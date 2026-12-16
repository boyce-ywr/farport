//! 高层客户端 `ironrdp_client::RdpClient` 能不能走 SSH 通道。
//!
//! 通道接线（EGFX、H.264、剪贴板、声音、自动重连）都在这个高层客户端里，自己重接一遍代价很大，
//! 所以要先知道它收不收自定义流。0.18.0 的答案是不收：这里用回环桥绕过去，证明这条退路能用。

use std::sync::Arc;
use std::time::Duration;

use ironrdp::client::config::{ConfigBuilder, Destination};
use ironrdp::client::output_channel::output_channel;
use ironrdp::client::rdp::{DesktopUpdate, RdpClient, RdpOutputEvent};
use ironrdp::pdu::geometry::Rectangle as _;
use ironrdp_probe::target::{DOMAIN, HEIGHT, PASSWORD, Security, USER, WIDTH, solid, target};
use ironrdp_probe::transport::{ChildPipe, LoopbackBridge};
use tokio::net::TcpListener;

const STEP: Duration = Duration::from_secs(20);
const GREEN: [u8; 3] = [0x00, 0xff, 0x00];
const BLUE: [u8; 3] = [0x00, 0x00, 0xff];

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn high_level_client_reaches_the_target_through_a_loopback_bridge() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::from_env("PROBE_LOG"))
        .with_writer(std::io::stderr)
        .try_init();

    // 靶机：单独一个线程跑自己的运行时（服务端的 future 不是 Send）。
    let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let target_port = listener.local_addr().unwrap().port();
    let listener = listener.into_std().unwrap();
    let (ready_tx, ready_rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let ironrdp_probe::target::Target {
            mut server,
            display,
            input: _input,
            certificate_der,
        } = target(Security::Nla);
        ready_tx.send((display.clone(), certificate_der)).unwrap();
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        runtime.block_on(async move {
            let listener = TcpListener::from_std(listener).unwrap();
            let (stream, _) = listener.accept().await.unwrap();
            let _ = server.run_connection(stream).await;
            drop(display);
        });
    });
    let (display, certificate_der) = ready_rx.recv().unwrap();

    // 传输：子进程管道（`ssh -W` 的替身）→ 回环桥。
    let pipe = ChildPipe::spawn(
        env!("CARGO_BIN_EXE_tcp-relay").as_ref(),
        &["127.0.0.1".into(), target_port.to_string().into()],
    )
    .unwrap();
    let bridge = LoopbackBridge::bind(pipe).await.unwrap();

    let seen = Arc::new(std::sync::Mutex::new(Vec::<(Vec<u8>, String)>::new()));
    let record = Arc::clone(&seen);
    let config = ConfigBuilder::new()
        .with_destination(Destination::new(bridge.addr.to_string()).unwrap())
        .with_username(USER)
        .with_domain(DOMAIN)
        .with_password(PASSWORD)
        .with_desktop_width(WIDTH)
        .with_desktop_height(HEIGHT)
        // 只留 RemoteFX，原因见 `bitmap_codecs` 的说明。
        .with_codecs(ironrdp_probe::bitmap_codecs())
        .with_client_build(0)
        .with_client_dir("C:\\Windows\\System32\\mstscax.dll")
        .with_client_name("farport-probe")
        .with_platform(ironrdp::pdu::rdp::capability_sets::MajorPlatformType::MACINTOSH)
        .with_certificate_validation_callback(Arc::new(move |der: &[u8], endpoint: &str, _why: &str| {
            record.lock().unwrap().push((der.to_vec(), endpoint.to_owned()));
            true
        }))
        .build()
        .expect("配置");

    let (output_tx, mut output_rx) = output_channel(64);
    let client = RdpClient::new(config, output_tx).with_desktop_updates();
    let input = client.input_sender();
    let run = std::thread::spawn(move || {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        runtime.block_on(client.run());
    });

    // 等到连上。
    loop {
        let event = tokio::time::timeout(STEP, output_rx.recv())
            .await
            .expect("等连接超时")
            .expect("输出通道关了");
        match event {
            RdpOutputEvent::Connected => break,
            RdpOutputEvent::ConnectionFailure(error) => panic!("连接失败：{error:#}"),
            _ => {}
        }
    }
    {
        let seen = seen.lock().unwrap();
        assert_eq!(seen.len(), 1, "证书回调应被问一次");
        assert_eq!(seen[0].0, certificate_der);
        // 回调拿到的端点是回环桥地址，不是目标机：指纹要按 Farport 自己知道的目标机来记。
        assert_eq!(seen[0].1, bridge.addr.to_string());
    }

    // 壳这一侧的做法：自己留一块帧缓冲，把每个更新贴上去。
    let whole_frame = usize::from(WIDTH) * usize::from(HEIGHT);
    let mut local = LocalFramebuffer::new();

    // 高层客户端对每种帧缓冲尺寸的第一次更新给整帧（上游文档如此），之后只给变了的区域。
    // 服务端会把一次位图切成几块发，所以要一直贴到目标像素出现为止。
    display
        .send(solid(100, 200, 300, 50, [0x00, 0xff, 0x00, 0xff]))
        .unwrap();
    let first = local
        .apply_until(&mut output_rx, |fb| fb.is(100, 200, GREEN) && fb.is(399, 249, GREEN))
        .await;
    assert_eq!(first[0], whole_frame, "第一次更新是整帧");

    display.send(solid(500, 600, 64, 32, [0xff, 0x00, 0x00, 0xff])).unwrap();
    let second = local
        .apply_until(&mut output_rx, |fb| fb.is(500, 600, BLUE) && fb.is(563, 631, BLUE))
        .await;
    let transferred: usize = second.iter().sum();
    assert!(
        transferred * 50 < whole_frame,
        "之后的更新应只带脏区域：共 {transferred} 像素（{second:?}），整帧 {whole_frame} 像素"
    );
    assert!(local.is(100, 200, GREEN), "先前画的还在");

    input.request_close();
    drop(display);
    tokio::task::spawn_blocking(move || run.join())
        .await
        .unwrap()
        .expect("客户端线程");
}

/// 壳侧帧缓冲：`0x00RRGGBB`，和高层客户端交出来的像素格式一致。
struct LocalFramebuffer(Vec<u32>);

impl LocalFramebuffer {
    fn new() -> Self {
        Self(vec![0; usize::from(WIDTH) * usize::from(HEIGHT)])
    }

    fn pixel(&self, x: u16, y: u16) -> u32 {
        self.0[usize::from(y) * usize::from(WIDTH) + usize::from(x)] & 0x00ff_ffff
    }

    /// RemoteFX 有损，边缘像素会差一两级，按每通道容差比较。
    fn is(&self, x: u16, y: u16, rgb: [u8; 3]) -> bool {
        let [_, r, g, b] = self.pixel(x, y).to_be_bytes();
        [r, g, b].iter().zip(rgb).all(|(have, want)| have.abs_diff(want) <= 8)
    }

    fn blit(&mut self, update: &DesktopUpdate) {
        let region = update.region();
        let width = usize::from(region.width());
        assert_eq!(update.buffer().len(), width * usize::from(region.height()));
        for (row, source) in update.buffer().chunks_exact(width).enumerate() {
            let start = (usize::from(region.top) + row) * usize::from(WIDTH) + usize::from(region.left);
            self.0[start..start + width].copy_from_slice(source);
        }
    }

    /// 一直贴更新，直到 `done` 成立。返回每个更新带了多少像素。
    async fn apply_until(
        &mut self,
        output: &mut ironrdp::client::output_channel::OutputEventReceiver,
        done: impl Fn(&Self) -> bool,
    ) -> Vec<usize> {
        let mut sizes = Vec::new();
        while !done(self) {
            let event = tokio::time::timeout(STEP, output.recv())
                .await
                .expect("等画面超时")
                .expect("输出通道关了");
            match event {
                RdpOutputEvent::DesktopUpdate(update) => {
                    sizes.push(update.buffer().len());
                    self.blit(&update);
                }
                RdpOutputEvent::Terminated(result) => panic!("会话提前结束：{result:?}"),
                _ => {}
            }
        }
        sizes
    }
}
