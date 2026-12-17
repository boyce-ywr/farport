//! `ssh -W host:port` 的替身：把标准输入输出接到一条 TCP 连接上。只用标准库。
//!
//! 测试用它证明“RDP 跑在子进程管道上”这条路，不依赖本机有没有 sshd。不进产品安装包。
//! 用法：`tcp-relay 127.0.0.1 3389`。连不上时往标准错误写一行原因，以 1 退出（和 ssh 一样先报错再退）。

use std::io::{Read as _, Write as _};
use std::net::{Shutdown, TcpStream};

fn main() {
    let mut args = std::env::args().skip(1);
    let (Some(host), Some(Ok(port))) = (args.next(), args.next().map(|port| port.parse::<u16>())) else {
        eprintln!("usage: tcp-relay <host> <port>");
        std::process::exit(2);
    };
    let tcp = match TcpStream::connect((host.as_str(), port)) {
        Ok(tcp) => tcp,
        Err(error) => {
            eprintln!("channel 0: open failed: connect failed: {error}");
            std::process::exit(1);
        }
    };
    let _ = tcp.set_nodelay(true);
    let mut upstream = tcp.try_clone().expect("clone socket");
    std::thread::spawn(move || {
        let mut stdin = std::io::stdin().lock();
        let mut buffer = [0u8; 16 * 1024];
        while let Ok(count) = stdin.read(&mut buffer) {
            if count == 0 || upstream.write_all(&buffer[..count]).is_err() {
                break;
            }
        }
        // 任一方向结束就退出，和 `ssh -W` 在对端关闭时的行为一致。
        let _ = upstream.shutdown(Shutdown::Both);
        std::process::exit(0);
    });
    let mut downstream = tcp;
    let mut stdout = std::io::stdout().lock();
    let mut buffer = [0u8; 16 * 1024];
    while let Ok(count) = downstream.read(&mut buffer) {
        if count == 0 || stdout.write_all(&buffer[..count]).is_err() || stdout.flush().is_err() {
            break;
        }
    }
}
