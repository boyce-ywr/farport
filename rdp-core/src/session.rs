//! 一个远程桌面会话：连接、重连、画面节拍、分辨率、统计、连接记录。
//!
//! 会话有自己的线程。壳只做三件事：给它一个画面出口（[`FrameSink`]）和一个观察者
//! （[`SessionObserver`]），把输入交给它，在合适的时候叫它暂停、改尺寸或关闭。
//!
//! 生命周期：
//!
//! ```text
//! Connecting ──► Connected ──断线──► Reconnecting ──► Connecting ──► …
//!     │              │                    │
//!     │              └────────────────────┴──► Failed（不值得重试，或重试用完）
//!     └──► Failed（第一次就没连上：不自动重试）
//! 任何时候 close() ──► Closed
//! ```
//!
//! 每一步都记进连接记录（[`Session::lifecycle`]），界面的“复制连接诊断”和测试都读它。
//! 结束时回环桥一定关掉：`Failed`、`Closed` 都是在清理完之后才报出去的。

use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::Serialize;
use tokio::sync::mpsc;

use crate::cert::CertificateInfo;
use crate::engine::{CertificateCheck, Credentials, EngineConnection, EngineEvent, EngineInput, EngineRequest, InputEvent, Pointer, RdpEngine};
use crate::failure::{Failure, FailureKind};
use crate::frame::{Frame, FrameSink, Framebuffer};
use crate::preflight;
use crate::transport::{LoopbackBridge, Route, Traffic};

/// 远端桌面尺寸的范围（[MS-RDPEDISP] 2.2.2.2.1）：200–8192，宽必须是偶数。
pub fn normalize_size(width: u16, height: u16) -> (u16, u16) {
    (width.clamp(200, 8192) & !1, height.clamp(200, 8192))
}

/// 会话参数。
#[derive(Clone, Debug)]
pub struct SessionConfig {
    pub channels: crate::channels::Channels,
    /// Farport 所知的桌面目标。证书记录、提示文案都按它，不按引擎实际拨的地址。
    pub address: String,
    pub port: u16,
    pub route: Route,
    pub credentials: Credentials,
    pub width: u16,
    pub height: u16,
    pub scale_percent: u32,
    pub nla: bool,
    /// 用户确认过的证书指纹（SHA-256 十六进制）。系统信任链不认的证书只有和它一致才放行。
    pub pinned_certificate: Option<String>,
    /// 一次连接尝试的总时限。
    pub connect_timeout: Duration,
    /// 断线后各次重连前等多久；用完就停。空表示不自动重连。
    pub reconnect_delays: Vec<Duration>,
    /// 多久出一帧。
    pub frame_interval: Duration,
    /// 改尺寸的请求安静这么久才发给远端（拖窗口时不逐像素发）。
    pub resize_debounce: Duration,
    /// 发出改尺寸后这么久远端还没换好，就算失败并回滚。
    pub resize_timeout: Duration,
    /// 正式连接前先做一次协商探测。只有测试会关。
    pub preflight: bool,
}

impl SessionConfig {
    pub fn new(address: impl Into<String>, port: u16, credentials: Credentials) -> Self {
        Self {
            channels: Default::default(),
            address: address.into(),
            port,
            route: Route::Direct,
            credentials,
            width: 1280,
            height: 800,
            scale_percent: 100,
            nla: true,
            pinned_certificate: None,
            connect_timeout: Duration::from_secs(20),
            reconnect_delays: [1, 2, 4, 8, 16, 30].map(Duration::from_secs).to_vec(),
            frame_interval: Duration::from_millis(16),
            resize_debounce: Duration::from_millis(250),
            resize_timeout: Duration::from_secs(5),
            preflight: true,
        }
    }

    /// `地址:端口`，给提示文案和证书记录用。
    pub fn target(&self) -> String {
        format!("{}:{}", self.address, self.port)
    }

    fn direct_endpoint(&self) -> String {
        // 裸的 IPv6 地址要加方括号才能和端口拼在一起。
        if self.address.contains(':') && !self.address.starts_with('[') { format!("[{}]:{}", self.address, self.port) } else { self.target() }
    }
}

/// 会话状态。`Failed` 和 `Closed` 是终态。
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub enum SessionState {
    /// 正在连接。`attempt` 从 1 起，每次重连加一。
    Connecting { attempt: u32 },
    #[serde(rename_all = "camelCase")]
    Connected { width: u16, height: u16, nla: bool, kerberos: bool },
    /// 断线了，等 `delay_ms` 后做第 `retry` 次重连；`limit` 是这一轮最多重连几次（界面显示“第 2/6 次”）。
    #[serde(rename_all = "camelCase")]
    Reconnecting { retry: u32, limit: u32, delay_ms: u64, failure: Failure },
    /// 结束了。`certificate` 只在证书需要用户确认时有。
    Failed { failure: Failure, certificate: Option<CertificateInfo> },
    Closed,
}

impl SessionState {
    pub fn is_terminal(&self) -> bool {
        matches!(self, Self::Failed { .. } | Self::Closed)
    }

    /// 交给壳的 JSON：状态本身；失败或等重连时再加给用户看的提示——`message` 是填好目标的中文，
    /// `messageTemplate` 是词条的键（`{0}` 处填 `target`），界面要翻译时用后两项。两端的壳收到的是同一份结构。
    pub fn to_json(&self, target: &str) -> serde_json::Value {
        let mut value = serde_json::to_value(self).unwrap_or_default();
        let failure = match self {
            Self::Failed { failure, .. } | Self::Reconnecting { failure, .. } => Some(failure),
            _ => None,
        };
        if let (Some(failure), Some(object)) = (failure, value.as_object_mut()) {
            object.insert("message".into(), failure.message(target).into());
            object.insert("messageTemplate".into(), failure.template().into());
            object.insert("target".into(), target.into());
            object.insert("retryable".into(), failure.retryable().into());
            object.insert("asksForCredentials".into(), failure.asks_for_credentials().into());
        }
        value
    }
}

/// 连接记录的一条。
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LifecycleEntry {
    /// Unix 毫秒。
    pub at_ms: u64,
    pub phase: &'static str,
    pub detail: String,
}

/// 每秒一次的统计，状态栏用。拿不到的项为 `None`，界面显示“—”，不编数字。
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    /// 这一秒交给界面的帧数。
    pub fps: u32,
    /// 这一秒引擎交来的画面更新数。
    pub updates: u32,
    /// 往返时间：服务器测得的；没有就是直连时连接前探测那一次的。经 SSH 通道且服务器没测时为空。
    pub rtt_ms: Option<u32>,
    /// `rtt_ms` 是不是服务器持续测的（否则只是连接时的一次）。
    pub rtt_live: bool,
    /// 服务器估计的链路带宽。
    pub link_kbps: Option<u32>,
    /// 回环桥上实测的收、发速率。只有经 SSH 通道时有。
    pub received_kbps: Option<u32>,
    pub sent_kbps: Option<u32>,
    pub width: u16,
    pub height: u16,
    /// 这个会话断线后重新连上过几次（不含第一次连接）。
    pub reconnects: u32,
}

/// 会话交给壳的事件。在会话线程上回调，不能长时间阻塞。
#[derive(Clone, Debug)]
pub enum SessionEvent {
    State(SessionState),
    Pointer(Pointer),
    Status(Status),
    /// 改分辨率没成：远端仍是这个尺寸，界面按它等比缩放。
    ResizeRolledBack { width: u16, height: u16 },
}

pub trait SessionObserver: Send {
    fn event(&mut self, event: SessionEvent);
}

/// 某一刻的整幅画面（截图用）。`pixels` 是 `width * height` 个 `0x00RRGGBB`，按行排列。
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    pub width: u16,
    pub height: u16,
    pub pixels: Vec<u32>,
}

impl Snapshot {
    /// 按 R、G、B、A 排的字节（A 固定 255），给 PNG 编码器或画布用。
    pub fn rgba(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(self.pixels.len() * 4);
        for pixel in &self.pixels {
            out.extend_from_slice(&[(pixel >> 16) as u8, (pixel >> 8) as u8, *pixel as u8, 0xff]);
        }
        out
    }
}

enum Command {
    Resize { width: u16, height: u16, scale_percent: u32 },
    Pause(bool),
    Refresh,
    Snapshot(tokio::sync::oneshot::Sender<Option<Snapshot>>),
    ReconnectNow,
    Close,
}

type InputSlot = Arc<Mutex<Option<Arc<dyn EngineInput>>>>;
type Log = Arc<Mutex<VecDeque<LifecycleEntry>>>;

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// 会话句柄。丢弃时关闭会话。
pub struct Session {
    commands: mpsc::UnboundedSender<Command>,
    input: InputSlot,
    /// 只读：键盘、鼠标、滚轮一律不发，只看画面。
    view_only: Arc<std::sync::atomic::AtomicBool>,
    log: Log,
    state: Arc<Mutex<SessionState>>,
    thread: Mutex<Option<std::thread::JoinHandle<()>>>,
}

impl Session {
    /// 开始连接，立刻返回。之后的进展经 `observer` 报告。
    pub fn start(engine: Arc<dyn RdpEngine>, config: SessionConfig, sink: Box<dyn FrameSink>, observer: Box<dyn SessionObserver>) -> Self {
        let (commands, receiver) = mpsc::unbounded_channel();
        let input: InputSlot = Arc::default();
        let log: Log = Arc::default();
        let state = Arc::new(Mutex::new(SessionState::Connecting { attempt: 1 }));
        let worker = Worker {
            engine,
            config,
            sink,
            observer,
            commands: receiver,
            input: Arc::clone(&input),
            log: Arc::clone(&log),
            state: Arc::clone(&state),
            connections: 0,
            framebuffer: Framebuffer::new(),
            sequence: 0,
            paused: false,
            bridge: None,
            pointer: None,
            probe_rtt: None,
        };
        let failed = (Arc::clone(&state), Arc::clone(&log));
        let thread = std::thread::Builder::new().name("farport-rdp-session".to_owned()).spawn(move || match tokio::runtime::Builder::new_current_thread().enable_all().build() {
            Ok(runtime) => runtime.block_on(worker.run()),
            Err(error) => worker.abort(format!("tokio runtime: {error}")),
        });
        let thread = match thread {
            Ok(thread) => Some(thread),
            Err(error) => {
                *lock(&failed.0) = SessionState::Failed { failure: Failure::new(FailureKind::Protocol, format!("spawn session thread: {error}")), certificate: None };
                None
            }
        };
        Self { commands, input, view_only: Arc::default(), log, state, thread: Mutex::new(thread) }
    }

    /// 发输入。没连上时返回 false；只读时除“松开所有键”外一律不发，也返回 false。
    pub fn input(&self, event: InputEvent) -> bool {
        if event != InputEvent::ReleaseAll && self.view_only() {
            return false;
        }
        let input = lock(&self.input).clone();
        input.is_some_and(|input| input.send(event))
    }

    /// 切换只读。打开时先让远端松开还按着的键和鼠标键，免得修饰键或拖拽卡在远端。
    pub fn set_view_only(&self, view_only: bool) {
        let before = self.view_only.swap(view_only, std::sync::atomic::Ordering::AcqRel);
        if before == view_only {
            return;
        }
        if view_only {
            let input = lock(&self.input).clone();
            if let Some(input) = input {
                input.send(InputEvent::ReleaseAll);
            }
        }
        let at_ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|elapsed| elapsed.as_millis() as u64).unwrap_or(0);
        let mut log = lock(&self.log);
        if log.len() >= LOG_LIMIT {
            log.pop_front();
        }
        log.push_back(LifecycleEntry { at_ms, phase: if view_only { "view-only" } else { "interactive" }, detail: String::new() });
    }

    pub fn view_only(&self) -> bool {
        self.view_only.load(std::sync::atomic::Ordering::Acquire)
    }

    /// 窗口尺寸变了。会话做防抖，安静一会儿才发给远端；没成会回滚并报告。
    pub fn resize(&self, width: u16, height: u16, scale_percent: u32) {
        let _ = self.commands.send(Command::Resize { width, height, scale_percent });
    }

    /// 后台标签暂停出帧：更新照常收进帧缓冲，只是不往界面送；恢复时先发一次整帧。
    pub fn set_paused(&self, paused: bool) {
        let _ = self.commands.send(Command::Pause(paused));
    }

    /// 要求重发一次整帧和当前光标（画面出口换了地方时用）。
    pub fn refresh(&self) {
        let _ = self.commands.send(Command::Refresh);
    }

    /// 取当前整幅画面。还没有收到过画面时返回 `None`。断线等重连期间给的是断线前最后的画面。
    /// 会话线程忙时最多等 2 秒。
    pub fn snapshot(&self) -> Option<Snapshot> {
        let (reply, answer) = tokio::sync::oneshot::channel();
        self.commands.send(Command::Snapshot(reply)).ok()?;
        let deadline = Instant::now() + Duration::from_secs(2);
        let mut answer = answer;
        loop {
            match answer.try_recv() {
                Ok(snapshot) => return snapshot,
                Err(tokio::sync::oneshot::error::TryRecvError::Closed) => return None,
                Err(tokio::sync::oneshot::error::TryRecvError::Empty) if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(2)),
                Err(_) => return None,
            }
        }
    }

    /// 正在等重连时立刻重连。
    pub fn reconnect_now(&self) {
        let _ = self.commands.send(Command::ReconnectNow);
    }

    /// 关闭并等会话线程结束。返回后不再有回调，回环桥已经关闭。
    pub fn close(&self) {
        let _ = self.commands.send(Command::Close);
        if let Some(thread) = lock(&self.thread).take() {
            let _ = thread.join();
        }
    }

    pub fn state(&self) -> SessionState {
        lock(&self.state).clone()
    }

    /// 连接记录，按时间先后。
    pub fn lifecycle(&self) -> Vec<LifecycleEntry> {
        lock(&self.log).iter().cloned().collect()
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.close();
    }
}

/// 连上超过这么久才算“连稳了”，重连计数清零。刚连上就掉的不算，免得紧着重试。
const STABLE_AFTER: Duration = Duration::from_secs(10);
/// 连接记录最多留多少条。
const LOG_LIMIT: usize = 200;
/// 连接失败后最多等通道子进程把原因交出来这么久。
const TUNNEL_SETTLE: Duration = Duration::from_secs(2);

struct Worker {
    engine: Arc<dyn RdpEngine>,
    config: SessionConfig,
    sink: Box<dyn FrameSink>,
    observer: Box<dyn SessionObserver>,
    commands: mpsc::UnboundedReceiver<Command>,
    input: InputSlot,
    log: Log,
    state: Arc<Mutex<SessionState>>,
    /// 一共连上过几次。
    connections: u32,
    framebuffer: Framebuffer,
    sequence: u32,
    paused: bool,
    bridge: Option<LoopbackBridge>,
    pointer: Option<Pointer>,
    /// 连接前探测量到的往返时间。
    probe_rtt: Option<Duration>,
}

/// 一次连接尝试的结果。
struct Outcome {
    /// `None` 表示是本端关闭的。
    failure: Option<Failure>,
    /// 连上过的话，连了多久。
    connected_for: Option<Duration>,
    certificate: Option<CertificateInfo>,
}

impl Outcome {
    fn closed() -> Self {
        Self { failure: None, connected_for: None, certificate: None }
    }

    fn failed(failure: Failure) -> Self {
        Self { failure: Some(failure), connected_for: None, certificate: None }
    }
}

impl Worker {
    fn record(&self, phase: &'static str, detail: impl Into<String>) {
        let at_ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|elapsed| elapsed.as_millis() as u64).unwrap_or(0);
        let mut log = lock(&self.log);
        if log.len() >= LOG_LIMIT {
            log.pop_front();
        }
        log.push_back(LifecycleEntry { at_ms, phase, detail: detail.into() });
    }

    fn set_state(&mut self, state: SessionState) {
        *lock(&self.state) = state.clone();
        self.observer.event(SessionEvent::State(state));
    }

    /// 运行时都没起来：直接报失败。
    fn abort(mut self, detail: String) {
        self.record("failed", detail.clone());
        self.set_state(SessionState::Failed { failure: Failure::new(FailureKind::Protocol, detail), certificate: None });
    }

    async fn run(mut self) {
        let route = match &self.config.route {
            Route::Direct => "direct".to_owned(),
            Route::Tunnel(command) => format!("tunnel {}", command.label),
        };
        self.record("start", format!("target={} route={route} nla={} size={}x{}", self.config.target(), self.config.nla, self.config.width, self.config.height));

        let mut end = None;
        if let Route::Tunnel(command) = &self.config.route {
            match LoopbackBridge::start(command.clone()).await {
                Ok(bridge) => {
                    self.record("bridge-open", bridge.addr().to_string());
                    self.bridge = Some(bridge);
                }
                Err(error) => end = Some(SessionState::Failed { failure: Failure::new(FailureKind::Tunnel, format!("bind loopback bridge: {error}")), certificate: None }),
            }
        }

        let mut attempt = 0u32;
        let mut retries = 0usize;
        let mut ever_connected = false;
        let end = loop {
            if let Some(end) = end.take() {
                break end;
            }
            attempt += 1;
            self.record("connect", format!("attempt={attempt}"));
            self.set_state(SessionState::Connecting { attempt });
            let outcome = self.attempt().await;
            let Some(failure) = outcome.failure else { break SessionState::Closed };
            if let Some(lasted) = outcome.connected_for {
                ever_connected = true;
                if lasted >= STABLE_AFTER {
                    retries = 0;
                }
            }
            self.record("ended", format!("kind={:?} code={} detail={}", failure.kind, failure.code.map(|code| format!("{code:#x}")).unwrap_or_else(|| "-".into()), failure.detail));
            // 第一次就没连上不自动重试：多半是地址、凭据、证书的问题，要人来处理。
            if ever_connected && failure.retryable() && retries < self.config.reconnect_delays.len() {
                let delay = self.config.reconnect_delays[retries];
                retries += 1;
                self.record("retry-wait", format!("retry={retries} delay={}ms", delay.as_millis()));
                self.set_state(SessionState::Reconnecting { retry: retries as u32, limit: self.config.reconnect_delays.len() as u32, delay_ms: delay.as_millis() as u64, failure });
                if self.wait(delay).await {
                    break SessionState::Closed;
                }
                continue;
            }
            break SessionState::Failed { failure, certificate: outcome.certificate };
        };

        // 先清理，再报终态：壳收到 Failed/Closed 时端口已经关了、子进程已经结束。
        *lock(&self.input) = None;
        if let Some(bridge) = self.bridge.take() {
            let (addr, opened, traffic) = (bridge.addr(), bridge.opened(), bridge.traffic());
            bridge.close().await;
            self.record("bridge-closed", format!("{addr} tunnels={opened} received={} sent={}", traffic.received, traffic.sent));
        }
        self.record(if end == SessionState::Closed { "closed" } else { "failed" }, String::new());
        self.set_state(end);
    }

    /// 处理一条不在连接中的命令。返回 true 表示要关闭。
    fn idle_command(&mut self, command: Option<Command>) -> bool {
        match command {
            None | Some(Command::Close) => return true,
            Some(Command::Pause(paused)) => self.pause(paused),
            // 还没连上：记下最新的尺寸，下次连接直接用它。
            Some(Command::Resize { width, height, scale_percent }) => {
                (self.config.width, self.config.height) = normalize_size(width, height);
                self.config.scale_percent = scale_percent;
            }
            Some(Command::Refresh) => self.framebuffer.invalidate(),
            Some(Command::Snapshot(reply)) => {
                let _ = reply.send(self.snapshot());
            }
            Some(Command::ReconnectNow) => {}
        }
        false
    }

    fn snapshot(&self) -> Option<Snapshot> {
        let (width, height) = (self.framebuffer.width(), self.framebuffer.height());
        (width > 0 && height > 0).then(|| Snapshot { width, height, pixels: self.framebuffer.pixels().to_vec() })
    }

    fn pause(&mut self, paused: bool) {
        if self.paused == paused {
            return;
        }
        self.paused = paused;
        self.record(if paused { "paused" } else { "resumed" }, String::new());
        if !paused {
            // 回到前台先发一次整帧。
            self.framebuffer.invalidate();
        }
    }

    /// 等重连。返回 true 表示要关闭；用户要求立刻重连时提前返回 false。
    async fn wait(&mut self, delay: Duration) -> bool {
        let timer = tokio::time::sleep(delay);
        tokio::pin!(timer);
        loop {
            tokio::select! {
                () = &mut timer => return false,
                command = self.commands.recv() => match command {
                    Some(Command::ReconnectNow) => {
                        self.record("retry-now", String::new());
                        return false;
                    }
                    other => if self.idle_command(other) { return true },
                },
            }
        }
    }

    /// 通道子进程留下的失败原因（有的话）。等中继把结果记下再取，最多等 2 秒。
    async fn tunnel_failure(&self) -> Option<Failure> {
        let bridge = self.bridge.as_ref()?;
        bridge.settled_error(TUNNEL_SETTLE).await.map(|reason| Failure::new(FailureKind::Tunnel, reason))
    }

    async fn attempt(&mut self) -> Outcome {
        let endpoint = match &self.bridge {
            Some(bridge) => bridge.addr().to_string(),
            None => self.config.direct_endpoint(),
        };

        if self.config.preflight {
            let probe = preflight::probe(&endpoint, self.config.nla, self.config.connect_timeout);
            tokio::pin!(probe);
            let probed = loop {
                tokio::select! {
                    result = &mut probe => break result,
                    command = self.commands.recv() => if self.idle_command(command) { return Outcome::closed() },
                }
            };
            match probed {
                Ok(negotiated) => {
                    self.probe_rtt = Some(negotiated.round_trip);
                    self.record("negotiated", format!("selected={:#x} round-trip={}ms", negotiated.selected, negotiated.round_trip.as_millis()));
                    if self.config.nla && !negotiated.nla() {
                        return Outcome::failed(Failure::new(FailureKind::NlaNotEnabled, format!("server selected protocol {:#x}", negotiated.selected)).with_code(negotiated.selected));
                    }
                }
                // 经通道时，探测失败的真正原因在子进程的标准错误里。
                Err(failure) => return Outcome::failed(self.tunnel_failure().await.unwrap_or(failure)),
            }
        }

        // 证书：系统信任链不认的，只有和用户确认过的指纹一致才放行；不一致就记下它，留给界面问用户。
        let presented: Arc<Mutex<Option<CertificateInfo>>> = Arc::default();
        let (slot, pinned) = (Arc::clone(&presented), self.config.pinned_certificate.clone());
        let certificate: CertificateCheck = Arc::new(move |der: &[u8]| {
            let info = CertificateInfo::from_der(der);
            let accepted = pinned.as_deref().is_some_and(|pinned| pinned.eq_ignore_ascii_case(&info.sha256));
            if !accepted {
                *lock(&slot) = Some(info);
            }
            accepted
        });
        let connection = self.engine.connect(EngineRequest {
            channels: self.config.channels.clone(),
            endpoint,
            credentials: self.config.credentials.clone(),
            width: self.config.width,
            height: self.config.height,
            scale_percent: self.config.scale_percent,
            nla: self.config.nla,
            connect_timeout: self.config.connect_timeout,
            certificate,
        });
        let mut outcome = self.drive(connection).await;
        *lock(&self.input) = None;

        if let (Some(failure), None) = (&mut outcome.failure, outcome.connected_for) {
            if let Some(info) = lock(&presented).take() {
                // 证书被本端拒了：TLS 到此为止，密码没有发出去。
                let kind = if self.config.pinned_certificate.is_some() { FailureKind::CertificateChanged } else { FailureKind::CertificateUnknown };
                *failure = Failure::new(kind, std::mem::take(&mut failure.detail));
                outcome.certificate = Some(info);
            } else if let Some(tunnel) = self.tunnel_failure().await {
                *failure = tunnel;
            }
        } else if outcome.failure.is_some() {
            if let (Some(failure), Some(tunnel)) = (outcome.failure.as_mut(), self.tunnel_failure().await) {
                // 连上之后通道断了：仍按断线处理（可重连），原因带上。
                failure.detail = format!("{}; tunnel: {}", failure.detail, tunnel.detail);
            }
        }
        outcome
    }

    /// 驱动一次连接，直到它结束。
    async fn drive(&mut self, mut connection: EngineConnection) -> Outcome {
        let mut flush = tokio::time::interval(self.config.frame_interval);
        flush.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        let mut second = tokio::time::interval(Duration::from_secs(1));
        second.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        second.reset();

        let far = || tokio::time::Instant::now() + Duration::from_secs(86400);
        let mut connected_at: Option<Instant> = None;
        let mut authentication = (false, false);
        let mut remote = (0u16, 0u16);
        let mut closing = false;
        let close_guard = tokio::time::sleep_until(far());
        tokio::pin!(close_guard);

        // 分辨率：等防抖的、已发出等结果的。
        let mut wanted: Option<(u16, u16, u32)> = None;
        let debounce = tokio::time::sleep_until(far());
        tokio::pin!(debounce);
        let mut in_flight: Option<((u16, u16), (u16, u16))> = None;
        let resize_deadline = tokio::time::sleep_until(far());
        tokio::pin!(resize_deadline);

        let (mut frames, mut updates) = (0u32, 0u32);
        let mut server_network: Option<(u32, Option<u32>)> = None;
        let mut traffic = self.bridge.as_ref().map(LoopbackBridge::traffic);

        let failure = loop {
            tokio::select! {
                event = connection.events.recv() => match event {
                    None => break Some(Failure::new(FailureKind::NetworkLost, "engine stopped")),
                    Some(EngineEvent::Ended(failure)) => break failure,
                    Some(EngineEvent::Connected { nla, kerberos }) => {
                        authentication = (nla && self.config.nla, kerberos);
                        if connected_at.is_none() {
                            connected_at = Some(Instant::now());
                            self.connections += 1;
                            *lock(&self.input) = Some(Arc::clone(&connection.input));
                        }
                        if remote == (0, 0) {
                            remote = (self.config.width, self.config.height);
                        }
                        self.record("connected", format!("size={}x{} nla={} kerberos={kerberos}", remote.0, remote.1, authentication.0));
                        self.set_state(SessionState::Connected { width: remote.0, height: remote.1, nla: authentication.0, kerberos });
                    }
                    Some(EngineEvent::DesktopSize { width, height }) => {
                        let changed = remote != (width, height);
                        remote = (width, height);
                        self.framebuffer.resize(width, height);
                        if in_flight.is_some_and(|(requested, _)| requested == remote) {
                            in_flight = None;
                            resize_deadline.as_mut().reset(far());
                            self.record("resize-done", format!("{width}x{height}"));
                        }
                        if changed && connected_at.is_some() {
                            (self.config.width, self.config.height) = remote;
                            self.set_state(SessionState::Connected { width, height, nla: authentication.0, kerberos: authentication.1 });
                        }
                    }
                    Some(EngineEvent::Region { framebuffer_width, framebuffer_height, rect, pixels }) => {
                        self.framebuffer.resize(framebuffer_width, framebuffer_height);
                        if self.framebuffer.blit(rect, &pixels) {
                            updates += 1;
                        }
                    }
                    Some(EngineEvent::Pointer(pointer)) => {
                        self.pointer = Some(pointer.clone());
                        self.observer.event(SessionEvent::Pointer(pointer));
                    }
                    Some(EngineEvent::LoginComplete) => self.record("login-complete", String::new()),
                    Some(EngineEvent::Network { rtt_ms, bandwidth_kbps }) => server_network = Some((rtt_ms, bandwidth_kbps.or(server_network.and_then(|(_, link)| link)))),
                    Some(EngineEvent::ResizeFallback) => {
                        // 引擎会自己断开、按新尺寸重连；多给它一次连接的时间。
                        self.record("resize-fallback", "engine reconnects with the new size".to_owned());
                        if in_flight.is_some() {
                            resize_deadline.as_mut().reset(tokio::time::Instant::now() + self.config.connect_timeout);
                        }
                    }
                    Some(EngineEvent::Notice(text)) => self.record("notice", text),
                },

                _ = flush.tick() => {
                    if !self.paused && self.framebuffer.is_dirty() && self.sink.ready() {
                        let (full, rects) = self.framebuffer.take_dirty();
                        if !rects.is_empty() {
                            self.sequence = self.sequence.wrapping_add(1);
                            self.sink.present(&Frame { sequence: self.sequence, full, rects: &rects, framebuffer: &self.framebuffer });
                            frames += 1;
                        }
                    }
                }

                _ = second.tick() => {
                    let now = self.bridge.as_ref().map(LoopbackBridge::traffic);
                    let rate = |pick: fn(&Traffic) -> u64| match (&traffic, &now) {
                        (Some(before), Some(after)) => Some((pick(after).saturating_sub(pick(before)) * 8 / 1000) as u32),
                        _ => None,
                    };
                    let status = Status {
                        fps: frames,
                        updates,
                        // 经通道时探测那一次的耗时里含 SSH 通道的建立，不是往返时间，不拿来充数。
                        rtt_ms: server_network.map(|(rtt, _)| rtt).or(self.probe_rtt.filter(|_| self.bridge.is_none()).map(|rtt| rtt.as_millis() as u32)),
                        rtt_live: server_network.is_some(),
                        link_kbps: server_network.and_then(|(_, link)| link),
                        received_kbps: rate(|traffic| traffic.received),
                        sent_kbps: rate(|traffic| traffic.sent),
                        width: remote.0,
                        height: remote.1,
                        reconnects: self.connections.saturating_sub(1),
                    };
                    (frames, updates, traffic) = (0, 0, now);
                    if connected_at.is_some() {
                        self.observer.event(SessionEvent::Status(status));
                    }
                }

                command = self.commands.recv() => match command {
                    None | Some(Command::Close) => {
                        if !closing {
                            closing = true;
                            connection.input.close();
                            // 引擎迟迟不收场也不等它。
                            close_guard.as_mut().reset(tokio::time::Instant::now() + Duration::from_secs(3));
                        }
                    }
                    Some(Command::Pause(paused)) => self.pause(paused),
                    Some(Command::Refresh) => {
                        self.framebuffer.invalidate();
                        if let Some(pointer) = self.pointer.clone() {
                            self.observer.event(SessionEvent::Pointer(pointer));
                        }
                    }
                    Some(Command::ReconnectNow) => {}
                    Some(Command::Snapshot(reply)) => {
                        let _ = reply.send(self.snapshot());
                    }
                    Some(Command::Resize { width, height, scale_percent }) => {
                        let (width, height) = normalize_size(width, height);
                        if connected_at.is_none() {
                            // 还在握手：记下来，握手完按远端实际给的尺寸再比。
                            (self.config.width, self.config.height, self.config.scale_percent) = (width, height, scale_percent);
                        }
                        let target = in_flight.map(|(requested, _)| requested).unwrap_or(remote);
                        if (width, height) == target && scale_percent == self.config.scale_percent {
                            wanted = None;
                            debounce.as_mut().reset(far());
                        } else {
                            wanted = Some((width, height, scale_percent));
                            debounce.as_mut().reset(tokio::time::Instant::now() + self.config.resize_debounce);
                        }
                    }
                },

                () = &mut debounce => {
                    debounce.as_mut().reset(far());
                    if let (Some((width, height, scale_percent)), Some(_)) = (wanted.take(), connected_at) {
                        // 连着发两次时，回滚的目标仍是最初那个确实生效的尺寸。
                        let previous = in_flight.map(|(_, previous)| previous).unwrap_or(remote);
                        if connection.input.resize(width, height, scale_percent) {
                            self.config.scale_percent = scale_percent;
                            self.record("resize-request", format!("{width}x{height}@{scale_percent}% from {}x{}", previous.0, previous.1));
                            in_flight = Some(((width, height), previous));
                            resize_deadline.as_mut().reset(tokio::time::Instant::now() + self.config.resize_timeout);
                        } else {
                            self.record("resize-rollback", format!("request {width}x{height} not sent; staying at {}x{}", previous.0, previous.1));
                            self.observer.event(SessionEvent::ResizeRolledBack { width: previous.0, height: previous.1 });
                        }
                    }
                }

                () = &mut resize_deadline => {
                    resize_deadline.as_mut().reset(far());
                    if let Some((requested, _)) = in_flight.take() {
                        // 远端没按时换好：以它现在的实际尺寸为准，界面按这个尺寸等比缩放。
                        self.record("resize-rollback", format!("no answer for {}x{} within {}ms; staying at {}x{}", requested.0, requested.1, self.config.resize_timeout.as_millis(), remote.0, remote.1));
                        self.observer.event(SessionEvent::ResizeRolledBack { width: remote.0, height: remote.1 });
                    }
                }

                () = &mut close_guard => break None,
            }
        };

        Outcome { failure: if closing { None } else { failure.or_else(|| Some(Failure::new(FailureKind::NetworkLost, "connection closed"))) }, connected_for: connected_at.map(|at| at.elapsed()), certificate: None }
    }
}
