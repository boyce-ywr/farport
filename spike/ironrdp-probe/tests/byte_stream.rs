//! RDP 跑在“不是套接字”的字节流上：TLS、NLA、能力交换、画面、键盘都走同一条流。
//!
//! 对端是进程内的 IronRDP 服务端（见 `src/target.rs`），不是 Windows。这里证明的是传输与握手路径，
//! 不是与 Windows 的互通。

use std::ffi::OsString;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use ironrdp::connector::ConnectorErrorKind;
use ironrdp::graphics::image_processing::PixelFormat;
use ironrdp::input::{Database, Operation, Scancode};
use ironrdp::pdu::geometry::InclusiveRectangle;
use ironrdp::pdu::nego::SecurityProtocol;
use ironrdp::session::image::DecodedImage;
use ironrdp::session::{ActiveStage, ActiveStageOutput};
use ironrdp_probe::sink::{CountingSink, FrameSink as _};
use ironrdp_probe::target::{DOMAIN, HEIGHT, InputSeen, PASSWORD, Security, Target, USER, WIDTH, solid, target};
use ironrdp_probe::transport::ChildPipe;
use ironrdp_probe::{
    CertificatePolicy, ConnectError, Connected, active_stage, connect_over_stream, connector_config, sha256_fingerprint,
};
use ironrdp_tokio::{FramedWrite as _, TokioFramed};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpListener;

const STEP: Duration = Duration::from_secs(15);

/// 首次确认的替身：记下回调收到的证书，然后接受。
fn trust_on_first_use() -> (CertificatePolicy, Arc<Mutex<Vec<Vec<u8>>>>) {
    let seen = Arc::new(Mutex::new(Vec::new()));
    let record = Arc::clone(&seen);
    let policy = CertificatePolicy::Callback(Arc::new(move |der: &[u8], _endpoint: &str, _why: &str| {
        record.lock().unwrap().push(der.to_vec());
        true
    }));
    (policy, seen)
}

/// 把 `target` 挂在一个回环端口上，只服务一条连接。
async fn listen(mut target: Target) -> (u16, tokio::task::JoinHandle<()>, TargetHandles) {
    let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let handles = TargetHandles {
        display: target.display.clone(),
        input: target.input,
        certificate_der: target.certificate_der.clone(),
    };
    let display_keepalive = target.display;
    let serve = tokio::task::spawn_local(async move {
        let (stream, _) = listener.accept().await.unwrap();
        stream.set_nodelay(true).unwrap();
        // 握手失败的用例里服务端也会报错，这里不关心它的返回值。
        let _ = target.server.run_connection(stream).await;
        drop(display_keepalive);
    });
    (port, serve, handles)
}

struct TargetHandles {
    display: tokio::sync::mpsc::UnboundedSender<ironrdp::server::DisplayUpdate>,
    input: tokio::sync::mpsc::UnboundedReceiver<InputSeen>,
    certificate_der: Vec<u8>,
}

/// 读帧、交给会话状态机、把要回的帧写回去，直到 `covered` 被画到为止。返回每次的脏矩形。
async fn pump_until_drawn<S>(
    stage: &mut ActiveStage,
    framed: &mut TokioFramed<S>,
    image: &mut DecodedImage,
    covered: InclusiveRectangle,
) -> Vec<InclusiveRectangle>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + Sync,
{
    let mut dirty = Vec::new();
    loop {
        let (action, payload) = tokio::time::timeout(STEP, framed.read_pdu())
            .await
            .expect("等画面更新超时")
            .expect("读帧");
        for output in stage.process(image, action, &payload, None).expect("会话状态机") {
            match output {
                ActiveStageOutput::ResponseFrame(frame) => framed.write_all(&frame).await.expect("写回应帧"),
                ActiveStageOutput::GraphicsUpdate(region) => dirty.push(region),
                _ => {}
            }
        }
        let done = dirty.iter().any(|r| {
            r.left <= covered.left && r.top <= covered.top && r.right >= covered.right && r.bottom >= covered.bottom
        });
        if done {
            return dirty;
        }
    }
}

fn pixel(image: &DecodedImage, x: u16, y: u16) -> [u8; 3] {
    assert_eq!(image.pixel_format(), PixelFormat::RgbA32);
    let offset = usize::from(y) * image.stride() + usize::from(x) * image.bytes_per_pixel();
    let data = image.data();
    [data[offset], data[offset + 1], data[offset + 2]]
}

/// 握手之后的通用检查：画一块、确认脏矩形与像素；按一个键、确认服务端收到扫描码。
async fn exercise_session<S>(connected: Connected<S>, handles: &mut TargetHandles)
where
    S: AsyncRead + AsyncWrite + Unpin + Send + Sync,
{
    let Connected { mut framed, result, .. } = connected;
    assert_eq!(result.desktop_size.width, WIDTH);
    assert_eq!(result.desktop_size.height, HEIGHT);
    let mut stage = active_stage(result);
    let mut image = DecodedImage::new(PixelFormat::RgbA32, WIDTH, HEIGHT);

    // 远端画一块 200×100 的橙色。
    let block = InclusiveRectangle {
        left: 64,
        top: 128,
        right: 64 + 200 - 1,
        bottom: 128 + 100 - 1,
    };
    handles
        .display
        .send(solid(64, 128, 200, 100, [0x10, 0x80, 0xf0, 0xff]))
        .unwrap();
    let dirty = pump_until_drawn(&mut stage, &mut framed, &mut image, block.clone()).await;

    assert_eq!(pixel(&image, 64, 128), [0xf0, 0x80, 0x10], "BGRA 应转成客户端的 RGBA");
    assert_eq!(pixel(&image, 263, 227), [0xf0, 0x80, 0x10]);
    assert_eq!(pixel(&image, 300, 300), [0, 0, 0], "没画到的地方保持初值");

    // 脏矩形远小于整帧：设计里“只传脏区域”的前提成立。
    let mut sink = CountingSink::default();
    for region in &dirty {
        sink.present(&image, region);
    }
    assert_eq!(sink.framebuffer_pixels, u64::from(WIDTH) * u64::from(HEIGHT));
    assert!(sink.dirty_pixels >= 200 * 100);
    assert!(
        sink.dirty_pixels * 10 < sink.framebuffer_pixels,
        "脏区域 {} 像素，整帧 {} 像素",
        sink.dirty_pixels,
        sink.framebuffer_pixels
    );

    // 键盘：只发扫描码。0x1E 是 A 键的位置，远端按自己的键盘布局和输入法解释。
    let mut keys = Database::new();
    let scancode = Scancode::from_u8(false, 0x1E);
    let mut events = keys.apply([Operation::KeyPressed(scancode)]);
    events.extend(keys.apply([Operation::KeyReleased(scancode)]));
    for output in stage.process_fastpath_input(&mut image, &events).expect("编码输入") {
        if let ActiveStageOutput::ResponseFrame(frame) = output {
            framed.write_all(&frame).await.expect("写输入帧");
        }
    }
    let pressed = tokio::time::timeout(STEP, handles.input.recv())
        .await
        .expect("等按键超时");
    assert_eq!(
        pressed,
        Some(InputSeen::KeyPressed {
            code: 0x1E,
            extended: false
        })
    );
    let released = tokio::time::timeout(STEP, handles.input.recv())
        .await
        .expect("等松键超时");
    assert_eq!(
        released,
        Some(InputSeen::KeyReleased {
            code: 0x1E,
            extended: false
        })
    );
}

fn relay_args(port: u16) -> Vec<OsString> {
    vec!["127.0.0.1".into(), port.to_string().into()]
}

fn local() -> tokio::task::LocalSet {
    tokio::task::LocalSet::new()
}

/// 主用例：传输是一个子进程的标准输入输出，和 `ssh -W host:3389 jump` 同形。
#[tokio::test]
async fn nla_session_over_a_child_process_pipe() {
    local()
        .run_until(async {
            let (port, serve, mut handles) = listen(target(Security::Nla)).await;

            let pipe =
                ChildPipe::spawn(env!("CARGO_BIN_EXE_tcp-relay").as_ref(), &relay_args(port)).expect("起中继子进程");
            let (policy, seen_certificates) = trust_on_first_use();
            let config = connector_config(USER, PASSWORD, Some(DOMAIN), WIDTH, HEIGHT);
            // 名字填“目标机”，流连到哪里与它无关。
            let connected = tokio::time::timeout(STEP, connect_over_stream(pipe, config, "rdp-target.test", policy))
                .await
                .expect("握手超时")
                .expect("握手");

            assert!(
                connected
                    .result
                    .selected_protocol
                    .intersects(SecurityProtocol::HYBRID | SecurityProtocol::HYBRID_EX),
                "应走 NLA，实际 {:?}",
                connected.result.selected_protocol
            );
            // 自签证书过不了系统信任链，回调恰好被问一次，拿到的就是服务端那张。
            let seen = seen_certificates.lock().unwrap().clone();
            assert_eq!(seen, vec![handles.certificate_der.clone()]);
            assert_eq!(
                sha256_fingerprint(&connected.server_certificate_der),
                sha256_fingerprint(&handles.certificate_der)
            );

            exercise_session(connected, &mut handles).await;
            serve.abort();
        })
        .await;
}

/// 同一件事，传输换成内存管道：对应在 SSH 库里直接开 `direct-tcpip` 通道、不起子进程的做法。
/// 客户端和服务端之间没有任何套接字。
#[tokio::test]
async fn nla_session_over_an_in_memory_duplex() {
    local()
        .run_until(async {
            let Target {
                mut server,
                display,
                input,
                certificate_der,
            } = target(Security::Nla);
            let (client_end, server_end) = tokio::io::duplex(16 * 1024);
            let keepalive = display.clone();
            let serve = tokio::task::spawn_local(async move {
                let _ = server.run_connection(server_end).await;
                drop(keepalive);
            });
            let mut handles = TargetHandles {
                display,
                input,
                certificate_der,
            };

            let (policy, _) = trust_on_first_use();
            let config = connector_config(USER, PASSWORD, Some(DOMAIN), WIDTH, HEIGHT);
            let connected =
                tokio::time::timeout(STEP, connect_over_stream(client_end, config, "rdp-target.test", policy))
                    .await
                    .expect("握手超时")
                    .expect("握手");

            exercise_session(connected, &mut handles).await;
            serve.abort();
        })
        .await;
}

/// 密码错：失败落在 TLS 之后的 CredSSP 阶段，和证书错、协商错分得开。
#[tokio::test]
async fn wrong_password_fails_after_tls_in_credssp() {
    local()
        .run_until(async {
            let (port, serve, _handles) = listen(target(Security::Nla)).await;
            let pipe = ChildPipe::spawn(env!("CARGO_BIN_EXE_tcp-relay").as_ref(), &relay_args(port)).unwrap();
            let (policy, seen_certificates) = trust_on_first_use();
            let config = connector_config(USER, "wrong", Some(DOMAIN), WIDTH, HEIGHT);

            let error = tokio::time::timeout(STEP, connect_over_stream(pipe, config, "rdp-target.test", policy))
                .await
                .expect("握手超时")
                .err()
                .expect("错密码不应连上");

            let ConnectError::Finalize(error) = error else {
                panic!("错密码应在 TLS 之后失败，实际：{error}");
            };
            println!("错密码时的错误：kind={:?} display={error}", error.kind());
            assert!(
                matches!(
                    error.kind(),
                    ConnectorErrorKind::Credssp(_) | ConnectorErrorKind::AccessDenied
                ),
                "错密码应归到 CredSSP/拒绝访问，实际 {:?}",
                error.kind()
            );
            assert_eq!(seen_certificates.lock().unwrap().len(), 1, "证书确认发生在密码校验之前");
            serve.abort();
        })
        .await;
}

/// 用户在指纹确认框里点了“不信任”：失败落在 TLS 阶段，密码根本没发出去。
#[tokio::test]
async fn rejecting_the_certificate_stops_before_credentials_are_sent() {
    local()
        .run_until(async {
            let (port, serve, _handles) = listen(target(Security::Nla)).await;
            let pipe = ChildPipe::spawn(env!("CARGO_BIN_EXE_tcp-relay").as_ref(), &relay_args(port)).unwrap();
            let policy = CertificatePolicy::Callback(Arc::new(|_: &[u8], _: &str, _: &str| false));
            let config = connector_config(USER, PASSWORD, Some(DOMAIN), WIDTH, HEIGHT);

            let error = tokio::time::timeout(STEP, connect_over_stream(pipe, config, "rdp-target.test", policy))
                .await
                .expect("握手超时")
                .err()
                .expect("拒绝证书后不应连上");
            assert!(matches!(error, ConnectError::Tls(_)), "实际：{error}");
            serve.abort();
        })
        .await;
}

/// 对端没开 NLA：连接仍会成功，但协商结果里看得出来，产品据此提示或拒绝。
#[tokio::test]
async fn a_target_without_nla_is_visible_in_the_negotiation_result() {
    local()
        .run_until(async {
            let (port, serve, _handles) = listen(target(Security::TlsOnly)).await;
            let pipe = ChildPipe::spawn(env!("CARGO_BIN_EXE_tcp-relay").as_ref(), &relay_args(port)).unwrap();
            let (policy, _) = trust_on_first_use();
            let config = connector_config(USER, PASSWORD, Some(DOMAIN), WIDTH, HEIGHT);

            let connected = tokio::time::timeout(STEP, connect_over_stream(pipe, config, "rdp-target.test", policy))
                .await
                .expect("握手超时")
                .expect("握手");
            assert_eq!(connected.result.selected_protocol, SecurityProtocol::SSL);
            serve.abort();
        })
        .await;
}

/// 中继连不上目标（跳板到目标 3389 不通）：子进程直接退出，客户端在协商阶段读到流结束。
#[tokio::test]
async fn an_unreachable_target_fails_in_negotiation() {
    // 绑一个端口再放掉，拿到一个大概率没人监听的端口。
    let port = {
        let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        listener.local_addr().unwrap().port()
    };
    let pipe = ChildPipe::spawn(env!("CARGO_BIN_EXE_tcp-relay").as_ref(), &relay_args(port)).unwrap();
    let (policy, seen_certificates) = trust_on_first_use();
    let config = connector_config(USER, PASSWORD, Some(DOMAIN), WIDTH, HEIGHT);

    let error = tokio::time::timeout(STEP, connect_over_stream(pipe, config, "rdp-target.test", policy))
        .await
        .expect("握手超时")
        .err()
        .expect("目标不通不应连上");
    assert!(matches!(error, ConnectError::Negotiation(_)), "实际：{error}");
    assert!(seen_certificates.lock().unwrap().is_empty());
}
