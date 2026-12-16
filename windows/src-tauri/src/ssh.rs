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

/// `interactive` 为终端标签：主机密钥与密码在终端内询问。后台命令没有终端，由 askpass 处理提示。
pub fn options(host: &Host, interactive: bool) -> Result<Vec<String>, Failure> {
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
    args.extend(["-p".into(), host.port.to_string()]);
    if !host.username.is_empty() { args.extend(["-l".into(), host.username.clone()]); }
    if !host.identity_file.is_empty() { args.extend(["-i".into(), expand_home(&host.identity_file), "-o".into(), "IdentitiesOnly=yes".into()]); }
    if !host.jump_host.is_empty() { args.extend(["-J".into(), host.jump_host.clone()]); }
    if !interactive && std::env::var_os("FARPORT_ASKPASS_DISABLED").is_some() { args.extend(["-o".into(), "BatchMode=yes".into()]); }
    Ok(args)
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
