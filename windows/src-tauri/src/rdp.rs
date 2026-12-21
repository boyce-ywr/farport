//! 内嵌远程桌面（RDP）。会话、重连、帧合并、回环桥都在共享核心 `farport-rdp-core` 里；这里只做 Windows 壳的事：
//! 把一帧打成二进制包经 Tauri 的原始字节通道发给 WebView、把界面送来的二进制输入交给会话、
//! 密码进出 Windows 凭据管理器、证书记录、经 SSH 通道时的 ssh 命令行。
//!
//! 画面不走 JSON 也不走 base64：`Channel` 上小于 1024 字节的原始包会被 Tauri 转成 JSON 数组用脚本送过去，
//! 所以帧包和光标包一律补零到 1024 字节以上，走取回原始字节的那条路；接收方按包头里的数量解析，忽略尾部。
//! 状态、统计这类每秒至多几条的控制消息用 JSON。
use crate::store::{self, Failure, Host};
use farport_rdp_core::cert::{self, CertificateInfo, KnownCertificate, KnownHosts};
use farport_rdp_core::channels::{Audio, Clipboard};
use farport_rdp_core::LoopbackBridge;
use farport_rdp_core::frame::{encode_frame_packet, encode_pointer_packet};
use farport_rdp_core::wire::{self, ShellMessage};
use farport_rdp_core::{Credentials, FailureKind, Frame, FrameSink, IronRdpEngine, LifecycleEntry, RdpEngine, Route, Session, SessionConfig, SessionEvent, SessionObserver, SessionState, TunnelCommand};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::ipc::{Channel, InvokeResponseBody};

mod keyboard;

/// 原始包的最小长度：不足这个长度的会被 Tauri 转成 JSON 数组。
const RAW_MINIMUM: usize = 1024;
/// 界面最多欠几帧没回执。超过就不再出帧，脏区域在核心里攒着。
const FRAMES_IN_FLIGHT: u32 = 2;
/// 回执迟迟不来（界面重载、窗口换了地方）时，隔这么久仍然再发一帧。
const ACK_PATIENCE: Duration = Duration::from_secs(1);

fn credential_target(host_id: &str) -> String { format!("Farport:{host_id}:rdp") }

/// 保存的桌面密码。
pub fn saved_password(host_id: &str) -> Option<String> { crate::askpass::read(&credential_target(host_id)) }

fn known_hosts(data_dir: &std::path::Path) -> KnownHosts { KnownHosts::new(data_dir.join("rdp_known_hosts.json")) }

/// 界面打开登录框之前要知道的东西。不含密码。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub address: String,
    pub port: u16,
    pub username: String,
    pub domain: String,
    pub route: String,
    /// 界面上标出的连接路径：直连为空，否则是经过的主机或跳板机。
    pub via: String,
    pub dynamic_resolution: bool,
    pub has_saved_password: bool,
    pub known_certificate: Option<KnownCertificate>,
}

pub fn profile(host: &Host) -> Result<Profile, Failure> {
    let desktop = host.desktop();
    let via = match desktop.route.as_str() { "ssh" => host.name.clone(), "jump" => host.jump_host.clone(), _ => String::new() };
    let known_certificate = known_hosts(&store::data_dir()?).lookup(&cert::target_key(&desktop.address, desktop.port))?;
    Ok(Profile { address: desktop.address, port: desktop.port, username: desktop.username, domain: desktop.domain, route: desktop.route, via, dynamic_resolution: desktop.dynamic_resolution,
                 has_saved_password: saved_password(&host.id).is_some(), known_certificate })
}

/// 用户确认了证书：记下指纹。之后同一目标出示别的证书会报“证书变了”。
pub fn trust(host: &Host, certificate: &CertificateInfo) -> Result<(), Failure> {
    if certificate.sha256.len() != 64 || !certificate.sha256.bytes().all(|byte| byte.is_ascii_hexdigit()) { return Err("证书指纹格式不正确。".into()); }
    let desktop = host.desktop();
    known_hosts(&store::data_dir()?).remember(&cert::target_key(&desktop.address, desktop.port), certificate)
}

/// 界面发起连接时给的参数。
#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Open {
    #[serde(default)]
    pub defaults: Defaults,
    pub host_id: String,
    pub username: String,
    #[serde(default)]
    pub domain: String,
    /// 省略时用凭据管理器里保存的。
    #[serde(default)]
    pub password: Option<String>,
    /// 连上之后把这次输入的密码存进凭据管理器。
    #[serde(default)]
    pub save: bool,
    pub width: u16,
    pub height: u16,
    #[serde(default)]
    pub scale: u32,
    /// 用户已同意在对端没开 NLA 的情况下继续时为 false。
    #[serde(default = "yes")]
    pub nla: bool,
    /// 断线后自动重连（设置 → 远程桌面）。关掉时断线即停，由用户点“重新连接”。
    #[serde(default = "yes")]
    pub reconnect: bool,
    /// 以只读方式打开：只看画面，键鼠一律不发。
    #[serde(default)]
    pub view_only: bool,
}
fn yes() -> bool { true }

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Defaults {
    clipboard: String,
    audio: String,
    latency_ms: Option<u16>,
}

impl Defaults {
    fn resolve(mut self, host: &Host) -> Self {
        for (field, value, choices) in [("desktopClipboard", &mut self.clipboard, ["auto", "ask", "off"]), ("desktopAudio", &mut self.audio, ["local", "remote", "off"])] {
            if let Some(setting) = host.extra.get(field).and_then(|item| item.as_str()).filter(|setting| choices.contains(setting)) { *value = setting.to_owned(); }
        }
        self
    }
}

/// 帧的流量控制：发出去几帧、界面回执到第几帧。
#[derive(Default)]
struct Flow { sent: AtomicU32, acked: AtomicU32, last_sent: Mutex<Option<Instant>> }

/// 画面与事件的出口。弹出到独立窗口、收回标签时整个换掉。
type Output = Arc<Mutex<Channel<InvokeResponseBody>>>;

fn send(output: &Output, body: InvokeResponseBody) { let _ = output.lock().unwrap().send(body); }
fn send_json(output: &Output, value: serde_json::Value) { send(output, InvokeResponseBody::Json(value.to_string())); }
fn send_raw(output: &Output, mut packet: Vec<u8>) { wire::pad(&mut packet, RAW_MINIMUM); send(output, InvokeResponseBody::Raw(packet)); }

/// Windows 壳的画面出口：一帧一个二进制包。
struct ChannelSink { output: Output, flow: Arc<Flow> }

impl FrameSink for ChannelSink {
    fn ready(&mut self) -> bool {
        let outstanding = self.flow.sent.load(Ordering::Relaxed).wrapping_sub(self.flow.acked.load(Ordering::Relaxed));
        outstanding < FRAMES_IN_FLIGHT || self.flow.last_sent.lock().unwrap().is_none_or(|at| at.elapsed() > ACK_PATIENCE)
    }
    fn present(&mut self, frame: &Frame<'_>) {
        let mut packet = Vec::new();
        encode_frame_packet(frame, &mut packet);
        self.flow.sent.store(frame.sequence, Ordering::Relaxed);
        *self.flow.last_sent.lock().unwrap() = Some(Instant::now());
        send_raw(&self.output, packet);
    }
}

/// 会话事件 → 界面；顺带处理密码的保存与清除。
struct Reporter {
    output: Output,
    target: String,
    host_id: String,
    /// 连上之后要存进凭据管理器的（用户名、密码）；存过即清空。
    save: Option<(String, String)>,
    /// 这次用的是不是凭据管理器里保存的密码。
    used_saved: bool,
}

impl SessionObserver for Reporter {
    fn event(&mut self, event: SessionEvent) {
        match event {
            SessionEvent::State(state) => {
                match &state {
                    // 登录成功了才保存，错密码不进凭据管理器。
                    SessionState::Connected { .. } => if let Some((user, password)) = self.save.take() { crate::askpass::write(&credential_target(&self.host_id), &user, &password); },
                    // 被服务器拒绝的已保存密码删掉，下次重新询问；不带着它再试，域里连续错几次会锁账户。
                    SessionState::Failed { failure, .. } if failure.kind == FailureKind::Credentials && self.used_saved => crate::askpass::delete(&credential_target(&self.host_id)),
                    _ => {}
                }
                let mut value = state.to_json(&self.target);
                value["type"] = "state".into();
                send_json(&self.output, value);
            }
            SessionEvent::Status(status) => {
                let mut value = serde_json::to_value(&status).unwrap_or_default();
                value["type"] = "status".into();
                send_json(&self.output, value);
            }
            SessionEvent::Pointer(pointer) => {
                let mut packet = Vec::new();
                encode_pointer_packet(&pointer, &mut packet);
                send_raw(&self.output, packet);
            }
            SessionEvent::ResizeRolledBack { width, height } => send_json(&self.output, serde_json::json!({ "type": "resizeRolledBack", "width": width, "height": height })),
        }
    }
}

struct Entry {
    shortcuts: Mutex<Option<keyboard::Hook>>,
    /// 捕获系统快捷键的钩子实际看到、转发了多少键（诊断与验收用）。
    keys: keyboard::Counters,
    clipboard: Option<Clipboard>,
    session: Session,
    output: Output,
    flow: Arc<Flow>,
    host_id: String,
    /// （现在显示它的窗口，弹出到独立窗口时原来所在的窗口）。独立窗口关掉后会话回到原窗口。
    place: Mutex<(String, Option<String>)>,
}

/// 打开着的桌面会话。
#[derive(Default)]
pub struct Desktops {
    next: AtomicU32,
    active: Mutex<Option<u32>>,
    map: Mutex<HashMap<u32, Arc<Entry>>>,
}

/// 经 SSH 通道时的子进程：系统 ssh.exe，认证提示交给主窗口（askpass）。
fn tunnel(host: &Host, route: &str, target: &str, port: u16) -> Result<TunnelCommand, Failure> {
    let mut command = TunnelCommand { program: crate::ssh::ssh_exe().into(), args: crate::ssh::desktop_tunnel(host, route, target, port)?.into_iter().map(Into::into).collect(),
                                      label: if route == "ssh" { host.name.clone() } else { host.jump_host.clone() }, ..Default::default() };
    if std::env::var_os("FARPORT_ASKPASS_DISABLED").is_none() {
        for (name, value) in crate::askpass::environment(&host.id, &host.name) {
            // 每条通道一个连接标识：askpass 靠它判断“同一条连接又来问密码”，即上次给的被拒了。
            if name == "FARPORT_CONNECTION" { command.per_spawn_env.push(name.into()); } else { command.envs.push((name.into(), value.into())); }
        }
    }
    Ok(command)
}

impl Desktops {
    /// 开始一个桌面会话。之后的状态、统计（JSON）和帧、光标（二进制包）都从 `output` 出去。
    pub fn open(&self, window: &str, host: &Host, data_dir: PathBuf, request: Open, output: Channel<InvokeResponseBody>) -> Result<u32, Failure> {
        self.open_with(Arc::new(IronRdpEngine), window, host, data_dir, request, output, |_| {})
    }

    fn open_with(&self, engine: Arc<dyn RdpEngine>, window: &str, host: &Host, data_dir: PathBuf, request: Open, output: Channel<InvokeResponseBody>, adjust: impl FnOnce(&mut SessionConfig)) -> Result<u32, Failure> {
        let desktop = host.desktop();
        let username = request.username.trim().to_string();
        if username.is_empty() { return Err("请输入桌面登录名。".into()); }
        let (password, used_saved) = match request.password.clone().filter(|password| !password.is_empty()) {
            Some(password) => (password, false),
            None => (saved_password(&host.id).ok_or("需要输入密码。")?, true),
        };
        let domain = request.domain.trim().to_string();
        let mut config = SessionConfig::new(desktop.address.clone(), desktop.port, Credentials { username: username.clone(), password: password.clone(), domain: (!domain.is_empty()).then_some(domain) });
        (config.width, config.height) = farport_rdp_core::session::normalize_size(request.width, request.height);
        config.scale_percent = if request.scale == 0 { 100 } else { request.scale.clamp(100, 500) };
        config.nla = request.nla;
        if !request.reconnect { config.reconnect_delays.clear(); }
        config.pinned_certificate = known_hosts(&data_dir).lookup(&cert::target_key(&desktop.address, desktop.port))?.map(|known| known.sha256);
        if desktop.route != "direct" { config.route = Route::Tunnel(tunnel(host, &desktop.route, &desktop.address, desktop.port)?); }
        let output: Output = Arc::new(Mutex::new(output));
        let options = request.defaults.resolve(host);
        config.channels.audio = match options.audio.as_str() { "local" => Audio::Local, "remote" => Audio::Remote, _ => Audio::Off };
        config.channels.latency_ms = options.latency_ms;
        let prompts = output.clone();
        let clipboard = match options.clipboard.as_str() {
            "auto" => Some(Clipboard::new(None)),
            "ask" => Some(Clipboard::new(Some(Arc::new(move |token, inbound| send_json(&prompts, serde_json::json!({"type":"clipboard", "token":token, "inbound":inbound})))))),
            _ => None,
        };
        config.channels.clipboard = clipboard.clone();
        adjust(&mut config);
        let flow = Arc::new(Flow::default());
        let reporter = Reporter { output: output.clone(), target: config.target(), host_id: host.id.clone(), save: (request.save && !used_saved).then(|| (username, password)), used_saved };
        let session = Session::start(engine, config, Box::new(ChannelSink { output: output.clone(), flow: flow.clone() }), Box::new(reporter));
        session.set_view_only(request.view_only);
        let id = self.next.fetch_add(1, Ordering::Relaxed) + 1;
        self.map.lock().unwrap().insert(id, Arc::new(Entry { session, output, flow, clipboard, shortcuts: Mutex::default(), keys: keyboard::Counters::default(), host_id: host.id.clone(), place: Mutex::new((window.to_string(), None)) }));
        Ok(id)
    }

    fn entry(&self, id: u32) -> Result<Arc<Entry>, Failure> { self.map.lock().unwrap().get(&id).cloned().ok_or_else(|| "桌面会话已关闭。".into()) }

    /// 界面送来的一批二进制输入：前 4 个字节是会话号，后面是若干条 8 字节记录（见核心的 `wire`）。
    pub fn input(&self, bytes: &[u8]) -> Result<(), Failure> {
        let Some((id, records)) = bytes.split_first_chunk::<4>() else { return Err("输入数据格式不正确。".into()) };
        let entry = self.entry(u32::from_le_bytes(*id))?;
        for message in wire::decode(records).map_err(|_| "输入数据格式不正确。".to_string())? {
            match message {
                ShellMessage::Input(event) => { entry.session.input(event); }
                ShellMessage::FrameAck(sequence) => entry.flow.acked.store(sequence, Ordering::Relaxed),
            }
        }
        Ok(())
    }
    pub fn resize(&self, id: u32, width: u16, height: u16, scale: u32) -> Result<(), Failure> { self.entry(id)?.session.resize(width, height, if scale == 0 { 100 } else { scale }); Ok(()) }
    /// 后台标签暂停出帧；回到前台先来一次整帧。
    pub fn pause(&self, id: u32, paused: bool) -> Result<(), Failure> {
        self.entry(id)?.session.set_paused(paused);
        if paused { self.focus(id, false)?; }
        Ok(())
    }
    pub fn focus(&self, id: u32, focused: bool) -> Result<(), Failure> {
        let entry = self.entry(id)?;
        let mut active = self.active.lock().unwrap();
        if focused && *active != Some(id) {
            if let Some(previous) = active.and_then(|old| self.entry(old).ok()) {
                previous.shortcuts.lock().unwrap().take();
                if let Some(clipboard) = &previous.clipboard { clipboard.activate(false); }
            }
            *active = Some(id);
            if let Some(clipboard) = &entry.clipboard { clipboard.activate(true); }
        } else if !focused && *active == Some(id) {
            *active = None;
            entry.shortcuts.lock().unwrap().take();
            if let Some(clipboard) = &entry.clipboard { clipboard.activate(false); }
        }
        Ok(())
    }
    pub fn answer(&self, id: u32, token: u32, allow: bool) -> Result<(), Failure> {
        if let Some(clipboard) = &self.entry(id)?.clipboard { clipboard.answer(token, allow); }
        Ok(())
    }
    pub fn reconnect(&self, id: u32) -> Result<(), Failure> { self.entry(id)?.session.reconnect_now(); Ok(()) }
    /// 只读：键鼠一律不发（核心那边也拦一道），捕获的系统快捷键也交还本机。
    pub fn view_only(&self, id: u32, view_only: bool) -> Result<(), Failure> {
        let entry = self.entry(id)?;
        entry.session.set_view_only(view_only);
        if view_only { entry.shortcuts.lock().unwrap().take(); }
        Ok(())
    }
    /// 当前整幅画面编成 PNG。还没有画面时报错。
    pub fn screenshot(&self, id: u32) -> Result<Vec<u8>, Failure> {
        let snapshot = self.entry(id)?.session.snapshot().ok_or("还没有收到画面，无法截图。")?;
        encode_png(&snapshot)
    }
    /// 捕获系统快捷键的钩子状态：装了没有、看到几个键、转发了几个。
    pub fn keyboard_state(&self, id: u32) -> Result<serde_json::Value, Failure> {
        let entry = self.entry(id)?;
        let installed = entry.shortcuts.lock().unwrap().is_some();
        Ok(entry.keys.json(installed, entry.session.view_only()))
    }
    pub fn lifecycle(&self, id: u32) -> Result<Vec<LifecycleEntry>, Failure> { Ok(self.entry(id)?.session.lifecycle()) }

    /// 换一个出口（弹出到独立窗口、收回标签、界面重载）：先报当前状态，再要一次整帧和光标。
    pub fn attach(&self, window: &str, id: u32, output: Channel<InvokeResponseBody>) -> Result<String, Failure> {
        let entry = self.entry(id)?;
        *entry.output.lock().unwrap() = output;
        // 旧出口欠的回执不会再来了。
        entry.flow.acked.store(entry.flow.sent.load(Ordering::Relaxed), Ordering::Relaxed);
        {
            let mut place = entry.place.lock().unwrap();
            if place.0 != window {
                entry.shortcuts.lock().unwrap().take();
                // 记下从哪个窗口来的；回到来处时清掉。
                let home = if place.1.as_deref() == Some(window) { None } else { place.1.clone().or_else(|| Some(place.0.clone())) };
                *place = (window.to_string(), home);
            }
        }
        let mut value = entry.session.state().to_json("");
        value["type"] = "state".into();
        send_json(&entry.output, value);
        entry.session.refresh();
        Ok(entry.host_id.clone())
    }

    /// 关闭会话。等会话线程结束：返回后回环端口已关、通道子进程已结束。
    pub fn close(&self, id: u32) {
        let _ = self.focus(id, false);
        let entry = self.map.lock().unwrap().remove(&id);
        if let Some(entry) = entry { entry.session.close(); }
    }

    /// 窗口关了。它显示着的会话：有来处的回到来处（返回这些会话号与来处窗口），其余关闭。
    pub fn window_closed(&self, window: &str) -> Vec<(u32, String)> {
        let mut returned = Vec::new();
        for id in self.in_window(window) {
            let home = self.entry(id).ok().and_then(|entry| entry.place.lock().unwrap().1.clone());
            match home { Some(home) => returned.push((id, home)), None => self.close(id) }
        }
        returned
    }

    /// 某个窗口里的会话号。
    pub fn in_window(&self, window: &str) -> Vec<u32> {
        let mut ids: Vec<u32> = self.map.lock().unwrap().iter().filter(|(_, entry)| entry.place.lock().unwrap().0 == window).map(|(id, _)| *id).collect();
        ids.sort_unstable();
        ids
    }
    #[cfg(test)]
    fn count(&self) -> usize { self.map.lock().unwrap().len() }
    pub fn host_of(&self, id: u32) -> Result<String, Failure> { Ok(self.entry(id)?.host_id.clone()) }
    /// 某台主机的全部会话（删除主机时关闭它们）。
    pub fn of_host(&self, host_id: &str) -> Vec<u32> { self.map.lock().unwrap().iter().filter(|(_, entry)| entry.host_id == host_id).map(|(id, _)| *id).collect() }
}

/// 截图编成 PNG（RGB，不带透明通道）。
pub fn encode_png(snapshot: &farport_rdp_core::Snapshot) -> Result<Vec<u8>, Failure> {
    let mut out = Vec::new();
    {
        let mut encoder = png::Encoder::new(&mut out, u32::from(snapshot.width), u32::from(snapshot.height));
        encoder.set_color(png::ColorType::Rgb);
        encoder.set_depth(png::BitDepth::Eight);
        let mut writer = encoder.write_header().map_err(|e| format!("截图编码失败：{e}"))?;
        let rgb: Vec<u8> = snapshot.pixels.iter().flat_map(|pixel| [(pixel >> 16) as u8, (pixel >> 8) as u8, *pixel as u8]).collect();
        writer.write_image_data(&rgb).map_err(|e| format!("截图编码失败：{e}"))?;
    }
    Ok(out)
}

/// 把截图写到用户选的位置。只写 `.png`。
pub fn save_screenshot(png: &[u8], path: &std::path::Path) -> Result<(), Failure> {
    if !path.extension().is_some_and(|extension| extension.eq_ignore_ascii_case("png")) { return Err("截图只能保存为 .png 文件。".into()); }
    std::fs::write(path, png).map_err(|e| format!("无法保存截图：{e}"))
}

pub async fn system_client(host: Host, data_dir: PathBuf, defaults: Defaults) -> Result<(), Failure> {
    host.validate()?;
    let desktop = host.desktop();
    let bridge = if desktop.route == "direct" { None } else {
        let command = tunnel(&host, &desktop.route, &desktop.address, desktop.port)?;
        Some(LoopbackBridge::start(command).await.map_err(|error| format!("无法建立本地转发：{error}"))?)
    };
    let path = system_client_file(&host, &data_dir, bridge.as_ref().map(LoopbackBridge::addr), defaults.resolve(&host))?;
    let mut child = match std::process::Command::new("mstsc.exe").arg(&path).spawn() {
        Ok(child) => child,
        Err(error) => {
            let _ = std::fs::remove_file(path);
            return Err(format!("无法启动系统远程桌面：{error}"));
        }
    };
    tauri::async_runtime::spawn(async move {
        let _ = tauri::async_runtime::spawn_blocking(move || child.wait()).await;
        if let Some(bridge) = bridge { bridge.close().await; }
        let _ = std::fs::remove_file(path);
    });
    Ok(())
}

fn system_client_file(host: &Host, data_dir: &std::path::Path, bridge: Option<std::net::SocketAddr>, options: Defaults) -> Result<PathBuf, Failure> {
    let desktop = host.desktop();
    let directory = data_dir.join("rdp");
    std::fs::create_dir_all(&directory).map_err(|e| format!("无法创建目录：{e}"))?;
    let address = if desktop.address.contains(':') { format!("[{}]", desktop.address) } else { desktop.address.clone() };
    let endpoint = match (desktop.route.as_str(), bridge) {
        ("direct", None) => format!("{address}:{}", desktop.port),
        ("ssh" | "jump", Some(addr)) if addr.ip().is_loopback() => addr.to_string(),
        _ => return Err("本地转发地址不正确。".into()),
    };
    let audio = match options.audio.as_str() { "local" => 0, "remote" => 1, _ => 2 };
    let mut lines = vec![format!("full address:s:{endpoint}"), "prompt for credentials:i:1".to_string(), "authentication level:i:2".to_string(), "enablecredsspsupport:i:1".to_string(),
        format!("redirectclipboard:i:{}", u8::from(options.clipboard == "auto")), format!("audiomode:i:{audio}"), "audiocapturemode:i:0".into(), "keyboardhook:i:0".into()];
    let clean = |value: &str| value.chars().filter(|c| !c.is_control()).collect::<String>();
    if !desktop.username.is_empty() { lines.push(format!("username:s:{}", clean(&desktop.username))); }
    if !desktop.domain.is_empty() { lines.push(format!("domain:s:{}", clean(&desktop.domain))); }
    let path = directory.join(format!("{}.rdp", uuid::Uuid::new_v4().simple()));
    std::fs::write(&path, lines.join("\r\n") + "\r\n").map_err(|e| format!("无法写入 .rdp 文件：{e}"))?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    use super::*;
    use farport_rdp_core::target::{self, InputSeen, Security, DOMAIN, HEIGHT, PASSWORD, USER, WIDTH};

    const STEP: Duration = Duration::from_secs(30);

    /// 界面那一头：收通道上的消息。
    #[derive(Default)]
    struct Seen { json: Vec<serde_json::Value>, raw: Vec<Vec<u8>> }
    fn channel() -> (Channel<InvokeResponseBody>, Arc<Mutex<Seen>>) {
        let seen = Arc::new(Mutex::new(Seen::default()));
        let sink = seen.clone();
        let channel = Channel::new(move |body| {
            match body { InvokeResponseBody::Json(text) => sink.lock().unwrap().json.push(serde_json::from_str(&text).unwrap()), InvokeResponseBody::Raw(bytes) => sink.lock().unwrap().raw.push(bytes) }
            Ok(())
        });
        (channel, seen)
    }
    fn wait<T>(seen: &Arc<Mutex<Seen>>, what: &str, find: impl Fn(&Seen) -> Option<T>) -> T {
        let deadline = Instant::now() + STEP;
        loop {
            if let Some(found) = find(&seen.lock().unwrap()) { return found; }
            assert!(Instant::now() < deadline, "等“{what}”超时：{:?}", seen.lock().unwrap().json);
            std::thread::sleep(Duration::from_millis(5));
        }
    }
    fn state(seen: &Arc<Mutex<Seen>>, name: &str) -> serde_json::Value {
        wait(seen, name, |seen| seen.json.iter().find(|value| value["type"] == "state" && value["state"] == name).cloned())
    }
    fn data_dir() -> PathBuf {
        let directory = std::env::temp_dir().join(format!("farport-rdp-test-{}", uuid::Uuid::new_v4().simple()));
        std::fs::create_dir_all(&directory).unwrap();
        directory
    }
    fn host(port: u16) -> Host {
        serde_json::from_value(serde_json::json!({ "id": format!("TEST-{}", uuid::Uuid::new_v4().simple()), "name": "靶机", "address": "127.0.0.1", "port": 22, "desktopPort": port, "desktopUsername": USER, "domain": DOMAIN })).unwrap()
    }
    fn open(password: Option<&str>) -> Open { Open { defaults: Defaults::default(), host_id: String::new(), username: USER.into(), domain: DOMAIN.into(), password: password.map(str::to_string), save: false, width: WIDTH, height: HEIGHT, scale: 100, nla: true, reconnect: true, view_only: false } }
    fn record(kind: u8, flags: u8, a: u16, b: u16) -> [u8; 8] { let (a, b) = (a.to_le_bytes(), b.to_le_bytes()); [kind, flags, a[0], a[1], b[0], b[1], 0, 0] }
    fn batch(id: u32, records: &[[u8; 8]]) -> Vec<u8> { [id.to_le_bytes().to_vec(), records.concat()].concat() }
    /// 帧包头：（序号、是否整帧、矩形数、帧缓冲宽、高）。
    fn frame_header(packet: &[u8]) -> (u32, bool, u16, u16, u16) {
        assert_eq!(packet[0], 1);
        (u32::from_le_bytes(packet[4..8].try_into().unwrap()), packet[1] & 1 == 1, u16::from_le_bytes([packet[2], packet[3]]), u16::from_le_bytes([packet[8], packet[9]]), u16::from_le_bytes([packet[10], packet[11]]))
    }
    fn frames(seen: &Arc<Mutex<Seen>>) -> Vec<Vec<u8>> { seen.lock().unwrap().raw.iter().filter(|packet| packet[0] == 1).cloned().collect() }

    /// 完整走一遍界面的流程：没见过的证书 → 确认 → 连上 → 画面以二进制包到达 → 二进制输入送达 → 关闭。
    #[test]
    fn a_desktop_opens_confirms_the_certificate_streams_binary_frames_and_takes_binary_input() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, host) = (Desktops::default(), data_dir(), host(running.port));

        // 第一次：证书没有记录，会话停下来，界面拿到指纹。密码还没发出去。
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(Some(PASSWORD)), output).unwrap();
        let failed = state(&seen, "failed");
        assert_eq!(failed["failure"]["kind"], "certificateUnknown");
        assert_eq!(failed["messageTemplate"], "这台主机的证书需要你确认。");
        let certificate: CertificateInfo = serde_json::from_value(failed["certificate"].clone()).unwrap();
        assert_eq!(certificate.sha256, cert::fingerprint(&running.certificate_der));
        desktops.close(id);
        assert_eq!(desktops.count(), 0);

        // 用户确认：记进 rdp_known_hosts.json，按桌面地址:端口索引。
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &certificate).unwrap();
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(Some(PASSWORD)), output).unwrap();
        let connected = state(&seen, "connected");
        assert_eq!((connected["width"].as_u64(), connected["height"].as_u64(), connected["nla"].as_bool()), (Some(u64::from(WIDTH)), Some(u64::from(HEIGHT)), Some(true)));

        // 远端画一块：界面收到的是原始字节包，不是 JSON；第一帧是整帧，1024×768×4 字节加包头。
        running.display.send(target::solid(64, 128, 200, 100, [0x10, 0x80, 0xf0, 0xff])).unwrap();
        let first = wait(&seen, "第一帧", |seen| seen.raw.iter().find(|packet| packet[0] == 1).cloned());
        assert_eq!(frame_header(&first), (1, true, 1, WIDTH, HEIGHT));
        assert_eq!(first.len(), 16 + 8 + usize::from(WIDTH) * usize::from(HEIGHT) * 4);
        assert!(seen.lock().unwrap().json.iter().all(|value| value["type"] != "frame"), "画面不走 JSON");

        // 没有回执时最多欠两帧：第三次更新先攒着。
        desktops.input(&batch(id, &[record(7, 0, 1, 0)])).unwrap();
        for index in 0..4u16 {
            running.display.send(target::solid(300 + index * 70, 300, 64, 64, [0xff, 0x00, 0x00, 0xff])).unwrap();
            std::thread::sleep(Duration::from_millis(150));
        }
        let held = frames(&seen).len();
        assert!((2..=3).contains(&held), "欠着回执时不应继续出帧，实际已发 {held} 帧");
        // 回执之后，攒着的更新合成后面的帧发出来，都是小包（只带脏矩形），而且每个包都不小于 1024 字节。
        let last = frame_header(frames(&seen).last().unwrap()).0;
        desktops.input(&batch(id, &[record(7, 0, last as u16, (last >> 16) as u16)])).unwrap();
        wait(&seen, "回执后的帧", |seen| (seen.raw.iter().filter(|packet| packet[0] == 1).count() > held).then_some(()));
        // 回执之后发出的帧只带脏矩形。（回执之前那两帧里可能还有靶机初始画面的剩余部分，不算。）
        let later = frames(&seen);
        let sizes: Vec<usize> = later.iter().map(Vec::len).collect();
        assert!(later[held..].iter().all(|packet| !frame_header(packet).1 && packet.len() < 400_000), "回执后的帧只带脏矩形，各帧字节数 {sizes:?}");
        assert!(seen.lock().unwrap().raw.iter().all(|packet| packet.len() >= RAW_MINIMUM), "不足 1024 字节的包要补齐，否则 Tauri 会把它转成 JSON 数组");

        // 二进制输入：键盘扫描码、鼠标。
        desktops.input(&batch(id, &[record(1, 1, 0x1e, 0), record(1, 0, 0x1e, 0), record(2, 0, 321, 123), record(3, 1, 0, 0), record(3, 0, 0, 0), record(4, 0, (-120i16) as u16, 0)])).unwrap();
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1e, extended: false }));
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::MouseButton { .. })), Some(InputSeen::MouseButton { x: 321, y: 123, button: "Left".into(), pressed: true }));
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::VerticalScroll { .. })), Some(InputSeen::VerticalScroll { value: -120 }));
        desktops.input(&batch(id, &[record(4, 1, 120, 0), record(6, 1, 0x4e2d, 0), record(6, 0, 0x4e2d, 0)])).unwrap();
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::HorizontalScroll { .. })), Some(InputSeen::HorizontalScroll { value: 120 }));
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::UnicodePressed(_))), Some(InputSeen::UnicodePressed(0x4e2d)));
        assert!(desktops.input(&batch(id, &[[9, 0, 0, 0, 0, 0, 0, 0]])).is_err(), "不认识的记录整批拒绝");
        assert!(desktops.input(&[1, 2]).is_err());
        assert!(desktops.input(&batch(id + 100, &[])).unwrap_err().contains("已关闭"));

        // 状态栏的统计每秒一条，JSON。
        let status = wait(&seen, "统计", |seen| seen.json.iter().find(|value| value["type"] == "status").cloned());
        assert_eq!((status["width"].as_u64(), status["height"].as_u64()), (Some(u64::from(WIDTH)), Some(u64::from(HEIGHT))));
        assert!(status["fps"].is_u64() && status["rttMs"].is_u64());

        // 连接记录能取到，里面没有密码。
        let log = serde_json::to_string(&desktops.lifecycle(id).unwrap()).unwrap();
        assert!(log.contains("\"connected\"") && !log.contains(PASSWORD), "{log}");

        desktops.close(id);
        assert_eq!(seen.lock().unwrap().json.last().unwrap()["state"], "closed");
        assert!(desktops.lifecycle(id).is_err());
        let _ = std::fs::remove_dir_all(directory);
    }

    /// 后台标签：暂停时一帧都不发，恢复后先来整帧；换出口（弹出窗口）后新出口先收到当前状态和整帧。
    #[test]
    fn a_background_tab_gets_no_frames_and_a_new_output_starts_with_the_state_and_a_full_frame() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, host) = (Desktops::default(), data_dir(), host(running.port));
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(Some(PASSWORD)), output).unwrap();
        state(&seen, "connected");
        running.display.send(target::solid(0, 0, 64, 64, [0, 0xff, 0, 0xff])).unwrap();
        wait(&seen, "第一帧", |seen| seen.raw.iter().any(|packet| packet[0] == 1).then_some(()));
        desktops.input(&batch(id, &[record(7, 0, 1, 0)])).unwrap();

        desktops.pause(id, true).unwrap();
        std::thread::sleep(Duration::from_millis(100));
        let before = frames(&seen).len();
        for index in 0..3u16 { running.display.send(target::solid(100 + index * 80, 200, 64, 64, [0xff, 0, 0, 0xff])).unwrap(); }
        std::thread::sleep(Duration::from_millis(600));
        assert_eq!(frames(&seen).len(), before, "暂停时不出帧");
        desktops.pause(id, false).unwrap();
        wait(&seen, "恢复后的帧", |seen| (seen.raw.iter().filter(|packet| packet[0] == 1).count() > before).then_some(()));
        assert!(frame_header(&frames(&seen)[before]).1, "回到前台先发一次整帧");

        // 弹出到独立窗口：新出口。
        let (popped, seen_popped) = channel();
        assert_eq!(desktops.attach("d-1", id, popped).unwrap(), host.id);
        assert_eq!(state(&seen_popped, "connected")["width"], u64::from(WIDTH));
        let frame = wait(&seen_popped, "新出口的整帧", |seen| seen.raw.iter().find(|packet| packet[0] == 1).cloned());
        assert!(frame_header(&frame).1);
        assert_eq!((desktops.in_window("d-1"), desktops.in_window("main")), (vec![id], vec![]));
        // 独立窗口关掉：会话回到原来的窗口，不结束。
        assert_eq!(desktops.window_closed("d-1"), vec![(id, "main".to_string())]);
        assert_eq!(desktops.count(), 1);
        let (back, seen_back) = channel();
        desktops.attach("main", id, back).unwrap();
        state(&seen_back, "connected");
        // 原窗口也关掉：会话结束。
        assert_eq!(desktops.window_closed("main"), vec![]);
        assert_eq!(desktops.count(), 0);
        let _ = std::fs::remove_dir_all(directory);
    }

    /// 只读：键鼠到不了远端；截图是当前整幅画面的 PNG，能存成文件。
    #[test]
    fn view_only_blocks_input_and_a_screenshot_is_the_current_picture() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, host) = (Desktops::default(), data_dir(), host(running.port));
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), Open { view_only: true, ..open(Some(PASSWORD)) }, output).unwrap();
        state(&seen, "connected");
        running.display.send(target::solid(32, 48, 40, 20, [0x10, 0x80, 0xf0, 0xff])).unwrap();
        wait(&seen, "画面", |seen| seen.raw.iter().any(|packet| packet[0] == 1).then_some(()));

        // 只读时发的键鼠不到远端；关掉只读后才到。
        desktops.input(&batch(id, &[record(1, 1, 0x1e, 0), record(1, 0, 0x1e, 0)])).unwrap();
        assert_eq!(running.next_input(Duration::from_millis(800), |seen| matches!(seen, InputSeen::KeyPressed { .. })), None, "只读时键盘不应送达");
        desktops.view_only(id, false).unwrap();
        desktops.input(&batch(id, &[record(1, 1, 0x30, 0), record(1, 0, 0x30, 0)])).unwrap();
        assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x30, extended: false }));
        let log = serde_json::to_string(&desktops.lifecycle(id).unwrap()).unwrap();
        assert!(log.contains("\"view-only\"") && log.contains("\"interactive\""), "{log}");

        // 截图：PNG 文件头、尺寸与远端一致，画上去的那块颜色对。
        let png = desktops.screenshot(id).unwrap();
        let decoder = png::Decoder::new(std::io::Cursor::new(png.clone()));
        let mut reader = decoder.read_info().unwrap();
        let mut pixels = vec![0; reader.output_buffer_size().unwrap()];
        let info = reader.next_frame(&mut pixels).unwrap();
        assert_eq!((info.width, info.height, info.color_type), (u32::from(WIDTH), u32::from(HEIGHT), png::ColorType::Rgb));
        let at = ((50 * u32::from(WIDTH) + 40) * 3) as usize;
        let (r, g, b) = (pixels[at], pixels[at + 1], pixels[at + 2]);
        assert!(r.abs_diff(0xf0) < 32 && g.abs_diff(0x80) < 32 && b.abs_diff(0x10) < 32, "截图颜色 {r:02x}{g:02x}{b:02x}");
        let file = directory.join("shot.png");
        save_screenshot(&png, &file).unwrap();
        assert_eq!(std::fs::read(&file).unwrap(), png);
        assert!(save_screenshot(&png, &directory.join("shot.exe")).unwrap_err().contains(".png"));
        let keys = desktops.keyboard_state(id).unwrap();
        assert_eq!((keys["installed"].as_bool(), keys["viewOnly"].as_bool()), (Some(false), Some(false)));
        desktops.close(id);
        let _ = std::fs::remove_dir_all(directory);
    }

    /// 关掉自动重连：断线即停，不再尝试。
    #[test]
    fn with_reconnect_off_a_lost_connection_ends_the_session() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, host) = (Desktops::default(), data_dir(), host(running.port));
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), Open { reconnect: false, ..open(Some(PASSWORD)) }, output).unwrap();
        state(&seen, "connected");
        drop(running);
        let failed = state(&seen, "failed");
        assert_eq!(failed["retryable"].as_bool(), Some(true), "{failed}");
        assert!(seen.lock().unwrap().json.iter().all(|value| value["state"] != "reconnecting"), "关掉自动重连后不应进入重连");
        desktops.close(id);
        let _ = std::fs::remove_dir_all(directory);
    }

    /// 密码只在登录成功后进凭据管理器；之后可以不输密码直接连；被服务器拒绝的已保存密码会删掉。
    #[test]
    fn the_password_is_saved_to_the_credential_manager_only_after_a_successful_login() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, host) = (Desktops::default(), data_dir(), host(running.port));
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let target_name = credential_target(&host.id);
        assert_eq!(target_name, format!("Farport:{}:rdp", host.id));
        // 经 SSH 公钥登录的会话没有凭据库（CredWriteW 报“不能从此登录会话保存凭据”）；要在交互登录的桌面会话里跑。
        crate::askpass::write(&target_name, USER, "probe");
        if saved_password(&host.id).is_none() { eprintln!("跳过：这个登录会话不能使用 Windows 凭据管理器（经 SSH 公钥登录时如此），请在交互登录的会话里运行"); return; }
        crate::askpass::delete(&target_name);
        assert!(saved_password(&host.id).is_none());
        assert!(desktops.open("main", &host, directory.clone(), open(None), channel().0).unwrap_err().contains("需要输入密码"));

        // 错密码并勾了保存：登录失败，凭据管理器里什么都没有。
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), Open { save: true, ..open(Some("wrong-Pa55word")) }, output).unwrap();
        let failed = state(&seen, "failed");
        assert_eq!((failed["failure"]["kind"].as_str(), failed["asksForCredentials"].as_bool(), failed["retryable"].as_bool()), (Some("credentials"), Some(true), Some(false)));
        assert_eq!(failed["messageTemplate"], "用户名或密码不正确。域账户请确认域填对了。");
        assert!(!failed.to_string().contains("wrong-Pa55word"));
        desktops.close(id);
        assert!(saved_password(&host.id).is_none(), "错密码不能进凭据管理器");

        // 对的密码并勾了保存：连上之后才写入。
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), Open { save: true, ..open(Some(PASSWORD)) }, output).unwrap();
        state(&seen, "connected");
        assert_eq!(saved_password(&host.id).as_deref(), Some(PASSWORD));
        assert!(profile_for_test(&host, &directory).has_saved_password);
        desktops.close(id);

        // 不输密码：用保存的直接连。
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(None), output).unwrap();
        state(&seen, "connected");
        desktops.close(id);

        // 服务器不再接受这个密码（这里换成一个记着别的密码的条目来模拟）：失败后已保存的密码被删掉。
        crate::askpass::write(&target_name, USER, "stale-Pa55word");
        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(None), output).unwrap();
        assert_eq!(state(&seen, "failed")["failure"]["kind"], "credentials");
        desktops.close(id);
        assert!(saved_password(&host.id).is_none(), "被拒绝的已保存密码应删除");

        // “清除此主机保存的凭据”也清掉桌面密码。
        crate::askpass::write(&target_name, USER, PASSWORD);
        crate::askpass::forget(&host.id);
        assert!(saved_password(&host.id).is_none());
        // hosts.json 里不会有密码：主机结构里根本没有这个字段。
        assert!(!serde_json::to_string(&host).unwrap().contains(PASSWORD));
        let _ = std::fs::remove_dir_all(directory);
    }
    fn profile_for_test(host: &Host, directory: &std::path::Path) -> Profile {
        let desktop = host.desktop();
        Profile { known_certificate: known_hosts(directory).lookup(&cert::target_key(&desktop.address, desktop.port)).unwrap(), has_saved_password: saved_password(&host.id).is_some(),
                  address: desktop.address, port: desktop.port, username: desktop.username, domain: desktop.domain, route: desktop.route, via: String::new(), dynamic_resolution: desktop.dynamic_resolution }
    }

    /// 经 SSH 通道：用测试替身 ssh（FARPORT_TEST_SSH）把 `-W 目标:端口` 接到本机，走完整条回环桥路径。
    #[test]
    fn a_desktop_connects_through_the_ssh_tunnel_route_and_the_bridge_is_closed_afterwards() {
        let Some(relay) = std::env::var_os("FARPORT_TEST_SSH") else { eprintln!("跳过：未设置 FARPORT_TEST_SSH（scripts/loopback-ssh.rs 编译出的替身）"); return };
        assert!(std::path::Path::new(&relay).exists());
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory) = (Desktops::default(), data_dir());
        let mut host = host(running.port);
        host.extra.insert("desktopRoute".into(), "ssh".into());
        host.extra.insert("desktopAddress".into(), "127.0.0.1".into());
        host.address = "relay.invalid".into();
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let command = tunnel(&host, "ssh", "127.0.0.1", running.port).unwrap();
        let arguments: Vec<String> = command.args.iter().map(|argument| argument.to_string_lossy().into_owned()).collect();
        assert!(arguments.ends_with(&["-W".into(), format!("127.0.0.1:{}", running.port), "relay.invalid".into()]), "{arguments:?}");

        let (output, seen) = channel();
        let id = desktops.open("main", &host, directory.clone(), open(Some(PASSWORD)), output).unwrap();
        state(&seen, "connected");
        running.display.send(target::solid(10, 10, 64, 64, [0, 0, 0xff, 0xff])).unwrap();
        wait(&seen, "经通道的画面", |seen| seen.raw.iter().any(|packet| packet[0] == 1).then_some(()));
        // 经桥时状态里有实测流量。
        wait(&seen, "流量", |seen| seen.json.iter().any(|value| value["type"] == "status" && value["receivedKbps"].is_u64()).then_some(()));
        let log = desktops.lifecycle(id).unwrap();
        let bridge: std::net::SocketAddr = log.iter().find(|entry| entry.phase == "bridge-open").expect("连接记录里有桥的地址").detail.parse().unwrap();
        assert!(bridge.ip().is_loopback());
        desktops.close(id);
        assert!(std::net::TcpStream::connect_timeout(&bridge, Duration::from_secs(2)).is_err(), "会话结束后回环端口应已关闭");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn local_audio_override_reaches_the_embedded_session_with_its_buffer() {
        let running = target::serve(Security::Nla, 0);
        let (desktops, directory, mut host) = (Desktops::default(), data_dir(), host(running.port));
        host.extra.insert("desktopAudio".into(), "local".into());
        let mut request = open(Some(PASSWORD));
        request.defaults = serde_json::from_value(serde_json::json!({"clipboard":"off", "audio":"off", "latencyMs":160})).unwrap();
        known_hosts(&directory).remember(&cert::target_key("127.0.0.1", running.port), &CertificateInfo::from_der(&running.certificate_der)).unwrap();
        let (output, seen) = channel();
        let id = desktops.open_with(Arc::new(IronRdpEngine), "main", &host, directory.clone(), request, output, |config| {
            assert_eq!(config.channels.audio, Audio::Local);
            assert_eq!(config.channels.latency(), Duration::from_millis(160));
        }).unwrap();
        state(&seen, "connected");
        desktops.close(id);
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn host_policy_overrides_defaults_without_replacing_unknown_fields() {
        let mut host = host(3389);
        let defaults = Defaults { clipboard: "ask".into(), audio: "remote".into(), latency_ms: Some(160) };
        host.extra.insert("desktopClipboard".into(), "off".into());
        host.extra.insert("desktopAudio".into(), "future".into());
        let resolved = defaults.resolve(&host);
        assert_eq!((resolved.clipboard.as_str(), resolved.audio.as_str(), resolved.latency_ms), ("off", "remote", Some(160)));
        assert_eq!(host.extra["desktopAudio"], "future");
    }

    #[test]
    fn the_system_client_file_carries_the_target_but_never_a_password() {
        let directory = data_dir();
        let mut host = host(3390);
        host.extra.insert("desktopAddress".into(), "desk.example".into());
        let path = system_client_file(&host, &directory, None, Defaults::default()).unwrap();
        let text = std::fs::read_to_string(&path).unwrap();
        assert!(text.contains("full address:s:desk.example:3390\r\n") && text.contains(&format!("username:s:{USER}\r\n")) && text.contains(&format!("domain:s:{DOMAIN}\r\n")), "{text}");
        assert!(!text.to_lowercase().contains("password"), "{text}");
        assert!(path.starts_with(&directory) && path.extension().is_some_and(|extension| extension == "rdp"));
        host.extra.insert("desktopRoute".into(), "ssh".into());
        assert!(system_client_file(&host, &directory, None, Defaults::default()).unwrap_err().contains("本地转发"));
        host.extra.insert("desktopClipboard".into(), "ask".into());
        host.extra.insert("desktopAudio".into(), "remote".into());
        let defaults = Defaults { clipboard: "auto".into(), audio: "local".into(), latency_ms: None };
        let path = system_client_file(&host, &directory, Some("127.0.0.1:23456".parse().unwrap()), defaults.resolve(&host)).unwrap();
        let text = std::fs::read_to_string(path).unwrap();
        assert!(text.contains("full address:s:127.0.0.1:23456\r\n") && !text.contains("desk.example"));
        assert!(text.contains("redirectclipboard:i:0\r\n") && text.contains("audiomode:i:1\r\n"));
        let _ = std::fs::remove_dir_all(directory);
    }

    /// 核心给出的每一句失败提示，界面都要有英文词条（词条以中文原文为键）。
    #[test]
    fn every_failure_message_from_the_core_has_an_english_entry() {
        let entries: serde_json::Map<String, serde_json::Value> = [include_str!("../../src/en.json"), include_str!("../../../Sources/WorkbenchCore/Resources/en.json")]
            .iter().flat_map(|text| serde_json::from_str::<serde_json::Map<String, serde_json::Value>>(text).unwrap()).collect();
        let kinds = [FailureKind::Unreachable, FailureKind::Tunnel, FailureKind::NotRdp, FailureKind::NlaRequired, FailureKind::NlaNotEnabled, FailureKind::LegacySecurity, FailureKind::ServerCertificateMissing,
                     FailureKind::CertificateUnknown, FailureKind::CertificateChanged, FailureKind::Credentials, FailureKind::AccountLocked, FailureKind::AccountDisabled, FailureKind::PasswordExpired,
                     FailureKind::AccountRestricted, FailureKind::NoRemoteLogonRight, FailureKind::Nla, FailureKind::ReplacedByOtherConnection, FailureKind::SessionTimeout,
                     FailureKind::DisconnectedByAdministrator, FailureKind::LoggedOff, FailureKind::ServerDenied, FailureKind::NetworkLost, FailureKind::Protocol];
        let mut templates: Vec<&str> = kinds.iter().map(|kind| farport_rdp_core::Failure::new(*kind, "").template()).collect();
        for code in [0xC000_006Fu32, 0xC000_0070] { templates.push(farport_rdp_core::Failure::new(FailureKind::AccountRestricted, "").with_code(code).template()); }
        for template in templates {
            let english = entries.get(template).and_then(|value| value.as_str()).unwrap_or_else(|| panic!("缺少英文词条：{template}"));
            assert!(english.is_ascii() || english.chars().all(|c| !('\u{4e00}'..='\u{9fff}').contains(&c)), "英文词条里有中文：{english}");
            assert_eq!(template.contains("{0}"), english.contains("{0}"), "占位符不一致：{template}");
        }
    }
}
