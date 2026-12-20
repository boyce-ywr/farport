//! 进程内靶机（IronRDP 自带服务端，开 NLA）做成独立程序：在回环地址上监听，把收到的每个键盘、
//! 鼠标事件按时间打印到标准输出。实机验证 Windows 壳的按键路径（尤其是捕获系统快捷键）时用：
//! 壳连上它，在本机按键，看这里收到的是不是对应的扫描码。不进产品。
//!
//! ```text
//! cargo run --release --locked --features test-target --example rdp-target -- 33890
//! ```
//!
//! 启动后打印一行 `ready port=<端口> sha256=<证书指纹> user=alice domain=CORP`，密码是
//! [`farport_rdp_core::target::PASSWORD`]（测试用的公开常量）。画面是一块灰底加一块橙色方块。

use std::time::{Duration, Instant};

use farport_rdp_core::cert::fingerprint;
use farport_rdp_core::target::{self, InputSeen, Security, solid};

fn main() {
    let port = std::env::args().nth(1).and_then(|port| port.parse().ok()).unwrap_or(0);
    let server = target::serve(Security::Nla, port);
    println!("ready port={} sha256={} user={} domain={}", server.port, fingerprint(&server.certificate_der), target::USER, target::DOMAIN);
    server.display.send(solid(0, 0, target::WIDTH, target::HEIGHT, [0x40, 0x40, 0x40, 0xff])).unwrap();
    server.display.send(solid(64, 128, 200, 100, [0x10, 0x80, 0xf0, 0xff])).unwrap();
    let started = Instant::now();
    loop {
        let Some(event) = server.next_input(Duration::from_secs(3600), |event| !matches!(event, InputSeen::MouseMove { .. })) else { continue };
        let at = started.elapsed().as_millis();
        match event {
            InputSeen::KeyPressed { code, extended } => println!("[{at:>8}ms] key down {}{code:#04x}", if extended { "E0 " } else { "" }),
            InputSeen::KeyReleased { code, extended } => println!("[{at:>8}ms] key up   {}{code:#04x}", if extended { "E0 " } else { "" }),
            other => println!("[{at:>8}ms] {other:?}"),
        }
    }
}
