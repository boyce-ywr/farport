//! 会话加 IronRDP 引擎，连进程内靶机（IronRDP 自带的服务端，开 NLA，不是 Windows）。
//!
//! 能证明的：直连与经回环桥两条路上，TLS、NLA、画面、键盘鼠标都通；错密码、没见过的证书、
//! 证书变了、对端没开 NLA、端口不通、通道建不起来各自归到不同的失败；断线后重连回来；结束后端口关闭。
//! 证明不了的：与 Windows 的互通、EGFX、动态分辨率（靶机不处理）——这些在实机上验证。

mod common;

use std::sync::Arc;
use std::time::Duration;

use common::{Events, Sink};
use farport_rdp_core::target::{self, DOMAIN, HEIGHT, InputSeen, PASSWORD, Security, USER, WIDTH, solid};
use farport_rdp_core::{Credentials, FailureKind, InputEvent, IronRdpEngine, MouseButton, Route, Session, SessionConfig, SessionEvent, SessionState};

const STEP: Duration = Duration::from_secs(30);

fn config(port: u16, password: &str) -> SessionConfig {
    let mut config = SessionConfig::new("127.0.0.1", port, Credentials { username: USER.into(), password: password.into(), domain: Some(DOMAIN.into()) });
    (config.width, config.height) = (WIDTH, HEIGHT);
    config.reconnect_delays = vec![Duration::from_millis(200), Duration::from_millis(400), Duration::from_millis(800), Duration::from_millis(1600)];
    config
}

fn start(config: SessionConfig) -> (Session, Events, Sink) {
    let (events, sink) = (Events::default(), Sink::default());
    let session = Session::start(Arc::new(IronRdpEngine), config, Box::new(sink.clone()), Box::new(events.clone()));
    (session, events, sink)
}

fn failed(events: &Events) -> (farport_rdp_core::Failure, Option<farport_rdp_core::CertificateInfo>) {
    match events.wait_state("失败", STEP, SessionState::is_terminal) {
        SessionState::Failed { failure, certificate } => (failure, certificate),
        other => panic!("应以失败结束：{other:?}"),
    }
}

/// 第一次连接拿到证书指纹（没有记录时会话会停下来等确认），返回指纹。
fn learn_certificate(port: u16) -> String {
    let (session, events, _sink) = start(config(port, PASSWORD));
    let (failure, certificate) = failed(&events);
    assert_eq!(failure.kind, FailureKind::CertificateUnknown, "{failure:?}");
    drop(session);
    certificate.expect("要带上出示的证书").sha256
}

/// 连上以后的通用检查：远端画一块，本地在对的位置看到；键盘、鼠标送达。
fn exercise(session: &Session, sink: &Sink, running: &target::Running) {
    running.display.send(solid(64, 128, 200, 100, [0x10, 0x80, 0xf0, 0xff])).unwrap();
    sink.wait("远端画的橙色块", STEP, |screen| screen.is(64, 128, 0x00f0_8010) && screen.is(263, 227, 0x00f0_8010));
    assert!(sink.frames()[0].full, "第一帧是整帧");
    {
        let screen = sink.screen.lock().unwrap();
        assert_eq!((screen.width, screen.height), (WIDTH, HEIGHT));
        assert!(screen.is(400, 400, 0), "没画到的地方保持初值");
    }

    // 再画一小块：这一帧只带脏区域。
    let before = sink.frames().len();
    running.display.send(solid(500, 600, 64, 32, [0xff, 0x00, 0x00, 0xff])).unwrap();
    sink.wait("远端画的蓝色块", STEP, |screen| screen.is(500, 600, 0x0000_00ff) && screen.is(563, 631, 0x0000_00ff));
    let later: Vec<_> = sink.frames()[before..].to_vec();
    assert!(later.iter().all(|frame| !frame.full), "之后的更新不该是整帧：{later:?}");
    let pixels: u64 = later.iter().flat_map(|frame| frame.rects.iter()).map(|rect| rect.area()).sum();
    assert!(pixels * 20 < u64::from(WIDTH) * u64::from(HEIGHT), "只传脏区域：{pixels} 像素");
    assert!(sink.screen.lock().unwrap().is(64, 128, 0x00f0_8010), "先前画的还在");

    // 键盘只发扫描码：0x1E 是 A 键的位置。
    assert!(session.input(InputEvent::Key { code: 0x1e, extended: false, pressed: true }));
    assert!(session.input(InputEvent::Key { code: 0x1e, extended: false, pressed: false }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1e, extended: false }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyReleased { .. })), Some(InputSeen::KeyReleased { code: 0x1e, extended: false }));
    // 按住不放的自动重复：远端只看到又一次按下，中间没有松开。
    assert!(session.input(InputEvent::Key { code: 0x38, extended: false, pressed: true }));
    assert!(session.input(InputEvent::Key { code: 0x38, extended: false, pressed: true }));
    assert!(session.input(InputEvent::Key { code: 0x38, extended: false, pressed: false }));
    let mut alt = Vec::new();
    while alt.len() < 3 {
        alt.push(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. } | InputSeen::KeyReleased { .. })).expect("Alt 的按下与松开"));
    }
    assert_eq!(alt, vec![InputSeen::KeyPressed { code: 0x38, extended: false }, InputSeen::KeyPressed { code: 0x38, extended: false }, InputSeen::KeyReleased { code: 0x38, extended: false }]);
    // 带 E0 前缀的键（右 Ctrl）。
    assert!(session.input(InputEvent::Key { code: 0x1d, extended: true, pressed: true }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1d, extended: true }));
    // 失焦时松开所有按着的键。
    assert!(session.input(InputEvent::ReleaseAll));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyReleased { .. })), Some(InputSeen::KeyReleased { code: 0x1d, extended: true }));

    // 鼠标：移动、左键、滚轮。
    assert!(session.input(InputEvent::MouseMove { x: 321, y: 123 }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::MouseMove { .. })), Some(InputSeen::MouseMove { x: 321, y: 123 }));
    assert!(session.input(InputEvent::MouseButton { button: MouseButton::Left, pressed: true }));
    assert!(session.input(InputEvent::MouseButton { button: MouseButton::Left, pressed: false }));
    assert_eq!(
        running.next_input(STEP, |seen| matches!(seen, InputSeen::MouseButton { .. })),
        Some(InputSeen::MouseButton { x: 321, y: 123, button: "Left".into(), pressed: true })
    );
    assert!(session.input(InputEvent::Wheel { horizontal: false, delta: -120 }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::VerticalScroll { .. })), Some(InputSeen::VerticalScroll { value: -120 }));
}

#[test]
fn direct_connection_with_nla_shows_the_desktop_and_carries_input() {
    let running = target::serve(Security::Nla, 0);
    let mut config = config(running.port, PASSWORD);
    config.pinned_certificate = Some(learn_certificate(running.port));
    assert_eq!(config.pinned_certificate.as_deref(), Some(farport_rdp_core::cert::fingerprint(&running.certificate_der).as_str()), "会话报的指纹就是服务器那张证书的");

    let (session, events, sink) = start(config);
    let state = events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    assert_eq!(state, SessionState::Connected { width: WIDTH, height: HEIGHT, nla: true, kerberos: false });
    exercise(&session, &sink, &running);

    // 状态栏的统计每秒来一次；直连时没有桥上的流量数字，往返时间来自连接前的探测。
    events.wait("统计", STEP, |all| all.iter().any(|event| matches!(event, SessionEvent::Status(_))));
    let status = events.all().into_iter().find_map(|event| if let SessionEvent::Status(status) = event { Some(status) } else { None }).unwrap();
    assert_eq!((status.width, status.height), (WIDTH, HEIGHT));
    assert!(status.rtt_ms.is_some());
    assert_eq!((status.received_kbps, status.sent_kbps), (None, None));

    session.close();
    assert_eq!(session.state(), SessionState::Closed);
    let phases: Vec<_> = session.lifecycle().iter().map(|entry| entry.phase).collect();
    assert_eq!(phases.first(), Some(&"start"));
    assert!(phases.contains(&"negotiated") && phases.contains(&"connected"), "{phases:?}");
    assert_eq!(phases.last(), Some(&"closed"));
}

#[test]
fn the_same_session_works_through_the_loopback_bridge_and_the_port_is_closed_afterwards() {
    let running = target::serve(Security::Nla, 0);
    let fingerprint = learn_certificate(running.port);
    // 会话认的目标是 desk.example；实际字节走“通道子进程”到靶机。
    let mut config = config(3389, PASSWORD);
    config.address = "desk.example".into();
    config.route = Route::Tunnel(common::relay_to(running.port));
    config.pinned_certificate = Some(fingerprint);

    let (session, events, sink) = start(config);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    exercise(&session, &sink, &running);

    // 经桥时有实测流量。
    events.wait("流量统计", STEP, |all| all.iter().any(|event| matches!(event, SessionEvent::Status(status) if status.received_kbps.is_some_and(|rate| rate > 0))));

    let bridge = session.lifecycle().iter().find(|entry| entry.phase == "bridge-open").expect("连接记录里有桥的地址").detail.clone();
    assert!(bridge.starts_with("127.0.0.1:"), "{bridge}");
    let addr: std::net::SocketAddr = bridge.parse().unwrap();
    assert!(std::net::TcpStream::connect_timeout(&addr, Duration::from_secs(2)).is_ok(), "会话期间桥在监听");

    session.close();
    assert!(std::net::TcpStream::connect_timeout(&addr, Duration::from_secs(2)).is_err(), "会话结束后回环端口应已关闭");
    let log = session.lifecycle();
    let closed = log.iter().find(|entry| entry.phase == "bridge-closed").expect("关桥要进连接记录");
    // 探测一条、正式连接一条。
    assert!(closed.detail.contains("tunnels=2"), "{}", closed.detail);
}

#[test]
fn a_wrong_password_is_a_credentials_failure_and_is_not_retried() {
    let running = target::serve(Security::Nla, 0);
    let mut config = config(running.port, "wrong-Pa55word");
    config.pinned_certificate = Some(learn_certificate(running.port));
    let (session, events, _sink) = start(config);
    let (failure, certificate) = failed(&events);
    assert_eq!(failure.kind, FailureKind::Credentials, "{failure:?}");
    assert!(failure.asks_for_credentials() && !failure.retryable());
    assert_eq!(certificate, None);
    assert_eq!(failure.message("127.0.0.1:3389"), "用户名或密码不正确。域账户请确认域填对了。");
    let text = format!("{failure:?} {:?}", session.lifecycle());
    assert!(!text.contains("wrong-Pa55word"), "密码不能出现在错误详情或连接记录里：{text}");
    assert_eq!(session.lifecycle().iter().filter(|entry| entry.phase == "connect").count(), 1);
}

#[test]
fn a_changed_certificate_is_reported_before_any_credentials_are_sent() {
    let running = target::serve(Security::Nla, 0);
    let real = learn_certificate(running.port);
    let mut config = config(running.port, PASSWORD);
    config.pinned_certificate = Some("00".repeat(32));
    let (_session, events, _sink) = start(config);
    let (failure, certificate) = failed(&events);
    assert_eq!(failure.kind, FailureKind::CertificateChanged, "{failure:?}");
    let certificate = certificate.unwrap();
    assert_eq!(certificate.sha256, real);
    assert!(certificate.subject.contains("rcgen") || !certificate.subject.is_empty(), "{certificate:?}");
    assert!(certificate.not_after > certificate.not_before);
}

#[test]
fn a_target_without_nla_is_reported_and_connects_once_the_user_agrees() {
    let running = target::serve(Security::TlsOnly, 0);
    let (session, events, _sink) = start(config(running.port, PASSWORD));
    let (failure, _) = failed(&events);
    assert_eq!(failure.kind, FailureKind::NlaNotEnabled, "{failure:?}");
    assert_eq!(session.lifecycle().iter().filter(|entry| entry.phase == "connect").count(), 1);
    drop(session);

    // 用户同意不做 NLA 后：先确认证书，再连上。
    let mut without = config(running.port, PASSWORD);
    without.nla = false;
    let (session, events, _sink) = start(without.clone());
    let (failure, certificate) = failed(&events);
    assert_eq!(failure.kind, FailureKind::CertificateUnknown, "{failure:?}");
    drop(session);
    without.pinned_certificate = Some(certificate.unwrap().sha256);
    let (session, events, _sink) = start(without);
    let state = events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    assert!(matches!(state, SessionState::Connected { nla: false, .. }), "{state:?}");
    session.close();
}

#[test]
fn a_closed_port_is_unreachable_and_a_dead_tunnel_is_a_tunnel_failure() {
    let port = common::closed_port();
    let (_session, events, _sink) = start(config(port, PASSWORD));
    let (failure, _) = failed(&events);
    assert_eq!(failure.kind, FailureKind::Unreachable, "{failure:?}");
    assert!(failure.message(&format!("127.0.0.1:{port}")).starts_with(&format!("连不上 127.0.0.1:{port}。")));

    let mut tunnelled = config(3389, PASSWORD);
    tunnelled.address = "desk.example".into();
    tunnelled.route = Route::Tunnel(common::relay_to(port));
    let (session, events, _sink) = start(tunnelled);
    let (failure, _) = failed(&events);
    assert_eq!(failure.kind, FailureKind::Tunnel, "{failure:?}");
    assert!(failure.detail.contains("connect failed"), "通道子进程的报错应带出来：{}", failure.detail);
    assert!(session.lifecycle().iter().any(|entry| entry.phase == "bridge-closed"), "失败时也要关桥");
}

#[test]
fn something_that_is_not_rdp_is_recognised() {
    // 一个回 SSH 横幅的端口。
    let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    std::thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            use std::io::Write as _;
            let mut stream = stream;
            let _ = stream.write_all(b"SSH-2.0-OpenSSH_9.6\r\n");
            std::thread::sleep(Duration::from_millis(200));
        }
    });
    let (_session, events, _sink) = start(config(port, PASSWORD));
    let (failure, _) = failed(&events);
    assert_eq!(failure.kind, FailureKind::NotRdp, "{failure:?}");
}

#[test]
fn a_lost_connection_is_retried_with_backoff_and_comes_back_when_the_target_returns() {
    let identity = target::Identity::generate();
    let running = target::serve_with(Security::Nla, 0, identity.clone());
    let port = running.port;
    let mut config = config(port, PASSWORD);
    config.pinned_certificate = Some(farport_rdp_core::cert::fingerprint(&running.certificate_der));
    let (session, events, sink) = start(config);
    events.wait_state("连上", STEP, |state| matches!(state, SessionState::Connected { .. }));
    running.display.send(solid(0, 0, 64, 64, [0x00, 0xff, 0x00, 0xff])).unwrap();
    sink.wait("第一次的画面", STEP, |screen| screen.is(10, 10, 0x0000_ff00));

    // 服务器没了（拔网线、重启）。
    drop(running);
    let waiting = events.wait_state("开始重连", STEP, |state| matches!(state, SessionState::Reconnecting { .. }));
    assert!(matches!(&waiting, SessionState::Reconnecting { retry: 1, limit: 4, delay_ms: 200, failure } if failure.retryable()), "{waiting:?}");
    // 端口上没人：重连失败，间隔递增。
    events.wait_state("第二次等待", STEP, |state| matches!(state, SessionState::Reconnecting { retry: 2, delay_ms: 400, .. }));

    // 服务器回来了，证书没变：自动连回去。
    let running = target::serve_with(Security::Nla, port, identity);
    events.wait("重新连上", STEP, |all| all.iter().filter(|event| matches!(event, SessionEvent::State(SessionState::Connected { .. }))).count() == 2);
    running.display.send(solid(100, 100, 64, 64, [0x00, 0x00, 0xff, 0xff])).unwrap();
    sink.wait("重连后的画面", STEP, |screen| screen.is(110, 110, 0x00ff_0000));
    assert!(session.input(InputEvent::Key { code: 0x1c, extended: false, pressed: true }));
    assert_eq!(running.next_input(STEP, |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1c, extended: false }));

    let phases: Vec<_> = session.lifecycle().iter().map(|entry| entry.phase).collect();
    assert!(phases.iter().filter(|phase| **phase == "retry-wait").count() >= 2, "{phases:?}");
    assert_eq!(phases.iter().filter(|phase| **phase == "connected").count(), 2, "{phases:?}");
    session.close();
}
