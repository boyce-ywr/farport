//! 调用系统 OpenSSH。Windows 自带的 OpenSSH 不支持 ControlMaster，每次后台命令都是独立连接。
use crate::store::{self, Failure, Host};
use std::io::{Read, Write};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

pub type Cancel = Arc<AtomicBool>;
pub const CANCELLED: &str = "操作已取消。";

pub fn ssh_exe() -> PathBuf {
    // 测试构建可用 FARPORT_TEST_SSH 换成 scripts/loopback-ssh.rs 编译出的替身，在本机实测“目标是 Windows 主机”的路径；正式构建不含这一行。
    #[cfg(test)]
    if let Some(path) = std::env::var_os("FARPORT_TEST_SSH") { return PathBuf::from(path); }
    let system = PathBuf::from(std::env::var_os("SystemRoot").unwrap_or_else(|| "C:\\Windows".into())).join("System32\\OpenSSH\\ssh.exe");
    if system.exists() { system } else { PathBuf::from("ssh.exe") }
}

/// POSIX Shell 单引号引用。
pub fn quote(value: &str) -> String { format!("'{}'", value.replace('\'', "'\"'\"'")) }

fn expand_home(path: &str) -> String {
    match (path.strip_prefix("~/").or_else(|| path.strip_prefix("~\\")), std::env::var("USERPROFILE")) {
        (Some(rest), Ok(home)) => format!("{home}\\{rest}"),
        _ => path.to_string(),
    }
}

/// 与目标无关的选项：配置文件、超时、主机密钥记录。`interactive` 为终端标签：主机密钥与密码在终端内询问；后台命令没有终端，由 askpass 处理提示。
fn common_options(host: &Host, interactive: bool) -> Result<Vec<String>, Failure> {
    host.validate()?;
    let known = store::known_hosts()?;
    let mut args: Vec<String> = Vec::new();
    if let Some(config) = host.extra.get("configFile").and_then(|v| v.as_str()) { args.extend(["-F".into(), config.into()]); }
    for option in [
        "ConnectTimeout=15", "ConnectionAttempts=1", "ServerAliveInterval=15", "ServerAliveCountMax=3",
        "StrictHostKeyChecking=ask", "UpdateHostKeys=no", "ForwardAgent=no", "NumberOfPasswordPrompts=2", "LogLevel=ERROR",
    ] {
        args.extend(["-o".into(), option.into()]);
    }
    args.extend(["-o".into(), format!("UserKnownHostsFile=\"{}\"", known.display())]);
    if !interactive && std::env::var_os("FARPORT_ASKPASS_DISABLED").is_some() { args.extend(["-o".into(), "BatchMode=yes".into()]); }
    Ok(args)
}

pub fn options(host: &Host, interactive: bool) -> Result<Vec<String>, Failure> {
    if !host.has_ssh() { return Err("此主机未配置 SSH。".into()); }
    let mut args = common_options(host, interactive)?;
    args.extend(["-p".into(), host.port.to_string()]);
    if !host.username.is_empty() { args.extend(["-l".into(), host.username.clone()]); }
    if !host.identity_file.is_empty() { args.extend(["-i".into(), expand_home(&host.identity_file), "-o".into(), "IdentitiesOnly=yes".into()]); }
    if !host.jump_host.is_empty() { args.extend(["-J".into(), host.jump_host.clone()]); }
    Ok(args)
}

/// 远程桌面经 SSH 通道时的 ssh 参数：`… -W 目标:端口 <经谁>`，进程的标准输入输出就是到目标端口的字节流。
/// `route` 为 `ssh` 时经这台主机自己（沿用它的端口、用户、密钥和跳板）；为 `jump` 时只到跳板机为止，
/// 跳板机的认证和终端里一样用 ssh 的默认身份（配置文件、Agent），不套用目标主机的密钥。
pub fn desktop_tunnel(host: &Host, route: &str, target: &str, port: u16) -> Result<Vec<String>, Failure> {
    let forward = if target.contains(':') { format!("[{target}]:{port}") } else { format!("{target}:{port}") };
    let relay = ["-T".to_string(), "-o".into(), "ClearAllForwardings=yes".into(), "-W".into(), forward];
    match route {
        "ssh" => {
            if !host.has_ssh() { return Err("此主机未配置 SSH，不能经它的 SSH 通道连接桌面。请把连接路径改为直连或经跳板机。".into()); }
            let mut args = options(host, false)?;
            args.extend(relay);
            args.push(host.address.clone());
            Ok(args)
        }
        "jump" => {
            let hops: Vec<&str> = host.jump_host.split(',').map(str::trim).filter(|hop| !hop.is_empty()).collect();
            let Some((last, earlier)) = hops.split_last() else { return Err("这台主机没有填写跳板机，不能经跳板机连接桌面。".into()) };
            let mut args = common_options(host, false)?;
            if !earlier.is_empty() { args.extend(["-J".into(), earlier.join(",")]); }
            args.extend(relay);
            // 跳板机写作 [用户@]主机[:端口]：用 ssh:// 形式交给 ssh，端口和用户不用自己拆。
            args.push(format!("ssh://{last}"));
            Ok(args)
        }
        _ => Err("连接路径不正确。".into()),
    }
}

/// 后台 ssh 进程的环境：没有控制台，认证提示经 askpass 交给主窗口显示。
pub fn background(command: &mut Command, host: &Host) {
    use std::os::windows::process::CommandExt;
    command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    if std::env::var_os("FARPORT_ASKPASS_DISABLED").is_none() { command.envs(crate::askpass::environment(&host.id, &host.name)); }
}

/// 结束进程及其子进程（ssh 可能正挂着 askpass 提示窗口）。
pub fn kill_tree(child: &mut std::process::Child) {
    use std::os::windows::process::CommandExt;
    let _ = Command::new("taskkill").args(["/PID", &child.id().to_string(), "/T", "/F"]).creation_flags(0x0800_0000)
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).status();
    let _ = child.kill();
    let _ = child.wait();
}

pub fn kill_pid(pid: u32) {
    use std::os::windows::process::CommandExt;
    let _ = Command::new("taskkill").args(["/PID", &pid.to_string(), "/T", "/F"]).creation_flags(0x0800_0000)
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).status();
}

#[repr(C)]
struct JobLimits {
    per_process_time: i64, per_job_time: i64, flags: u32, minimum_working_set: usize, maximum_working_set: usize,
    active_processes: u32, affinity: usize, priority: u32, scheduling: u32, io: [u64; 6],
    process_memory: usize, job_memory: usize, peak_process_memory: usize, peak_job_memory: usize,
}
#[link(name = "kernel32")]
extern "system" {
    fn CreateJobObjectW(attributes: *const std::ffi::c_void, name: *const u16) -> isize;
    fn SetInformationJobObject(job: isize, class: u32, information: *const JobLimits, length: u32) -> i32;
    fn AssignProcessToJobObject(job: isize, process: isize) -> i32;
}

/// 让长时间运行的后台进程（隧道、监控连接）随本程序结束：把它放进一个“句柄关闭即结束”的作业对象。
/// 作业句柄在本程序存活期间一直持有；程序退出或崩溃时由系统关闭，作业内的进程随之结束。
pub fn bind_lifetime(child: &std::process::Child) {
    use std::os::windows::io::AsRawHandle;
    static JOB: std::sync::OnceLock<isize> = std::sync::OnceLock::new();
    let job = *JOB.get_or_init(|| unsafe {
        let job = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if job != 0 {
            let mut limits: JobLimits = std::mem::zeroed();
            limits.flags = 0x2000; // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
            SetInformationJobObject(job, 9, &limits, std::mem::size_of::<JobLimits>() as u32); // JobObjectExtendedLimitInformation
        }
        job
    });
    if job != 0 { unsafe { AssignProcessToJobObject(job, child.as_raw_handle() as isize); } }
}

pub struct Output {
    pub stdout: Vec<u8>,
    pub stderr: String,
    pub status: i32,
}

impl Output {
    pub fn text(&self) -> String { String::from_utf8_lossy(&self.stdout).into_owned() }
    pub fn checked(self) -> Result<Output, Failure> {
        if self.status == 0 { return Ok(self); }
        let detail = self.stderr.trim();
        Err(if !detail.is_empty() { detail.to_string() } else if self.status == 255 { "SSH 连接失败：无法连接、连接被对端关闭，或认证未通过。".into() } else { format!("远程命令失败（{}）。", self.status) })
    }
}

/// 运行进程并收集输出；超时或取消时结束进程。
pub fn run_process(mut command: Command, input: Option<Vec<u8>>, timeout: Duration, cancel: Option<&Cancel>) -> Result<Output, Failure> {
    command.stdin(if input.is_some() { Stdio::piped() } else { Stdio::null() }).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = command.spawn().map_err(|e| format!("无法启动 ssh：{e}"))?;
    let writer = input.and_then(|data| child.stdin.take().map(|mut stdin| std::thread::spawn(move || { let _ = stdin.write_all(&data); })));
    let mut stdout = child.stdout.take().unwrap();
    let mut stderr = child.stderr.take().unwrap();
    let out = std::thread::spawn(move || { let mut data = Vec::new(); let _ = stdout.read_to_end(&mut data); data });
    let err = std::thread::spawn(move || { let mut data = Vec::new(); let _ = stderr.read_to_end(&mut data); data });
    let mut deadline = Instant::now() + timeout;
    let status = loop {
        if let Some(status) = child.try_wait().map_err(|e| e.to_string())? { break status; }
        // 等待用户回答认证提示的时间不计入超时。
        if crate::askpass::pending() { deadline += Duration::from_millis(20); }
        let cancelled = cancel.map(|flag| flag.load(Ordering::Relaxed)).unwrap_or(false);
        if cancelled || Instant::now() > deadline {
            kill_tree(&mut child);
            return Err(if cancelled { CANCELLED.into() } else { "操作超时，连接已关闭。请检查网络、跳板机和远端状态。".into() });
        }
        std::thread::sleep(Duration::from_millis(20));
    };
    if let Some(writer) = writer { let _ = writer.join(); }
    let stdout = out.join().unwrap_or_default();
    let stderr = String::from_utf8_lossy(&err.join().unwrap_or_default()).into_owned();
    Ok(Output { stdout, stderr, status: status.code().unwrap_or(-1) })
}

pub fn command(host: &Host, remote: &str) -> Result<Command, Failure> {
    let mut command = Command::new(ssh_exe());
    command.args(options(host, false)?).arg(&host.address).arg(remote);
    background(&mut command, host);
    Ok(command)
}

pub fn run(host: &Host, remote: &str, input: Option<Vec<u8>>, timeout: Duration, cancel: Option<&Cancel>) -> Result<Output, Failure> {
    run_process(command(host, remote)?, input, timeout, cancel)
}

/// 在远端 `/bin/sh` 中执行脚本。
pub fn sh(host: &Host, script: &str, input: Option<Vec<u8>>, timeout: Duration, cancel: Option<&Cancel>) -> Result<Output, Failure> {
    run(host, &format!("/bin/sh -c {}", quote(script)), input, timeout, cancel)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn host(extra: &str) -> Host {
        serde_json::from_str(&format!(r#"{{"id":"1","name":"h","address":"web.example","port":2222,"username":"deploy","group":"g","identityFile":"C:\\keys\\id","jumpHost":"","prefersTmux":false,"lastSession":"","color":"mint"{extra}}}"#)).unwrap()
    }
    fn tail(args: &[String], count: usize) -> Vec<&str> { args[args.len() - count..].iter().map(String::as_str).collect() }

    #[test]
    fn desktop_tunnel_through_the_host_reuses_its_ssh_settings() {
        let _ = std::env::var("APPDATA").expect("需要 APPDATA 或 FARPORT_DATA_DIR");
        let args = desktop_tunnel(&host(""), "ssh", "127.0.0.1", 3389).unwrap();
        assert_eq!(tail(&args, 6), ["-T", "-o", "ClearAllForwardings=yes", "-W", "127.0.0.1:3389", "web.example"]);
        let text = args.join(" ");
        assert!(text.contains("-p 2222") && text.contains("-l deploy") && text.contains("-i C:\\keys\\id"), "{text}");
        assert!(text.contains("StrictHostKeyChecking=ask") && text.contains("UserKnownHostsFile="), "主机密钥仍按 Farport 的 known_hosts 核对：{text}");
        // IPv6 目标加方括号。
        assert_eq!(tail(&desktop_tunnel(&host(""), "ssh", "fe80::1", 3390).unwrap(), 2), ["[fe80::1]:3390", "web.example"]);
    }

    #[test]
    fn desktop_tunnel_through_a_jump_host_stops_at_the_last_hop() {
        let args = desktop_tunnel(&host("").tap_jump("ops@gate.example:2200"), "jump", "10.0.0.5", 3389).unwrap();
        assert_eq!(tail(&args, 6), ["-T", "-o", "ClearAllForwardings=yes", "-W", "10.0.0.5:3389", "ssh://ops@gate.example:2200"]);
        let text = args.join(" ");
        assert!(!text.contains("-l deploy") && !text.contains("-p 2222") && !text.contains("C:\\keys") && !text.contains("-J"), "目标主机自己的端口、用户、密钥不带给跳板：{text}");
        // 多级跳板：前面的仍走 -J，最后一级是通道的落点。
        let chained = desktop_tunnel(&host("").tap_jump("a.example,b@b.example"), "jump", "10.0.0.5", 3389).unwrap();
        assert_eq!(tail(&chained, 8), ["-J", "a.example", "-T", "-o", "ClearAllForwardings=yes", "-W", "10.0.0.5:3389", "ssh://b@b.example"]);
    }

    #[test]
    fn desktop_tunnel_refuses_routes_the_host_cannot_serve() {
        assert!(desktop_tunnel(&host(""), "jump", "10.0.0.5", 3389).unwrap_err().contains("没有填写跳板机"));
        assert!(desktop_tunnel(&host(r#","protocol":"rdp""#), "ssh", "10.0.0.5", 3389).unwrap_err().contains("未配置 SSH"));
        assert!(desktop_tunnel(&host(""), "direct", "10.0.0.5", 3389).is_err());
    }

    trait TapJump { fn tap_jump(self, jump: &str) -> Self; }
    impl TapJump for Host { fn tap_jump(mut self, jump: &str) -> Self { self.jump_host = jump.into(); self } }
}
