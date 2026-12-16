//! 测试用的 ssh.exe 替身：不联网，把 Farport 交给 ssh 的远端命令直接在本机执行，用来在一台 Windows 上实测
//! “目标是 Windows OpenSSH 主机”的代码路径（附件上传等），不需要第二台机器或额外的 SSH 账号。
//!
//! 行为按 Windows 版 sshd 的做法模拟：
//! - `-s <主机> sftp`：运行系统自带的 `sftp-server.exe`（与 sshd 的 SFTP 子系统是同一个程序）。
//! - 其余远端命令：默认 Shell 为 cmd 时执行 `cmd.exe /c "<命令>"`；环境变量 `FARPORT_LOOPBACK_SHELL=powershell`
//!   时执行 `powershell.exe -c "<命令>"`（命令里的双引号转义为 `\"`），对应把 DefaultShell 设为 PowerShell 的主机。
//!
//! 只在测试构建里生效：`cargo test` 时由环境变量 `FARPORT_TEST_SSH` 指向本程序（见 `src/ssh.rs` 的 `ssh_exe`）。
//! 编译：`rustc windows\scripts\loopback-ssh.rs -o loopback-ssh.exe`
use std::os::windows::process::CommandExt;
use std::process::{exit, Command};

fn main() {
    let mut arguments = std::env::args().skip(1);
    let (mut subsystem, mut positional) = (false, Vec::new());
    while let Some(argument) = arguments.next() {
        match argument.as_str() {
            "-o" | "-p" | "-l" | "-i" | "-J" | "-F" => { arguments.next(); }
            "-s" => subsystem = true,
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
