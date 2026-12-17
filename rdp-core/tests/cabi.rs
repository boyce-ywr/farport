//! C 接口：照着头文件的用法（指针、回调、以 0 结尾的字符串）连进程内靶机。
//! 头文件本身和 Rust 这边对不对得上，由 `scripts/check-rdp-core.sh` 里的 C 程序核对。

mod common;

use core::ffi::{CStr, c_char, c_void};
use std::ffi::CString;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use farport_rdp_core::cabi::*;
use farport_rdp_core::target::{self, DOMAIN, HEIGHT, InputSeen, PASSWORD, Security, USER, WIDTH, solid};

#[derive(Default)]
struct Seen {
    states: Vec<(u32, String)>,
    frames: Vec<(u32, bool, Vec<FarportRdpRect>)>,
    pixels: Vec<u32>,
    size: (u16, u16),
    statuses: Vec<FarportRdpStatus>,
    pointers: usize,
}

extern "C" fn on_state(context: *mut c_void, state: u32, json: *const c_char) {
    let seen = unsafe { &*(context as *const Mutex<Seen>) };
    let json = unsafe { CStr::from_ptr(json) }.to_str().unwrap().to_owned();
    seen.lock().unwrap().states.push((state, json));
}

extern "C" fn on_frame(context: *mut c_void, sequence: u32, full: bool, width: u16, height: u16, framebuffer: *const u32, rects: *const FarportRdpRect, count: usize) {
    let seen = unsafe { &*(context as *const Mutex<Seen>) };
    let rects = unsafe { core::slice::from_raw_parts(rects, count) }.to_vec();
    let source = unsafe { core::slice::from_raw_parts(framebuffer, usize::from(width) * usize::from(height)) };
    let mut seen = seen.lock().unwrap();
    if seen.size != (width, height) {
        seen.size = (width, height);
        seen.pixels = vec![0; source.len()];
    }
    // 像 Swift 壳那样只拷脏矩形。
    for rect in &rects {
        for row in 0..usize::from(rect.height) {
            let start = (usize::from(rect.y) + row) * usize::from(width) + usize::from(rect.x);
            seen.pixels[start..start + usize::from(rect.width)].copy_from_slice(&source[start..start + usize::from(rect.width)]);
        }
    }
    seen.frames.push((sequence, full, rects));
}

extern "C" fn on_pointer(context: *mut c_void, _kind: u32, _width: u16, _height: u16, _x: u16, _y: u16, _rgba: *const u8) {
    let seen = unsafe { &*(context as *const Mutex<Seen>) };
    seen.lock().unwrap().pointers += 1;
}

extern "C" fn on_status(context: *mut c_void, status: *const FarportRdpStatus) {
    let seen = unsafe { &*(context as *const Mutex<Seen>) };
    seen.lock().unwrap().statuses.push(unsafe { *status });
}

extern "C" fn on_rollback(_: *mut c_void, _: u16, _: u16) {}

fn wait(seen: &Mutex<Seen>, what: &str, done: impl Fn(&Seen) -> bool) {
    let deadline = Instant::now() + Duration::from_secs(30);
    while !done(&seen.lock().unwrap()) {
        assert!(Instant::now() < deadline, "等“{what}”超时：{:?}", seen.lock().unwrap().states);
        std::thread::sleep(Duration::from_millis(5));
    }
}

struct Strings {
    address: CString,
    user: CString,
    domain: CString,
    password: CString,
    pin: Option<CString>,
}

fn start(seen: &Mutex<Seen>, strings: &Strings, port: u16, tunnel: Option<&[*const c_char]>) -> *mut FarportRdpSession {
    let config = FarportRdpConfig {
        address: strings.address.as_ptr(),
        port,
        username: strings.user.as_ptr(),
        domain: strings.domain.as_ptr(),
        password: strings.password.as_ptr(),
        width: WIDTH,
        height: HEIGHT,
        scale_percent: 100,
        nla: true,
        pinned_sha256: strings.pin.as_ref().map_or(core::ptr::null(), |pin| pin.as_ptr()),
        tunnel_argv: tunnel.map_or(core::ptr::null(), <[_]>::as_ptr),
    };
    let callbacks = FarportRdpCallbacks { context: seen as *const Mutex<Seen> as *mut c_void, on_state, on_frame, on_pointer, on_status, on_resize_rolled_back: on_rollback };
    unsafe { farport_rdp_start(&config, callbacks) }
}

fn strings(password: &str, pin: Option<&str>) -> Strings {
    Strings { address: CString::new("127.0.0.1").unwrap(), user: CString::new(USER).unwrap(), domain: CString::new(DOMAIN).unwrap(), password: CString::new(password).unwrap(), pin: pin.map(|pin| CString::new(pin).unwrap()) }
}

#[test]
fn a_shell_can_confirm_the_certificate_connect_draw_and_type_through_the_c_interface() {
    assert_eq!(farport_rdp_abi_version(), ABI_VERSION);
    let running = target::serve(Security::Nla, 0);

    // 第一次：没有记录的证书。状态回调给出 failed，JSON 里带指纹和中文提示。
    let seen = Mutex::new(Seen::default());
    let session = start(&seen, &strings(PASSWORD, None), running.port, None);
    assert!(!session.is_null());
    wait(&seen, "证书待确认", |seen| seen.states.iter().any(|(state, _)| *state == STATE_FAILED));
    let json: serde_json::Value = serde_json::from_str(&seen.lock().unwrap().states.last().unwrap().1).unwrap();
    assert_eq!(json["state"], "failed");
    assert_eq!(json["failure"]["kind"], "certificateUnknown");
    assert_eq!(json["message"], "这台主机的证书需要你确认。");
    let sha256 = json["certificate"]["sha256"].as_str().unwrap().to_owned();
    assert_eq!(sha256, farport_rdp_core::cert::fingerprint(&running.certificate_der));
    unsafe { farport_rdp_close(session) };

    // 第二次：带着确认过的指纹。
    let seen = Mutex::new(Seen::default());
    let session = start(&seen, &strings(PASSWORD, Some(&sha256)), running.port, None);
    wait(&seen, "连上", |seen| seen.states.iter().any(|(state, _)| *state == STATE_CONNECTED));
    {
        let seen = seen.lock().unwrap();
        assert_eq!(seen.states.first().map(|(state, _)| *state), Some(STATE_CONNECTING));
        let json: serde_json::Value = serde_json::from_str(&seen.states.last().unwrap().1).unwrap();
        assert_eq!((json["state"].as_str(), json["width"].as_u64(), json["nla"].as_bool()), (Some("connected"), Some(u64::from(WIDTH)), Some(true)));
    }

    // 远端画一块红色；壳按脏矩形拷出来，0x00RRGGBB。
    running.display.send(solid(32, 48, 128, 64, [0x00, 0x00, 0xff, 0xff])).unwrap();
    wait(&seen, "画面", |seen| seen.size == (WIDTH, HEIGHT) && (seen.pixels[48 * usize::from(WIDTH) + 32] >> 16) & 0xff > 0xe0 && seen.pixels[48 * usize::from(WIDTH) + 32] & 0xffff < 0x2020);
    assert!(seen.lock().unwrap().frames[0].1, "第一帧是整帧");

    // 输入：扫描码、Unicode、鼠标。
    unsafe {
        assert!(farport_rdp_send_key(session, 0x1e, false, true));
        assert!(farport_rdp_send_key(session, 0x1e, false, false));
        assert!(farport_rdp_send_mouse_move(session, 200, 100));
        assert!(farport_rdp_send_mouse_button(session, 2, true));
        assert!(farport_rdp_send_mouse_button(session, 2, false));
        assert!(farport_rdp_send_wheel(session, false, 120));
        assert!(farport_rdp_release_all(session));
        assert!(!farport_rdp_send_mouse_button(session, 9, true), "不认识的鼠标键");
        assert!(!farport_rdp_send_unicode(session, 0xD800, true), "不是合法的 Unicode 标量值");
    }
    assert_eq!(running.next_input(Duration::from_secs(20), |seen| matches!(seen, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1e, extended: false }));
    assert_eq!(
        running.next_input(Duration::from_secs(20), |seen| matches!(seen, InputSeen::MouseButton { .. })),
        Some(InputSeen::MouseButton { x: 200, y: 100, button: "Right".into(), pressed: true })
    );
    assert_eq!(running.next_input(Duration::from_secs(20), |seen| matches!(seen, InputSeen::VerticalScroll { .. })), Some(InputSeen::VerticalScroll { value: 120 }));

    wait(&seen, "统计", |seen| !seen.statuses.is_empty());
    let status = seen.lock().unwrap().statuses[0];
    assert_eq!((status.width, status.height), (WIDTH, HEIGHT));
    assert_eq!((status.link_kbps, status.received_kbps), (-1, -1), "拿不到的项是 -1");

    // 连接记录是 JSON；字符串由库分配、库释放。
    let log = unsafe { farport_rdp_lifecycle_json(session) };
    let text = unsafe { CStr::from_ptr(log) }.to_str().unwrap().to_owned();
    unsafe { farport_rdp_string_free(log) };
    let entries: Vec<serde_json::Value> = serde_json::from_str(&text).unwrap();
    assert!(entries.iter().any(|entry| entry["phase"] == "connected"), "{text}");
    assert!(!text.contains(PASSWORD));

    // close 返回后不再有回调。
    unsafe { farport_rdp_close(session) };
    let (states, frames) = { let seen = seen.lock().unwrap(); (seen.states.len(), seen.frames.len()) };
    assert_eq!(seen.lock().unwrap().states.last().map(|(state, _)| *state), Some(STATE_CLOSED));
    running.display.send(solid(0, 0, 64, 64, [0xff; 4])).unwrap();
    std::thread::sleep(Duration::from_millis(200));
    let seen = seen.lock().unwrap();
    assert_eq!((seen.states.len(), seen.frames.len()), (states, frames));
}

#[test]
fn a_tunnel_command_line_is_taken_as_a_null_terminated_argv() {
    let running = target::serve(Security::Nla, 0);
    let sha256 = farport_rdp_core::cert::fingerprint(&running.certificate_der);
    let words = [CString::new(env!("CARGO_BIN_EXE_tcp-relay")).unwrap(), CString::new("127.0.0.1").unwrap(), CString::new(running.port.to_string()).unwrap()];
    let argv = [words[0].as_ptr(), words[1].as_ptr(), words[2].as_ptr(), core::ptr::null()];
    let seen = Mutex::new(Seen::default());
    // 目标端口随便填：字节实际走通道子进程。
    let session = start(&seen, &strings(PASSWORD, Some(&sha256)), 3389, Some(&argv));
    wait(&seen, "经通道连上", |seen| seen.states.iter().any(|(state, _)| *state == STATE_CONNECTED));
    wait(&seen, "流量统计", |seen| seen.statuses.iter().any(|status| status.received_kbps >= 0));
    unsafe { farport_rdp_close(session) };
}

#[test]
fn invalid_arguments_are_rejected_without_starting_anything() {
    let seen = Mutex::new(Seen::default());
    assert!(unsafe { farport_rdp_start(core::ptr::null(), FarportRdpCallbacks { context: core::ptr::null_mut(), on_state, on_frame, on_pointer, on_status, on_resize_rolled_back: on_rollback }) }.is_null());
    assert!(start(&seen, &strings(PASSWORD, None), 0, None).is_null(), "端口 0");
    let mut empty = strings(PASSWORD, None);
    empty.address = CString::new("").unwrap();
    assert!(start(&seen, &empty, 3389, None).is_null(), "空地址");
    let argv = [core::ptr::null()];
    assert!(start(&seen, &strings(PASSWORD, None), 3389, Some(&argv)).is_null(), "空的通道命令行");
    unsafe {
        assert!(!farport_rdp_send_key(core::ptr::null(), 1, false, true));
        farport_rdp_close(core::ptr::null_mut());
        farport_rdp_string_free(core::ptr::null_mut());
    }
    assert!(seen.lock().unwrap().states.is_empty());
}
