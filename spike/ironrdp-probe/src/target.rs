//! 进程内的 RDP 靶机：IronRDP 自带的服务端，开 NLA（CredSSP + NTLM），不需要 Windows。
//!
//! 它不是 Windows 的 termsrv：没有 EGFX/H.264，没有真实桌面。能验证的是协议握手与传输，
//! 验证不了的见设计文档“验证实验表”。只在 `test-target` 特性下编译，测试和 C ABI 冒烟用。

use core::num::{NonZeroU16, NonZeroUsize};
use std::sync::Arc;

use ironrdp::server::{
    self, BitmapUpdate, DesktopSize, DisplayContext, DisplayUpdate, KeyboardEvent, MouseEvent, PixelFormat, RdpServer,
    RdpServerDisplay, RdpServerDisplayUpdates, RdpServerInputHandler, ServerResult, TlsIdentityCtx,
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
        DesktopSize {
            width: WIDTH,
            height: HEIGHT,
        }
    }

    async fn updates(&mut self, _: DisplayContext) -> ServerResult<Box<dyn RdpServerDisplayUpdates>> {
        Ok(Box::new(Updates(Arc::clone(&self.0))))
    }
}

struct Input(UnboundedSender<InputSeen>);

#[derive(Debug, PartialEq, Eq)]
pub enum InputSeen {
    KeyPressed { code: u8, extended: bool },
    KeyReleased { code: u8, extended: bool },
    Other,
}

impl RdpServerInputHandler for Input {
    fn keyboard(&mut self, event: KeyboardEvent) {
        let seen = match event {
            KeyboardEvent::Pressed { code, extended, .. } => InputSeen::KeyPressed { code, extended },
            KeyboardEvent::Released { code, extended, .. } => InputSeen::KeyReleased { code, extended },
            _ => InputSeen::Other,
        };
        let _ = self.0.send(seen);
    }

    fn mouse(&mut self, _: MouseEvent) {}
}

pub enum Security {
    /// NLA：TLS + CredSSP。Windows 默认配置。
    Nla,
    /// 只有 TLS，登录在远端画面里做。
    TlsOnly,
}

pub struct Target {
    pub server: RdpServer,
    /// 往“远端桌面”上画东西。丢掉它，服务端就结束会话。
    pub display: UnboundedSender<DisplayUpdate>,
    /// 服务端收到的键盘事件。
    pub input: UnboundedReceiver<InputSeen>,
    /// 服务端证书的 DER，用来核对客户端回调里拿到的是不是同一张。
    pub certificate_der: Vec<u8>,
}

/// 现场生成一张自签证书，不往仓库里放私钥。
fn identity() -> TlsIdentityCtx {
    let rcgen::CertifiedKey { cert, signing_key } =
        rcgen::generate_simple_self_signed(vec!["rdp-target.test".to_owned()]).expect("生成自签证书");
    let dir = std::env::temp_dir().join(format!(
        "farport-rdp-probe-{}-{:?}",
        std::process::id(),
        std::thread::current().id()
    ));
    std::fs::create_dir_all(&dir).expect("建临时目录");
    let cert_path = dir.join("cert.pem");
    let key_path = dir.join("key.pem");
    std::fs::write(&cert_path, cert.pem()).expect("写证书");
    std::fs::write(&key_path, signing_key.serialize_pem()).expect("写私钥");
    let identity = TlsIdentityCtx::init_from_paths(&cert_path, &key_path).expect("读回证书");
    let _ = std::fs::remove_dir_all(&dir);
    identity
}

pub fn target(security: Security) -> Target {
    let identity = identity();
    let certificate_der = identity.certs[0].to_vec();
    let acceptor = identity.make_acceptor().expect("建 TLS acceptor");

    let (display_tx, display_rx) = mpsc::unbounded_channel();
    let (input_tx, input_rx) = mpsc::unbounded_channel();
    let builder = RdpServer::builder().with_addr(([127, 0, 0, 1], 0));
    let builder = match security {
        Security::Nla => builder.with_hybrid(acceptor, identity.pub_key),
        Security::TlsOnly => builder.with_tls(acceptor),
    };
    let mut server = builder
        .with_input_handler(Input(input_tx))
        .with_display_handler(Display(Arc::new(Mutex::new(display_rx))))
        .build();
    server.set_credentials(Some(server::Credentials {
        username: USER.to_owned(),
        password: PASSWORD.to_owned(),
        domain: Some(DOMAIN.to_owned()),
    }));

    Target {
        server,
        display: display_tx,
        input: input_rx,
        certificate_der,
    }
}

/// 一块纯色矩形。`bgra` 按服务端的 BGRA 顺序给。
pub fn solid(x: u16, y: u16, width: u16, height: u16, bgra: [u8; 4]) -> DisplayUpdate {
    let data: Vec<u8> = core::iter::repeat_n(bgra, usize::from(width) * usize::from(height))
        .flatten()
        .collect();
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
