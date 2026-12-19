//! 引擎接口。上层（会话、两端的壳）只认这里的类型，不碰 IronRDP 的类型；
//! 将来换引擎只换 [`RdpEngine`] 的实现。

use std::sync::Arc;
use std::time::Duration;

use crate::failure::Failure;
use crate::frame::Rect;

/// 登录凭据。只在内存里，`Debug` 输出不带密码。
#[derive(Clone, PartialEq, Eq)]
pub struct Credentials {
    pub username: String,
    pub password: String,
    /// 空表示本地账户。
    pub domain: Option<String>,
}

impl core::fmt::Debug for Credentials {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("Credentials").field("username", &self.username).field("domain", &self.domain).field("password", &"<redacted>").finish()
    }
}

/// 系统信任链不认的证书由它裁决：收到叶子证书的 DER，返回是否接受。在引擎线程上调用，不能阻塞等用户。
pub type CertificateCheck = Arc<dyn Fn(&[u8]) -> bool + Send + Sync>;

/// 一次连接尝试的参数。
#[derive(Clone)]
pub struct EngineRequest {
    pub channels: crate::channels::Channels,
    /// 引擎实际拨的地址 `主机:端口`。直连时是目标本身，经 SSH 通道时是回环桥的地址。
    pub endpoint: String,
    pub credentials: Credentials,
    pub width: u16,
    pub height: u16,
    /// 桌面缩放百分比（100–500）。
    pub scale_percent: u32,
    /// 是否做网络级别身份验证。
    pub nla: bool,
    /// 从开始到连上的总时限。引擎自己在握手阶段没有超时，对端不应答时会一直等。
    pub connect_timeout: Duration,
    pub certificate: CertificateCheck,
}

/// 远端光标的形态。
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Pointer {
    /// 系统默认箭头。
    Default,
    Hidden,
    /// `rgba` 是 `width * height * 4` 字节，未预乘。
    Bitmap { width: u16, height: u16, hotspot_x: u16, hotspot_y: u16, rgba: Vec<u8> },
}

/// 引擎交给会话的事件。
#[derive(Debug)]
pub enum EngineEvent {
    /// 连接序列跑完，桌面即将出现。
    Connected {
        /// 协商结果里有没有做 NLA（服务器可能只选了 TLS）。
        nla: bool,
        kerberos: bool,
    },
    /// 服务器定下（或改了）桌面尺寸。
    DesktopSize { width: u16, height: u16 },
    /// 一块变了的画面。`pixels` 是 `rect.width * rect.height` 个 `0x00RRGGBB`。
    Region { framebuffer_width: u16, framebuffer_height: u16, rect: Rect, pixels: Vec<u32> },
    Pointer(Pointer),
    /// 登录完成（服务器发了会话信息）。
    LoginComplete,
    /// 服务器测得的网络状况。
    Network { rtt_ms: u32, bandwidth_kbps: Option<u32> },
    /// 分辨率没能原地改成，引擎会自己断开重连到新尺寸。
    ResizeFallback,
    /// 不影响连接的服务器通知，只进连接记录。
    Notice(String),
    /// 这次尝试结束，之后不再有事件。`None` 表示是本端要求关闭的。
    Ended(Option<Failure>),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MouseButton {
    Left,
    Middle,
    Right,
    /// 侧键：后退、前进。
    X1,
    X2,
}

/// 发给远端的输入。坐标是远端桌面的像素坐标。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InputEvent {
    /// 键盘扫描码（Set 1）；`extended` 对应 E0 前缀。只发键位，字符由远端的键盘布局和输入法决定。
    Key { code: u8, extended: bool, pressed: bool },
    /// Unicode 字符事件，给“本地组好字再发过去”用。
    Unicode { character: char, pressed: bool },
    MouseMove { x: u16, y: u16 },
    MouseButton { button: MouseButton, pressed: bool },
    /// 滚轮。`delta` 以 120 为一格，正数向上或向右。
    Wheel { horizontal: bool, delta: i16 },
    /// 松开所有还按着的键和鼠标键。桌面失去焦点时发，免得修饰键在远端卡住。
    ReleaseAll,
}

/// 一次连接的输入端。可以在任何线程上调用。
pub trait EngineInput: Send + Sync {
    /// 返回 false 表示没送出去（队列满了或连接已结束）。
    fn send(&self, event: InputEvent) -> bool;
    /// 请求把远端分辨率改成这个尺寸。
    fn resize(&self, width: u16, height: u16, scale_percent: u32) -> bool;
    /// 要求结束这次连接。引擎随后会发 [`EngineEvent::Ended`]。
    fn close(&self);
}

/// 一次连接尝试：事件从 `events` 里读，读到 [`EngineEvent::Ended`] 或通道关闭为止。
pub struct EngineConnection {
    pub events: tokio::sync::mpsc::Receiver<EngineEvent>,
    pub input: Arc<dyn EngineInput>,
}

/// RDP 引擎。每调一次 [`RdpEngine::connect`] 开始一次独立的连接尝试，重连就是再调一次。
pub trait RdpEngine: Send + Sync + 'static {
    fn connect(&self, request: EngineRequest) -> EngineConnection;
}
