//! 会话的生命周期，用一个按剧本出事件的假引擎来测：重连与退避、哪些失败不重试、暂停与恢复、
//! 界面跟不上时的限流、分辨率的防抖与回滚、证书确认、连接记录。不碰网络。

mod common;

use std::collections::VecDeque;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use common::{Events, Sink};
use farport_rdp_core::engine::{EngineConnection, EngineEvent, EngineInput, EngineRequest};
use farport_rdp_core::{Credentials, Failure, FailureKind, InputEvent, RdpEngine, Rect, Session, SessionConfig, SessionEvent, SessionState};
use tokio::sync::mpsc;

const STEP: Duration = Duration::from_secs(10);

/// 一次连接尝试的把手：测试经它往会话里送引擎事件，看会话发给引擎的输入。
struct Attempt {
    events: mpsc::Sender<EngineEvent>,
    request: EngineRequest,
    inputs: Arc<Mutex<Vec<InputEvent>>>,
    resizes: Arc<Mutex<Vec<(u16, u16, u32)>>>,
    closed: Arc<Mutex<bool>>,
}

impl Attempt {
    fn send(&self, event: EngineEvent) {
        self.events.blocking_send(event).expect("会话应还在读事件");
    }

    fn connect(&self, width: u16, height: u16) {
        self.send(EngineEvent::DesktopSize { width, height });
        self.send(EngineEvent::Connected { nla: true, kerberos: false });
    }

    fn paint(&self, rect: Rect, color: u32) {
        let pixels = vec![color; usize::from(rect.width) * usize::from(rect.height)];
        self.send(EngineEvent::Region { framebuffer_width: 640, framebuffer_height: 480, rect, pixels });
    }

    fn fail(&self, kind: FailureKind, detail: &str) {
        self.send(EngineEvent::Ended(Some(Failure::new(kind, detail))));
    }
}

struct FakeInput {
    inputs: Arc<Mutex<Vec<InputEvent>>>,
    resizes: Arc<Mutex<Vec<(u16, u16, u32)>>>,
    closed: Arc<Mutex<bool>>,
    events: mpsc::Sender<EngineEvent>,
    accept_resize: bool,
}

impl EngineInput for FakeInput {
    fn send(&self, event: InputEvent) -> bool {
        self.inputs.lock().unwrap().push(event);
        true
    }

    fn resize(&self, width: u16, height: u16, scale_percent: u32) -> bool {
        self.resizes.lock().unwrap().push((width, height, scale_percent));
        self.accept_resize
    }

    fn close(&self) {
        *self.closed.lock().unwrap() = true;
        let _ = self.events.try_send(EngineEvent::Ended(None));
    }
}

/// 假引擎：每次 connect 把这次尝试的把手放进队列，测试取出来按剧本驱动。
#[derive(Clone, Default)]
struct FakeEngine {
    attempts: Arc<Mutex<VecDeque<Attempt>>>,
    started: Arc<Mutex<Vec<Instant>>>,
    reject_resize: bool,
}

impl RdpEngine for FakeEngine {
    fn connect(&self, request: EngineRequest) -> EngineConnection {
        let (events, receiver) = mpsc::channel(64);
        let (inputs, resizes, closed) = (Arc::default(), Arc::default(), Arc::default());
        let input = FakeInput { inputs: Arc::clone(&inputs), resizes: Arc::clone(&resizes), closed: Arc::clone(&closed), events: events.clone(), accept_resize: !self.reject_resize };
        self.started.lock().unwrap().push(Instant::now());
        self.attempts.lock().unwrap().push_back(Attempt { events, request, inputs, resizes, closed });
        EngineConnection { events: receiver, input: Arc::new(input) }
    }
}

impl FakeEngine {
    fn next(&self) -> Attempt {
        let deadline = Instant::now() + STEP;
        loop {
            if let Some(attempt) = self.attempts.lock().unwrap().pop_front() {
                return attempt;
            }
            assert!(Instant::now() < deadline, "会话没有发起下一次连接");
            std::thread::sleep(Duration::from_millis(2));
        }
    }

    fn attempts_started(&self) -> usize {
        self.started.lock().unwrap().len()
    }
}

fn config() -> SessionConfig {
    let mut config = SessionConfig::new("desk.example", 3389, Credentials { username: "alice".into(), password: "s3cret-Pa55".into(), domain: Some("CORP".into()) });
    config.preflight = false;
    config.width = 640;
    config.height = 480;
    config.frame_interval = Duration::from_millis(5);
    config.reconnect_delays = vec![Duration::from_millis(40), Duration::from_millis(80), Duration::from_millis(160)];
    config.resize_debounce = Duration::from_millis(60);
    config.resize_timeout = Duration::from_millis(300);
    config
}

fn start(engine: &FakeEngine, config: SessionConfig) -> (Session, Events, Sink) {
    let (events, sink) = (Events::default(), Sink::default());
    let session = Session::start(Arc::new(engine.clone()), config, Box::new(sink.clone()), Box::new(events.clone()));
    (session, events, sink)
}

fn phases(session: &Session) -> Vec<&'static str> {
    session.lifecycle().iter().map(|entry| entry.phase).collect()
}

/// 等一条引擎通知进连接记录。
fn events_processed(session: &Session, notice: &str) {
    let deadline = Instant::now() + STEP;
    while !session.lifecycle().iter().any(|entry| entry.phase == "notice" && entry.detail == notice) {
        assert!(Instant::now() < deadline, "会话没有处理到通知 {notice}");
        std::thread::sleep(Duration::from_millis(2));
    }
}

#[test]
fn a_session_connects_shows_frames_and_closes_cleanly() {
    let engine = FakeEngine::default();
    let (session, events, sink) = start(&engine, config());
    assert!(!session.input(InputEvent::Key { code: 0x1e, extended: false, pressed: true }), "没连上时输入送不出去");
    assert_eq!(session.snapshot(), None, "还没有画面时没有截图");

    let attempt = engine.next();
    assert_eq!(attempt.request.endpoint, "desk.example:3389");
    assert_eq!((attempt.request.width, attempt.request.height, attempt.request.nla), (640, 480, true));
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { width: 640, height: 480, nla: true, .. }));

    // 第一帧是整帧。
    attempt.paint(Rect { x: 0, y: 0, width: 640, height: 480 }, 0x0010_2030);
    sink.wait("首帧", STEP, |screen| screen.is(639, 479, 0x0010_2030));
    assert!(sink.frames()[0].full);

    // 之后的小更新只带脏矩形，像素落在对的位置。
    attempt.paint(Rect { x: 100, y: 50, width: 20, height: 10 }, 0x00ff_8000);
    sink.wait("局部更新", STEP, |screen| screen.is(119, 59, 0x00ff_8000));
    let last = sink.frames().last().cloned().unwrap();
    assert!(!last.full);
    assert_eq!(last.rects, vec![Rect { x: 100, y: 50, width: 20, height: 10 }]);
    assert_eq!(last.packet_len, 16 + 8 + 20 * 10 * 4);
    assert!(sink.screen.lock().unwrap().is(120, 59, 0x0010_2030), "脏矩形之外不动");

    // 截图拿到的是会话帧缓冲里的整幅画面，与界面上看到的一致。
    let snapshot = session.snapshot().expect("有画面时能截图");
    assert_eq!((snapshot.width, snapshot.height, snapshot.pixels.len()), (640, 480, 640 * 480));
    assert_eq!(snapshot.pixels[50 * 640 + 100] & 0x00ff_ffff, 0x00ff_8000);
    assert_eq!(snapshot.pixels[0] & 0x00ff_ffff, 0x0010_2030);
    assert_eq!(&snapshot.rgba()[(50 * 640 + 100) * 4..][..4], &[0xff, 0x80, 0x00, 0xff]);

    // 输入到达引擎。
    assert!(session.input(InputEvent::Key { code: 0x1e, extended: false, pressed: true }));
    assert!(session.input(InputEvent::MouseMove { x: 10, y: 20 }));
    assert_eq!(attempt.inputs.lock().unwrap().len(), 2);

    session.close();
    assert_eq!(session.state(), SessionState::Closed);
    assert!(*attempt.closed.lock().unwrap(), "关闭时应通知引擎");
    assert!(!session.input(InputEvent::MouseMove { x: 1, y: 1 }), "关闭后输入送不出去");
    assert_eq!(phases(&session), vec!["start", "connect", "connected", "closed"]);
    assert_eq!(events.states().last(), Some(&SessionState::Closed));
}

#[test]
fn a_dropped_connection_is_retried_with_growing_delays_until_they_run_out() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let first = engine.next();
    first.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    first.fail(FailureKind::NetworkLost, "connection reset");

    // 三次重连都连不上。
    for retry in 1..=3 {
        let attempt = engine.next();
        attempt.fail(FailureKind::Unreachable, "[TCP connect] refused");
        let _ = retry;
    }
    let end = events.wait_state("重试用完", STEP, SessionState::is_terminal);
    let SessionState::Failed { failure, .. } = end else { panic!("应以失败结束：{end:?}") };
    assert_eq!(failure.kind, FailureKind::Unreachable);

    // 重连前的等待时间按配置递增，状态里报了第几次、等多久。
    let waits: Vec<(u32, u32, u64)> = events.states().iter().filter_map(|state| if let SessionState::Reconnecting { retry, limit, delay_ms, .. } = state { Some((*retry, *limit, *delay_ms)) } else { None }).collect();
    assert_eq!(waits, vec![(1, 3, 40), (2, 3, 80), (3, 3, 160)]);
    let json = events.states().iter().find(|state| matches!(state, SessionState::Reconnecting { .. })).unwrap().to_json("desk.example:3389");
    assert_eq!((json["state"].as_str(), json["retry"].as_u64(), json["limit"].as_u64(), json["delayMs"].as_u64()), (Some("reconnecting"), Some(1), Some(3), Some(40)), "{json}");
    let started = engine.started.lock().unwrap().clone();
    assert_eq!(started.len(), 4, "首次连接加三次重连");
    let gaps: Vec<Duration> = started.windows(2).map(|pair| pair[1] - pair[0]).collect();
    assert!(gaps[0] >= Duration::from_millis(40) && gaps[1] >= Duration::from_millis(80) && gaps[2] >= Duration::from_millis(160), "{gaps:?}");

    let connecting: Vec<u32> = events.states().iter().filter_map(|state| if let SessionState::Connecting { attempt } = state { Some(*attempt) } else { None }).collect();
    assert_eq!(connecting, vec![1, 2, 3, 4]);
    assert_eq!(phases(&session).iter().filter(|phase| **phase == "retry-wait").count(), 3);
    session.close();
}

#[test]
fn reconnecting_succeeds_and_the_first_frame_afterwards_is_full() {
    let engine = FakeEngine::default();
    let (session, events, sink) = start(&engine, config());
    let first = engine.next();
    first.connect(640, 480);
    first.paint(Rect { x: 0, y: 0, width: 640, height: 480 }, 0x0000_00ff);
    sink.wait("首帧", STEP, |screen| screen.is(0, 0, 0x0000_00ff));
    first.fail(FailureKind::NetworkLost, "eof");

    let second = engine.next();
    assert_eq!(second.request.credentials.password, "s3cret-Pa55", "断线重连沿用内存里的凭据");
    let before = sink.frames().len();
    second.connect(800, 600);
    events.wait("重新连上", STEP, |all| all.iter().filter(|event| matches!(event, SessionEvent::State(SessionState::Connected { .. }))).count() == 2);
    second.send(EngineEvent::Region { framebuffer_width: 800, framebuffer_height: 600, rect: Rect { x: 0, y: 0, width: 8, height: 8 }, pixels: vec![0x00ff_ffff; 64] });
    sink.wait("重连后的画面", STEP, |screen| screen.is(7, 7, 0x00ff_ffff));
    let frame = sink.frames()[before].clone();
    assert!(frame.full, "尺寸变了，先发整帧");
    assert_eq!(frame.rects, vec![Rect { x: 0, y: 0, width: 800, height: 600 }]);
    // 状态栏的统计里带上“重连过几次”。
    events.wait("统计里的重连次数", STEP, |all| all.iter().any(|event| matches!(event, SessionEvent::Status(status) if status.reconnects == 1 && status.width == 800)));
    session.close();
}

#[test]
fn view_only_drops_input_but_still_lets_held_keys_go() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    assert!(session.input(InputEvent::Key { code: 0x1d, extended: false, pressed: true }));

    // 打开只读：先让远端松开所有键，之后键盘、鼠标、滚轮都不发。
    session.set_view_only(true);
    assert!(session.view_only());
    assert!(!session.input(InputEvent::Key { code: 0x1e, extended: false, pressed: true }));
    assert!(!session.input(InputEvent::MouseMove { x: 5, y: 5 }));
    assert!(!session.input(InputEvent::Wheel { horizontal: false, delta: 120 }));
    assert!(!session.input(InputEvent::Unicode { character: '中', pressed: true }));
    assert!(session.input(InputEvent::ReleaseAll), "失焦时松开按键仍要送达");
    assert_eq!(*attempt.inputs.lock().unwrap(), vec![InputEvent::Key { code: 0x1d, extended: false, pressed: true }, InputEvent::ReleaseAll, InputEvent::ReleaseAll]);

    // 关掉只读：恢复正常。
    session.set_view_only(false);
    assert!(session.input(InputEvent::MouseMove { x: 6, y: 6 }));
    let log = phases(&session);
    assert!(log.contains(&"view-only") && log.contains(&"interactive"), "{log:?}");
    session.close();
}

#[test]
fn authentication_failures_stop_at_once_even_while_reconnecting() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let first = engine.next();
    first.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    first.fail(FailureKind::NetworkLost, "eof");
    // 重连时服务器说密码不对（比如密码刚被改了）：立刻停，不带着同一个密码再试。
    let second = engine.next();
    second.send(EngineEvent::Ended(Some(Failure::new(FailureKind::Credentials, "logon failure").with_code(0xC000_006D))));
    let end = events.wait_state("停下", STEP, SessionState::is_terminal);
    assert!(matches!(&end, SessionState::Failed { failure, .. } if failure.kind == FailureKind::Credentials && failure.code == Some(0xC000_006D)), "{end:?}");
    std::thread::sleep(Duration::from_millis(250));
    assert_eq!(engine.attempts_started(), 2, "认证失败后不应再有连接尝试");
    session.close();
}

#[test]
fn a_first_attempt_that_fails_is_not_retried() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    engine.next().fail(FailureKind::Unreachable, "[TCP connect] timed out");
    let end = events.wait_state("失败", STEP, SessionState::is_terminal);
    assert!(matches!(end, SessionState::Failed { ref failure, .. } if failure.kind == FailureKind::Unreachable));
    std::thread::sleep(Duration::from_millis(150));
    assert_eq!(engine.attempts_started(), 1);
    assert_eq!(phases(&session), vec!["start", "connect", "ended", "failed"]);
}

#[test]
fn closing_while_waiting_to_reconnect_ends_quickly_and_reconnect_now_skips_the_wait() {
    let engine = FakeEngine::default();
    let mut slow = config();
    slow.reconnect_delays = vec![Duration::from_secs(30)];
    let (session, events, _sink) = start(&engine, slow.clone());
    let first = engine.next();
    first.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    first.fail(FailureKind::NetworkLost, "eof");
    events.wait_state("等重连", STEP, |state| matches!(state, SessionState::Reconnecting { retry: 1, delay_ms: 30000, .. }));
    let started = Instant::now();
    session.close();
    assert!(started.elapsed() < Duration::from_secs(2), "关闭不应等满重连间隔");
    assert_eq!(session.state(), SessionState::Closed);
    assert_eq!(engine.attempts_started(), 1);

    // 同样的等待里，“立即重连”直接开始下一次尝试。
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, slow);
    let first = engine.next();
    first.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    first.fail(FailureKind::NetworkLost, "eof");
    events.wait_state("等重连", STEP, |state| matches!(state, SessionState::Reconnecting { .. }));
    session.reconnect_now();
    engine.next().connect(640, 480);
    events.wait("重新连上", STEP, |all| all.iter().filter(|event| matches!(event, SessionEvent::State(SessionState::Connected { .. }))).count() == 2);
    assert!(phases(&session).contains(&"retry-now"));
    session.close();
}

#[test]
fn a_paused_session_keeps_receiving_but_presents_nothing_until_resumed() {
    let engine = FakeEngine::default();
    let (session, events, sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    attempt.paint(Rect { x: 0, y: 0, width: 640, height: 480 }, 0x0011_1111);
    sink.wait("首帧", STEP, |screen| screen.is(5, 5, 0x0011_1111));
    let shown = sink.frames().len();

    session.set_paused(true);
    events.wait("暂停生效", STEP, |_| session.lifecycle().iter().any(|entry| entry.phase == "paused"));
    // 后台期间来了两块更新：引擎照常被读（不会堵住会话），但界面一帧都收不到。
    attempt.paint(Rect { x: 10, y: 10, width: 4, height: 4 }, 0x0022_2222);
    attempt.paint(Rect { x: 300, y: 300, width: 4, height: 4 }, 0x0033_3333);
    attempt.send(EngineEvent::LoginComplete);
    events.wait("后台期间引擎事件仍被处理", STEP, |_| session.lifecycle().iter().any(|entry| entry.phase == "login-complete"));
    std::thread::sleep(Duration::from_millis(60));
    assert_eq!(sink.frames().len(), shown, "暂停时不出帧");

    session.set_paused(false);
    sink.wait("恢复后的整帧", STEP, |screen| screen.frames.len() > shown);
    let frame = sink.frames()[shown].clone();
    assert!(frame.full, "回到前台先发一次整帧");
    let screen = sink.screen.lock().unwrap();
    assert!(screen.is(10, 10, 0x0022_2222) && screen.is(300, 300, 0x0033_3333) && screen.is(5, 5, 0x0011_1111), "后台期间的更新都在");
    drop(screen);
    session.close();
}

#[test]
fn when_the_sink_is_not_ready_updates_accumulate_into_one_frame() {
    let engine = FakeEngine::default();
    let (session, _events, sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    // 等到整屏那块真的上了屏再往下走。只等“有帧”不够：连上时帧缓冲按新尺寸整块标脏，
    // 节拍恰好落在 DesktopSize 与这次绘制之间时，先出去的是一张全黑整帧，这块整屏的脏区域
    // 会并进后面那一帧，后面断言的“只有 50 个小更新的包围盒”就成了整屏（Windows 上计时器粒度粗，常见）。
    attempt.paint(Rect { x: 0, y: 0, width: 640, height: 480 }, 0x0040_4040);
    sink.wait("首帧", STEP, |screen| screen.is(639, 479, 0x0040_4040) && screen.is(0, 0, 0x0040_4040));
    let shown = sink.frames().len();

    // 界面还没回执上一帧：这段时间来的 50 个小更新不逐个发。
    sink.blocked.store(true, Ordering::Relaxed);
    for index in 0..50u16 {
        attempt.paint(Rect { x: 64 + (index % 10) * 8, y: 64 + (index / 10) * 8, width: 8, height: 8 }, 0x0000_ff00);
    }
    // 会话按顺序处理引擎事件：这条通知进了连接记录，前面 50 块就都已贴进帧缓冲。不靠睡多久来猜。
    attempt.send(EngineEvent::Notice("marker".into()));
    events_processed(&session, "marker");
    std::thread::sleep(Duration::from_millis(20));
    assert_eq!(sink.frames().len(), shown, "界面没回执时不出帧");
    sink.blocked.store(false, Ordering::Relaxed);
    sink.wait("积累的更新", STEP, |screen| screen.frames.len() > shown);
    std::thread::sleep(Duration::from_millis(40));
    let frames = sink.frames();
    assert_eq!(frames.len(), shown + 1, "50 个更新合成一帧");
    assert_eq!(frames[shown].rects, vec![Rect { x: 64, y: 64, width: 80, height: 40 }]);
    session.close();
}

#[test]
fn resize_requests_are_debounced_and_complete_when_the_remote_reports_the_new_size() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));

    // 拖窗口：一串尺寸，只有停下来之后的最后一个发给远端。奇数宽被规整成偶数。
    for width in [700u16, 760, 820, 901] {
        session.resize(width, 600, 100);
        std::thread::sleep(Duration::from_millis(10));
    }
    events.wait("发出改尺寸", STEP, |_| !attempt.resizes.lock().unwrap().is_empty());
    std::thread::sleep(Duration::from_millis(100));
    assert_eq!(*attempt.resizes.lock().unwrap(), vec![(900, 600, 100)]);

    attempt.send(EngineEvent::DesktopSize { width: 900, height: 600 });
    events.wait_state("新尺寸生效", STEP, |state| matches!(state, SessionState::Connected { width: 900, height: 600, .. }));
    std::thread::sleep(Duration::from_millis(400));
    assert!(!events.all().iter().any(|event| matches!(event, SessionEvent::ResizeRolledBack { .. })), "按时换好了，不该回滚");
    assert!(phases(&session).ends_with(&["resize-request", "resize-done"]), "{:?}", phases(&session));

    // 和远端当前尺寸一样的请求不发。
    session.resize(900, 600, 100);
    std::thread::sleep(Duration::from_millis(150));
    assert_eq!(attempt.resizes.lock().unwrap().len(), 1);
    session.close();
}

#[test]
fn a_resize_the_remote_never_applies_is_rolled_back_to_the_real_size() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));

    session.resize(1000, 700, 100);
    events.wait("回滚", STEP, |all| all.iter().any(|event| matches!(event, SessionEvent::ResizeRolledBack { width: 640, height: 480 })));
    assert_eq!(*attempt.resizes.lock().unwrap(), vec![(1000, 700, 100)]);
    let log = session.lifecycle();
    let rollback = log.iter().find(|entry| entry.phase == "resize-rollback").expect("回滚要进连接记录");
    assert!(rollback.detail.contains("1000x700") && rollback.detail.contains("640x480"), "{}", rollback.detail);
    assert!(matches!(session.state(), SessionState::Connected { width: 640, height: 480, .. }), "连接不受影响");

    // 引擎连请求都没收下（队列满）：同样回滚并报告。
    let engine = FakeEngine { reject_resize: true, ..Default::default() };
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    session.resize(1000, 700, 100);
    events.wait("回滚", STEP, |all| all.iter().any(|event| matches!(event, SessionEvent::ResizeRolledBack { width: 640, height: 480 })));
    session.close();
}

#[test]
fn an_unknown_certificate_stops_the_attempt_and_is_handed_to_the_shell() {
    let engine = FakeEngine::default();
    let der = b"pretend this is a certificate".to_vec();
    let sha256 = farport_rdp_core::cert::fingerprint(&der);

    // 没有记录：引擎问到时拒绝，失败报成“证书需要确认”，带上证书摘要。
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    assert!(!(attempt.request.certificate)(&der));
    attempt.fail(FailureKind::Protocol, "[TLS upgrade] custom error");
    let end = events.wait_state("失败", STEP, SessionState::is_terminal);
    let SessionState::Failed { failure, certificate } = end else { panic!() };
    assert_eq!(failure.kind, FailureKind::CertificateUnknown);
    assert_eq!(certificate.expect("要带上出示的证书").sha256, sha256);
    assert_eq!(engine.attempts_started(), 1, "证书问题不重试");
    drop(session);

    // 用户确认后带着指纹再连：放行。
    let mut pinned = config();
    pinned.pinned_certificate = Some(sha256.to_uppercase());
    let (session, events, _sink) = start(&engine, pinned.clone());
    let attempt = engine.next();
    assert!((attempt.request.certificate)(&der), "和确认过的指纹一致应放行（不分大小写）");
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    session.close();

    // 服务器换了证书：报“证书变了”，带新证书。
    let (session, events, _sink) = start(&engine, pinned);
    let attempt = engine.next();
    assert!(!(attempt.request.certificate)(b"a different certificate"));
    attempt.fail(FailureKind::Protocol, "[TLS upgrade] custom error");
    let end = events.wait_state("失败", STEP, SessionState::is_terminal);
    let SessionState::Failed { failure, certificate } = end else { panic!() };
    assert_eq!(failure.kind, FailureKind::CertificateChanged);
    assert_eq!(certificate.unwrap().sha256, farport_rdp_core::cert::fingerprint(b"a different certificate"));
    drop(session);
}

#[test]
fn the_password_never_appears_in_the_lifecycle_log_or_debug_output() {
    let engine = FakeEngine::default();
    let (session, events, _sink) = start(&engine, config());
    let attempt = engine.next();
    attempt.connect(640, 480);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    attempt.fail(FailureKind::NetworkLost, "eof");
    engine.next().fail(FailureKind::Credentials, "logon failure");
    events.wait_state("结束", STEP, SessionState::is_terminal);
    let log = format!("{:?}", session.lifecycle());
    assert!(!log.contains("s3cret-Pa55"), "{log}");
    assert!(!format!("{:?}", config()).contains("s3cret-Pa55"));
    assert!(!format!("{:?}", events.all()).contains("s3cret-Pa55"));
}
