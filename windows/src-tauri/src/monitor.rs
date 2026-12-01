//! 主机监控：只读采集，脚本与 Mac 版共用（`Sources/OpenSSHBackend/Resources`），经 stdin 发送，不写远端文件。
//! POSIX 主机用一条 SSH 连接循环采样（Windows 自带的 OpenSSH 不能复用连接，逐次采样会频繁登录）；
//! Windows 主机和本机每次采样运行一次 PowerShell。解析与差分在界面一侧完成。
use crate::ssh;
use crate::store::{self, Failure, Host};
use base64::Engine;
use serde::Serialize;
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tauri::ipc::Channel;

const POSIX: &str = include_str!("../../../Sources/OpenSSHBackend/Resources/monitor-posix.sh");
const WINDOWS: &str = include_str!("../../../Sources/OpenSSHBackend/Resources/monitor-windows.ps1");
const END: &str = "FARPORT_MONITOR_END";

#[derive(Clone, Serialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Event {
    /// linux、macOS、termux、windows
    Platform { platform: String },
    /// `time` 为收到样本时的毫秒时间戳。
    Sample { text: String, time: u64 },
    Error { message: String },
}

struct Running { stop: Arc<AtomicBool>, pid: Arc<Mutex<Option<u32>>> }

#[derive(Default)]
pub struct Monitors {
    next: AtomicU32,
    map: Mutex<HashMap<u32, Running>>,
}

fn now() -> u64 { SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0) }

pub fn powershell(script: &str) -> String {
    let bytes: Vec<u8> = script.encode_utf16().flat_map(u16::to_le_bytes).collect();
    format!("powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand {}", base64::engine::general_purpose::STANDARD.encode(bytes))
}

const READER: &str = "[Console]::InputEncoding=New-Object System.Text.UTF8Encoding($false); & ([ScriptBlock]::Create([Console]::In.ReadToEnd()))";

fn windows_input(info: bool) -> Vec<u8> { format!("$IncludeInfo=${};\n{WINDOWS}", if info { "true" } else { "false" }).into_bytes() }

fn detect(host: &Host) -> Result<String, Failure> {
    let probe = ssh::run(host, "uname -s", None, Duration::from_secs(20), None)?;
    if probe.status == 255 { return Err(probe.checked().err().unwrap_or_default()); }
    let text = probe.text();
    if probe.status == 0 && text.contains("Darwin") { return Ok("macOS".into()); }
    if probe.status == 0 && text.contains("Linux") {
        let android = ssh::run(host, "sh -c 'test -d /data/data/com.termux || test -n \"$TERMUX_VERSION\"'", None, Duration::from_secs(20), None)?;
        return Ok(if android.status == 0 { "termux" } else { "linux" }.into());
    }
    let windows = ssh::run(host, &powershell("[Console]::Write('FARPORT_WINDOWS')"), None, Duration::from_secs(20), None)?;
    if windows.status == 0 && windows.text().contains("FARPORT_WINDOWS") { return Ok("windows".into()); }
    Err("无法识别目标系统，或目标没有可用的只读采集工具。".into())
}

/// 可被停止标记打断的等待。
fn pause(stop: &AtomicBool, seconds: u64) {
    for _ in 0..seconds * 10 { if stop.load(Ordering::Relaxed) { return; } std::thread::sleep(Duration::from_millis(100)); }
}

/// 每次采样运行一次 PowerShell（本机或 Windows 主机）；每 30 次附带一次系统信息。
fn poll(host: Option<&Host>, seconds: u64, stop: &ssh::Cancel, output: &Channel<Event>) -> Result<(), Failure> {
    let cancel = stop;
    let mut count = 0u32;
    while !stop.load(Ordering::Relaxed) {
        let input = windows_input(count % 30 == 0);
        let result = match host {
            Some(host) => ssh::run(host, &powershell(READER), Some(input), Duration::from_secs(40), Some(cancel))?,
            None => {
                use std::os::windows::process::CommandExt;
                let mut command = Command::new("powershell.exe");
                command.args(["-NoLogo", "-NoProfile", "-NonInteractive", "-Command", READER]).creation_flags(0x0800_0000);
                ssh::run_process(command, Some(input), Duration::from_secs(40), Some(cancel))?
            }
        };
        if stop.load(Ordering::Relaxed) { break; }
        let text = result.checked()?.text();
        if output.send(Event::Sample { text, time: now() }).is_err() { break; }
        count += 1;
        pause(stop, seconds);
    }
    Ok(())
}

/// 一条 SSH 连接上循环采样：脚本存在远端 Shell 变量里，每轮输出后跟结束标记；输出管道关闭时循环退出。
fn stream(host: &Host, seconds: u64, running: &Running, output: &Channel<Event>) -> Result<(), Failure> {
    let script = format!("script=$(cat); n=0; while :; do if [ $((n % 30)) -eq 0 ]; then mode=info; else mode=sample; fi; printf '%s\\n' \"$script\" | sh -s -- $mode; printf '\\n{END}\\n' || exit 0; n=$((n+1)); sleep {seconds}; done");
    let mut command = ssh::command(host, &format!("/bin/sh -c {}", ssh::quote(&script)))?;
    command.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = command.spawn().map_err(|e| format!("无法启动 ssh：{e}"))?;
    ssh::bind_lifetime(&child);
    *running.pid.lock().unwrap() = Some(child.id());
    if let Some(mut stdin) = child.stdin.take() { let _ = stdin.write_all(POSIX.as_bytes()); }
    let mut stderr = child.stderr.take().unwrap();
    let errors = std::thread::spawn(move || { let mut text = String::new(); let _ = stderr.read_to_string(&mut text); text });
    let mut sample = String::new();
    for line in BufReader::new(child.stdout.take().unwrap()).lines() {
        let Ok(line) = line else { break };
        if line.trim() != END { if sample.len() < 4 * 1024 * 1024 { sample.push_str(&line); sample.push('\n'); } continue; }
        if output.send(Event::Sample { text: std::mem::take(&mut sample), time: now() }).is_err() { break; }
    }
    ssh::kill_tree(&mut child);
    *running.pid.lock().unwrap() = None;
    if running.stop.load(Ordering::Relaxed) { return Ok(()); }
    let detail = errors.join().unwrap_or_default();
    Err(if detail.trim().is_empty() { "监控连接已断开。".into() } else { detail.trim().to_string() })
}

impl Monitors {
    /// `host_id` 为 None 时监控本机。
    pub fn start(&self, host_id: Option<String>, seconds: u64, output: Channel<Event>) -> u32 {
        let id = self.next.fetch_add(1, Ordering::Relaxed) + 1;
        let running = Running { stop: Arc::new(AtomicBool::new(false)), pid: Arc::new(Mutex::new(None)) };
        let worker = Running { stop: running.stop.clone(), pid: running.pid.clone() };
        self.map.lock().unwrap().insert(id, running);
        let seconds = seconds.clamp(1, 60);
        std::thread::spawn(move || {
            let result = (|| -> Result<(), Failure> {
                let host = match &host_id { Some(id) => Some(store::host(id)?), None => None };
                let platform = match &host { Some(host) => detect(host)?, None => "windows".into() };
                if worker.stop.load(Ordering::Relaxed) { return Ok(()); }
                let _ = output.send(Event::Platform { platform: platform.clone() });
                match (&host, platform.as_str()) {
                    (Some(host), "windows") => poll(Some(host), seconds, &worker.stop, &output),
                    (Some(host), _) => stream(host, seconds, &worker, &output),
                    (None, _) => poll(None, seconds, &worker.stop, &output),
                }
            })();
            if let (Err(message), false) = (result, worker.stop.load(Ordering::Relaxed)) { let _ = output.send(Event::Error { message }); }
        });
        id
    }
    pub fn stop(&self, id: u32) {
        if let Some(running) = self.map.lock().unwrap().remove(&id) {
            running.stop.store(true, Ordering::Relaxed);
            if let Some(pid) = *running.pid.lock().unwrap() { ssh::kill_pid(pid); }
        }
    }
}
