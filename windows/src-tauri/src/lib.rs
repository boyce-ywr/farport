mod agent;
mod askpass;
mod attach;
mod files;
mod monitor;
mod mux;
mod pty;
mod rdp;
mod ssh;
mod store;
mod transfer;
mod tunnel;

use files::{Entry, Files};
use serde::Serialize;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use store::{Failure, Host};
use tauri::ipc::{Channel, InvokeResponseBody};
use tauri::{Manager, State, WebviewUrl, WebviewWindowBuilder};

/// 文件浏览复用的 SFTP 连接，每台主机一条。
#[derive(Default)]
struct Browsers(Mutex<HashMap<String, Arc<Mutex<Box<dyn Files>>>>>);

impl Browsers {
    fn with<T>(&self, host_id: &Option<String>, action: impl Fn(&mut dyn Files) -> Result<T, Failure>) -> Result<T, Failure> {
        let Some(id) = host_id else { return action(&mut files::Local) };
        let host = store::host(id)?;
        for attempt in 0..2 {
            let cached = self.0.lock().unwrap().get(id).cloned();
            let (connection, reused) = match cached {
                Some(connection) => (connection, true),
                None => {
                    let connection = Arc::new(Mutex::new(files::open(Some(&host))?));
                    self.0.lock().unwrap().insert(id.clone(), connection.clone());
                    (connection, false)
                }
            };
            let result = action(connection.lock().unwrap().as_mut());
            match result {
                // 复用的连接可能已被对端关闭：丢弃后重连一次。
                Err(error) if reused && attempt == 0 && error.contains("已断开") => { self.0.lock().unwrap().remove(id); }
                other => return other,
            }
        }
        unreachable!()
    }
}

#[tauri::command(async)]
fn hosts_load() -> Result<Vec<Host>, Failure> { store::load_hosts() }

#[tauri::command(async)]
fn hosts_save(browsers: State<Browsers>, transfers: State<transfer::Transfers>, desktops: State<rdp::Desktops>, hosts: Vec<Host>) -> Result<(), Failure> {
    let before = store::load_hosts().unwrap_or_default();
    // 有未完成传输的主机不能改连接参数或删除，否则任务会连到别处或永远失败。
    let busy = transfers.busy_hosts();
    for old in before.iter().filter(|old| busy.contains(&old.id)) {
        let changed = match hosts.iter().find(|host| host.id == old.id) {
            Some(host) => (&host.address, host.port, &host.username, &host.identity_file, &host.jump_host) != (&old.address, old.port, &old.username, &old.identity_file, &old.jump_host),
            None => true,
        };
        if changed { return Err(format!("主机“{}”关联未完成的传输任务，请先等待完成或取消后再修改、删除。", old.name)); }
    }
    store::save_hosts(&hosts)?;
    browsers.0.lock().unwrap().clear();
    for removed in before.iter().filter(|old| !hosts.iter().any(|host| host.id == old.id)) {
        askpass::forget(&removed.id);
        for id in desktops.of_host(&removed.id) { desktops.close(id); }
    }
    Ok(())
}

#[tauri::command(async)]
fn hosts_export(path: String) -> Result<usize, Failure> {
    let hosts = store::load_hosts()?;
    std::fs::write(&path, serde_json::to_string_pretty(&hosts).map_err(|e| e.to_string())?).map_err(|e| format!("无法写入文件：{e}"))?;
    Ok(hosts.len())
}

/// 导入 Farport（Mac 或 Windows）导出的 hosts.json；ID 相同的主机以导入内容为准。
#[tauri::command(async)]
fn hosts_import(path: String) -> Result<usize, Failure> {
    let text = std::fs::read_to_string(&path).map_err(|e| format!("无法读取文件：{e}"))?;
    let incoming: Vec<Host> = serde_json::from_str(text.trim_start_matches('\u{feff}')).map_err(|e| format!("不是有效的 Farport 主机配置：{e}"))?;
    for host in &incoming { host.validate().map_err(|error| format!("{}：{error}", host.name))?; }
    let mut hosts = store::load_hosts()?;
    for host in &incoming {
        match hosts.iter_mut().find(|existing| existing.id == host.id) { Some(existing) => *existing = host.clone(), None => hosts.push(host.clone()) }
    }
    store::save_hosts(&hosts)?;
    Ok(incoming.len())
}

#[tauri::command(async)]
fn host_forget(host_id: String) { askpass::forget(&host_id); }

#[derive(Serialize)]
struct TestResult { millis: u128, sftp: bool, detail: String }

#[tauri::command(async)]
fn host_test(host: Host) -> Result<TestResult, Failure> {
    let started = Instant::now();
    let output = ssh::run(&host, "echo FARPORT_SSH_READY", None, Duration::from_secs(120), None)?.checked()?;
    if !output.text().contains("FARPORT_SSH_READY") { return Err("SSH 已连接，但没有收到预期的回应。".into()); }
    let sftp = files::Sftp::connect(&host).and_then(|mut client| client.resolve(""));
    Ok(TestResult {
        millis: started.elapsed().as_millis(), sftp: sftp.is_ok(),
        detail: match sftp { Ok(_) => "SSH 认证与 SFTP 文件访问均通过。".into(), Err(error) => format!("SSH 已连接，但 SFTP 不可用：{error}") },
    })
}

#[derive(Serialize)]
struct LocalShell { id: String, title: String }

#[tauri::command(async)]
fn local_shells() -> Vec<LocalShell> {
    let mut shells = vec![LocalShell { id: "powershell".into(), title: "PowerShell".into() }, LocalShell { id: "cmd".into(), title: "CMD".into() }];
    // 没装过发行版的机器上，系统自带的 wsl.exe 会另开一个控制台窗口提示“按任意键安装”，盖住 Farport 并抢走焦点。
    // 发行版登记在当前用户的 Lxss 键下：没有这个键就不调 wsl.exe。
    let mut registered = std::process::Command::new("reg.exe");
    registered.args(["query", r"HKCU\Software\Microsoft\Windows\CurrentVersion\Lxss"]).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
    { use std::os::windows::process::CommandExt; registered.creation_flags(0x0800_0000); }
    if !registered.status().is_ok_and(|status| status.success()) { return shells; }
    let mut command = std::process::Command::new("wsl.exe");
    command.args(["-l", "-q"]);
    { use std::os::windows::process::CommandExt; command.creation_flags(0x0800_0000); }
    if let Ok(output) = ssh::run_process(command, None, Duration::from_secs(5), None) {
        if output.status == 0 {
            let units: Vec<u16> = output.stdout.chunks_exact(2).map(|pair| u16::from_le_bytes([pair[0], pair[1]])).collect();
            for name in String::from_utf16_lossy(&units).lines().map(|line| line.trim().trim_start_matches('\u{feff}')).filter(|line| !line.is_empty()) {
                if name.chars().all(|c| c.is_ascii_alphanumeric() || "-._".contains(c)) { shells.push(LocalShell { id: format!("wsl:{name}"), title: format!("WSL · {name}") }); }
            }
        }
    }
    shells
}

#[tauri::command(async)]
fn term_spawn(window: tauri::Window, sessions: State<pty::Sessions>, target: pty::Target, cols: u16, rows: u16, output: Channel<InvokeResponseBody>) -> Result<u32, Failure> {
    sessions.spawn(window.label(), target, cols, rows, output)
}
#[tauri::command]
fn term_directory(sessions: State<pty::Sessions>, id: u32) -> Option<String> { sessions.directory(id) }
#[tauri::command]
fn term_write(sessions: State<pty::Sessions>, id: u32, data: String) -> Result<(), Failure> { sessions.write(id, data.as_bytes()) }
#[tauri::command]
fn term_write_bytes(sessions: State<pty::Sessions>, id: u32, data: Vec<u8>) -> Result<(), Failure> { sessions.write(id, &data) }
#[tauri::command]
fn term_resize(sessions: State<pty::Sessions>, id: u32, cols: u16, rows: u16) -> Result<(), Failure> { sessions.resize(id, cols, rows) }
#[tauri::command]
fn term_kill(sessions: State<pty::Sessions>, id: u32) { sessions.kill(id) }

#[tauri::command(async)]
fn mux_overview(host_id: Option<String>) -> Result<Vec<mux::Tool>, Failure> {
    match host_id { Some(id) => mux::overview(&store::host(&id)?), None => mux::overview_local() }
}
#[tauri::command(async)]
fn mux_action(host_id: Option<String>, kind: String, action: String, session: String, pane: String, name: String) -> Result<(), Failure> {
    match host_id {
        Some(id) => mux::action(&store::host(&id)?, &kind, &action, &session, &pane, &name),
        None if kind == "herdr" => mux::action_local(&action, &session, &name),
        None => Err("本机只支持 herdr 会话。".into()),
    }
}

#[tauri::command(async)]
fn tmux_selection(host_id: String, session: String) -> Result<Option<String>, Failure> { mux::tmux_selection(&store::host(&host_id)?, &session) }
#[tauri::command(async)]
fn tmux_clipboard_relay(host_id: String, session: String) -> Result<(bool, bool), Failure> { mux::tmux_clipboard_relay(&store::host(&host_id)?, &session) }
#[tauri::command(async)]
fn tmux_directory(host_id: String, session: String) -> Result<String, Failure> { mux::tmux_directory(&store::host(&host_id)?, &session) }

/// 连接诊断：版本与连接参数，不含密码、口令和密钥内容。
#[tauri::command(async)]
fn diagnostics(app: tauri::AppHandle, host_id: Option<String>) -> Result<String, Failure> {
    use std::os::windows::process::CommandExt;
    let run = |program: &str, arguments: &[&str]| std::process::Command::new(program).args(arguments).creation_flags(0x0800_0000).output()
        .map(|output| format!("{}{}", String::from_utf8_lossy(&output.stdout), String::from_utf8_lossy(&output.stderr)).trim().to_string()).unwrap_or_else(|error| error.to_string());
    let mut lines = vec![format!("Farport for Windows {}", app.package_info().version), run("cmd.exe", &["/c", "ver"]).chars().filter(char::is_ascii).collect::<String>().replace("[ ", "["),
                         format!("ssh: {} ({})", run(&ssh::ssh_exe().to_string_lossy(), &["-V"]), ssh::ssh_exe().display())];
    if let Some(id) = host_id {
        let host = store::host(&id)?;
        lines.push(format!("host: {}@{}:{}", if host.username.is_empty() { "(default)" } else { &host.username }, host.address, host.port));
        lines.push(format!("identity file: {}", if host.identity_file.is_empty() { "(agent / default)" } else { &host.identity_file }));
        lines.push(format!("jump host: {}", if host.jump_host.is_empty() { "(none)" } else { &host.jump_host }));
        if host.has_ssh() { lines.push(format!("ssh options: {}", ssh::options(&host, true)?.join(" "))); } else { lines.push("ssh: not configured for this host".into()); }
        let desktop = host.desktop();
        lines.push(format!("desktop: {}:{} route={} dynamic-resolution={}", desktop.address, desktop.port, desktop.route, desktop.dynamic_resolution));
    } else { lines.push("target: local shell".into()); }
    Ok(lines.join("\n"))
}

#[derive(Serialize)]
struct Listing { path: String, parent: Option<String>, entries: Vec<Entry>, skipped: u32 }

#[tauri::command(async)]
fn files_list(browsers: State<Browsers>, host_id: Option<String>, path: String) -> Result<Listing, Failure> {
    browsers.with(&host_id, |fs| {
        let path = fs.resolve(&path)?;
        let entries = fs.list(&path)?;
        Ok(Listing { entries, parent: fs.parent(&path), skipped: fs.skipped(), path })
    })
}
#[tauri::command(async)]
fn files_mkdir(browsers: State<Browsers>, host_id: Option<String>, parent: String, name: String) -> Result<(), Failure> {
    if !files::valid_name(&name) { return Err("名称不能为空，也不能包含 / 或 \\。".into()); }
    browsers.with(&host_id, |fs| { let path = fs.join(&parent, &name); fs.mkdir(&path) })
}
#[tauri::command(async)]
fn files_rename(browsers: State<Browsers>, host_id: Option<String>, path: String, name: String) -> Result<(), Failure> {
    if !files::valid_name(&name) { return Err("名称不能为空，也不能包含 / 或 \\。".into()); }
    browsers.with(&host_id, |fs| {
        let target = fs.join(&fs.parent(&path).ok_or("不能重命名根目录。")?, &name);
        if fs.stat(&target)?.is_some() { return Err("已存在同名项目。".into()); }
        fs.rename(&path, &target, false)
    })
}
/// 删除文件或整个目录（不跟随符号链接）。
#[tauri::command(async)]
fn files_delete(browsers: State<Browsers>, host_id: Option<String>, paths: Vec<String>) -> Result<(), Failure> {
    browsers.with(&host_id, |fs| {
        for path in &paths {
            if fs.parent(path).is_none() || path == "\\" || path.trim_end_matches(['\\', '/']).len() <= 2 { return Err("不能删除根目录或盘符。".into()); }
            let Some(entry) = fs.stat(path)? else { continue };
            if !entry.is_dir || entry.is_link { fs.remove_file(path)?; continue; }
            // 先序收集目录，逆序删除。
            let (mut directories, mut stack) = (vec![path.clone()], vec![path.clone()]);
            while let Some(directory) = stack.pop() {
                for child in fs.list(&directory)? {
                    if child.is_dir && !child.is_link { directories.push(child.path.clone()); stack.push(child.path); } else { fs.remove_file(&child.path)?; }
                }
            }
            for directory in directories.iter().rev() { fs.remove_dir(directory)?; }
        }
        Ok(())
    })
}

/// 修改权限（仅远端；三位八进制）。
#[tauri::command(async)]
fn files_chmod(browsers: State<Browsers>, host_id: Option<String>, path: String, mode: u32) -> Result<(), Failure> {
    if host_id.is_none() { return Err("此电脑上的文件不支持修改 POSIX 权限。".into()); }
    if mode > 0o777 { return Err("请输入三位八进制权限，例如 644 或 755。".into()); }
    browsers.with(&host_id, |fs| fs.chmod(&path, mode))
}
/// 新建空文本文件；已存在时失败。
#[tauri::command(async)]
fn files_touch(browsers: State<Browsers>, host_id: Option<String>, parent: String, name: String) -> Result<String, Failure> {
    if !files::valid_name(&name) { return Err("名称不能为空，也不能包含 / 或 \\。".into()); }
    browsers.with(&host_id, |fs| { let path = fs.join(&parent, &name); fs.write_new(&path, &mut std::io::empty(), &mut |_| true)?; Ok(path) })
}
#[tauri::command(async)]
fn hosts_import_ssh_config(path: String) -> Result<usize, Failure> { store::import_ssh_config(&path) }
#[tauri::command]
fn default_ssh_config() -> String { std::env::var("USERPROFILE").map(|home| format!("{home}\\.ssh\\config")).unwrap_or_default() }
/// 在资源管理器中打开应用数据目录。
#[tauri::command(async)]
fn open_data_dir() -> Result<(), Failure> {
    std::process::Command::new("explorer.exe").arg(store::data_dir()?).spawn().map(|_| ()).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn files_stat(browsers: State<Browsers>, host_id: Option<String>, path: String) -> Result<Option<Entry>, Failure> { browsers.with(&host_id, |fs| fs.stat(&path)) }

/// 预览用的分段读取；返回原始字节。
#[tauri::command(async)]
fn files_read(browsers: State<Browsers>, host_id: Option<String>, path: String, offset: u64, length: usize) -> Result<tauri::ipc::Response, Failure> {
    if length > 64 * 1024 * 1024 { return Err("单次读取超过上限。".into()); }
    browsers.with(&host_id, |fs| fs.read_at(&path, offset, length)).map(tauri::ipc::Response::new)
}

#[derive(Serialize)]
struct Saved { size: u64, modified: u64, hash: String }

/// 保存编辑：先核对文件自打开以来没有变化（大小、修改时间、内容哈希），再写临时文件并替换。
/// SFTP 没有原子的“比较并替换”，核对与替换之间仍有极短的窗口。
#[tauri::command(async)]
fn files_save(browsers: State<Browsers>, host_id: Option<String>, path: String, text: String, base_size: u64, base_modified: u64, base_hash: String) -> Result<Saved, Failure> {
    use sha2::{Digest, Sha256};
    const LIMIT: usize = 512 * 1024;
    let hex = |bytes: &[u8]| Sha256::digest(bytes).iter().map(|byte| format!("{byte:02x}")).collect::<String>();
    if text.len() > LIMIT { return Err("内容超过 512 KiB 的编辑上限，未保存。".into()); }
    browsers.with(&host_id, |fs| {
        let changed = || "文件在打开后已被修改，未保存。请复制你的改动，重新打开后再编辑。".to_string();
        let entry = fs.stat(&path)?.ok_or("文件已不存在，未保存。")?;
        if entry.is_dir { return Err("目标是文件夹，未保存。".into()); }
        if entry.size != base_size || entry.modified != base_modified { return Err(changed()); }
        if hex(&fs.read_at(&path, 0, LIMIT + 1)?) != base_hash { return Err(changed()); }
        let directory = fs.parent(&path).ok_or("路径不正确。")?;
        let partial = fs.join(&directory, &format!(".farport-edit-{}", uuid::Uuid::new_v4().simple()));
        let result = (|| {
            fs.write_new(&partial, &mut text.as_bytes(), &mut |_| true)?;
            if entry.mode & 0o777 != 0 { fs.chmod(&partial, entry.mode & 0o777)?; }
            if fs.read_at(&partial, 0, LIMIT + 1)? != text.as_bytes() { return Err("写入后的内容与编辑内容不一致，未替换原文件。".to_string()); }
            fs.rename(&partial, &path, true)
        })();
        if let Err(error) = result { let _ = fs.remove_file(&partial); return Err(error); }
        let saved = fs.stat(&path)?.ok_or("保存后无法读取文件信息。")?;
        Ok(Saved { size: saved.size, modified: saved.modified, hash: hex(text.as_bytes()) })
    })
}

/// 流式预览的文件登记：令牌 →（主机、路径、类型、大小）。只有登记过的文件能经 `fpmedia` 协议读取。
#[derive(Default)]
struct Media(Mutex<HashMap<String, (Option<String>, String, String, u64)>>);

#[tauri::command(async)]
fn media_open(browsers: State<Browsers>, media: State<Media>, host_id: Option<String>, path: String, mime: String) -> Result<String, Failure> {
    let entry = browsers.with(&host_id, |fs| fs.stat(&path))?.ok_or("文件已不存在。")?;
    if entry.is_dir { return Err("目标是文件夹。".into()); }
    let token = uuid::Uuid::new_v4().simple().to_string();
    media.0.lock().unwrap().insert(token.clone(), (host_id, path, mime, entry.size));
    Ok(token)
}
#[tauri::command]
fn media_close(media: State<Media>, token: String) { media.0.lock().unwrap().remove(&token); }

/// 按 Range 分段返回已登记文件的内容，每次最多 4 MiB；播放器按需继续请求。
fn media_response(app: &tauri::AppHandle, request: &tauri::http::Request<Vec<u8>>) -> tauri::http::Response<Vec<u8>> {
    use tauri::http::{Response, StatusCode};
    let fail = |status: StatusCode| Response::builder().status(status).body(Vec::new()).unwrap();
    let token = request.uri().path().trim_start_matches('/').to_string();
    let Some((host_id, path, mime, size)) = app.state::<Media>().0.lock().unwrap().get(&token).cloned() else { return fail(StatusCode::NOT_FOUND) };
    let range = request.headers().get("range").and_then(|value| value.to_str().ok()).and_then(|value| value.strip_prefix("bytes=")).map(str::to_string);
    let (start, end) = match &range {
        Some(range) => {
            let (from, to) = range.split_once('-').unwrap_or((range.as_str(), ""));
            let Ok(start) = from.trim().parse::<u64>() else { return fail(StatusCode::RANGE_NOT_SATISFIABLE) };
            (start, to.trim().parse::<u64>().ok())
        }
        None => (0, None),
    };
    if start >= size && size > 0 { return fail(StatusCode::RANGE_NOT_SATISFIABLE) }
    let last = end.unwrap_or(u64::MAX).min(size.saturating_sub(1)).min(start + 4 * 1024 * 1024 - 1);
    let length = if size == 0 { 0 } else { (last - start + 1) as usize };
    let data = match app.state::<Browsers>().with(&host_id, |fs| fs.read_at(&path, start, length)) { Ok(data) => data, Err(_) => return fail(StatusCode::INTERNAL_SERVER_ERROR) };
    Response::builder().status(StatusCode::PARTIAL_CONTENT).header("content-type", mime).header("accept-ranges", "bytes")
        .header("content-range", format!("bytes {start}-{}/{size}", start + data.len().max(1) as u64 - 1)).header("content-length", data.len().to_string())
        .header("access-control-allow-origin", "*").body(data).unwrap()
}

/// 目录范围的 HTML 预览登记：令牌 →（主机、根目录）。只能读取该目录及其子目录中的文件。
#[derive(Default)]
struct Sites(Mutex<HashMap<String, (Option<String>, String)>>);

#[tauri::command]
fn site_open(sites: State<Sites>, host_id: Option<String>, directory: String) -> String {
    let token = uuid::Uuid::new_v4().simple().to_string();
    sites.0.lock().unwrap().insert(token.clone(), (host_id, directory));
    token
}
#[tauri::command]
fn site_close(sites: State<Sites>, server: State<SiteServer>, token: String) {
    let mut sites = sites.0.lock().unwrap();
    sites.remove(&token);
    // 预览关闭时，由它派生的浏览器地址一并失效。
    server.tokens.lock().unwrap().retain(|browser, (parent, _)| { if *parent == token { sites.remove(browser); false } else { true } });
}

/// “在浏览器打开”用的本机 HTTP 服务：只监听 127.0.0.1，地址以一次性令牌开头，只能读取该 HTML 所在目录。
/// 令牌 →（来源预览令牌、是否允许脚本）。
#[derive(Default)]
struct SiteServer { port: Mutex<Option<u16>>, tokens: Mutex<HashMap<String, (String, bool)>> }

fn site_serve(app: tauri::AppHandle, listener: std::net::TcpListener, port: u16) {
    use std::io::{BufRead, BufReader, Write};
    for stream in listener.incoming().flatten() {
        let app = app.clone();
        std::thread::spawn(move || {
            let mut stream = stream;
            let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
            let _ = stream.set_write_timeout(Some(Duration::from_secs(60)));
            let Ok(clone) = stream.try_clone() else { return };
            let mut reader = BufReader::new(clone);
            let mut line = String::new();
            if reader.read_line(&mut line).is_err() { return; }
            // 核对 Host 头，防止别的域名经 DNS 重绑定访问这个端口。
            let mut host_ok = false;
            loop {
                let mut header = String::new();
                match reader.read_line(&mut header) { Ok(0) | Err(_) => break, Ok(_) => {} }
                if header.trim().is_empty() { break; }
                if let Some((key, value)) = header.split_once(':') { if key.eq_ignore_ascii_case("host") { host_ok = value.trim() == format!("127.0.0.1:{port}"); } }
            }
            let mut parts = line.split_whitespace();
            let (method, target) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
            let token = target.trim_start_matches('/').split('/').next().unwrap_or("").to_string();
            let scripts = app.state::<SiteServer>().tokens.lock().unwrap().get(&token).map(|(_, scripts)| *scripts);
            let mut write = |status: &str, mime: &str, policy: &str, body: &[u8]| {
                let head = format!("HTTP/1.1 {status}\r\nContent-Type: {mime}\r\nContent-Length: {}\r\nContent-Security-Policy: {policy}\r\nX-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n", body.len());
                let _ = stream.write_all(head.as_bytes()).and_then(|_| stream.write_all(body));
            };
            let (Some(scripts), true, true) = (scripts, host_ok, method == "GET" && target.starts_with('/')) else { return write("404 Not Found", "text/plain", "default-src 'none'", b"") };
            let Ok(request) = tauri::http::Request::builder().uri(format!("http://127.0.0.1{target}")).body(Vec::new()) else { return write("400 Bad Request", "text/plain", "default-src 'none'", b"") };
            let response = site_response(&app, &request);
            if response.status() != tauri::http::StatusCode::OK { return write("404 Not Found", "text/plain", "default-src 'none'", b""); }
            let header = |name: &str| response.headers().get(name).and_then(|value| value.to_str().ok()).unwrap_or("").to_string();
            // 默认不运行脚本；用户在预览里允许脚本后打开的地址才放行。
            let policy = header("content-security-policy") + if scripts { "" } else { "; script-src 'none'" };
            write("200 OK", &header("content-type"), &policy, response.body());
        });
    }
}

/// 在默认浏览器打开正在预览的 HTML。返回地址；验收时设置 FARPORT_NO_BROWSER 只返回地址、不打开浏览器。
#[tauri::command(async)]
fn site_browse(app: tauri::AppHandle, sites: State<Sites>, server: State<SiteServer>, token: String, name: String, scripts: bool) -> Result<String, Failure> {
    if name.is_empty() || !name.chars().all(|c| c.is_ascii_alphanumeric() || "%._~!'()*-".contains(c)) { return Err("文件名无法用于浏览器地址。".into()); }
    let origin = sites.0.lock().unwrap().get(&token).cloned().ok_or("预览已关闭，请重新打开文件。")?;
    let port = {
        let mut port = server.port.lock().unwrap();
        match *port {
            Some(port) => port,
            None => {
                let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).map_err(|e| format!("无法启动本机预览服务：{e}"))?;
                let bound = listener.local_addr().map_err(|e| e.to_string())?.port();
                let handle = app.clone();
                std::thread::spawn(move || site_serve(handle, listener, bound));
                *port = Some(bound);
                bound
            }
        }
    };
    let browser = uuid::Uuid::new_v4().simple().to_string();
    sites.0.lock().unwrap().insert(browser.clone(), origin);
    server.tokens.lock().unwrap().insert(browser.clone(), (token, scripts));
    let url = format!("http://127.0.0.1:{port}/{browser}/{name}");
    if std::env::var_os("FARPORT_NO_BROWSER").is_none() { open_url(url.clone())?; }
    Ok(url)
}

/// `http://fpsite.localhost/<令牌>/<相对路径>`：返回登记目录下的文件。响应带内容安全策略，页面只能加载本目录资源，外部网络请求被阻止。
fn site_response(app: &tauri::AppHandle, request: &tauri::http::Request<Vec<u8>>) -> tauri::http::Response<Vec<u8>> {
    use tauri::http::{Response, StatusCode};
    let fail = |status: StatusCode| Response::builder().status(status).body(Vec::new()).unwrap();
    let path = request.uri().path().trim_start_matches('/').to_string();
    let Some((token, relative)) = path.split_once('/') else { return fail(StatusCode::NOT_FOUND) };
    let Some((host_id, root)) = app.state::<Sites>().0.lock().unwrap().get(token).cloned() else { return fail(StatusCode::NOT_FOUND) };
    // 逐段解码并拒绝 ..、绝对路径和反斜杠，保证不越出登记目录。
    let mut segments = Vec::new();
    for raw in relative.split('/').filter(|part| !part.is_empty()) {
        let mut bytes = Vec::new();
        let mut chars = raw.bytes();
        while let Some(byte) = chars.next() {
            if byte == b'%' {
                let hex = [chars.next().unwrap_or(b'x'), chars.next().unwrap_or(b'x')];
                match u8::from_str_radix(std::str::from_utf8(&hex).unwrap_or("x"), 16) { Ok(value) => bytes.push(value), Err(_) => return fail(StatusCode::BAD_REQUEST) }
            } else { bytes.push(byte); }
        }
        let Ok(segment) = String::from_utf8(bytes) else { return fail(StatusCode::BAD_REQUEST) };
        if segment == ".." || segment == "." || segment.contains(['/', '\\', '\0']) || segment.contains(':') { return fail(StatusCode::FORBIDDEN) }
        segments.push(segment);
    }
    if segments.is_empty() { return fail(StatusCode::NOT_FOUND) }
    let mime = match segments.last().and_then(|name| name.rsplit_once('.')).map(|(_, extension)| extension.to_ascii_lowercase()).as_deref() {
        Some("html" | "htm") => "text/html; charset=utf-8", Some("css") => "text/css; charset=utf-8", Some("js" | "mjs") => "text/javascript; charset=utf-8", Some("json") => "application/json",
        Some("svg") => "image/svg+xml", Some("png") => "image/png", Some("jpg" | "jpeg") => "image/jpeg", Some("gif") => "image/gif", Some("webp") => "image/webp", Some("ico") => "image/x-icon",
        Some("woff2") => "font/woff2", Some("woff") => "font/woff", Some("ttf") => "font/ttf", Some("txt" | "md") => "text/plain; charset=utf-8", _ => "application/octet-stream",
    };
    let data = app.state::<Browsers>().with(&host_id, |fs| {
        let full = segments.iter().fold(root.clone(), |path, part| fs.join(&path, part));
        let entry = fs.stat(&full)?.ok_or("not found")?;
        if entry.is_dir || entry.size > 32 * 1024 * 1024 { return Err("unsupported".into()); }
        fs.read_at(&full, 0, entry.size as usize)
    });
    match data {
        Ok(data) => Response::builder().status(StatusCode::OK).header("content-type", mime)
            .header("content-security-policy", "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:; connect-src 'self'; form-action 'none'").body(data).unwrap(),
        Err(_) => fail(StatusCode::NOT_FOUND),
    }
}

/// 各窗口共用的 WebView2 启动参数（同一用户数据目录下必须一致）。
struct BrowserArgs(String);

fn open_window(app: &tauri::AppHandle, label: &str) -> Result<(), Box<dyn std::error::Error>> {
    WebviewWindowBuilder::new(app, label, WebviewUrl::default())
        .title("栖远 Farport")
        .inner_size(1280.0, 800.0)
        .min_inner_size(900.0, 560.0)
        .additional_browser_args(&app.state::<BrowserArgs>().0)
        .build()?;
    Ok(())
}
/// 新建窗口：各窗口有自己的标签、分栏和文件位置，共用主机、设置、传输队列和隧道。
#[tauri::command]
async fn window_new(app: tauri::AppHandle) -> Result<(), Failure> {
    open_window(&app, &format!("w-{}", uuid::Uuid::new_v4().simple())).map_err(|e| format!("无法打开新窗口：{e}"))
}
/// 当前打开的窗口数：只有关闭最后一个窗口才是退出。
#[tauri::command]
fn window_count(app: tauri::AppHandle) -> usize { app.webview_windows().len() }

/// 用默认浏览器打开网址；只接受 http 与 https。
#[tauri::command(async)]
fn open_url(url: String) -> Result<(), Failure> {
    use std::os::windows::process::CommandExt;
    if !(url.starts_with("http://") || url.starts_with("https://")) || url.chars().any(|c| c.is_control() || c == '"') { return Err("只能打开 http 或 https 链接。".into()); }
    std::process::Command::new("rundll32.exe").args(["url.dll,FileProtocolHandler", &url]).creation_flags(0x0800_0000).spawn().map(|_| ()).map_err(|e| e.to_string())
}
/// 在资源管理器中选中一个本机文件或文件夹。
#[tauri::command(async)]
fn reveal_local(path: String) -> Result<(), Failure> {
    if !std::path::Path::new(&path).exists() { return Err("文件已不存在。".into()); }
    std::process::Command::new("explorer.exe").arg(format!("/select,{path}")).spawn().map(|_| ()).map_err(|e| e.to_string())
}

#[tauri::command]
fn clipboard_text() -> String { attach::clipboard_text() }

#[tauri::command]
fn transfers_list(transfers: State<transfer::Transfers>) -> Vec<transfer::Job> { transfers.list() }
#[tauri::command]
fn transfer_enqueue(transfers: State<transfer::Transfers>, sources: Vec<transfer::Endpoint>, destination: transfer::Endpoint, operation: Option<String>, rename: Option<String>) -> Result<(), Failure> {
    transfers.enqueue(sources, destination, operation.as_deref().unwrap_or("copy"), rename.filter(|name| !name.is_empty()))
}
#[tauri::command]
fn transfer_action(transfers: State<transfer::Transfers>, id: String, action: String) {
    match action.as_str() { "approve" => transfers.approve(&id), "retry" => transfers.retry(&id), "cancel" => transfers.cancel(&id), "clear" => transfers.clear(false), "clear-failed" => transfers.clear(true), "remove" => transfers.remove(&id), "pause" => transfers.pause(&id), _ => {} }
}

#[tauri::command(async)]
fn attach_destination(sessions: State<pty::Sessions>, id: u32) -> Result<attach::Destination, Failure> { attach::destination(&sessions.target(id)?) }
#[tauri::command(async)]
fn attach_send(app: tauri::AppHandle, sessions: State<pty::Sessions>, uploads: State<Uploads>, id: u32, destination: attach::Destination, items: Vec<attach::Item>, insert: Option<bool>, batch: Option<String>) -> Result<attach::Sent, Failure> {
    use tauri::Emitter;
    let batch = batch.unwrap_or_default();
    let cancel = ssh::Cancel::default();
    if !batch.is_empty() { uploads.0.lock().unwrap().insert(batch.clone(), cancel.clone()); }
    // 进度事件最多每 100 毫秒发一次。
    let mut last = Instant::now() - Duration::from_secs(1);
    let mut report = |done: u64, total: u64| {
        if batch.is_empty() || (done < total && last.elapsed() < Duration::from_millis(100)) { return; }
        last = Instant::now();
        let _ = app.emit("attach-progress", serde_json::json!({ "batch": batch, "done": done, "total": total }));
    };
    let result = attach::send(&sessions.target(id)?, &destination, items, insert.unwrap_or(true), &mut attach::Control { cancel: &cancel, report: &mut report });
    uploads.0.lock().unwrap().remove(&batch);
    result
}
/// 正在上传的附件批次 → 取消标志。
#[derive(Default)]
struct Uploads(Mutex<HashMap<String, ssh::Cancel>>);
#[tauri::command]
fn attach_cancel(uploads: State<Uploads>, batch: String) {
    if let Some(cancel) = uploads.0.lock().unwrap().get(&batch) { cancel.store(true, std::sync::atomic::Ordering::Relaxed); }
}
#[tauri::command(async)]
fn attach_cleanup(sessions: State<pty::Sessions>, id: u32, destination: attach::Destination, directory: String) -> Result<(), Failure> {
    attach::cleanup(&sessions.target(id)?, &destination, &directory)
}
#[tauri::command(async)]
fn attach_insert(sessions: State<pty::Sessions>, id: u32, destination: attach::Destination, text: String) -> Result<bool, Failure> {
    attach::insert(&sessions.target(id)?, &destination, &text)
}
#[tauri::command(async)]
fn composer_stage(name: String, data: String) -> Result<String, Failure> { attach::stage(&name, &data) }
#[tauri::command(async)]
fn composer_sweep(keep: Vec<String>) -> Result<(), Failure> { attach::sweep(&keep) }
#[tauri::command]
fn clipboard_files() -> Vec<String> { attach::clipboard_files() }

#[tauri::command]
fn tunnels_list(tunnels: State<tunnel::Tunnels>) -> Vec<tunnel::Tunnel> { tunnels.list() }
#[tauri::command(async)]
fn tunnel_start(tunnels: State<tunnel::Tunnels>, host_id: String, kind: String, port: u16, target: String, target_port: u16) -> Result<(), Failure> {
    tunnels.start(&host_id, &kind, port, &target, target_port)
}
#[tauri::command(async)]
fn tunnel_action(tunnels: State<tunnel::Tunnels>, id: String, action: String) {
    match action.as_str() { "stop" => tunnels.stop(&id), "clear" => tunnels.clear(), _ => {} }
}

#[tauri::command(async)]
fn services_load() -> Result<Vec<tunnel::Service>, Failure> { tunnel::load_services() }
#[tauri::command(async)]
fn services_save(mut services: Vec<tunnel::Service>) -> Result<(), Failure> {
    // 保存时记录主机当前的连接配置；之后配置变化要求重新保存模板。
    for service in services.iter_mut() { if service.connection_key.is_empty() { service.connection_key = tunnel::connection_key(&store::host(&service.host_id)?); } }
    tunnel::save_services(&services)
}
/// 建立服务通道并用默认浏览器打开本机入口；返回打开的地址。
#[tauri::command(async)]
fn service_open(tunnels: State<tunnel::Tunnels>, service: tunnel::Service) -> Result<String, Failure> {
    let url = tunnels.open_service(&service)?;
    // 验收时设置 FARPORT_NO_BROWSER，只建立通道、不在桌面上打开浏览器。
    if std::env::var_os("FARPORT_NO_BROWSER").is_none() {
        use std::os::windows::process::CommandExt;
        std::process::Command::new("rundll32.exe").args(["url.dll,FileProtocolHandler", &url]).creation_flags(0x0800_0000).spawn().map_err(|_| "浏览器未能打开服务地址。".to_string())?;
    }
    Ok(url)
}

#[tauri::command(async)]
fn agent_listing(host_id: String, tool: String, recent: Option<u32>) -> Result<serde_json::Value, Failure> { agent::listing(&store::host(&host_id)?, &tool, recent.unwrap_or(0)) }

#[tauri::command(async)]
fn agent_live(host_id: String) -> Result<serde_json::Value, Failure> { agent::live(&store::host(&host_id)?) }

#[tauri::command]
fn monitor_start(monitors: State<monitor::Monitors>, host_id: Option<String>, seconds: u64, output: Channel<monitor::Event>) -> u32 { monitors.start(host_id, seconds, output) }
#[tauri::command(async)]
fn monitor_stop(monitors: State<monitor::Monitors>, id: u32) { monitors.stop(id) }

/// 打开远程桌面之前：桌面目标、路径、有没有保存的密码、已确认的证书。不含密码。
#[tauri::command(async)]
fn rdp_profile(host_id: String) -> Result<rdp::Profile, Failure> { rdp::profile(&store::host(&host_id)?) }
/// 开始一个桌面会话。状态与统计（JSON）、帧与光标（二进制包）经 `output` 送到界面。
#[tauri::command(async)]
fn rdp_open(window: tauri::Window, desktops: State<rdp::Desktops>, request: rdp::Open, output: Channel<InvokeResponseBody>) -> Result<u32, Failure> {
    desktops.open(window.label(), &store::host(&request.host_id)?, store::data_dir()?, request, output)
}
/// 键鼠输入与帧回执：请求体是原始字节（4 字节会话号加若干条 8 字节记录），不经 JSON。
#[tauri::command]
fn rdp_input(desktops: State<rdp::Desktops>, request: tauri::ipc::Request<'_>) -> Result<(), Failure> {
    match request.body() { tauri::ipc::InvokeBody::Raw(bytes) => desktops.input(bytes), _ => Err("输入数据格式不正确。".into()) }
}
#[tauri::command]
fn rdp_resize(desktops: State<rdp::Desktops>, id: u32, width: u16, height: u16, scale: u32) -> Result<(), Failure> { desktops.resize(id, width, height, scale) }
#[tauri::command]
fn rdp_pause(desktops: State<rdp::Desktops>, id: u32, paused: bool) -> Result<(), Failure> { desktops.pause(id, paused) }
#[tauri::command]
fn rdp_focus(window: tauri::Window, desktops: State<rdp::Desktops>, id: u32, focused: bool, capture: bool) -> Result<(), Failure> {
    desktops.keyboard(&window, id, focused, capture)
}
#[tauri::command]
fn rdp_clipboard_answer(desktops: State<rdp::Desktops>, id: u32, token: u32, allow: bool) -> Result<(), Failure> { desktops.answer(id, token, allow) }
#[tauri::command]
fn rdp_reconnect(desktops: State<rdp::Desktops>, id: u32) -> Result<(), Failure> { desktops.reconnect(id) }
/// 只读：键鼠一律不发给远端。
#[tauri::command]
fn rdp_view_only(desktops: State<rdp::Desktops>, id: u32, view_only: bool) -> Result<(), Failure> { desktops.view_only(id, view_only) }
/// 当前画面的 PNG（原始字节，不经 JSON）。复制到剪贴板时界面自己写。
#[tauri::command(async)]
fn rdp_screenshot(desktops: State<rdp::Desktops>, id: u32) -> Result<tauri::ipc::Response, Failure> { desktops.screenshot(id).map(tauri::ipc::Response::new) }
/// 把当前画面存成 PNG 文件（路径来自系统保存对话框）。
#[tauri::command(async)]
fn rdp_screenshot_save(desktops: State<rdp::Desktops>, id: u32, path: String) -> Result<(), Failure> { rdp::save_screenshot(&desktops.screenshot(id)?, std::path::Path::new(&path)) }
/// 捕获系统快捷键的钩子状态（诊断用）。
#[tauri::command]
fn rdp_keyboard_state(desktops: State<rdp::Desktops>, id: u32) -> Result<serde_json::Value, Failure> { desktops.keyboard_state(id) }
#[tauri::command]
fn rdp_lifecycle(desktops: State<rdp::Desktops>, id: u32) -> Result<Vec<farport_rdp_core::LifecycleEntry>, Failure> { desktops.lifecycle(id) }
/// 把会话的画面与事件改送到这个窗口（弹出到独立窗口、收回标签）。返回会话所属的主机 ID。
#[tauri::command]
fn rdp_attach(window: tauri::Window, desktops: State<rdp::Desktops>, id: u32, output: Channel<InvokeResponseBody>) -> Result<String, Failure> { desktops.attach(window.label(), id, output) }
/// 关闭会话；返回时回环端口已关、通道进程已结束。
#[tauri::command(async)]
fn rdp_close(desktops: State<rdp::Desktops>, id: u32) { desktops.close(id) }
/// 用户确认了服务器证书：记下指纹。
#[tauri::command(async)]
fn rdp_trust(host_id: String, certificate: farport_rdp_core::CertificateInfo) -> Result<(), Failure> { rdp::trust(&store::host(&host_id)?, &certificate) }
/// 把桌面会话弹出到独立窗口。原窗口随后丢掉自己的标签；独立窗口关闭时会话回到原窗口。
#[tauri::command]
async fn rdp_popout(app: tauri::AppHandle, desktops: State<'_, rdp::Desktops>, id: u32, title: String) -> Result<(), Failure> {
    desktops.host_of(id)?;
    WebviewWindowBuilder::new(&app, format!("d-{}", uuid::Uuid::new_v4().simple()), WebviewUrl::App(format!("index.html?desktop={id}").into()))
        .title(format!("{title} · 栖远 Farport")).inner_size(1280.0, 800.0).min_inner_size(480.0, 320.0)
        .additional_browser_args(&app.state::<BrowserArgs>().0).build().map(|_| ()).map_err(|e| format!("无法打开新窗口：{e}"))
}
/// 用系统远程桌面（mstsc.exe）打开：写一份不含密码的 .rdp 交给它。
#[tauri::command]
async fn rdp_system_client(host_id: String, defaults: rdp::Defaults) -> Result<(), Failure> {
    rdp::system_client(store::host(&host_id)?, store::data_dir()?, defaults).await
}

#[tauri::command]
fn askpass_answer(id: u64, value: Option<String>, save: bool) { askpass::answer(id, value, save) }

/// 本机 7897 端口有代理在监听时，更新检查与下载先经它访问 GitHub，失败了界面再直连一次（见 src/update-route.ts）；没有时沿用系统代理设置。
#[tauri::command(async)]
fn update_proxy() -> Option<String> {
    let address = std::net::SocketAddr::from(([127, 0, 0, 1], 7897));
    std::net::TcpStream::connect_timeout(&address, Duration::from_millis(300)).ok().map(|_| "http://127.0.0.1:7897".to_string())
}

#[tauri::command]
fn app_version(app: tauri::AppHandle) -> String { app.package_info().version.to_string() }

pub fn run() {
    // 后台 ssh 需要认证时以 askpass 模式启动本程序。
    if let Ok(endpoint) = std::env::var("FARPORT_ASKPASS") { std::process::exit(askpass::main(&endpoint)); }
    tauri::Builder::default()
        .device_event_filter(tauri::DeviceEventFilter::Always)
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::Destroyed = event {
                window.state::<pty::Sessions>().kill_window(window.label());
                // 这个窗口显示着的桌面会话：弹出来的回到原窗口，其余关闭（关闭要等会话线程收场，放到别的线程）。
                let (app, label) = (window.app_handle().clone(), window.label().to_string());
                std::thread::spawn(move || {
                    use tauri::Emitter;
                    let desktops = app.state::<rdp::Desktops>();
                    for (id, home) in desktops.window_closed(&label) {
                        match desktops.host_of(id) {
                            Ok(host_id) if app.get_webview_window(&home).is_some() => { let _ = app.emit_to(home.as_str(), "rdp-returned", serde_json::json!({ "id": id, "hostId": host_id })); }
                            _ => desktops.close(id),
                        }
                    }
                });
            }
        })
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_process::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .manage(pty::Sessions::default())
        .manage(rdp::Desktops::default())
        .manage(Browsers::default())
        .manage(Media::default())
        .manage(Sites::default())
        .manage(Uploads::default())
        .manage(SiteServer::default())
        .register_asynchronous_uri_scheme_protocol("fpsite", |context, request, responder| {
            let app = context.app_handle().clone();
            std::thread::spawn(move || responder.respond(site_response(&app, &request)));
        })
        .register_asynchronous_uri_scheme_protocol("fpmedia", |context, request, responder| {
            let app = context.app_handle().clone();
            std::thread::spawn(move || responder.respond(media_response(&app, &request)));
        })
        .manage(monitor::Monitors::default())
        .setup(|app| {
            app.manage(transfer::Transfers::new(app.handle().clone()));
            app.manage(tunnel::Tunnels::new(app.handle().clone()));
            askpass::serve(app.handle().clone());
            // 默认参数与 wry 一致；验收时设置 FARPORT_CDP_PORT 才额外打开本机调试端口。
            let mut browser_args = String::from("--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection");
            if let Ok(port) = std::env::var("FARPORT_CDP_PORT") {
                if port.parse::<u16>().is_ok() { browser_args.push_str(&format!(" --remote-debugging-port={port}")); }
            }
            app.manage(BrowserArgs(browser_args));
            open_window(app.handle(), "main")?;
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            window_new, window_count, hosts_load, hosts_save, hosts_export, hosts_import, host_forget, host_test, local_shells,
            term_spawn, term_directory, term_write, term_write_bytes, term_resize, term_kill, mux_overview, mux_action, tmux_directory, tmux_selection, tmux_clipboard_relay, diagnostics,
            files_list, files_mkdir, files_rename, files_delete, files_stat, files_read, files_save, files_chmod, files_touch, hosts_import_ssh_config, default_ssh_config, open_data_dir, attach_insert, media_open, media_close, open_url, reveal_local, site_open, site_close, site_browse, clipboard_text, transfers_list, transfer_enqueue, transfer_action,
            attach_destination, attach_send, attach_cancel, attach_cleanup, composer_stage, composer_sweep, clipboard_files, tunnels_list, tunnel_start, tunnel_action, services_load, services_save, service_open, agent_listing, agent_live, monitor_start, monitor_stop, askpass_answer, update_proxy, app_version,
            rdp_profile, rdp_open, rdp_input, rdp_resize, rdp_pause, rdp_focus, rdp_clipboard_answer, rdp_reconnect, rdp_lifecycle, rdp_attach, rdp_close, rdp_trust, rdp_popout, rdp_system_client, rdp_view_only, rdp_screenshot, rdp_screenshot_save, rdp_keyboard_state
        ])
        .run(tauri::generate_context!())
        .expect("启动 Farport 失败");
}
