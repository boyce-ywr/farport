//! 后台 ssh 没有终端，需要确认主机密钥或输入密码时，OpenSSH 以提示文本为参数启动 `SSH_ASKPASS` 程序并读取其标准输出。
//! 本程序以 askpass 模式启动时，经回环连接把提示交给主程序，由主窗口显示对话框；不使用系统原生窗口，避免被主窗口挡住。
//! 密码可保存到 Windows 凭据管理器（普通凭据，目标名 `Farport:<主机 ID>:<类型>`），不写入应用配置。
//! 类型：`password`、`passphrase` 是 SSH 的，`rdp` 是远程桌面的登录密码。
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::ffi::c_void;
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::ptr::null_mut;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc::{channel, Sender};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use tauri::{AppHandle, Emitter};

#[repr(C)]
struct Credential {
    flags: u32, kind: u32, target: *mut u16, comment: *mut u16, written: [u32; 2], blob_size: u32, blob: *mut u8,
    persist: u32, attribute_count: u32, attributes: *mut c_void, alias: *mut u16, user: *mut u16,
}
#[link(name = "advapi32")]
extern "system" {
    fn CredReadW(target: *const u16, kind: u32, flags: u32, credential: *mut *mut Credential) -> i32;
    fn CredWriteW(credential: *const Credential, flags: u32) -> i32;
    fn CredDeleteW(target: *const u16, kind: u32, flags: u32) -> i32;
    fn CredFree(buffer: *const c_void);
}

fn wide(text: &str) -> Vec<u16> { text.encode_utf16().chain(std::iter::once(0)).collect() }

pub(crate) fn read(target: &str) -> Option<String> {
    let mut credential: *mut Credential = null_mut();
    unsafe {
        if CredReadW(wide(target).as_ptr(), 1, 0, &mut credential) == 0 || credential.is_null() { return None; }
        let blob = std::slice::from_raw_parts((*credential).blob, (*credential).blob_size as usize).to_vec();
        CredFree(credential as *const c_void);
        String::from_utf8(blob).ok()
    }
}

pub(crate) fn write(target: &str, user: &str, secret: &str) {
    let (mut target, mut user, mut blob) = (wide(target), wide(user), secret.as_bytes().to_vec());
    let credential = Credential {
        flags: 0, kind: 1, target: target.as_mut_ptr(), comment: null_mut(), written: [0; 2], blob_size: blob.len() as u32, blob: blob.as_mut_ptr(),
        persist: 2, attribute_count: 0, attributes: null_mut(), alias: null_mut(), user: user.as_mut_ptr(),
    };
    unsafe { CredWriteW(&credential, 0); }
}

pub(crate) fn delete(target: &str) { unsafe { CredDeleteW(wide(target).as_ptr(), 1, 0); } }

/// 删除某台主机保存的全部凭据（删除主机或用户要求忘记密码时）。
pub fn forget(host_id: &str) {
    // `rdp` 是远程桌面的登录密码（见 rdp.rs）。
    for kind in ["password", "passphrase", "rdp"] {
        let target = format!("Farport:{host_id}:{kind}");
        delete(&target);
        if let Some(server) = SERVER.get() { server.remembered.lock().unwrap().remove(&target); }
    }
}

// ---------- 主程序一侧 ----------

#[derive(Serialize, Deserialize)]
struct Request { token: String, text: String, label: String, host: String, connection: String }
#[derive(Serialize, Deserialize)]
struct Reply { answer: Option<String> }

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct Prompt { id: u64, kind: &'static str, text: String, label: String, can_save: bool }

pub struct Answer { pub value: Option<String>, pub save: bool }

struct Server {
    port: u16,
    token: String,
    waiting: Mutex<HashMap<u64, Sender<Answer>>>,
    /// 已经交出过保存凭据的连接：同一连接再次询问说明凭据被拒绝。
    supplied: Mutex<HashSet<String>>,
    /// 本次运行中用户输入过的凭据，只在内存里；避免未保存密码时每个后台操作都重新询问。
    remembered: Mutex<HashMap<String, String>>,
}

static SERVER: OnceLock<Server> = OnceLock::new();
static PENDING: AtomicUsize = AtomicUsize::new(0);
static NEXT: AtomicUsize = AtomicUsize::new(1);

/// 有提示正在等待用户回答；后台命令据此暂停超时计时。
pub fn pending() -> bool { PENDING.load(Ordering::Relaxed) > 0 }

/// 后台 ssh 的环境变量；主程序尚未启动监听时返回空。
pub fn environment(host_id: &str, label: &str) -> Vec<(&'static str, String)> {
    let (Some(server), Ok(exe)) = (SERVER.get(), std::env::current_exe()) else { return Vec::new() };
    vec![
        ("SSH_ASKPASS", exe.to_string_lossy().into_owned()), ("SSH_ASKPASS_REQUIRE", "force".into()), ("DISPLAY", "farport".into()),
        ("FARPORT_ASKPASS", format!("{}:{}", server.port, server.token)), ("FARPORT_HOST_LABEL", label.into()),
        ("FARPORT_HOST_ID", host_id.into()), ("FARPORT_CONNECTION", uuid::Uuid::new_v4().to_string()),
    ]
}

pub fn answer(id: u64, value: Option<String>, save: bool) {
    if let Some(sender) = SERVER.get().and_then(|server| server.waiting.lock().unwrap().remove(&id)) { let _ = sender.send(Answer { value, save }); }
}

fn ask(app: &AppHandle, server: &Server, stream: &TcpStream, prompt: Prompt) -> Answer {
    let (sender, receiver) = channel();
    server.waiting.lock().unwrap().insert(prompt.id, sender);
    PENDING.fetch_add(1, Ordering::Relaxed);
    let id = prompt.id;
    let mut result = Answer { value: None, save: false };
    if app.emit("askpass", prompt).is_ok() {
        // 最多等 5 分钟；askpass 进程已退出（连接被取消或超时）时提前结束并关闭提示。
        let _ = stream.set_nonblocking(true);
        for _ in 0..1200 {
            match receiver.recv_timeout(Duration::from_millis(250)) {
                Ok(answer) => { result = answer; break; }
                Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => break,
                Err(_) => {}
            }
            match stream.peek(&mut [0u8; 1]) {
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {}
                _ => break,
            }
        }
        let _ = stream.set_nonblocking(false);
    }
    PENDING.fetch_sub(1, Ordering::Relaxed);
    server.waiting.lock().unwrap().remove(&id);
    let _ = app.emit("askpass-closed", id);
    result
}

fn handle(app: &AppHandle, server: &Server, stream: TcpStream) -> Option<()> {
    let mut line = String::new();
    BufReader::new(stream.try_clone().ok()?).read_line(&mut line).ok()?;
    let request: Request = serde_json::from_str(&line).ok()?;
    if request.token != server.token { return None; }
    let lower = request.text.to_lowercase();
    let id = NEXT.fetch_add(1, Ordering::Relaxed) as u64;
    let value = if lower.contains("(yes/no") {
        ask(app, server, &stream, Prompt { id, kind: "confirm", text: request.text, label: request.label, can_save: false }).value
    } else {
        let kind = if lower.contains("passphrase") { "passphrase" } else if lower.contains("password") { "password" } else { "" };
        let storable = !kind.is_empty() && !request.host.is_empty();
        let target = format!("Farport:{}:{kind}", request.host);
        let rejected = storable && !server.supplied.lock().unwrap().insert(request.connection.clone());
        if rejected { delete(&target); server.remembered.lock().unwrap().remove(&target); }
        let known = (storable && !rejected).then(|| server.remembered.lock().unwrap().get(&target).cloned().or_else(|| read(&target))).flatten();
        match known {
            Some(saved) => Some(saved),
            None => {
                // 没有保存的凭据：这次连接不算“已交出保存凭据”。
                if storable && !rejected { server.supplied.lock().unwrap().remove(&request.connection); }
                let reply = ask(app, server, &stream, Prompt { id, kind: "secret", text: request.text, label: request.label.clone(), can_save: storable });
                if let (Some(secret), true) = (&reply.value, storable) {
                    server.remembered.lock().unwrap().insert(target.clone(), secret.clone());
                    if reply.save { write(&target, &request.label, secret); }
                    server.supplied.lock().unwrap().insert(request.connection);
                }
                reply.value
            }
        }
    };
    let mut stream = stream;
    let _ = writeln!(stream, "{}", serde_json::to_string(&Reply { answer: value }).ok()?);
    Some(())
}

/// 主程序启动时调用一次：监听回环地址上的随机端口。
pub fn serve(app: AppHandle) {
    let Ok(listener) = TcpListener::bind("127.0.0.1:0") else { return };
    let Ok(address) = listener.local_addr() else { return };
    let server = SERVER.get_or_init(|| Server { port: address.port(), token: uuid::Uuid::new_v4().simple().to_string(), waiting: Mutex::new(HashMap::new()), supplied: Mutex::new(HashSet::new()), remembered: Mutex::new(HashMap::new()) });
    std::thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let app = app.clone();
            std::thread::spawn(move || { let _ = handle(&app, server, stream); });
        }
    });
}

// ---------- askpass 进程一侧 ----------

#[repr(C)]
struct ProcessEntry { size: u32, usage: u32, process: u32, heap: usize, module: u32, threads: u32, parent: u32, priority: i32, flags: u32, name: [u16; 260] }
#[link(name = "kernel32")]
extern "system" {
    fn CreateToolhelp32Snapshot(flags: u32, process: u32) -> isize;
    fn Process32FirstW(snapshot: isize, entry: *mut ProcessEntry) -> i32;
    fn Process32NextW(snapshot: isize, entry: *mut ProcessEntry) -> i32;
    fn OpenProcess(access: u32, inherit: i32, process: u32) -> isize;
    fn TerminateProcess(process: isize, code: u32) -> i32;
    fn CloseHandle(handle: isize) -> i32;
}

/// 用户取消提示时结束启动本进程的 ssh：否则 OpenSSH 会把空密码当作一次认证尝试发给服务器，可能触发登录防护。
fn terminate_parent_ssh() {
    unsafe {
        let snapshot = CreateToolhelp32Snapshot(0x2, 0); // TH32CS_SNAPPROCESS
        if snapshot == -1 { return; }
        let mut entry: ProcessEntry = std::mem::zeroed();
        entry.size = std::mem::size_of::<ProcessEntry>() as u32;
        let (mut parent, mut names) = (0u32, HashMap::new());
        let mut more = Process32FirstW(snapshot, &mut entry);
        while more != 0 {
            let length = entry.name.iter().position(|unit| *unit == 0).unwrap_or(entry.name.len());
            names.insert(entry.process, String::from_utf16_lossy(&entry.name[..length]).to_lowercase());
            if entry.process == std::process::id() { parent = entry.parent; }
            more = Process32NextW(snapshot, &mut entry);
        }
        CloseHandle(snapshot);
        if names.get(&parent).map(String::as_str) != Some("ssh.exe") { return; }
        let handle = OpenProcess(0x1, 0, parent); // PROCESS_TERMINATE
        if handle != 0 { TerminateProcess(handle, 255); CloseHandle(handle); }
    }
}

/// 返回进程退出码；回答写到标准输出。取消或失败时以非零退出，ssh 视为认证失败。
pub fn main(endpoint: &str) -> i32 {
    let Some((port, token)) = endpoint.split_once(':') else { return 1 };
    let variable = |name: &str| std::env::var(name).unwrap_or_default();
    let request = Request { token: token.into(), text: std::env::args().nth(1).unwrap_or_default(), label: variable("FARPORT_HOST_LABEL"), host: variable("FARPORT_HOST_ID"), connection: variable("FARPORT_CONNECTION") };
    let exchange = || -> Option<String> {
        let mut stream = TcpStream::connect(format!("127.0.0.1:{port}")).ok()?;
        writeln!(stream, "{}", serde_json::to_string(&request).ok()?).ok()?;
        let mut line = String::new();
        BufReader::new(stream).read_line(&mut line).ok()?;
        serde_json::from_str::<Reply>(&line).ok()?.answer
    };
    match exchange() {
        Some(answer) => { let mut output = std::io::stdout(); let _ = writeln!(output, "{answer}"); let _ = output.flush(); 0 }
        None => { terminate_parent_ssh(); 1 }
    }
}
