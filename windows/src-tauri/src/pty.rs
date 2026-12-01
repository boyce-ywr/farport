//! 终端会话：ConPTY 承载本机 Shell 或系统 ssh.exe。
use crate::mux::{self, Attachment};
use crate::ssh;
use crate::store::{self, Failure};
use portable_pty::{native_pty_system, ChildKiller, CommandBuilder, MasterPty, PtySize};
use serde::Deserialize;
use std::collections::HashMap;
use std::io::{Read, Write};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use tauri::ipc::{Channel, InvokeResponseBody};

#[derive(Clone, Deserialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Target {
    /// `shell`：powershell、cmd 或 `wsl:<发行版>`。
    Local { shell: String, #[serde(default)] attach: Option<Attachment>, /** 起始目录（分屏继承原窗格的目录）；无效时回到用户主目录。 */ #[serde(default)] cwd: Option<String> },
    #[serde(rename_all = "camelCase")]
    Ssh { host_id: String, attach: Option<Attachment>, #[serde(default)] agent: Option<crate::agent::Launch> },
}

struct Session {
    master: Box<dyn MasterPty + Send>,
    writer: Box<dyn Write + Send>,
    killer: Box<dyn ChildKiller + Send + Sync>,
    target: Target,
    /// 所属窗口的标签：窗口关闭时结束它的终端进程。
    window: String,
    /// 终端里直接启动的那个进程（Shell 或 ssh）。
    pid: Option<u32>,
}

// 读取另一个进程的当前目录：Windows 没有公开接口，按 x64 的固定布局从进程环境块读取。
// 只用于我们自己启动的本机 Shell（同为 64 位）；任何一步失败都返回 None。
#[link(name = "ntdll")]
extern "system" {
    fn NtQueryInformationProcess(process: isize, class: u32, information: *mut core::ffi::c_void, length: u32, returned: *mut u32) -> i32;
}
#[link(name = "kernel32")]
extern "system" {
    fn OpenProcess(access: u32, inherit: i32, pid: u32) -> isize;
    fn ReadProcessMemory(process: isize, address: usize, buffer: *mut core::ffi::c_void, size: usize, read: *mut usize) -> i32;
    fn CloseHandle(handle: isize) -> i32;
}
#[cfg(target_pointer_width = "64")]
fn process_directory(pid: u32) -> Option<String> {
    // PROCESS_QUERY_INFORMATION | PROCESS_VM_READ
    let process = unsafe { OpenProcess(0x0400 | 0x0010, 0, pid) };
    if process == 0 { return None; }
    let read = |address: usize, buffer: &mut [u8]| -> bool {
        let mut done = 0usize;
        unsafe { ReadProcessMemory(process, address, buffer.as_mut_ptr().cast(), buffer.len(), &mut done) != 0 && done == buffer.len() }
    };
    let word = |bytes: &[u8]| usize::from_le_bytes(bytes.try_into().unwrap());
    let result = (|| {
        // PROCESS_BASIC_INFORMATION：PebBaseAddress 在偏移 8。
        let mut basic = [0u8; 48];
        if unsafe { NtQueryInformationProcess(process, 0, basic.as_mut_ptr().cast(), 48, std::ptr::null_mut()) } != 0 { return None; }
        // PEB.ProcessParameters 在偏移 0x20；RTL_USER_PROCESS_PARAMETERS.CurrentDirectory.DosPath（UNICODE_STRING）在偏移 0x38。
        let mut pointer = [0u8; 8];
        if !read(word(&basic[8..16]) + 0x20, &mut pointer) { return None; }
        let mut string = [0u8; 16];
        if !read(word(&pointer) + 0x38, &mut string) { return None; }
        let length = u16::from_le_bytes([string[0], string[1]]) as usize;
        if length == 0 || length > 65534 || length % 2 != 0 { return None; }
        let mut text = vec![0u8; length];
        if !read(word(&string[8..16]), &mut text) { return None; }
        let path = String::from_utf16(&text.chunks_exact(2).map(|pair| u16::from_le_bytes([pair[0], pair[1]])).collect::<Vec<u16>>()).ok()?;
        // 当前目录以反斜杠结尾（盘符根目录保留）。
        let trimmed = path.trim_end_matches('\\');
        Some(if trimmed.ends_with(':') { format!("{trimmed}\\") } else { trimmed.to_string() })
    })();
    unsafe { CloseHandle(process) };
    result.filter(|path| std::path::Path::new(path).is_dir())
}
#[cfg(not(target_pointer_width = "64"))]
fn process_directory(_pid: u32) -> Option<String> { None }

#[derive(Default)]
pub struct Sessions {
    next: AtomicU32,
    map: Arc<Mutex<HashMap<u32, Session>>>,
}

fn size(cols: u16, rows: u16) -> PtySize { PtySize { cols: cols.max(2), rows: rows.max(2), pixel_width: 0, pixel_height: 0 } }

fn command(target: &Target) -> Result<CommandBuilder, Failure> {
    let mut command = match target {
        Target::Local { shell, attach, cwd } => {
            let mut command = if let Some(attach) = attach {
                // 本机只有 herdr：直接运行 herdr.exe 占用这个终端。
                if attach.kind != "herdr" { return Err("本机只支持 herdr 会话。".into()); }
                mux::validate_name("herdr", &attach.session)?;
                let mut c = CommandBuilder::new(mux::local_herdr().ok_or("本机没有找到 herdr。")?);
                if attach.create { c.args(["--session", &attach.session]); } else { c.args(["session", "attach", &attach.session]); }
                c
            } else { match shell.strip_prefix("wsl:") {
                // WSL：起始目录是发行版里的路径（来自 Shell 的目录报告）。
                Some(distribution) => { let mut c = CommandBuilder::new("wsl.exe"); c.args(["-d", distribution, "--cd", cwd.as_deref().filter(|path| path.starts_with('/') && !path.contains(['\0', '\n'])).unwrap_or("~")]); c }
                None if shell == "cmd" => CommandBuilder::new("cmd.exe"),
                None => {
                    // PowerShell 的 cd 不改进程的当前目录，外部读不到它的位置：启动时包一层提示符函数，让它在每次提示符前用 OSC 7 报告所在的文件系统目录。
                    // 用户配置文件照常加载（-NoExit 的命令在配置文件之后执行），原有的提示符保留。
                    const REPORT: &str = "$global:__farport_prompt = $function:prompt; function global:prompt { $l = $ExecutionContext.SessionState.Path.CurrentFileSystemLocation.ProviderPath; if ($l) { [Console]::Write(\"$([char]27)]7;file://$env:COMPUTERNAME/$($l -replace '\\\\','/')$([char]7)\") }; & $global:__farport_prompt }";
                    let mut c = CommandBuilder::new("powershell.exe");
                    c.args(["-NoLogo", "-NoExit", "-EncodedCommand", &base64::Engine::encode(&base64::engine::general_purpose::STANDARD, REPORT.encode_utf16().flat_map(u16::to_le_bytes).collect::<Vec<u8>>())]);
                    c
                }
            } };
            match cwd.as_deref().filter(|path| !shell.starts_with("wsl:") && std::path::Path::new(path).is_absolute() && std::path::Path::new(path).is_dir()) {
                Some(directory) => command.cwd(directory),
                None => if let Some(home) = std::env::var_os("USERPROFILE") { command.cwd(home); },
            }
            command
        }
        Target::Ssh { host_id, attach, agent } => {
            let host = store::host(host_id)?;
            let mut command = CommandBuilder::new(ssh::ssh_exe());
            command.args(ssh::options(&host, true)?);
            command.args(["-tt", &host.address]);
            if let Some(attach) = attach {
                // Windows 原生 Shell 的主机没有 /bin/sh：herdr 经 PowerShell 进入。
                if attach.kind == "herdr" && mux::is_windows(&host) { command.arg(mux::windows_attach_command(attach)?); } else { command.arg(mux::attach_command(attach)?); }
            }
            else if let Some(agent) = agent { command.arg(crate::agent::command(&host, agent)?); }
            command
        }
    };
    command.env("TERM", "xterm-256color");
    command.env("COLORTERM", "truecolor");
    for key in ["SSH_ASKPASS", "SSH_ASKPASS_REQUIRE", "FARPORT_CDP_PORT", "HERDR_ENV"] { command.env_remove(key); }
    Ok(command)
}

impl Sessions {
    pub fn spawn(&self, window: &str, target: Target, cols: u16, rows: u16, output: Channel<InvokeResponseBody>) -> Result<u32, Failure> {
        let pair = native_pty_system().openpty(size(cols, rows)).map_err(|e| e.to_string())?;
        let mut child = pair.slave.spawn_command(command(&target)?).map_err(|e| format!("无法启动终端进程：{e}"))?;
        drop(pair.slave);
        let mut reader = pair.master.try_clone_reader().map_err(|e| e.to_string())?;
        let writer = pair.master.take_writer().map_err(|e| e.to_string())?;
        // 进程退出码由等待线程写入；ssh 以 255 表示连接层面的失败，界面据此决定是否自动重连。
        let code = Arc::new(std::sync::atomic::AtomicI64::new(-1));
        let reported = code.clone();
        std::thread::spawn(move || {
            let mut buffer = [0u8; 16384];
            while let Ok(count) = reader.read(&mut buffer) {
                if count == 0 || output.send(InvokeResponseBody::Raw(buffer[..count].to_vec())).is_err() { break; }
            }
            let _ = output.send(InvokeResponseBody::Json(format!("{{\"exit\":{}}}", reported.load(Ordering::Relaxed))));
        });
        let pid = child.process_id();
        let id = self.next.fetch_add(1, Ordering::Relaxed) + 1;
        self.map.lock().unwrap().insert(id, Session { master: pair.master, writer, killer: child.clone_killer(), target, window: window.to_string(), pid });
        // ConPTY 在子进程退出后不会自行结束输出流：等进程退出、留出时间输出最后的内容，再关闭伪终端让读取线程结束。
        let map = self.map.clone();
        std::thread::spawn(move || {
            if let Ok(status) = child.wait() { code.store(status.exit_code() as i64, Ordering::Relaxed); }
            std::thread::sleep(std::time::Duration::from_millis(200));
            map.lock().unwrap().remove(&id);
        });
        Ok(id)
    }
    pub fn write(&self, id: u32, data: &[u8]) -> Result<(), Failure> {
        let mut map = self.map.lock().unwrap();
        let session = map.get_mut(&id).ok_or("终端已关闭。")?;
        session.writer.write_all(data).map_err(|e| e.to_string())
    }
    pub fn resize(&self, id: u32, cols: u16, rows: u16) -> Result<(), Failure> {
        let map = self.map.lock().unwrap();
        map.get(&id).ok_or("终端已关闭。")?.master.resize(size(cols, rows)).map_err(|e| e.to_string())
    }
    /// 结束某个窗口的全部终端进程（空闲的 ssh 不产生输出，不会因窗口消失而自行结束）。
    pub fn kill_window(&self, window: &str) {
        let mut map = self.map.lock().unwrap();
        let ids: Vec<u32> = map.iter().filter(|(_, session)| session.window == window).map(|(id, _)| *id).collect();
        for id in ids { if let Some(mut session) = map.remove(&id) { let _ = session.killer.kill(); } }
    }
    /// 本机 Shell（PowerShell、cmd）当前所在的目录；ssh、WSL、herdr 的终端返回 None。
    pub fn directory(&self, id: u32) -> Option<String> {
        let map = self.map.lock().unwrap();
        let session = map.get(&id)?;
        match &session.target { Target::Local { shell, attach: None, .. } if !shell.starts_with("wsl:") => process_directory(session.pid?), _ => None }
    }
    pub fn kill(&self, id: u32) {
        if let Some(mut session) = self.map.lock().unwrap().remove(&id) { let _ = session.killer.kill(); }
    }
    pub fn target(&self, id: u32) -> Result<Target, Failure> {
        self.map.lock().unwrap().get(&id).map(|session| session.target.clone()).ok_or_else(|| "终端已关闭。".into())
    }
}
