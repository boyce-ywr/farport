use farport_rdp_core::cert::fingerprint;
use farport_rdp_core::target::{self, Identity, InputSeen, Security, solid};
use std::os::unix::fs::OpenOptionsExt;
use std::io::Write;
use std::time::Duration;

fn main() {
    let identity = Identity::generate();
    let server = target::serve_with(Security::Nla, 0, identity.clone());
    let port = server.port;
    let pin = fingerprint(&server.certificate_der);
    let mut secret = std::fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open("password").unwrap();
    secret.write_all(target::PASSWORD.as_bytes()).unwrap();
    std::fs::write("ready", format!("{port} {pin}\n")).unwrap();
    server.display.send(solid(64, 128, 200, 100, [0x10, 0x80, 0xf0, 0xff])).unwrap();
    let wait = Duration::from_secs(20);
    for expected in [
        InputSeen::KeyPressed { code: 0x1d, extended: false },
        InputSeen::KeyPressed { code: 0x2e, extended: false },
        InputSeen::KeyReleased { code: 0x2e, extended: false },
        InputSeen::KeyReleased { code: 0x1d, extended: false },
        InputSeen::KeyPressed { code: 0x5c, extended: true },
        InputSeen::KeyReleased { code: 0x5c, extended: true },
        InputSeen::MouseButton { x: 512, y: 384, button: "Left".into(), pressed: true },
        InputSeen::MouseButton { x: 512, y: 384, button: "Left".into(), pressed: false },
        InputSeen::VerticalScroll { value: -120 },
        InputSeen::KeyPressed { code: 0x1d, extended: false },
        InputSeen::KeyPressed { code: 0x2a, extended: false },
        InputSeen::KeyPressed { code: 0x01, extended: false },
        InputSeen::KeyReleased { code: 0x01, extended: false },
        InputSeen::KeyReleased { code: 0x2a, extended: false },
        InputSeen::KeyReleased { code: 0x1d, extended: false },
    ] {
        assert_eq!(server.next_input(wait, |event| !matches!(event, InputSeen::MouseMove { .. } | InputSeen::Other)), Some(expected));
    }
    if std::env::var_os("SWB_QA_RDP_LOCAL_IME").is_some() {
        for round in ["ABC", "简体拼音"] {
            for code in [0x31, 0x17, 0x23, 0x1e, 0x18, 0x39, 0x1c] {
                assert_eq!(server.next_input(wait, |event| matches!(event, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code, extended: false }), "{round}");
            }
        }
        println!("PASS · 靶机在本机 ABC 与简体拼音下都收到 n i h a o 空格 回车 的扫描码");
    }
    println!("PASS · 靶机收到 Ctrl+C、右 Win 与失焦释放、中心点击、滚轮 -120 和特殊键 Ctrl+Shift+Esc，只读期间的按键与点击没有漏出");
    drop(server);
    std::thread::sleep(Duration::from_millis(1400));
    let server = target::serve_with(Security::Nla, port, identity);
    server.display.send(solid(64, 128, 200, 100, [0xff, 0, 0, 0xff])).unwrap();
    assert_eq!(server.next_input(wait, |event| matches!(event, InputSeen::KeyPressed { .. })), Some(InputSeen::KeyPressed { code: 0x1e, extended: false }));
    println!("PASS · 靶机重启后收到 A 键");
}
