//! 给 Swift 壳用的 C ABI 的最小形状，对应 `include/farport_rdp.h`。
//!
//! 只为回答一个问题：Rust 核心编成静态库后，Swift 能不能连上、拿到脏矩形、发出按键。
//! 接口本身是探针级的，产品接口要重新设计（错误码、重连、剪贴板、声音都没有）。
//!
//! 线程约定：`farport_rdp_connect` 立刻返回，会话在它自己起的线程上跑；所有回调都在那个线程上
//! 被调用，壳自己负责切回主线程。回调返回后传入的指针即失效。

use core::ffi::{CStr, c_char, c_void};
use std::ffi::CString;
use std::sync::Arc;

use ironrdp::client::config::{ConfigBuilder, Destination};
use ironrdp::client::output_channel::output_channel;
use ironrdp::client::rdp::{RdpClient, RdpInputEvent, RdpInputSender, RdpOutputEvent};
use ironrdp::input::{Database, Operation, Scancode};
use ironrdp::pdu::geometry::Rectangle as _;
use ironrdp::pdu::rdp::capability_sets::MajorPlatformType;

/// 头文件与静态库对不上时让壳尽早发现。
pub const ABI_VERSION: u32 = 1;

pub const STATE_CONNECTED: u32 = 1;
pub const STATE_FAILED: u32 = 2;
pub const STATE_CLOSED: u32 = 3;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct FarportRdpCallbacks {
    pub context: *mut c_void,
    /// `detail` 是 UTF-8、以 0 结尾；连上时为空串，失败时是给日志看的英文原因。
    pub on_state: extern "C" fn(context: *mut c_void, state: u32, detail: *const c_char),
    /// 服务器证书过不了系统信任链时调用。返回 `true` 接受。
    pub on_certificate:
        extern "C" fn(context: *mut c_void, der: *const u8, der_len: usize, sha256_hex: *const c_char) -> bool,
    /// 一块脏矩形。`pixels` 是 `width * height` 个紧密排列的 `0x00RRGGBB`；在小端机器上按字节看就是
    /// B、G、R、0，可以整行拷进 BGRA 的 IOSurface。
    pub on_frame: extern "C" fn(
        context: *mut c_void,
        framebuffer_width: u16,
        framebuffer_height: u16,
        x: u16,
        y: u16,
        width: u16,
        height: u16,
        pixels: *const u32,
    ),
}

// 回调里的 context 指针由壳保证可以跨线程使用。
struct SendCallbacks(FarportRdpCallbacks);
unsafe impl Send for SendCallbacks {}
unsafe impl Sync for SendCallbacks {}

pub struct FarportRdpSession {
    input: RdpInputSender,
    keys: std::sync::Mutex<Database>,
    thread: Option<std::thread::JoinHandle<()>>,
}

#[unsafe(no_mangle)]
pub extern "C" fn farport_rdp_abi_version() -> u32 {
    ABI_VERSION
}

/// 开始连接。字符串都是 UTF-8、以 0 结尾；`domain` 可为空指针。参数不合法时返回空指针。
///
/// # Safety
///
/// 字符串指针必须有效；`callbacks.context` 在 `farport_rdp_close` 返回前必须有效。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_connect(
    host: *const c_char,
    port: u16,
    username: *const c_char,
    domain: *const c_char,
    password: *const c_char,
    width: u16,
    height: u16,
    callbacks: FarportRdpCallbacks,
) -> *mut FarportRdpSession {
    // SAFETY: 调用方保证指针有效。
    let text = |pointer: *const c_char| -> Option<String> {
        if pointer.is_null() {
            return None;
        }
        unsafe { CStr::from_ptr(pointer) }.to_str().ok().map(str::to_owned)
    };
    let (Some(host), Some(username), Some(password)) = (text(host), text(username), text(password)) else {
        return core::ptr::null_mut();
    };
    let Ok(destination) = Destination::new(format!("{host}:{port}")) else {
        return core::ptr::null_mut();
    };

    let callbacks = Arc::new(SendCallbacks(callbacks));
    let for_certificate = Arc::clone(&callbacks);
    let mut builder = ConfigBuilder::new()
        .with_destination(destination)
        .with_username(username)
        .with_password(password)
        .with_desktop_width(width)
        .with_desktop_height(height)
        .with_codecs(crate::bitmap_codecs())
        .with_client_build(0)
        .with_client_dir("C:\\Windows\\System32\\mstscax.dll")
        .with_client_name("farport")
        .with_platform(MajorPlatformType::MACINTOSH)
        .with_certificate_validation_callback(Arc::new(move |der: &[u8], _endpoint: &str, _reason: &str| {
            let fingerprint = CString::new(crate::sha256_fingerprint(der)).expect("十六进制里没有 0");
            let callbacks = &for_certificate.0;
            (callbacks.on_certificate)(callbacks.context, der.as_ptr(), der.len(), fingerprint.as_ptr())
        }));
    if let Some(domain) = text(domain).filter(|domain| !domain.is_empty()) {
        builder = builder.with_domain(domain);
    }
    let Ok(config) = builder.build() else {
        return core::ptr::null_mut();
    };

    let (output_tx, mut output_rx) = output_channel(64);
    let client = RdpClient::new(config, output_tx).with_desktop_updates();
    let input = client.input_sender();

    let thread = std::thread::Builder::new()
        .name("farport-rdp".to_owned())
        .spawn(move || {
            let Ok(runtime) = tokio::runtime::Builder::new_current_thread().enable_all().build() else {
                return;
            };
            let pump = async {
                let report = |state: u32, detail: &str| {
                    let detail = CString::new(detail.replace('\0', " ")).expect("已去掉 0");
                    (callbacks.0.on_state)(callbacks.0.context, state, detail.as_ptr());
                };
                while let Some(event) = output_rx.recv().await {
                    match event {
                        RdpOutputEvent::Connected => report(STATE_CONNECTED, ""),
                        RdpOutputEvent::ConnectionFailure(error) => report(STATE_FAILED, &format!("{error:#}")),
                        RdpOutputEvent::Terminated(result) => {
                            match result {
                                Ok(_) => report(STATE_CLOSED, ""),
                                Err(error) => report(STATE_FAILED, &format!("{error:#}")),
                            }
                            break;
                        }
                        RdpOutputEvent::DesktopUpdate(update) => {
                            let region = update.region();
                            (callbacks.0.on_frame)(
                                callbacks.0.context,
                                update.width().get(),
                                update.height().get(),
                                region.left,
                                region.top,
                                region.width(),
                                region.height(),
                                update.buffer().as_ptr(),
                            );
                        }
                        _ => {}
                    }
                }
            };
            runtime.block_on(async { tokio::join!(client.run(), pump) });
        });
    let Ok(thread) = thread else {
        return core::ptr::null_mut();
    };

    Box::into_raw(Box::new(FarportRdpSession {
        input,
        keys: std::sync::Mutex::new(Database::new()),
        thread: Some(thread),
    }))
}

/// 发一个键盘扫描码（Set 1）。`extended` 对应 E0 前缀。
///
/// # Safety
///
/// `session` 必须来自 `farport_rdp_connect` 且尚未关闭。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_send_scancode(
    session: *mut FarportRdpSession,
    code: u8,
    extended: bool,
    pressed: bool,
) -> bool {
    // SAFETY: 调用方保证指针有效。
    let Some(session) = (unsafe { session.as_ref() }) else {
        return false;
    };
    let scancode = Scancode::from_u8(extended, code);
    let operation = if pressed {
        Operation::KeyPressed(scancode)
    } else {
        Operation::KeyReleased(scancode)
    };
    let events = session
        .keys
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .apply([operation]);
    session.input.try_send(RdpInputEvent::FastPath(events)).is_ok()
}

/// 断开并释放。会等会话线程结束，所以返回后不会再有回调。
///
/// # Safety
///
/// `session` 必须来自 `farport_rdp_connect`，且只能关一次。不能在回调里调用。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn farport_rdp_close(session: *mut FarportRdpSession) {
    if session.is_null() {
        return;
    }
    // SAFETY: 调用方保证指针来自 Box::into_raw 且只释放一次。
    let mut session = unsafe { Box::from_raw(session) };
    session.input.request_close();
    if let Some(thread) = session.thread.take() {
        let _ = thread.join();
    }
}

/// 进程内靶机的 C 接口，只给冒烟程序用。
#[cfg(feature = "test-target")]
pub mod test_target {
    use core::ffi::{CStr, c_char};
    use std::sync::Mutex;
    use std::sync::mpsc;

    use ironrdp::server::DisplayUpdate;
    use tokio::net::TcpListener;
    use tokio::sync::mpsc::UnboundedSender;

    use crate::target::{DOMAIN, InputSeen, PASSWORD, Security, Target, USER, solid, target};

    pub struct FarportRdpTestTarget {
        port: u16,
        display: UnboundedSender<DisplayUpdate>,
        keys: Mutex<mpsc::Receiver<InputSeen>>,
    }

    static USER_C: &CStr = c"alice";
    static PASSWORD_C: &CStr = c"correct horse";
    static DOMAIN_C: &CStr = c"CORP";

    /// 在回环地址上起一个开了 NLA 的靶机，只服务一条连接。
    #[unsafe(no_mangle)]
    pub extern "C" fn farport_rdp_test_target_start() -> *mut FarportRdpTestTarget {
        debug_assert_eq!(
            (USER_C.to_str(), PASSWORD_C.to_str(), DOMAIN_C.to_str()),
            (Ok(USER), Ok(PASSWORD), Ok(DOMAIN))
        );
        let (ready_tx, ready_rx) = mpsc::channel();
        let (keys_tx, keys_rx) = mpsc::channel();
        std::thread::spawn(move || {
            let Target {
                mut server,
                display,
                mut input,
                ..
            } = target(Security::Nla);
            let runtime = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
                .expect("运行时");
            runtime.block_on(async move {
                let listener = TcpListener::bind(("127.0.0.1", 0)).await.expect("绑定");
                let port = listener.local_addr().expect("地址").port();
                ready_tx.send((port, display.clone())).expect("通知");
                let forward = async {
                    while let Some(seen) = input.recv().await {
                        if keys_tx.send(seen).is_err() {
                            break;
                        }
                    }
                };
                let serve = async {
                    let (stream, _) = listener.accept().await.expect("接受连接");
                    let _ = server.run_connection(stream).await;
                };
                tokio::join!(serve, forward);
                drop(display);
            });
        });
        let Ok((port, display)) = ready_rx.recv() else {
            return core::ptr::null_mut();
        };
        Box::into_raw(Box::new(FarportRdpTestTarget {
            port,
            display,
            keys: Mutex::new(keys_rx),
        }))
    }

    /// # Safety
    ///
    /// `target` 必须来自 `farport_rdp_test_target_start`。
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn farport_rdp_test_target_port(target: *const FarportRdpTestTarget) -> u16 {
        // SAFETY: 调用方保证指针有效。
        unsafe { target.as_ref() }.map_or(0, |target| target.port)
    }

    #[unsafe(no_mangle)]
    pub extern "C" fn farport_rdp_test_target_username() -> *const c_char {
        USER_C.as_ptr()
    }

    #[unsafe(no_mangle)]
    pub extern "C" fn farport_rdp_test_target_password() -> *const c_char {
        PASSWORD_C.as_ptr()
    }

    #[unsafe(no_mangle)]
    pub extern "C" fn farport_rdp_test_target_domain() -> *const c_char {
        DOMAIN_C.as_ptr()
    }

    /// 在远端桌面上画一块纯色矩形。
    ///
    /// # Safety
    ///
    /// `target` 必须来自 `farport_rdp_test_target_start`。
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn farport_rdp_test_target_fill(
        target: *const FarportRdpTestTarget,
        x: u16,
        y: u16,
        width: u16,
        height: u16,
        red: u8,
        green: u8,
        blue: u8,
    ) -> bool {
        // SAFETY: 调用方保证指针有效。
        let Some(target) = (unsafe { target.as_ref() }) else {
            return false;
        };
        target
            .display
            .send(solid(x, y, width, height, [blue, green, red, 0xff]))
            .is_ok()
    }

    /// 等靶机收到下一个按键，最多等 `timeout_ms`。返回扫描码；高位 0x100 表示按下，0x200 表示带 E0 前缀；
    /// 超时返回 -1。
    ///
    /// # Safety
    ///
    /// `target` 必须来自 `farport_rdp_test_target_start`。
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn farport_rdp_test_target_next_key(
        target: *const FarportRdpTestTarget,
        timeout_ms: u32,
    ) -> i32 {
        // SAFETY: 调用方保证指针有效。
        let Some(target) = (unsafe { target.as_ref() }) else {
            return -1;
        };
        let keys = target.keys.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        match keys.recv_timeout(core::time::Duration::from_millis(u64::from(timeout_ms))) {
            Ok(InputSeen::KeyPressed { code, extended }) => i32::from(code) | 0x100 | if extended { 0x200 } else { 0 },
            Ok(InputSeen::KeyReleased { code, extended }) => i32::from(code) | if extended { 0x200 } else { 0 },
            _ => -1,
        }
    }

    /// # Safety
    ///
    /// `target` 必须来自 `farport_rdp_test_target_start`，且只能释放一次。
    #[unsafe(no_mangle)]
    pub unsafe extern "C" fn farport_rdp_test_target_free(target: *mut FarportRdpTestTarget) {
        if !target.is_null() {
            // SAFETY: 调用方保证指针来自 Box::into_raw 且只释放一次。
            drop(unsafe { Box::from_raw(target) });
        }
    }
}
