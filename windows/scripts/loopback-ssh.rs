//! 测试用的 ssh.exe 替身：不联网，把 Farport 交给 ssh 的远端命令直接在本机执行，用来在一台 Windows 上实测
//! “目标是 Windows OpenSSH 主机”的代码路径（附件上传等），不需要第二台机器或额外的 SSH 账号。
//!
//! 行为按 Windows 版 sshd 的做法模拟：
//! - `-s <主机> sftp`：运行系统自带的 `sftp-server.exe`（与 sshd 的 SFTP 子系统是同一个程序）。
//! - `-W <目标>:<端口>`：标准输入输出接到本机到该目标的 TCP 连接（远程桌面经 SSH 通道的路径），连不上时像 ssh 一样报错退出。
//! - 其余远端命令：默认 Shell 为 cmd 时执行 `cmd.exe /c "<命令>"`；环境变量 `FARPORT_LOOPBACK_SHELL=powershell`
//!   时执行 `powershell.exe -c "<命令>"`（命令里的双引号转义为 `\"`），对应把 DefaultShell 设为 PowerShell 的主机。
//!
//! 只在测试构建里生效：`cargo test` 时由环境变量 `FARPORT_TEST_SSH` 指向本程序（见 `src/ssh.rs` 的 `ssh_exe`）。
//! 编译：`rustc windows\scripts\loopback-ssh.rs -o loopback-ssh.exe`
use std::io::{Read, Write};
use std::os::windows::process::CommandExt;
use std::process::{exit, Command};

/// `-W`：把标准输入输出接到一条 TCP 连接上，任一方向结束就退出。
fn forward(target: &str) -> ! {
    let (host, port) = match target.rsplit_once(':') { Some((host, port)) => (host.trim_start_matches('[').trim_end_matches(']'), port), None => { eprintln!("loopback-ssh: -W 需要 主机:端口"); exit(255) } };
    let tcp = match std::net::TcpStream::connect((host, port.parse::<u16>().unwrap_or(0))) {
        Ok(tcp) => tcp,
        Err(error) => { eprintln!("channel 0: open failed: connect failed: {error}"); exit(255) }
    };
    let _ = tcp.set_nodelay(true);
    let mut upstream = tcp.try_clone().expect("clone socket");
    std::thread::spawn(move || {
        let (mut stdin, mut buffer) = (std::io::stdin().lock(), [0u8; 16 * 1024]);
        while let Ok(count) = stdin.read(&mut buffer) { if count == 0 || upstream.write_all(&buffer[..count]).is_err() { break; } }
        let _ = upstream.shutdown(std::net::Shutdown::Write);
    });
    let (mut downstream, mut stdout, mut buffer) = (tcp, std::io::stdout().lock(), [0u8; 64 * 1024]);
    while let Ok(count) = downstream.read(&mut buffer) { if count == 0 || stdout.write_all(&buffer[..count]).and_then(|()| stdout.flush()).is_err() { break; } }
    exit(0)
}

fn main() {
    let mut arguments = std::env::args().skip(1);
    let (mut subsystem, mut positional) = (false, Vec::new());
    while let Some(argument) = arguments.next() {
        match argument.as_str() {
            "-o" | "-p" | "-l" | "-i" | "-J" | "-F" => { arguments.next(); }
            "-s" => subsystem = true,
            "-W" => if let Some(target) = arguments.next() { forward(&target) },
            flag if flag.starts_with('-') && positional.is_empty() => {}
            _ => positional.push(argument),
        }
    }
    if positional.len() < 2 { eprintln!("loopback-ssh: 需要主机和远端命令"); exit(255); }
    let remote = positional[1..].join(" ");
    let system = std::env::var("SystemRoot").unwrap_or_else(|_| "C:\\Windows".into());
    let mut command = if subsystem && remote == "sftp" {
        Command::new(format!("{system}\\System32\\OpenSSH\\sftp-server.exe"))
    } else if std::env::var("FARPORT_LOOPBACK_SHELL").is_ok_and(|shell| shell.eq_ignore_ascii_case("powershell")) {
        let mut command = Command::new(format!("{system}\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"));
        command.raw_arg(format!("-c \"{}\"", remote.replace('"', "\\\"")));
        command
    } else {
        let mut command = Command::new(format!("{system}\\System32\\cmd.exe"));
        command.raw_arg(format!("/c \"{remote}\""));
        command
    };
    match command.status() {
        Ok(status) => exit(status.code().unwrap_or(255)),
        Err(error) => { eprintln!("loopback-ssh: {error}"); exit(255) }
    }
}
