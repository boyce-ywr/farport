//! 终端附件：把剪贴板图片或文件送到终端所在的机器（或 tmux 窗格里的容器），回读校验 SHA-256 后返回该机器上的路径。
//! 与 Mac 版一致：目录 700、文件 600，不覆盖已有文件，不自动回车；嵌套 SSH、su/sudo 等无法确认的环境拒绝发送。
use crate::files::{Files, Sftp};
use crate::mux::Attachment;
use crate::pty::Target;
use crate::ssh::{self, quote};
use crate::store::{self, Failure, Host};
use base64::Engine;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::io::Read;
use std::time::Duration;

const MAX_ITEMS: usize = 100;
const MAX_ENTRIES: usize = 1000;
const MAX_FILE: u64 = 128 * 1024 * 1024;
const MAX_BATCH: u64 = 256 * 1024 * 1024;
const PANE_FORMAT: &str = "#{pane_id}\t#{pane_pid}\t#{pane_current_command}\t#{pane_current_path}\t#{pane_in_mode}\t#{pane_dead}";
const TMUX: &str = "exe=$(command -v tmux 2>/dev/null || :)\nfor candidate in \"$exe\" /opt/homebrew/bin/tmux /usr/local/bin/tmux /usr/bin/tmux /bin/tmux; do case \"$candidate\" in /*) [ -x \"$candidate\" ] && exe=$candidate && break;; esac; done\n[ -x \"$exe\" ] || exit 127\n";

/// 读取 `$pane`（窗格 Shell 的 PID）前台进程的 Shell 片段；结束时 fg、started、docker、mode、args 可用。不是本用户的进程时退出 3。
const FOREGROUND: &str = r#"fg=$(ps -o tpgid= -p "$pane" 2>/dev/null | tr -d ' ')
case $fg in ''|*[!0-9]*|0) exit 3;; esac
[ "$(ps -o uid= -p "$fg" | tr -d ' ')" = "$(id -u)" ] || exit 3
started=$(ps -o lstart= -p "$fg" | tr -s ' ')
if [ -r "/proc/$fg/cmdline" ]; then
  docker=$(readlink "/proc/$fg/exe" 2>/dev/null || :); mode=nul
  args=$(base64 < "/proc/$fg/cmdline" | tr -d '\n')
else
  docker=$(ps -o comm= -p "$fg"); mode=space
  args=$(ps -ww -o args= -p "$fg" | base64 | tr -d '\n')
fi
case $docker in /*) ;; *) docker=$(command -v "${docker##*/}" 2>/dev/null || :);; esac
"#;
const HERDR: &str = "PATH=\"${PATH:-/usr/bin:/bin}:/usr/local/bin:$HOME/.local/bin:$HOME/.cargo/bin\"; exe=$(command -v herdr 2>/dev/null || :)\ncase \"$exe\" in /*) ;; *) exit 127;; esac\n";

#[derive(Deserialize)]
pub struct Item {
    /// 本机文件路径；与 `data` 二选一。
    pub path: Option<String>,
    pub name: String,
    /// Base64 内容（剪贴板图片）。
    pub data: Option<String>,
}

/// 附件的去向。容器目标须先由用户确认，再原样传回 `send`。
#[derive(Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Destination {
    /// local、host、container
    pub kind: String,
    pub label: String,
    /// tmux 窗格指纹（六个字段，制表符分隔）；非 tmux 为空。
    pub pane: String,
    pub container: String,
    pub user: String,
    pub docker: String,
    pub docker_arguments: Vec<String>,
    pub foreground: String,
    pub started: String,
}

#[derive(Serialize)]
pub struct Sent {
    /// 要插入终端的文本。
    pub text: String,
    /// true 表示已通过 tmux 定向粘贴到原窗格；false 时由界面写入当前终端。
    pub inserted: bool,
    /// 本批附件所在的专用目录；本机原路径直接插入、没有落盘时为空。用于“清理本批附件”。
    pub directory: String,
    /// 与发送的各项一一对应、已按目标 Shell 加好引号的路径，供输入框替换附件标签。
    pub paths: Vec<String>,
}

fn shell_word(path: &str) -> String {
    if path.chars().all(|c| c.is_ascii_alphanumeric() || "/._-+@%:,=".contains(c)) { path.to_string() } else { quote(path) }
}
fn local_word(path: &str) -> String { if path.contains(' ') { format!("\"{path}\"") } else { path.to_string() } }

/// 输入框的暂存目录：粘贴的剪贴板图片先存到这里，发送时再上传。
fn staging() -> Result<std::path::PathBuf, Failure> {
    let directory = store::data_dir()?.join("composer-staging");
    std::fs::create_dir_all(&directory).map_err(|e| format!("无法创建暂存目录：{e}"))?;
    Ok(directory)
}
/// 把一段内容暂存为文件，返回路径。
pub fn stage(name: &str, data: &str) -> Result<String, Failure> {
    use base64::Engine;
    let safe: String = name.chars().map(|c| if c.is_alphanumeric() || "._-".contains(c) { c } else { '_' }).collect();
    let bytes = base64::engine::general_purpose::STANDARD.decode(data).map_err(|_| "附件内容不正确。".to_string())?;
    if bytes.len() as u64 > MAX_FILE { return Err("附件过大，未暂存。".into()); }
    let path = staging()?.join(format!("{}-{}", uuid::Uuid::new_v4().simple(), if safe.is_empty() { "attachment" } else { &safe }));
    std::fs::write(&path, bytes).map_err(|e| format!("无法暂存附件：{e}"))?;
    Ok(path.to_string_lossy().into_owned())
}
/// 删除暂存目录里不再被草稿或“最近发送”引用的文件；只动暂存目录，不碰用户自己的文件。
pub fn sweep(keep: &[String]) -> Result<(), Failure> {
    let directory = staging()?;
    let keep: std::collections::HashSet<std::path::PathBuf> = keep.iter().map(std::path::PathBuf::from).collect();
    for entry in std::fs::read_dir(&directory).map_err(|e| e.to_string())?.filter_map(Result::ok) {
        let path = entry.path();
        if path.is_file() && !keep.contains(&path) { let _ = std::fs::remove_file(path); }
    }
    Ok(())
}

/// 上传过程的进度回报（已完成字节、总字节）与取消标志。
pub struct Control<'a> { pub cancel: &'a ssh::Cancel, pub report: &'a mut dyn FnMut(u64, u64) }
impl Control<'_> {
    fn cancelled(&self) -> bool { self.cancel.load(std::sync::atomic::Ordering::Relaxed) }
}

/// 专用目录名：`.farport-attachments-<UUID>`（本机没有前导点）。清理时只接受这种名字，避免误删别的目录。
fn batch_directory(path: &str, local: bool) -> bool {
    let name = path.trim_end_matches(['/', '\\']).rsplit(['/', '\\']).next().unwrap_or("");
    let prefix = if local { "farport-attachments-" } else { ".farport-attachments-" };
    name.strip_prefix(prefix).is_some_and(|id| uuid::Uuid::parse_str(id).is_ok()) && !path.contains("..") && !path.contains(['\0', '\n'])
        && (local || path.starts_with('/'))
}

/// 清理一批附件的专用目录。容器目标须仍是确认过的那个容器。
pub fn cleanup(target: &Target, expected: &Destination, directory: &str) -> Result<(), Failure> {
    let local = matches!(target, Target::Local { .. });
    if !batch_directory(directory, local) { return Err("不是附件专用目录，未清理。".into()); }
    match target {
        Target::Local { .. } => {
            let path = std::path::Path::new(directory);
            // Path 按组件比较，系统临时目录末尾的分隔符不影响结果。
            if path.parent() != Some(std::env::temp_dir().as_path()) { return Err("不是附件专用目录，未清理。".into()); }
            std::fs::remove_dir_all(path).map_err(|e| format!("无法清理附件：{e}"))
        }
        Target::Ssh { host_id, .. } => {
            let host = store::host(host_id)?;
            let script = if expected.kind == "container" {
                if &destination(target)? != expected { return Err("终端的附件去向已变化，未清理。可在容器里手动删除该目录。".into()); }
                let user = if expected.user.is_empty() { String::new() } else { format!("-u {} ", quote(&expected.user)) };
                let docker = std::iter::once(&expected.docker).chain(&expected.docker_arguments).map(|part| quote(part)).collect::<Vec<_>>().join(" ");
                format!("{docker} exec {user}{} rm -rf -- {}", quote(&expected.container), quote(directory))
            } else { format!("rm -rf -- {}", quote(directory)) };
            ssh::sh(&host, &script, None, Duration::from_secs(60), None)?.checked().map(|_| ()).map_err(|error| format!("无法清理附件：{error}"))
        }
    }
}

struct DockerCommand { container: String, user: Option<String>, connection: Vec<String> }

fn base(path: &str) -> &str { path.rsplit(['/', '\\']).next().unwrap_or(path) }

/// 解析窗格前台的 `docker exec -it` / `docker attach` 命令行，规则与 Mac 版 `DockerTerminalCommand` 一致。
fn parse_docker(arguments: &[String]) -> Option<DockerCommand> {
    if arguments.len() < 3 || base(&arguments[0]) != "docker" { return None; }
    let (mut index, mut context, mut host) = (1, None::<String>, None::<String>);
    while index < arguments.len() && arguments[index].starts_with('-') {
        let option = arguments[index].as_str();
        index += 1;
        if ["--context", "-c", "--host", "-H"].contains(&option) {
            let value = arguments.get(index)?.clone();
            index += 1;
            if option == "--context" || option == "-c" { if context.replace(value).is_some() { return None; } } else if host.replace(value).is_some() { return None; }
        } else if let Some(value) = option.strip_prefix("--context=") { if context.replace(value.into()).is_some() { return None; } }
        else if let Some(value) = option.strip_prefix("--host=") { if host.replace(value.into()).is_some() { return None; } }
        else { return None; }
    }
    if (context.is_some() && host.is_some()) || context.as_deref() == Some("") || host.as_deref() == Some("") { return None; }
    if host.as_ref().is_some_and(|value| !value.starts_with("unix:///")) { return None; }
    if arguments.get(index).map(String::as_str) == Some("container") { index += 1; }
    let operation = arguments.get(index)?.clone();
    if operation != "exec" && operation != "attach" { return None; }
    index += 1;
    let (mut interactive, mut terminal, mut user) = (operation == "attach", operation == "attach", None::<String>);
    while index < arguments.len() && arguments[index].starts_with('-') {
        let option = arguments[index].as_str();
        index += 1;
        if option == "--" { break; }
        if option == "--interactive" { interactive = true; continue; }
        if option == "--tty" { terminal = true; continue; }
        if !option.starts_with("--") && option[1..].chars().all(|c| c == 'i' || c == 't') {
            interactive |= option.contains('i');
            terminal |= option.contains('t');
            continue;
        }
        if operation != "exec" { return None; }
        if ["--user", "-u", "--workdir", "-w", "--env", "-e", "--env-file"].contains(&option) {
            let value = arguments.get(index)?;
            if option == "--user" || option == "-u" { user = Some(value.clone()); }
            index += 1;
            continue;
        }
        if let Some(value) = option.strip_prefix("--user=") { user = Some(value.into()); continue; }
        if ["--workdir=", "--env=", "--env-file="].iter().any(|prefix| option.starts_with(prefix)) { continue; }
        if let Some(value) = option.strip_prefix("-u").filter(|value| !value.is_empty()) { user = Some(value.into()); continue; }
        if (option.starts_with("-w") || option.starts_with("-e")) && option.len() > 2 { continue; }
        return None;
    }
    let container = arguments.get(index)?.clone();
    let valid = !container.is_empty() && !container.starts_with('-') && container.chars().all(|c| c.is_ascii_alphanumeric() || "-._".contains(c));
    if !interactive || !terminal || !valid || user.as_deref() == Some("") { return None; }
    if operation == "exec" && ["ssh", "mosh", "docker", "podman", "su", "sudo"].contains(&base(arguments.get(index + 1)?)) { return None; }
    let connection = match (context, host) { (Some(context), _) => vec!["--context".into(), context], (_, Some(host)) => vec!["--host".into(), host], _ => Vec::new() };
    Some(DockerCommand { container, user, connection })
}

fn decode(text: &str) -> Vec<u8> { base64::engine::general_purpose::STANDARD.decode(text.trim()).unwrap_or_default() }

/// 读取 tmux 会话当前窗格的指纹；前台是 docker 时一并读取其进程与命令行（读取前后核对窗格未变）。
fn probe(host: &Host, session: &str) -> Result<Destination, Failure> {
    let unavailable = || "无法确认原 tmux 窗格的状态，未发送附件。请通过会话页进入 tmux 会话后重试。".to_string();
    let script = format!(r#"{TMUX}format='{PANE_FORMAT}'
before=$("$exe" -u display-message -p -t {session} "$format") || exit 4
if [ "$(printf '%s\n' "$before" | cut -f3)" != docker ]; then printf '%s\n' "$before"; exit 0; fi
pane=$(printf '%s\n' "$before" | cut -f2)
fg=$(ps -o tpgid= -p "$pane" 2>/dev/null | tr -d ' ')
case $fg in ''|*[!0-9]*|0) exit 3;; esac
[ "$(ps -o uid= -p "$fg" | tr -d ' ')" = "$(id -u)" ] || exit 3
started=$(ps -o lstart= -p "$fg" | tr -s ' ')
if [ -r "/proc/$fg/cmdline" ]; then
  docker=$(readlink "/proc/$fg/exe" 2>/dev/null || :); mode=nul
  args=$(base64 < "/proc/$fg/cmdline" | tr -d '\n')
else
  docker=$(ps -o comm= -p "$fg"); mode=space
  args=$(ps -ww -o args= -p "$fg" | base64 | tr -d '\n')
fi
case $docker in /*) ;; *) docker=$(command -v "${{docker##*/}}" 2>/dev/null || :);; esac
[ "$("$exe" -u display-message -p -t {session} "$format")" = "$before" ] || exit 5
printf '%s\n%s\n%s\n%s\n%s\n%s\n' "$before" "$fg" "$started" "$docker" "$mode" "$args"
"#, session = quote(session));
    let output = ssh::sh(host, &script, None, Duration::from_secs(15), None)?;
    if output.status != 0 { return Err(unavailable()); }
    let text = output.text();
    let lines: Vec<&str> = text.lines().collect();
    let pane: Vec<&str> = lines.first().ok_or_else(unavailable)?.split('\t').collect();
    if pane.len() != 6 || pane[4] != "0" || pane[5] != "0" { return Err("tmux 窗格处于复制模式、已退出或不可识别，未发送附件。".into()); }
    if ["ssh", "mosh", "podman", "su", "sudo"].contains(&pane[2]) { return Err("窗格可能处于嵌套主机、容器或其他用户环境，请连接实际目标，不会自动发送附件。".into()); }
    let mut destination = Destination { kind: "host".into(), label: host.name.clone(), pane: lines[0].to_string(), container: String::new(), user: String::new(),
                                        docker: String::new(), docker_arguments: Vec::new(), foreground: String::new(), started: String::new() };
    if pane[2] != "docker" { return Ok(destination); }
    if lines.len() < 6 || !lines[3].starts_with('/') || base(lines[3]) != "docker" { return Err(unavailable()); }
    let raw = String::from_utf8(decode(lines[5])).map_err(|_| unavailable())?;
    let arguments: Vec<String> = if lines[4] == "nul" { raw.split('\0').filter(|part| !part.is_empty()).map(String::from).collect() } else { raw.split_whitespace().map(String::from).collect() };
    let command = parse_docker(&arguments).ok_or("仅支持窗格中直接运行的 docker exec -it 或 docker attach；无法从这条 docker 命令确认目标容器，未发送附件。")?;
    destination.kind = "container".into();
    destination.container = command.container;
    destination.user = command.user.unwrap_or_default();
    destination.docker = lines[3].to_string();
    destination.docker_arguments = command.connection;
    destination.foreground = lines[1].to_string();
    destination.started = lines[2].to_string();
    Ok(destination)
}

/// herdr 会话当前聚焦窗格（由 herdr 服务端决定）；前台是 docker 时识别其容器。读取前后核对聚焦窗格与窗格 Shell 未变化。
fn probe_herdr(host: &Host, session: &str) -> Result<Destination, Failure> {
    let unavailable = || "无法确认 herdr 当前窗格，未发送附件。".to_string();
    let m = format!("__FARPORT_{}__", uuid::Uuid::new_v4().simple());
    let name = quote(session);
    let focused = r#"tr '{' '\n' | grep '"focused":true' | grep -o '"pane_id":"[^"]*"' | head -1 | cut -d'"' -f4"#;
    let script = format!(r#"{HERDR}panes=$("$exe" --session {name} pane list) || exit 4
id=$(printf '%s' "$panes" | {focused})
[ -n "$id" ] || exit 5
info=$("$exe" --session {name} pane process-info --pane "$id") || exit 4
printf '%s\n{m}\n' "$info"
case "$info" in *'"name":"docker"'*|*'/docker"'*) ;; *) exit 0;; esac
pane=$(printf '%s' "$info" | grep -o '"shell_pid":[0-9]*' | head -1 | cut -d: -f2)
{FOREGROUND}again=$("$exe" --session {name} pane list | {focused})
[ "$again" = "$id" ] || exit 5
printf '%s\n%s\n%s\n%s\n%s\n' "$fg" "$started" "$docker" "$mode" "$args"
"#);
    let output = ssh::sh(host, &script, None, Duration::from_secs(20), None)?;
    if output.status != 0 { return Err(unavailable()); }
    let text = output.text();
    let (info, rest) = text.split_once(&format!("\n{m}\n")).ok_or_else(unavailable)?;
    let info: serde_json::Value = serde_json::from_str(info.trim()).map_err(|_| unavailable())?;
    let info = &info["result"]["process_info"];
    let (pane, shell) = (info["pane_id"].as_str().ok_or_else(unavailable)?, info["shell_pid"].as_i64().filter(|pid| *pid > 0).ok_or_else(unavailable)?);
    let foreground: Vec<String> = info["foreground_processes"].as_array().cloned().unwrap_or_default().iter()
        .filter_map(|item| item["name"].as_str().or(item["argv0"].as_str()).map(|name| base(name).to_string())).collect();
    if foreground.iter().any(|name| ["ssh", "mosh", "podman", "su", "sudo"].contains(&name.as_str())) { return Err("窗格可能处于嵌套主机、容器或其他用户环境，请连接实际目标，不会自动发送附件。".into()); }
    let mut destination = Destination { kind: "host".into(), label: host.name.clone(), pane: format!("{pane}\t{shell}"), container: String::new(), user: String::new(),
                                        docker: String::new(), docker_arguments: Vec::new(), foreground: String::new(), started: String::new() };
    if !foreground.iter().any(|name| name == "docker") { return Ok(destination); }
    let lines: Vec<&str> = rest.lines().collect();
    if lines.len() < 5 || !lines[2].starts_with('/') || base(lines[2]) != "docker" { return Err("无法确认远端 herdr 窗格的 Docker 进程，未发送附件。".into()); }
    let raw = String::from_utf8(decode(lines[4])).map_err(|_| unavailable())?;
    let arguments: Vec<String> = if lines[3] == "nul" { raw.split('\0').filter(|part| !part.is_empty()).map(String::from).collect() } else { raw.split_whitespace().map(String::from).collect() };
    let command = parse_docker(&arguments).ok_or("仅支持窗格中直接运行的 docker exec -it 或 docker attach；无法从这条 docker 命令确认目标容器，未发送附件。")?;
    destination.kind = "container".into();
    destination.container = command.container;
    destination.user = command.user.unwrap_or_default();
    destination.docker = lines[2].to_string();
    destination.docker_arguments = command.connection;
    destination.foreground = lines[0].to_string();
    destination.started = lines[1].to_string();
    Ok(destination)
}

/// 当前终端的附件去向。
pub fn destination(target: &Target) -> Result<Destination, Failure> {
    let plain = |kind: &str, label: String| Destination { kind: kind.into(), label, pane: String::new(), container: String::new(), user: String::new(),
                                                            docker: String::new(), docker_arguments: Vec::new(), foreground: String::new(), started: String::new() };
    match target {
        Target::Local { .. } => Ok(plain("local", "此电脑".into())),
        Target::Ssh { host_id, attach, .. } => {
            let host = store::host(host_id)?;
            match attach {
                Some(Attachment { kind, session, .. }) if kind == "tmux" => probe(&host, session),
                Some(Attachment { kind, session, .. }) if kind == "herdr" => probe_herdr(&host, session),
                _ => Ok(plain("host", host.name)),
            }
        }
    }
}

/// `name` 为相对附件目录的路径（文件夹内的条目含 `/`）。
struct Payload { name: String, bytes: Vec<u8>, hash: String, is_dir: bool }

/// 顶层名称只保留安全字符，批内重名时加序号。
fn clean(name: &str, existing: &[Payload]) -> String {
    let cleaned: String = name.chars().map(|c| if c.is_control() || "/\\:*?\"<>|'`$".contains(c) { '_' } else { c }).collect();
    let cleaned = if cleaned.trim_matches(['.', ' ']).is_empty() { "attachment".to_string() } else { cleaned };
    let (mut result, mut counter) = (cleaned.clone(), 1);
    while existing.iter().any(|payload| payload.name == result) {
        counter += 1;
        result = match cleaned.rsplit_once('.') { Some((stem, extension)) if !stem.is_empty() => format!("{stem}-{counter}.{extension}"), _ => format!("{cleaned}-{counter}") };
    }
    result
}

fn load(items: Vec<Item>) -> Result<Vec<Payload>, Failure> {
    if items.is_empty() || items.len() > MAX_ITEMS { return Err(format!("一次最多发送 {MAX_ITEMS} 个附件。")); }
    let (mut payloads, mut total) = (Vec::<Payload>::new(), 0u64);
    for item in items {
        let bytes = match (&item.path, &item.data) {
            (Some(path), _) => {
                let meta = std::fs::metadata(path).map_err(|e| format!("无法读取 {path}：{e}"))?;
                if meta.is_dir() {
                    // 文件夹：递归收集，文件名为“顶层名/相对路径”；符号链接与特殊文件拒绝。
                    let top = clean(&item.name, &payloads);
                    payloads.push(Payload { name: top.clone(), bytes: Vec::new(), hash: String::new(), is_dir: true });
                    let mut stack = vec![(std::path::PathBuf::from(path), top, 1usize)];
                    while let Some((directory, prefix, depth)) = stack.pop() {
                        if depth >= 64 { return Err("文件夹层级过深，未发送。".into()); }
                        let mut children: Vec<_> = std::fs::read_dir(&directory).map_err(|e| format!("无法读取 {}：{e}", directory.display()))?.filter_map(Result::ok).collect();
                        children.sort_by_key(|child| child.file_name());
                        for child in children {
                            let kind = child.file_type().map_err(|e| e.to_string())?;
                            let name = child.file_name().to_string_lossy().into_owned();
                            if name.contains(['/', '\\']) || name.chars().any(char::is_control) || name.contains(['\'', '`', '$']) { return Err(format!("文件夹中有无法安全传送的文件名：{name}")); }
                            let relative = format!("{prefix}/{name}");
                            if kind.is_symlink() || !(kind.is_dir() || kind.is_file()) { return Err(format!("文件夹中包含符号链接或特殊文件，未发送：{relative}")); }
                            if payloads.len() >= MAX_ENTRIES { return Err(format!("文件夹条目超过 {MAX_ENTRIES} 个，未发送。")); }
                            if kind.is_dir() {
                                payloads.push(Payload { name: relative.clone(), bytes: Vec::new(), hash: String::new(), is_dir: true });
                                stack.push((child.path(), relative, depth + 1));
                            } else {
                                let size = child.metadata().map_err(|e| e.to_string())?.len();
                                total += size;
                                if size > MAX_FILE || total > MAX_BATCH { return Err("附件超过大小上限（单个 128 MiB，每批 256 MiB），未发送。".into()); }
                                let bytes = std::fs::read(child.path()).map_err(|e| format!("无法读取 {relative}：{e}"))?;
                                let hash = hex(&Sha256::digest(&bytes));
                                payloads.push(Payload { name: relative, bytes, hash, is_dir: false });
                            }
                        }
                    }
                    continue;
                }
                if meta.len() > MAX_FILE { return Err(format!("{} 超过 128 MiB，未发送。", item.name)); }
                let mut bytes = Vec::new();
                std::fs::File::open(path).and_then(|mut file| file.read_to_end(&mut bytes)).map_err(|e| format!("无法读取 {path}：{e}"))?;
                bytes
            }
            (None, Some(data)) => base64::engine::general_purpose::STANDARD.decode(data).map_err(|_| "附件内容不正确。".to_string())?,
            _ => return Err("附件内容不正确。".into()),
        };
        total += bytes.len() as u64;
        if bytes.len() as u64 > MAX_FILE || total > MAX_BATCH { return Err("附件超过大小上限（单个 128 MiB，每批 256 MiB），未发送。".into()); }
        let name = clean(&item.name, &payloads);
        let hash = hex(&Sha256::digest(&bytes));
        payloads.push(Payload { name, bytes, hash, is_dir: false });
    }
    Ok(payloads)
}

fn hex(bytes: &[u8]) -> String { bytes.iter().map(|byte| format!("{byte:02x}")).collect() }

fn shell_text(paths: &[String]) -> String {
    paths.iter().map(|path| if path.chars().all(|c| c.is_ascii_alphanumeric() || "/._-+@%:,=".contains(c)) { path.clone() } else { quote(path) }).collect::<Vec<_>>().join(" ") + " "
}

fn send_local(payloads: &[Payload], items: &[Option<String>]) -> Result<(Vec<String>, String), Failure> {
    let mut directory: Option<std::path::PathBuf> = None;
    let mut pending = payloads.iter();
    let paths: Result<Vec<String>, Failure> = items.iter().map(|path| {
        if let Some(path) = path { return Ok(path.clone()); }
        let payload = pending.next().ok_or("附件内容不正确。")?;
        if directory.is_none() {
            let created = std::env::temp_dir().join(format!("farport-attachments-{}", uuid::Uuid::new_v4()));
            std::fs::create_dir_all(&created).map_err(|e| format!("无法创建附件目录：{e}"))?;
            directory = Some(created);
        }
        let target = directory.as_ref().unwrap().join(&payload.name);
        std::fs::write(&target, &payload.bytes).map_err(|e| format!("无法写入附件：{e}"))?;
        Ok(target.to_string_lossy().into_owned())
    }).collect();
    Ok((paths?, directory.map(|path| path.to_string_lossy().into_owned()).unwrap_or_default()))
}

fn send_host(host: &Host, payloads: &[Payload], control: &mut Control) -> Result<(Vec<String>, String), Failure> {
    let total: u64 = payloads.iter().map(|payload| payload.bytes.len() as u64).sum();
    let mut done = 0u64;
    let mut sftp = Sftp::connect(host)?;
    let mut directory = format!("/tmp/.farport-attachments-{}", uuid::Uuid::new_v4());
    if sftp.mkdir(&directory).is_err() {
        // 没有可写的 /tmp（例如 Termux）：改用远端的 $TMPDIR。
        let base = ssh::sh(host, "printf %s \"${TMPDIR:-/tmp}\"", None, Duration::from_secs(15), None)?.checked()?.text();
        if !base.starts_with('/') || base.trim_end_matches('/') == "/tmp" { return Err("无法在目标主机的临时目录创建附件目录。".into()); }
        directory = format!("{}/.farport-attachments-{}", base.trim_end_matches('/'), uuid::Uuid::new_v4());
        sftp.mkdir(&directory)?;
    }
    sftp.chmod(&directory, 0o700)?;
    let mut upload = |sftp: &mut Sftp| -> Result<Vec<String>, Failure> {
        let mut paths = Vec::new();
        for payload in payloads {
            if control.cancelled() { return Err(ssh::CANCELLED.into()); }
            let path = sftp.join(&directory, &payload.name);
            if !payload.name.contains('/') { paths.push(path.clone()); }
            if payload.is_dir { sftp.mkdir(&path)?; sftp.chmod(&path, 0o700)?; continue; }
            sftp.write_new(&path, &mut payload.bytes.as_slice(), &mut |count| { done += count; (control.report)(done, total); !control.cancelled() })?;
            sftp.chmod(&path, 0o600)?;
            // 从目标机器回读并核对内容。
            let mut hasher = Sha256::new();
            std::io::copy(&mut sftp.reader(&path)?, &mut hasher).map_err(|e| e.to_string())?;
            if hex(&hasher.finalize()) != payload.hash { return Err(format!("{} 上传后校验不一致，未插入路径。", payload.name)); }
        }
        Ok(paths)
    };
    match upload(&mut sftp) {
        Ok(paths) => Ok((paths, directory)),
        Err(error) => {
            // 取消或失败：这一批不会被使用，尽力删掉已上传的部分。
            drop(sftp);
            let _ = ssh::sh(host, &format!("rm -rf -- {}", quote(&directory)), None, Duration::from_secs(30), None);
            Err(error)
        }
    }
}

fn send_container(host: &Host, destination: &Destination, payloads: &[Payload], control: &mut Control) -> Result<(Vec<String>, String), Failure> {
    let total: u64 = payloads.iter().map(|payload| payload.bytes.len() as u64).sum();
    let mut done = 0u64;
    let directory = format!("/tmp/.farport-attachments-{}", uuid::Uuid::new_v4());
    let user = if destination.user.is_empty() { String::new() } else { format!("-u {} ", quote(&destination.user)) };
    let docker = std::iter::once(&destination.docker).chain(&destination.docker_arguments).map(|part| quote(part)).collect::<Vec<_>>().join(" ");
    let inner = r#"umask 077; mkdir -p "$1" && chmod 700 "$1" && [ ! -e "$1/$2" ] && cat > "$1/$2" && chmod 600 "$1/$2" && sha256sum "$1/$2""#;
    let inner_directory = r#"umask 077; mkdir -p "$1" && chmod 700 "$1" && [ ! -e "$1/$2" ] && mkdir "$1/$2" && cat >/dev/null && echo made"#;
    let mut paths = Vec::new();
    for payload in payloads {
        let inner = if payload.is_dir { inner_directory } else { inner };
        // 上传前核对窗格前台仍是同一个 docker 进程。
        let script = format!("[ \"$(ps -o lstart= -p {fg} | tr -s ' ')\" = {started} ] || exit 6\n{docker} exec -i {user}{container} sh -c {inner} sh {directory} {name}",
                             fg = quote(&destination.foreground), started = quote(&destination.started), container = quote(&destination.container),
                             inner = quote(inner), directory = quote(&directory), name = quote(&payload.name));
        let output = match ssh::sh(host, &script, Some(payload.bytes.clone()), Duration::from_secs(300), Some(control.cancel)) {
            Ok(output) => output,
            Err(error) => {
                // 取消或连接失败：尽力删掉这一批已写入容器的部分。
                let _ = ssh::sh(host, &format!("{docker} exec {user}{} rm -rf -- {}", quote(&destination.container), quote(&directory)), None, Duration::from_secs(30), None);
                return Err(error);
            }
        };
        done += payload.bytes.len() as u64;
        (control.report)(done, total);
        if output.status == 6 { return Err("Docker 进程或原 tmux 窗格已变化，请重新确认容器。".into()); }
        let text = output.checked().map_err(|error| format!("无法写入容器（需要 sh、mkdir、cat、chmod、sha256sum）：{error}"))?.text();
        let expected = if payload.is_dir { "made" } else { payload.hash.as_str() };
        if text.split_whitespace().next() != Some(expected) { return Err(format!("{} 写入容器后校验不一致，未插入路径。", payload.name)); }
        if !payload.name.contains('/') { paths.push(format!("{directory}/{}", payload.name)); }
    }
    Ok((paths, directory))
}

/// 通过一次性 tmux 缓冲区定向粘贴到原窗格；窗格指纹（及容器的前台进程）变化时不粘贴。
fn paste(host: &Host, session: &str, destination: &Destination, text: &str) -> Result<(), Failure> {
    let pane = destination.pane.split('\t').collect::<Vec<_>>();
    let buffer = quote(&format!("farport-{}", uuid::Uuid::new_v4()));
    let mut condition = format!("[ \"$(\"$exe\" -u display-message -p -t {} '{PANE_FORMAT}')\" = {} ]", quote(session), quote(&destination.pane));
    if destination.kind == "container" {
        condition += &format!(" && [ \"$(ps -o tpgid= -p {} | tr -d ' ')\" = {} ] && [ \"$(ps -o lstart= -p {} | tr -s ' ')\" = {} ]",
                              quote(pane[1]), quote(&destination.foreground), quote(&destination.foreground), quote(&destination.started));
    }
    let script = format!("{TMUX}printf %s {} | \"$exe\" -u load-buffer -b {buffer} - && {condition} && \"$exe\" -u paste-buffer -p -d -b {buffer} -t {}\ncode=$?\n\"$exe\" -u delete-buffer -b {buffer} 2>/dev/null\nexit $code",
                         quote(text), quote(pane[0]));
    let output = ssh::sh(host, &script, None, Duration::from_secs(15), None)?;
    if output.status != 0 { return Err("tmux 窗格或前台程序发生变化，附件已上传但未插入。".into()); }
    Ok(())
}

/// 手动插入模式：把已上传附件的路径文本送进原终端。tmux 窗格定向粘贴并核对指纹；其余返回 false，由界面写入当前终端。
pub fn insert(target: &Target, expected: &Destination, text: &str) -> Result<bool, Failure> {
    if &destination(target)? != expected { return Err("终端的附件去向已变化（窗格、前台程序或容器不同），未插入。".into()); }
    if let Target::Ssh { host_id, attach: Some(Attachment { kind, session, .. }), .. } = target {
        if kind == "tmux" { paste(&store::host(host_id)?, session, expected, text)?; return Ok(true); }
    }
    Ok(false)
}

/// `insert` 为 false 时只上传并校验，不插入（手动插入模式）。
pub fn send(target: &Target, expected: &Destination, items: Vec<Item>, insert: bool, control: &mut Control) -> Result<Sent, Failure> {
    let current = destination(target)?;
    if &current != expected { return Err("终端的附件去向已变化（窗格、前台程序或容器不同），请重新发送。".into()); }
    let local_paths: Vec<Option<String>> = items.iter().map(|item| item.path.clone()).collect();
    // 本机终端：已有路径的文件和文件夹直接插入原路径，只有剪贴板内容需要落盘。
    let payloads = if matches!(target, Target::Local { .. }) {
        let inline: Vec<Item> = items.into_iter().filter(|item| item.path.is_none()).collect();
        if inline.is_empty() { Vec::new() } else { load(inline)? }
    } else { load(items)? };
    match target {
        Target::Local { .. } => {
            let (paths, directory) = send_local(&payloads, &local_paths)?;
            let text = paths.iter().map(|path| local_word(path)).collect::<Vec<_>>().join(" ") + " ";
            Ok(Sent { text, inserted: false, directory, paths: paths.iter().map(|path| local_word(path)).collect() })
        }
        Target::Ssh { host_id, attach, .. } => {
            let host = store::host(host_id)?;
            let (paths, directory) = if current.kind == "container" { send_container(&host, &current, &payloads, control)? } else { send_host(&host, &payloads, control)? };
            let text = shell_text(&paths);
            let paths: Vec<String> = paths.iter().map(|path| shell_word(path)).collect();
            match attach {
                Some(Attachment { kind, session, .. }) if kind == "tmux" && insert => { paste(&host, session, &current, &text)?; Ok(Sent { text, inserted: true, directory, paths }) }
                // herdr：路径经本终端输入，由 herdr 转给聚焦窗格；上传期间聚焦窗格或前台进程变了就不插入。
                Some(Attachment { kind, .. }) if kind == "herdr" => {
                    if destination(target)? != current { return Err("herdr 聚焦窗格或前台程序发生变化，附件已上传但未插入。".into()); }
                    Ok(Sent { text, inserted: false, directory, paths })
                }
                _ => Ok(Sent { text, inserted: false, directory, paths }),
            }
        }
    }
}

// ---------- 剪贴板中的文件（资源管理器复制的文件） ----------

#[link(name = "user32")]
extern "system" {
    fn OpenClipboard(owner: isize) -> i32;
    fn CloseClipboard() -> i32;
    fn GetClipboardData(format: u32) -> isize;
}
#[link(name = "kernel32")]
extern "system" {
    fn GlobalLock(handle: isize) -> *const u16;
    fn GlobalUnlock(handle: isize) -> i32;
}

/// 剪贴板中的文本（最多 1 MiB）；用于终端右键粘贴，不经浏览器的剪贴板权限提示。
pub fn clipboard_text() -> String {
    let mut text = String::new();
    unsafe {
        if OpenClipboard(0) == 0 { return text; }
        let handle = GetClipboardData(13); // CF_UNICODETEXT
        if handle != 0 {
            let pointer = GlobalLock(handle);
            if !pointer.is_null() {
                let mut length = 0usize;
                while length < 512 * 1024 && *pointer.add(length) != 0 { length += 1; }
                text = String::from_utf16_lossy(std::slice::from_raw_parts(pointer, length));
                GlobalUnlock(handle);
            }
        }
        CloseClipboard();
    }
    text
}

#[link(name = "shell32")]
extern "system" {
    fn DragQueryFileW(drop: isize, index: u32, buffer: *mut u16, size: u32) -> u32;
}

pub fn clipboard_files() -> Vec<String> {
    let mut paths = Vec::new();
    unsafe {
        if OpenClipboard(0) == 0 { return paths; }
        let drop = GetClipboardData(15); // CF_HDROP
        if drop != 0 {
            for index in 0..DragQueryFileW(drop, u32::MAX, std::ptr::null_mut(), 0).min(MAX_ITEMS as u32 + 1) {
                let mut buffer = vec![0u16; DragQueryFileW(drop, index, std::ptr::null_mut(), 0) as usize + 1];
                let length = DragQueryFileW(drop, index, buffer.as_mut_ptr(), buffer.len() as u32) as usize;
                paths.push(String::from_utf16_lossy(&buffer[..length]));
            }
        }
        CloseClipboard();
    }
    paths
}
