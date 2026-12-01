//! SSH 隧道：本地转发、远程转发、SOCKS5，每条隧道是一个独立的 `ssh -N` 进程，只绑定回环地址。
//! 切换页面不会停止隧道；退出应用时由作业对象一并结束。
use crate::ssh;
use crate::store::{self, Failure};
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter};

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Tunnel {
    pub id: String,
    pub host_id: String,
    /// local、remote、dynamic
    pub kind: String,
    pub port: u16,
    pub target: String,
    pub target_port: u16,
    pub running: bool,
    pub message: String,
    /// 由服务模板建立的通道记录模板名称；手动隧道为空。
    pub label: String,
}

/// 远端网页与服务模板；字段与 Mac 版 ForwardedService 一致。
#[derive(Clone, Serialize, serde::Deserialize)]
pub struct Service {
    pub id: String,
    #[serde(rename = "hostID")]
    pub host_id: String,
    #[serde(rename = "connectionKey", default)]
    pub connection_key: String,
    pub name: String,
    pub target: String,
    pub port: u16,
    pub scheme: String,
    pub path: String,
}

pub fn connection_key(host: &store::Host) -> String {
    [host.address.clone(), host.port.to_string(), host.username.clone(), host.identity_file.clone(), host.jump_host.clone(),
     host.extra.get("configFile").and_then(|v| v.as_str()).unwrap_or("").to_string()].join("\0")
}

fn valid_target(target: &str) -> bool {
    !target.is_empty() && !target.starts_with('-') && !target.contains('/') && !target.chars().any(|c| c.is_whitespace() || c.is_control())
        && (!target.contains(':') || target.parse::<std::net::Ipv6Addr>().is_ok())
}

impl Service {
    pub fn validate(&self) -> Result<(), Failure> {
        let ok = !self.name.trim().is_empty() && self.name.chars().count() <= 100 && ["http", "https"].contains(&self.scheme.as_str())
            && self.path.starts_with('/') && self.path.len() <= 2048 && !self.path.contains(['?', '#']) && !self.path.chars().any(char::is_control)
            && valid_target(&self.target) && self.port != 0;
        if ok { Ok(()) } else { Err("请输入服务名称、有效地址和端口；路径须以 / 开头，不能保存查询参数、令牌或片段标记。".into()) }
    }
}

pub fn load_services() -> Result<Vec<Service>, Failure> {
    let path = store::data_dir()?.join("services.json");
    if !path.exists() { return Ok(Vec::new()); }
    serde_json::from_str(&std::fs::read_to_string(&path).map_err(|e| e.to_string())?).map_err(|e| format!("服务模板格式不正确：{e}"))
}

pub fn save_services(services: &[Service]) -> Result<(), Failure> {
    for service in services { service.validate()?; }
    let path = store::data_dir()?.join("services.json");
    let partial = path.with_extension("json.part");
    std::fs::write(&partial, serde_json::to_string_pretty(services).map_err(|e| e.to_string())?).map_err(|e| format!("无法保存服务模板：{e}"))?;
    std::fs::rename(&partial, &path).map_err(|e| format!("无法保存服务模板：{e}"))
}

#[derive(Default)]
struct Inner {
    list: Vec<Tunnel>,
    pids: HashMap<String, u32>,
    stopping: HashSet<String>,
}

#[derive(Clone)]
pub struct Tunnels {
    inner: Arc<Mutex<Inner>>,
    app: AppHandle,
}

impl Tunnels {
    pub fn new(app: AppHandle) -> Tunnels { Tunnels { inner: Arc::default(), app } }
    pub fn list(&self) -> Vec<Tunnel> { self.inner.lock().unwrap().list.clone() }
    fn emit(&self) { let _ = self.app.emit("tunnels", self.list()); }

    /// 为服务模板建立（或复用）本地转发，等通道可连接后返回本机地址。
    pub fn open_service(&self, service: &Service) -> Result<String, Failure> {
        service.validate()?;
        let host = store::host(&service.host_id)?;
        if !service.connection_key.is_empty() && service.connection_key != connection_key(&host) { return Err("主机连接配置已变化，请重新保存服务模板。".into()); }
        let existing = self.list().into_iter().find(|tunnel| tunnel.running && tunnel.kind == "local" && tunnel.host_id == service.host_id && tunnel.target == service.target && tunnel.target_port == service.port && tunnel.label == service.name);
        let port = match existing {
            Some(tunnel) => tunnel.port,
            None => {
                // 让系统挑一个空闲的回环端口。
                let port = std::net::TcpListener::bind("127.0.0.1:0").and_then(|listener| listener.local_addr()).map_err(|e| e.to_string())?.port();
                let id = self.launch(&service.host_id, "local", port, &service.target, service.port, &service.name)?;
                let address = std::net::SocketAddr::from(([127, 0, 0, 1], port));
                let mut ready = false;
                for _ in 0..150 {
                    std::thread::sleep(std::time::Duration::from_millis(200));
                    let Some(tunnel) = self.list().into_iter().find(|tunnel| tunnel.id == id) else { break };
                    if !tunnel.running { return Err(tunnel.message); }
                    if std::net::TcpStream::connect_timeout(&address, std::time::Duration::from_millis(200)).is_ok() { ready = true; break; }
                }
                if !ready { self.stop(&id); return Err("服务通道未能在 30 秒内建立，已停止。".into()); }
                port
            }
        };
        Ok(format!("{}://127.0.0.1:{port}{}", service.scheme, service.path))
    }

    pub fn start(&self, host_id: &str, kind: &str, port: u16, target: &str, target_port: u16) -> Result<(), Failure> {
        self.launch(host_id, kind, port, target, target_port, "").map(|_| ())
    }

    fn launch(&self, host_id: &str, kind: &str, port: u16, target: &str, target_port: u16, label: &str) -> Result<String, Failure> {
        let host = store::host(host_id)?;
        let invalid = || "请检查监听端口、目标主机和目标端口。".to_string();
        if port == 0 || !["local", "remote", "dynamic"].contains(&kind) { return Err(invalid()); }
        let binding = if kind == "dynamic" { format!("127.0.0.1:{port}") } else {
            if target_port == 0 || target.is_empty() || target.starts_with('-') || target.contains('/') || target.chars().any(|c| c.is_whitespace() || c.is_control()) { return Err(invalid()); }
            let destination = if target.contains(':') {
                target.parse::<std::net::Ipv6Addr>().map_err(|_| "目标 IPv6 地址格式不正确。".to_string())?;
                format!("[{target}]")
            } else { target.to_string() };
            format!("127.0.0.1:{port}:{destination}:{target_port}")
        };
        // Windows 允许 ssh 重复绑定已被占用的端口，ExitOnForwardFailure 不会触发：本机监听的端口先自行确认空闲。
        if kind != "remote" && std::net::TcpListener::bind(("127.0.0.1", port)).is_err() { return Err("本机端口已被占用，请换一个端口。".into()); }
        let option = match kind { "local" => "-L", "remote" => "-R", _ => "-D" };
        let mut command = Command::new(ssh::ssh_exe());
        command.args(ssh::options(&host, false)?).args(["-N", "-o", "ExitOnForwardFailure=yes", option, &binding, &host.address])
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::piped());
        ssh::background(&mut command, &host);
        let mut child = command.spawn().map_err(|e| format!("无法启动 ssh：{e}"))?;
        ssh::bind_lifetime(&child);
        let id = uuid::Uuid::new_v4().to_string();
        let launched = id.clone();
        {
            let mut inner = self.inner.lock().unwrap();
            inner.pids.insert(id.clone(), child.id());
            inner.list.push(Tunnel { id: id.clone(), host_id: host_id.into(), kind: kind.into(), port, target: target.into(), target_port, running: true, message: "隧道进程运行中".into(), label: label.into() });
        }
        self.emit();
        let manager = self.clone();
        std::thread::spawn(move || {
            let mut detail = String::new();
            if let Some(mut stderr) = child.stderr.take() { let _ = stderr.read_to_string(&mut detail); }
            let status = child.wait().ok().and_then(|status| status.code());
            {
                let mut inner = manager.inner.lock().unwrap();
                inner.pids.remove(&id);
                let stopped = inner.stopping.remove(&id);
                if let Some(tunnel) = inner.list.iter_mut().find(|tunnel| tunnel.id == id) {
                    tunnel.running = false;
                    tunnel.message = if stopped || status == Some(0) { "已停止".into() } else if detail.trim().is_empty() { "隧道已停止".into() } else { detail.trim().to_string() };
                }
            }
            manager.emit();
        });
        Ok(launched)
    }

    pub fn stop(&self, id: &str) {
        let pid = {
            let mut inner = self.inner.lock().unwrap();
            let pid = inner.pids.get(id).copied();
            if pid.is_some() { inner.stopping.insert(id.to_string()); }
            pid
        };
        if let Some(pid) = pid { ssh::kill_pid(pid); }
    }

    /// 清除已停止的记录。
    pub fn clear(&self) {
        self.inner.lock().unwrap().list.retain(|tunnel| tunnel.running);
        self.emit();
    }
}
