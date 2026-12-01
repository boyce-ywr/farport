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
    Local { shell: String, #[serde(default)] attach: Option<Attachment> },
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
}

#[derive(Default)]
pub struct Sessions {
    next: AtomicU32,
    map: Arc<Mutex<HashMap<u32, Session>>>,
}

fn size(cols: u16, rows: u16) -> PtySize { PtySize { cols: cols.max(2), rows: rows.max(2), pixel_width: 0, pixel_height: 0 } }

fn command(target: &Target) -> Result<CommandBuilder, Failure> {
    let mut command = match target {
        Target::Local { shell, attach } => {
            let mut command = if let Some(attach) = attach {
                // 本机只有 herdr：直接运行 herdr.exe 占用这个终端。
                if attach.kind != "herdr" { return Err("本机只支持 herdr 会话。".into()); }
                mux::validate_name("herdr", &attach.session)?;
                let mut c = CommandBuilder::new(mux::local_herdr().ok_or("本机没有找到 herdr。")?);
                if attach.create { c.args(["--session", &attach.session]); } else { c.args(["session", "attach", &attach.session]); }
                c
            } else { match shell.strip_prefix("wsl:") {
                Some(distribution) => { let mut c = CommandBuilder::new("wsl.exe"); c.args(["-d", distribution, "--cd", "~"]); c }
                None if shell == "cmd" => CommandBuilder::new("cmd.exe"),
                None => { let mut c = CommandBuilder::new("powershell.exe"); c.arg("-NoLogo"); c }
            } };
            if let Some(home) = std::env::var_os("USERPROFILE") { command.cwd(home); }
            command
        }
        Target::Ssh { host_id, attach, agent } => {
            let host = store::host(host_id)?;
            let mut command = CommandBuilder::new(ssh::ssh_exe());
            command.args(ssh::options(&host, true)?);
            command.args(["-tt", &host.address]);
            if let Some(attach) = attach { command.arg(mux::attach_command(attach)?); }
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
        let id = self.next.fetch_add(1, Ordering::Relaxed) + 1;
        self.map.lock().unwrap().insert(id, Session { master: pair.master, writer, killer: child.clone_killer(), target, window: window.to_string() });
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
    pub fn kill(&self, id: u32) {
        if let Some(mut session) = self.map.lock().unwrap().remove(&id) { let _ = session.killer.kill(); }
    }
    pub fn target(&self, id: u32) -> Result<Target, Failure> {
        self.map.lock().unwrap().get(&id).map(|session| session.target.clone()).ok_or_else(|| "终端已关闭。".into())
    }
}
