//! 给 Mac 版 Swift 壳用的 C 接口，对应 `include/farport_rdp.h`。
//!
//! 接口只有会话这一层：开始、输入、改尺寸、暂停、关闭，加四个回调。状态用 JSON 传
//! （和 Windows 版界面收到的是同一份结构），这样加字段不动 ABI。
//!
//! 线程约定：`farport_rdp_start` 立刻返回；所有回调都在会话线程上调用，壳自己切回主线程。
//! 回调返回后传入的指针即失效。`farport_rdp_close` 返回后不再有回调。

use core::ffi::{CStr, c_char, c_void};
use std::ffi::CString;
use std::sync::Arc;

use crate::engine::{Credentials, InputEvent, MouseButton, Pointer};
use crate::frame::{Frame, FrameSink, Rect};
use crate::ironrdp_engine::IronRdpEngine;
use crate::session::{Session, SessionConfig, SessionEvent, SessionObserver, SessionState, Status};
use crate::transport::{Route, TunnelCommand};

/// 头文件与静态库对不上时让壳尽早发现。改了任何结构体或函数签名就加一。
pub const ABI_VERSION: u32 = 2;

pub const STATE_CONNECTING: u32 = 1;
pub const STATE_CONNECTED: u32 = 2;
pub const STATE_RECONNECTING: u32 = 3;
pub const STATE_FAILED: u32 = 4;
pub const STATE_CLOSED: u32 = 5;

pub const POINTER_DEFAULT: u32 = 0;
pub const POINTER_HIDDEN: u32 = 1;
pub const POINTER_BITMAP: u32 = 2;

#[repr(C)]
pub struct FarportRdpConfig {
    /// 桌面目标地址与端口。证书按它记，不按实际拨的地址。
    pub address: *const c_char,
    pub port: u16,
    pub username: *const c_char,
    /// 可为空指针或空串：本地账户。
    pub domain: *const c_char,
    pub password: *const c_char,
    pub width: u16,
    pub height: u16,
    /// 桌面缩放百分比，100–500。
    pub scale_percent: u32,
    pub nla: bool,
    /// 用户确认过的证书指纹（SHA-256 十六进制）；没有时为空指针。
    pub pinned_sha256: *const c_char,
    /// 经 SSH 通道时的子进程命令行：以空指针结尾的字符串数组，第一个是程序。直连时为空指针。
    pub tunnel_argv: *const *const c_char,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct FarportRdpRect {
    pub x: u16,
    pub y: u16,
    pub width: u16,
    pub height: u16,
}

/// 每秒一次的统计。拿不到的项为 -1。
#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct FarportRdpStatus {
    pub fps: u32,
    pub updates: u32,
    pub rtt_ms: i32,
    /// 往返时间是不是服务器持续测的（否则只是连接时那一次）。
    pub rtt_live: bool,
    pub link_kbps: i32,
    pub received_kbps: i32,
    pub sent_kbps: i32,
    pub width: u16,
    pub height: u16,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FarportRdpCallbacks {
    pub context: *mut c_void,
    /// `json` 是 UTF-8、以 0 结尾的会话状态：`{"state":"connected","width":…}`。
    /// 失败时带 `failure.kind`、`failure.code`、`failure.detail`，另有 `message`（给用户看的中文提示）。
    pub on_state: extern "C" fn(context: *mut c_void, state: u32, json: *const c_char),
    /// 一帧。`framebuffer` 是整块帧缓冲，`framebuffer_width * framebuffer_height` 个 `0x00RRGGBB`
    /// （小端机器上按字节看是 B、G、R、0，可以整行拷进 BGRA 的 IOSurface）。只有 `rects` 里的区域变了；
    /// `full` 为真时只有一块，覆盖整个帧缓冲。
    pub on_frame: extern "C" fn(
        context: *mut c_void,
        sequence: u32,
        full: bool,
        framebuffer_width: u16,
        framebuffer_height: u16,
        framebuffer: *const u32,
        rects: *const FarportRdpRect,
        rect_count: usize,
    ),
    /// 远端光标。`kind` 为 `POINTER_BITMAP` 时 `rgba` 是 `width * height * 4` 字节（未预乘），否则为空指针。
    pub on_pointer: extern "C" fn(context: *mut c_void, kind: u32, width: u16, height: u16, hotspot_x: u16, hotspot_y: u16, rgba: *const u8),
    pub on_status: extern "C" fn(context: *mut c_void, status: *const FarportRdpStatus),
    /// 改分辨率没成，远端仍是这个尺寸。
    pub on_resize_rolled_back: extern "C" fn(context: *mut c_void, width: u16, height: u16),
}

// 头文件里的结构体布局（64 位）。scripts/check-rdp-core.sh 里的 C 程序对同样的数字做 _Static_assert，
// 两边任何一边改了字段而另一边没跟上，都会在编译时发现。
#[cfg(target_pointer_width = "64")]
const _: () = {
    assert!(size_of::<FarportRdpConfig>() == 72);
    assert!(size_of::<FarportRdpRect>() == 8);
    assert!(size_of::<FarportRdpStatus>() == 32);
    assert!(size_of::<FarportRdpCallbacks>() == 48);
    assert!(core::mem::offset_of!(FarportRdpConfig, nla) == 48);
    assert!(core::mem::offset_of!(FarportRdpConfig, tunnel_argv) == 64);
    assert!(core::mem::offset_of!(FarportRdpStatus, link_kbps) == 16);
};

// 回调里的 context 指针由壳保证可以跨线程使用。
struct Callbacks(FarportRdpCallbacks);
unsafe impl Send for Callbacks {}
unsafe impl Sync for Callbacks {}

struct Bridge {
    callbacks: Arc<Callbacks>,
    target: String,
    rects: Vec<FarportRdpRect>,
}

fn state_code(state: &SessionState) -> u32 {
    match state {
        SessionState::Connecting { .. } => STATE_CONNECTING,
        SessionState::Connected { .. } => STATE_CONNECTED,
        SessionState::Reconnecting { .. } => STATE_RECONNECTING,
        SessionState::Failed { .. } => STATE_FAILED,
        SessionState::Closed => STATE_CLOSED,
    }
}

/// 状态的 JSON：会话状态本身，失败或等重连时再加一条给用户看的提示。
pub fn state_json(state: &SessionState, target: &str) -> String {
    let mut value = serde_json::to_value(state).unwrap_or_default();
    let message = match state {
        SessionState::Failed { failure, .. } | SessionState::Reconnecting { failure, .. } => Some(failure.message(target)),
        _ => None,
    };
    if let (Some(message), Some(object)) = (message, value.as_object_mut()) {
        object.insert("message".into(), message.into());
    }
    value.to_string()
}

impl SessionObserver for Bridge {
    fn event(&mut self, event: SessionEvent) {
        let callbacks = &self.callbacks.0;
        match event {
            SessionEvent::State(state) => {
                let json = CString::new(state_json(&state, &self.target).replace('\0', " ")).unwrap_or_default();
                (callbacks.on_state)(callbacks.context, state_code(&state), json.as_ptr());
            }
            SessionEvent::Pointer(Pointer::Default) => (callbacks.on_pointer)(callbacks.context, POINTER_DEFAULT, 0, 0, 0, 0, core::ptr::null()),
            SessionEvent::Pointer(Pointer::Hidden) => (callbacks.on_pointer)(callbacks.context, POINTER_HIDDEN, 0, 0, 0, 0, core::ptr::null()),
            SessionEvent::Pointer(Pointer::Bitmap { width, height, hotspot_x, hotspot_y, rgba }) => {
                (callbacks.on_pointer)(callbacks.context, POINTER_BITMAP, width, height, hotspot_x, hotspot_y, rgba.as_ptr());
            }
            SessionEvent::Status(status) => {
                let status = c_status(&status);
                (callbacks.on_status)(callbacks.context, &status);
            }
            SessionEvent::ResizeRolledBack { width, height } => (callbacks.on_resize_rolled_back)(callbacks.context, width, height),
        }
    }
}

fn c_status(status: &Status) -> FarportRdpStatus {
    let optional = |value: Option<u32>| value.map_or(-1, |value| i32::try_from(value).unwrap_or(i32::MAX));
    FarportRdpStatus {
        fps: status.fps,
        updates: status.updates,
        rtt_ms: optional(status.rtt_ms),
        rtt_live: status.rtt_live,
        link_kbps: optional(status.link_kbps),
        received_kbps: optional(status.received_kbps),
        sent_kbps: optional(status.sent_kbps),
        width: status.width,
        height: status.height,
    }
}

impl FrameSink for Bridge {
    fn present(&mut self, frame: &Frame<'_>) {
        self.rects.clear();
        self.rects.extend(frame.rects.iter().map(|rect: &Rect| FarportRdpRect { x: rect.x, y: rect.y, width: rect.width, height: rect.height }));
        let callbacks = &self.callbacks.0;
        (callbacks.on_frame)(
            callbacks.context,
            frame.sequence,
            frame.full,
            frame.framebuffer.width(),
            frame.framebuffer.height(),
            frame.framebuffer.pixels().as_ptr(),
            self.rects.as_ptr(),
            self.rects.len(),
        );
    }
}

pub struct FarportRdpSession {
    session: Session,
}

/// # Safety
///
/// `pointer` 为空，或指向一个以 0 结尾的字符串。
unsafe fn text(pointer: *const c_char) -> Option<String> {
    if pointer.is_null() {
        return None;
    }
    // SAFETY: 调用方保证指针有效。
    unsafe { CStr::from_ptr(pointer) }.to_str().ok().map(str::to_owned)
}

#[unsafe(no_mangle)]
pub extern "C" fn farport_rdp_abi_version() -> u32 {
    ABI_VERSION
}

/// 开始一个会话。字符串都是 UTF-8、以 0 结尾，调用返回后即可释放。参数不合法时返回空指针。
///
/// # Safety
///
/// `config` 及其中的指针必须有效；`callbacks.context` 在 `farport_rdp_close` 返回前必须有效。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_start(config: *const FarportRdpConfig, callbacks: FarportRdpCallbacks) -> *mut FarportRdpSession {
    // SAFETY: 调用方保证指针有效。
    let Some(raw) = (unsafe { config.as_ref() }) else {
        return core::ptr::null_mut();
    };
    // SAFETY: 同上。
    let (Some(address), Some(username), Some(password)) = (unsafe { text(raw.address) }, unsafe { text(raw.username) }, unsafe { text(raw.password) }) else {
        return core::ptr::null_mut();
    };
    if address.is_empty() || raw.port == 0 {
        return core::ptr::null_mut();
    }
    // SAFETY: 同上。
    let domain = unsafe { text(raw.domain) }.filter(|domain| !domain.is_empty());
    let mut config = SessionConfig::new(address, raw.port, Credentials { username, password, domain });
    (config.width, config.height) = crate::session::normalize_size(raw.width, raw.height);
    config.scale_percent = raw.scale_percent.clamp(100, 500);
    config.nla = raw.nla;
    // SAFETY: 同上。
    config.pinned_certificate = unsafe { text(raw.pinned_sha256) }.filter(|pin| !pin.is_empty());
    if !raw.tunnel_argv.is_null() {
        let mut words = Vec::new();
        for index in 0.. {
            // SAFETY: 调用方保证数组以空指针结尾。
            let word = unsafe { *raw.tunnel_argv.add(index) };
            if word.is_null() {
                break;
            }
            // SAFETY: 数组里的每一项都是以 0 结尾的字符串。
            match unsafe { text(word) } {
                Some(word) => words.push(word),
                None => return core::ptr::null_mut(),
            }
        }
        let mut words = words.into_iter();
        let Some(program) = words.next() else {
            return core::ptr::null_mut();
        };
        config.route = Route::Tunnel(TunnelCommand { label: program.clone(), program: program.into(), args: words.map(Into::into).collect(), ..Default::default() });
    }

    let callbacks = Arc::new(Callbacks(callbacks));
    let target = config.target();
    let sink = Bridge { callbacks: Arc::clone(&callbacks), target: target.clone(), rects: Vec::new() };
    let observer = Bridge { callbacks, target, rects: Vec::new() };
    let session = Session::start(Arc::new(IronRdpEngine), config, Box::new(sink), Box::new(observer));
    Box::into_raw(Box::new(FarportRdpSession { session }))
}

/// # Safety
///
/// `session` 为空，或来自 `farport_rdp_start` 且尚未关闭。
unsafe fn with(session: *const FarportRdpSession, action: impl FnOnce(&Session) -> bool) -> bool {
    // SAFETY: 调用方保证指针有效。
    unsafe { session.as_ref() }.is_some_and(|session| action(&session.session))
}

/// 键盘扫描码（Set 1）。`extended` 对应 E0 前缀。没连上时返回 false。
///
/// # Safety
///
/// `session` 必须来自 `farport_rdp_start` 且尚未关闭。以下各输入函数同此。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_key(session: *const FarportRdpSession, code: u8, extended: bool, pressed: bool) -> bool {
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::Key { code, extended, pressed })) }
}

/// Unicode 字符事件。`scalar` 不是合法的 Unicode 标量值时返回 false。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_unicode(session: *const FarportRdpSession, scalar: u32, pressed: bool) -> bool {
    let Some(character) = char::from_u32(scalar) else {
        return false;
    };
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::Unicode { character, pressed })) }
}

/// 鼠标移动，远端桌面的像素坐标。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_mouse_move(session: *const FarportRdpSession, x: u16, y: u16) -> bool {
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::MouseMove { x, y })) }
}

/// 鼠标键：0 左、1 中、2 右、3 后退、4 前进。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_mouse_button(session: *const FarportRdpSession, button: u32, pressed: bool) -> bool {
    let button = match button {
        0 => MouseButton::Left,
        1 => MouseButton::Middle,
        2 => MouseButton::Right,
        3 => MouseButton::X1,
        4 => MouseButton::X2,
        _ => return false,
    };
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::MouseButton { button, pressed })) }
}

/// 滚轮。`delta` 以 120 为一格，正数向上或向右。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_wheel(session: *const FarportRdpSession, horizontal: bool, delta: i16) -> bool {
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::Wheel { horizontal, delta })) }
}

/// 松开所有还按着的键和鼠标键。桌面失去焦点时调用。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_release_all(session: *const FarportRdpSession) -> bool {
    // SAFETY: 见函数说明。
    unsafe { with(session, |session| session.input(InputEvent::ReleaseAll)) }
}

/// 窗口尺寸变了。核心做防抖；没成会经 `on_resize_rolled_back` 报告。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_resize(session: *const FarportRdpSession, width: u16, height: u16, scale_percent: u32) {
    // SAFETY: 见函数说明。
    unsafe {
        with(session, |session| {
            session.resize(width, height, scale_percent);
            true
        })
    };
}

/// 后台时暂停出帧；恢复时先来一次整帧。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_set_paused(session: *const FarportRdpSession, paused: bool) {
    // SAFETY: 见函数说明。
    unsafe {
        with(session, |session| {
            session.set_paused(paused);
            true
        })
    };
}

/// 要求重发一次整帧和当前光标。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_refresh(session: *const FarportRdpSession) {
    // SAFETY: 见函数说明。
    unsafe {
        with(session, |session| {
            session.refresh();
            true
        })
    };
}

/// 正在等重连时立刻重连。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_reconnect_now(session: *const FarportRdpSession) {
    // SAFETY: 见函数说明。
    unsafe {
        with(session, |session| {
            session.reconnect_now();
            true
        })
    };
}

/// 连接记录（JSON 数组，每项 `atMs`、`phase`、`detail`）。返回的字符串用 `farport_rdp_string_free` 释放。
///
/// # Safety
///
/// 同 [`farport_rdp_send_key`]。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_lifecycle_json(session: *const FarportRdpSession) -> *mut c_char {
    // SAFETY: 调用方保证指针有效。
    let Some(session) = (unsafe { session.as_ref() }) else {
        return core::ptr::null_mut();
    };
    let json = serde_json::to_string(&session.session.lifecycle()).unwrap_or_else(|_| "[]".to_owned());
    CString::new(json.replace('\0', " ")).map_or(core::ptr::null_mut(), CString::into_raw)
}

/// # Safety
///
/// `text` 为空，或来自本库返回的字符串，且只释放一次。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_string_free(text: *mut c_char) {
    if !text.is_null() {
        // SAFETY: 调用方保证指针来自 CString::into_raw 且只释放一次。
        drop(unsafe { CString::from_raw(text) });
    }
}

/// 断开并释放。会等会话线程结束，返回后不再有回调，回环端口已关闭。不能在回调里调用。
///
/// # Safety
///
/// `session` 必须来自 `farport_rdp_start`，且只能关一次。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_close(session: *mut FarportRdpSession) {
    if session.is_null() {
        return;
    }
    // SAFETY: 调用方保证指针来自 Box::into_raw 且只释放一次。
    let session = unsafe { Box::from_raw(session) };
    session.session.close();
}
