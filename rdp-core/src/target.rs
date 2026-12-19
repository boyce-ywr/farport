//! 进程内的 RDP 靶机：IronRDP 自带的服务端，开 NLA（CredSSP + NTLM），不需要 Windows。
//!
//! 它不是 Windows 的 termsrv：没有 EGFX/H.264，没有真实桌面，不处理动态分辨率。能验证的是协议握手、
//! 传输、画面与输入的通路；与 Windows 的互通要在实机上验证。只在 `test-target` 特性下编译。

use core::num::{NonZeroU16, NonZeroUsize};
use std::sync::Arc;

use ironrdp::server::{
    self, BitmapUpdate, DesktopSize, DisplayContext, DisplayUpdate, KeyboardEvent, MouseEvent, PixelFormat, RdpServer, RdpServerDisplay, RdpServerDisplayUpdates,
    RdpServerInputHandler, ServerResult, TlsIdentityCtx,
};
use tokio::sync::Mutex;
use tokio::sync::mpsc::{self, UnboundedReceiver, UnboundedSender};

pub const WIDTH: u16 = 1024;
pub const HEIGHT: u16 = 768;
pub const USER: &str = "alice";
pub const PASSWORD: &str = "correct horse";
pub const DOMAIN: &str = "CORP";

type UpdatesRx = Arc<Mutex<UnboundedReceiver<DisplayUpdate>>>;

struct Updates(UpdatesRx);

#[async_trait::async_trait]
impl RdpServerDisplayUpdates for Updates {
    async fn next_update(&mut self) -> ServerResult<Option<DisplayUpdate>> {
        Ok(self.0.lock().await.recv().await)
    }
}

struct Display(UpdatesRx);

#[async_trait::async_trait]
impl RdpServerDisplay for Display {
    async fn size(&mut self) -> DesktopSize {
        DesktopSize { width: WIDTH, height: HEIGHT }
    }

    async fn updates(&mut self, _: DisplayContext) -> ServerResult<Box<dyn RdpServerDisplayUpdates>> {
        Ok(Box::new(Updates(Arc::clone(&self.0))))
    }
}

struct Input(UnboundedSender<InputSeen>);

/// 靶机收到的输入。
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum InputSeen {
    KeyPressed { code: u8, extended: bool },
    KeyReleased { code: u8, extended: bool },
    MouseMove { x: u16, y: u16 },
    /// 鼠标键。`button` 是服务端枚举的调试名（`Left`、`Right`、`Middle`…）。
    MouseButton { x: u16, y: u16, button: String, pressed: bool },
    VerticalScroll { value: i16 },
    HorizontalScroll { value: i16 },
    UnicodePressed(u16),
    Other,
}

impl RdpServerInputHandler for Input {
    fn keyboard(&mut self, event: KeyboardEvent) {
        let seen = match event {
            KeyboardEvent::Pressed { code, extended, .. } => InputSeen::KeyPressed { code, extended },
            KeyboardEvent::Released { code, extended, .. } => InputSeen::KeyReleased { code, extended },
            KeyboardEvent::UnicodePressed(value) => InputSeen::UnicodePressed(value),
            _ => InputSeen::Other,
        };
        let _ = self.0.send(seen);
    }

    fn mouse(&mut self, event: MouseEvent) {
        let seen = match event {
            MouseEvent::Move { x, y } => InputSeen::MouseMove { x, y },
            MouseEvent::Button { x, y, button, pressed } => InputSeen::MouseButton { x, y, button: format!("{button:?}"), pressed },
            MouseEvent::VerticalScroll { value } => InputSeen::VerticalScroll { value },
            MouseEvent::HorizontalScroll { value } => InputSeen::HorizontalScroll { value },
            _ => InputSeen::Other,
        };
        let _ = self.0.send(seen);
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Security {
    /// NLA：TLS + CredSSP。Windows 默认配置。
    Nla,
    /// 只有 TLS，登录在远端画面里做。
    TlsOnly,
}

pub struct Target {
    pub server: RdpServer,
    /// 往“远端桌面”上画东西。
    pub display: UnboundedSender<DisplayUpdate>,
    /// 服务端收到的输入事件。
    pub input: UnboundedReceiver<InputSeen>,
    /// 服务端证书的 DER，用来核对客户端拿到的是不是同一张。
    pub certificate_der: Vec<u8>,
}

/// 靶机的证书与私钥（PEM）。现场生成，不往仓库里放私钥。同一份可以给先后起的两个靶机用，
/// 模拟“服务器重启后证书没变”。
#[derive(Clone)]
pub struct Identity {
    cert_pem: String,
    key_pem: String,
}

impl Identity {
    pub fn generate() -> Self {
        let rcgen::CertifiedKey { cert, signing_key } = rcgen::generate_simple_self_signed(vec!["rdp-target.test".to_owned()]).expect("生成自签证书");
        Self { cert_pem: cert.pem(), key_pem: signing_key.serialize_pem() }
    }

    fn load(&self) -> TlsIdentityCtx {
        static NEXT: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
        let dir = std::env::temp_dir().join(format!("farport-rdp-target-{}-{}", std::process::id(), NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed)));
        std::fs::create_dir_all(&dir).expect("建临时目录");
        let (cert_path, key_path) = (dir.join("cert.pem"), dir.join("key.pem"));
        std::fs::write(&cert_path, &self.cert_pem).expect("写证书");
        std::fs::write(&key_path, &self.key_pem).expect("写私钥");
        let identity = TlsIdentityCtx::init_from_paths(&cert_path, &key_path).expect("读回证书");
        let _ = std::fs::remove_dir_all(&dir);
        identity
    }
}

pub fn target(security: Security, identity: &Identity) -> Target {
    let identity = identity.load();
    let certificate_der = identity.certs[0].to_vec();
    let acceptor = identity.make_acceptor().expect("建 TLS acceptor");

    let (display_tx, display_rx) = mpsc::unbounded_channel();
    let (input_tx, input_rx) = mpsc::unbounded_channel();
    let builder = RdpServer::builder().with_addr(([127, 0, 0, 1], 0));
    let builder = match security {
        Security::Nla => builder.with_hybrid(acceptor, identity.pub_key),
        Security::TlsOnly => builder.with_tls(acceptor),
    };
    let mut server = builder.with_input_handler(Input(input_tx)).with_display_handler(Display(Arc::new(Mutex::new(display_rx)))).build();
    server.set_credentials(Some(server::Credentials { username: USER.to_owned(), password: PASSWORD.to_owned(), domain: Some(DOMAIN.to_owned()) }));

    Target { server, display: display_tx, input: input_rx, certificate_der }
}

/// 一块纯色矩形。`bgra` 按服务端的 BGRA 顺序给。
pub fn solid(x: u16, y: u16, width: u16, height: u16, bgra: [u8; 4]) -> DisplayUpdate {
    let data: Vec<u8> = core::iter::repeat_n(bgra, usize::from(width) * usize::from(height)).flatten().collect();
    DisplayUpdate::Bitmap(BitmapUpdate {
        x,
        y,
        width: NonZeroU16::new(width).unwrap(),
        height: NonZeroU16::new(height).unwrap(),
        format: PixelFormat::BgrA32,
        data: data.into(),
        stride: NonZeroUsize::new(usize::from(width) * 4).unwrap(),
    })
}

/// 在回环地址上跑着的靶机。丢弃时停止。
pub struct Running {
    pub port: u16,
    pub display: UnboundedSender<DisplayUpdate>,
    pub input: std::sync::Mutex<UnboundedReceiver<InputSeen>>,
    pub certificate_der: Vec<u8>,
    stop: Option<tokio::sync::oneshot::Sender<()>>,
    thread: Option<std::thread::JoinHandle<()>>,
}

impl Running {
    pub fn endpoint(&self) -> String {
        format!("127.0.0.1:{}", self.port)
    }

    /// 等下一个满足条件的输入，最多等 `timeout`。
    pub fn next_input(&self, timeout: std::time::Duration, wanted: impl Fn(&InputSeen) -> bool) -> Option<InputSeen> {
        let deadline = std::time::Instant::now() + timeout;
        let mut input = self.input.lock().unwrap();
        while std::time::Instant::now() < deadline {
            match input.try_recv() {
                Ok(seen) if wanted(&seen) => return Some(seen),
                Ok(_) => {}
                Err(_) => std::thread::sleep(std::time::Duration::from_millis(10)),
            }
        }
        None
    }
}

impl Drop for Running {
    fn drop(&mut self) {
        if let Some(stop) = self.stop.take() {
            let _ = stop.send(());
        }
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

/// 起一个靶机：自己的线程、自己的运行时，在 `port`（0 为随机）上一条接一条地服务连接。
pub fn serve(security: Security, port: u16) -> Running {
    serve_with(security, port, Identity::generate())
}

/// 同 [`serve`]，证书由调用方给。
pub fn serve_with(security: Security, port: u16, identity: Identity) -> Running {
    let (ready_tx, ready_rx) = std::sync::mpsc::channel();
    let (stop, mut stopped) = tokio::sync::oneshot::channel();
    let thread = std::thread::Builder::new()
        .name("farport-rdp-target".to_owned())
        .spawn(move || {
            // 服务端对象不是 Send，只能在这个线程里建。
            let Target { mut server, display, input, certificate_der } = target(security, &identity);
            let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("运行时");
            runtime.block_on(async move {
                let listener = tokio::net::TcpListener::bind(("127.0.0.1", port)).await.expect("绑定");
                ready_tx.send((listener.local_addr().expect("地址").port(), display.clone(), input, certificate_der)).expect("通知");
                loop {
                    let stream = tokio::select! {
                        _ = &mut stopped => break,
                        accepted = listener.accept() => match accepted { Ok((stream, _)) => stream, Err(_) => break },
                    };
                    let _ = stream.set_nodelay(true);
                    // 握手失败、对端断开都只结束这一条连接。
                    tokio::select! {
                        _ = &mut stopped => break,
                        _ = server.run_connection(stream) => {}
                    }
                }
                drop(display);
            });
        })
        .expect("起靶机线程");
    let (port, display, input, certificate_der) = ready_rx.recv().expect("靶机没起来");
    Running { port, display, input: std::sync::Mutex::new(input), certificate_der, stop: Some(stop), thread: Some(thread) }
}
