//! 会话页：远端 tmux、Zellij、herdr 的发现、列表与管理。命令与 Mac 版 `TmuxService` / `MultiplexerService` 一致。
use crate::ssh::{self, quote};
use crate::store::{Failure, Host};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;

const PATH: &str = r#"PATH="${PATH:-/usr/bin:/bin}:/opt/homebrew/bin:/usr/local/bin:/opt/local/bin:$HOME/.local/bin:$HOME/.cargo/bin"; export PATH"#;
/// 把某个工具的绝对路径放进 `$exe`，找不到时以 127 退出。
fn discover(tool: &str) -> String {
    format!("{PATH}\nexe=$(command -v {tool} 2>/dev/null || :)\ncase \"$exe\" in /*) ;; *) exe= ;; esac\nif [ -z \"$exe\" ] || [ ! -x \"$exe\" ]; then printf '%s\\n' 'Farport: 未找到可执行的 {tool}；已检查 PATH、Homebrew、~/.local/bin 与 ~/.cargo/bin。' >&2; exit 127; fi\n")
}

#[derive(Clone, Deserialize)]
pub struct Attachment {
    pub kind: String,
    pub session: String,
    #[serde(default)]
    pub create: bool,
}

fn title(kind: &str) -> &str { match kind { "zellij" => "Zellij", other => other } }

pub fn validate_name(kind: &str, name: &str) -> Result<(), Failure> {
    if kind == "tmux" {
        if name.is_empty() || name.chars().count() > 80 || name.contains(':') || name.contains('.') || name.chars().any(char::is_control) {
            return Err("tmux 会话名称限 1–80 个字符，不能包含句点、冒号或控制字符。".into());
        }
        return Ok(());
    }
    let valid = !name.is_empty() && name.len() <= 64 && !name.starts_with('-') && !name.starts_with('.')
        && name.chars().all(|c| c.is_ascii_alphanumeric() || "._-".contains(c));
    if valid { Ok(()) } else { Err(format!("{} 会话名称限 1–64 个英文字母、数字、点、下划线或连字符，且不能以点或连字符开头。", title(kind))) }
}

/// 终端标签里由 ssh 执行的附着命令。
pub fn attach_command(attachment: &Attachment) -> Result<String, Failure> {
    let name = quote(&attachment.session);
    let body = match (attachment.kind.as_str(), attachment.create) {
        ("tmux", false) => format!("exec \"$exe\" attach-session -t {name}"),
        ("tmux", true) => format!("exec \"$exe\" new-session -A -s {name}"),
        ("zellij", false) => format!("exec \"$exe\" attach {name}"),
        ("zellij", true) => format!("exec \"$exe\" attach -c {name}"),
        ("herdr", false) => format!("exec \"$exe\" session attach {name}"),
        ("herdr", true) => format!("exec \"$exe\" --session {name}"),
        _ => return Err("不支持的会话工具。".into()),
    };
    if attachment.create { validate_name(&attachment.kind, &attachment.session)?; }
    Ok(format!("/bin/sh -c {}", quote(&(discover(&attachment.kind) + &body))))
}

#[derive(Serialize, Default, Clone)]
#[serde(rename_all = "camelCase")]
pub struct Pane {
    pub id: String,
    pub group: String,
    pub command: String,
    pub directory: String,
    pub active: bool,
    pub agent: Option<String>,
    pub agent_status: Option<String>,
}

#[derive(Serialize, Default, Clone)]
#[serde(rename_all = "camelCase")]
pub struct Session {
    /// tmux 为 `$N`，其余为名称；管理操作用它定位会话。
    pub id: String,
    pub name: String,
    pub running: bool,
    pub windows: u32,
    pub attached: u32,
    pub created: u64,
    pub renamable: bool,
    pub panes: Vec<Pane>,
    /// herdr 的会话数据目录；重命名已停止的会话时使用。
    pub directory: String,
}

/// herdr 已停止、且数据目录位于 sessions/<名称> 的会话可以重命名；default 会话的数据在 herdr 根目录，不能重命名。
fn herdr_renamable(running: bool, directory: &str, name: &str) -> bool {
    let parts: Vec<&str> = directory.split(['/', '\\']).filter(|part| !part.is_empty()).collect();
    !running && parts.len() >= 2 && parts[parts.len() - 2] == "sessions" && parts[parts.len() - 1] == name
}

#[derive(Serialize, Default, Clone)]
pub struct Tool {
    pub kind: String,
    /// missing、outdated、available
    pub state: String,
    pub version: String,
    pub sessions: Vec<Session>,
}

const TMUX_SESSIONS: &str = "#{session_id}\t#{session_name}\t#{session_windows}\t#{session_attached}\t#{session_created}";
const TMUX_PANES: &str = "#{pane_id}\t#{session_id}\t#{window_id}\t#{window_name}\t#{pane_index}\t#{pane_current_command}\t#{pane_current_path}\t#{pane_active}";

fn parse_version(text: &str) -> Option<(u32, u32)> {
    let token = text.split_whitespace().find(|token| token.chars().next().is_some_and(|c| c.is_ascii_digit()))?;
    let mut parts = token.split('.');
    let major = parts.next()?.parse().ok()?;
    let minor = parts.next().map(|part| part.chars().take_while(char::is_ascii_digit).collect::<String>().parse().unwrap_or(0)).unwrap_or(0);
    Some((major, minor))
}

fn base_name(path: &str) -> String { path.rsplit('/').next().unwrap_or(path).to_string() }

fn zellij_panes(body: &str) -> Vec<Pane> {
    let Ok(Value::Array(items)) = serde_json::from_str::<Value>(body.trim()) else { return Vec::new() };
    items.iter().filter_map(|item| {
        if item["is_plugin"].as_bool() != Some(false) || item["exited"].as_bool() == Some(true) { return None; }
        let id = item["id"].as_i64()?;
        let command = ["pane_command", "terminal_command", "title"].iter().find_map(|key| item[*key].as_str()).unwrap_or("");
        Some(Pane { id: format!("terminal_{id}"), group: item["tab_name"].as_str().unwrap_or("").into(), command: base_name(command),
                    directory: item["pane_cwd"].as_str().unwrap_or("").into(), active: item["is_focused"].as_bool() == Some(true), ..Default::default() })
    }).collect()
}

fn herdr_panes(workspaces: &str, panes: &str) -> Vec<Pane> {
    let result = |text: &str| serde_json::from_str::<Value>(text.trim()).ok().map(|root| root["result"].clone());
    let Some(Value::Array(items)) = result(panes).map(|value| value["panes"].clone()) else { return Vec::new() };
    let labels: Vec<(String, String)> = result(workspaces).and_then(|value| value["workspaces"].as_array().cloned()).unwrap_or_default().iter()
        .filter_map(|item| Some((item["workspace_id"].as_str()?.to_string(), item["label"].as_str().unwrap_or(item["workspace_id"].as_str()?).to_string()))).collect();
    items.iter().filter_map(|item| {
        let workspace = item["workspace_id"].as_str().unwrap_or("");
        let label = labels.iter().find(|(id, _)| id == workspace).map(|(_, label)| label.as_str()).unwrap_or(workspace);
        let tab = item["tab_id"].as_str().and_then(|tab| tab.rsplit(':').next()).unwrap_or("");
        Some(Pane {
            id: item["pane_id"].as_str()?.into(), group: [label, tab].iter().filter(|part| !part.is_empty()).cloned().collect::<Vec<_>>().join(" · "),
            command: item["terminal_title_stripped"].as_str().or(item["terminal_title"].as_str()).unwrap_or("").into(),
            directory: item["foreground_cwd"].as_str().or(item["cwd"].as_str()).unwrap_or("").into(), active: item["focused"].as_bool() == Some(true),
            agent: item["agent"].as_str().map(String::from), agent_status: item["agent_status"].as_str().map(String::from),
        })
    }).collect()
}

/// 把输出按 `\n<标记> <标题>\n` 切成（标题, 正文）。
fn sections<'a>(output: &'a str, marker: &str) -> Vec<(&'a str, &'a str)> {
    output.split(&format!("\n{marker} ")).skip(1).map(|chunk| chunk.split_once('\n').unwrap_or((chunk, ""))).collect()
}

fn marker() -> String { format!("__FARPORT_{}__", uuid::Uuid::new_v4().simple()) }

// ---- Windows 原生 Shell 的 SSH 主机：只有 herdr 支持 Windows，经 PowerShell 调用（与 Mac 版一致） ----

/// PowerShell 前置段：从 PATH、再从官方安装目录找 herdr.exe，找不到时退出码 127；`farport_herdr` 以 UTF-8 输出并把退出码存入 `$farport_code`。
const WINDOWS_PRELUDE: &str = include_str!("herdr-windows.ps1");

/// 探测过的主机是否为 Windows 原生 Shell（主机 ID → 结果），避免每次操作都多一次往返。
static WINDOWS_HOSTS: std::sync::Mutex<Option<std::collections::HashMap<String, bool>>> = std::sync::Mutex::new(None);

pub(crate) fn encoded(script: &str) -> String {
    use base64::Engine;
    base64::engine::general_purpose::STANDARD.encode(script.encode_utf16().flat_map(u16::to_le_bytes).collect::<Vec<u8>>())
}
fn ps_quote(value: &str) -> String { format!("'{}'", value.replace('\'', "''")) }
fn ps_invoke(arguments: &[&str]) -> String { format!("farport_herdr {}\nexit $global:farport_code", arguments.iter().map(|part| ps_quote(part)).collect::<Vec<_>>().join(" ")) }
/// 脚本经标准输入交给 PowerShell：会话多时脚本会超过 cmd.exe 的命令行长度上限（8191 字符）。
pub(crate) fn ps_run(host: &Host, body: &str, seconds: u64) -> Result<ssh::Output, Failure> {
    const READER: &str = "[Console]::InputEncoding=New-Object System.Text.UTF8Encoding($false); & ([ScriptBlock]::Create([Console]::In.ReadToEnd()))";
    let script = format!("{WINDOWS_PRELUDE}\n{body}");
    ssh::run(host, &format!("powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand {}", encoded(READER)), Some(script.into_bytes()), Duration::from_secs(seconds), None)
}

/// 目标主机的登录 Shell 是否为 Windows 原生（cmd 或 PowerShell）。有 POSIX Shell 的主机（含装了 Git Bash、WSL 作默认 Shell 的）按原方式处理。
/// 两种探测都失败（例如连接不上）时返回 false 且不缓存。
pub fn is_windows(host: &Host) -> bool {
    if let Some(known) = WINDOWS_HOSTS.lock().unwrap().as_ref().and_then(|map| map.get(&host.id).copied()) { return known; }
    let posix = ssh::run(host, "uname -s", None, Duration::from_secs(20), None).map(|output| output.status == 0).unwrap_or(false);
    let windows = !posix && ssh::run(host, &format!("powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand {}", encoded("[Console]::Out.Write('FARPORT_WINDOWS')")), None, Duration::from_secs(20), None)
        .map(|output| output.status == 0 && output.text().contains("FARPORT_WINDOWS")).unwrap_or(false);
    if posix || windows { WINDOWS_HOSTS.lock().unwrap().get_or_insert_with(Default::default).insert(host.id.clone(), windows); }
    windows
}

fn herdr_sessions(json: &str) -> Vec<Session> {
    let Ok(root) = serde_json::from_str::<Value>(json.trim()) else { return Vec::new() };
    root["sessions"].as_array().cloned().unwrap_or_default().iter().filter_map(|item| {
        let name = item["name"].as_str()?;
        validate_name("herdr", name).ok()?;
        let (running, directory) = (item["running"].as_bool().unwrap_or(false), item["session_dir"].as_str().unwrap_or("").to_string());
        Some(Session { id: name.into(), name: name.into(), running, renamable: herdr_renamable(running, &directory, name), directory, ..Default::default() })
    }).collect()
}

fn overview_windows(host: &Host) -> Result<Vec<Tool>, Failure> {
    let mut tool = Tool { kind: "herdr".into(), state: "missing".into(), ..Default::default() };
    let m = marker();
    let mark = |name: &str| format!("[Console]::Out.Write(\"`n{m} {name}`n\")\n");
    let body = format!("{}farport_herdr --version\n{}farport_herdr session list --json\n{}exit 0", mark("version"), mark("sessions"), mark("end"));
    let output = ps_run(host, &body, 40)?;
    if output.status == 127 { return Ok(vec![tool]); }
    let text = output.text().replace("\r\n", "\n");
    let parts = sections(&text, &m);
    if !parts.iter().any(|(head, _)| head.trim() == "end") {
        let _ = output.checked()?;
        return Err("无法读取 Windows 主机上的 herdr 会话。".into());
    }
    for (head, body) in &parts {
        match head.trim() {
            "version" => {
                tool.version = body.trim().lines().next().unwrap_or("").to_string();
                tool.state = if parse_version(&tool.version).is_some_and(|version| version >= (0, 9)) { "available" } else { "outdated" }.into();
            }
            "sessions" => tool.sessions = herdr_sessions(body),
            _ => {}
        }
    }
    if tool.state != "available" { tool.sessions.clear(); return Ok(vec![tool]); }
    // 第二次往返：各运行中会话的工作区与窗格。单个会话失败不影响其他会话。
    let running: Vec<String> = tool.sessions.iter().filter(|session| session.running).map(|session| session.name.clone()).collect();
    if !running.is_empty() {
        let m = marker();
        let body: String = running.iter().enumerate().map(|(index, name)| {
            let name = ps_quote(name);
            format!("[Console]::Out.Write(\"`n{m} {index}`n\")\nfarport_herdr --session {name} workspace list\n[Console]::Out.Write(\"`n{m}-`n\")\nfarport_herdr --session {name} pane list\n")
        }).collect::<String>() + "exit 0";
        if let Ok(output) = ps_run(host, &body, 40) {
            let text = output.text().replace("\r\n", "\n");
            for (head, body) in sections(&text, &m) {
                let (Ok(index), Some((workspaces, panes))) = (head.trim().parse::<usize>(), body.split_once(&format!("\n{m}-\n"))) else { continue };
                if let Some(session) = running.get(index).and_then(|name| tool.sessions.iter_mut().find(|session| &session.name == name)) { session.panes = herdr_panes(workspaces, panes); }
            }
        }
    }
    Ok(vec![tool])
}

fn action_windows(host: &Host, action: &str, session: &str, name: &str) -> Result<(), Failure> {
    validate_name("herdr", session)?;
    match action {
        "stop" => ps_run(host, &ps_invoke(&["session", "stop", session, "--json"]), 30)?.checked().map(|_| ()),
        "kill" => {
            let _ = ps_run(host, &ps_invoke(&["session", "stop", session, "--json"]), 30);
            ps_run(host, &ps_invoke(&["session", "delete", session, "--json"]), 30)?.checked().map(|_| ())
        }
        // 与本机相同：已停止会话的数据只在 sessions\<名称> 目录里，移动目录即改名；之后核对列表。
        "rename" => {
            validate_name("herdr", name)?;
            let tools = overview_windows(host)?;
            let tool = tools.first().ok_or("目标主机上没有找到 herdr。")?;
            if !tool.version.contains(" 0.9") && !tool.version.starts_with("0.9") { return Err("当前 herdr 版本未验证重命名（仅支持 0.9.x），未改动会话。".into()); }
            if tool.sessions.iter().any(|item| item.name == name) { return Err("已存在同名会话，请换一个名称。".into()); }
            let source = tool.sessions.iter().find(|item| item.name == session).ok_or("herdr 会话已不存在，请刷新后重试。")?;
            if source.running { return Err("herdr 只能重命名已停止的会话，请先停止会话。".into()); }
            if !source.renamable { return Err("herdr 的 default 会话不能重命名。".into()); }
            let script = format!("$from = {}; $to = Join-Path (Split-Path -Parent $from) {}\nif (-not (Test-Path -LiteralPath $from -PathType Container) -or -not (Test-Path -LiteralPath (Join-Path $from 'session.json') -PathType Leaf) -or (Test-Path -LiteralPath $to)) {{ exit 3 }}\nMove-Item -LiteralPath $from -Destination $to -ErrorAction Stop\nexit 0",
                                 ps_quote(&source.directory), ps_quote(name));
            if ps_run(host, &script, 30)?.status != 0 { return Err("会话目录状态不符合预期，未改动。".into()); }
            if overview_windows(host)?.first().is_some_and(|tool| tool.sessions.iter().any(|item| item.name == name && !item.running)) { Ok(()) } else { Err("herdr 会话重命名后列表未更新，请刷新后确认。".into()) }
        }
        _ => Err("Windows 主机上的 herdr 不支持这个操作。".into()),
    }
}

/// Windows 主机上进入或新建 herdr 会话：直接运行 herdr，让它占用 SSH 分配的终端。
pub fn windows_attach_command(attachment: &Attachment) -> Result<String, Failure> {
    validate_name("herdr", &attachment.session)?;
    let name = ps_quote(&attachment.session);
    let body = if attachment.create { format!("& $farport_mux --session {name}") } else { format!("& $farport_mux session attach {name}") };
    Ok(format!("powershell.exe -NoLogo -NoProfile -EncodedCommand {}", encoded(&format!("{WINDOWS_PRELUDE}\n{body}\nexit $LASTEXITCODE"))))
}

/// 一次 SSH 往返读取三种工具的安装状态、会话与窗格（herdr 窗格需要第二次往返）。
pub fn overview(host: &Host) -> Result<Vec<Tool>, Failure> {
    if is_windows(host) { return overview_windows(host); }
    let m = marker();
    let script = format!(r#"{PATH}
m='{m}'
find() {{ p=$(command -v "$1" 2>/dev/null || :); case "$p" in /*) [ -x "$p" ] && printf %s "$p";; esac; }}
t=$(find tmux); printf '\n%s tmux %s\n' "$m" "${{t:+yes}}"
if [ -n "$t" ]; then "$t" -V
  printf '\n%s tmux-sessions\n' "$m"; "$t" -u list-sessions -F '{TMUX_SESSIONS}' 2>/dev/null
  printf '\n%s tmux-panes\n' "$m"; "$t" -u list-panes -a -F '{TMUX_PANES}' 2>/dev/null
fi
z=$(find zellij); printf '\n%s zellij %s\n' "$m" "${{z:+yes}}"
if [ -n "$z" ]; then "$z" --version
  list=$("$z" list-sessions -n 2>/dev/null || :)
  printf '\n%s zellij-sessions\n%s\n' "$m" "$list"
  printf '%s\n' "$list" | while IFS= read -r line; do
    case "$line" in ''|*EXITED*) continue;; esac
    name=${{line%% \[Created*}}; [ "$name" = "$line" ] && continue
    printf '\n%s zellij-panes %s\n' "$m" "$name"; "$z" --session "$name" action list-panes --json 2>/dev/null
  done
fi
h=$(find herdr); printf '\n%s herdr %s\n' "$m" "${{h:+yes}}"
if [ -n "$h" ]; then "$h" --version
  printf '\n%s herdr-sessions\n' "$m"; "$h" session list --json 2>/dev/null
fi
printf '\n%s end\n' "$m"
"#);
    let output = ssh::sh(host, &script, None, Duration::from_secs(30), None)?;
    let text = output.text();
    let parts = sections(&text, &m);
    if !parts.iter().any(|(head, _)| *head == "end") {
        let _ = output.checked()?;
        return Err("目标 SSH 没有可用的 /bin/sh，无法管理会话；普通终端仍可使用。".into());
    }
    let mut tools: Vec<Tool> = ["tmux", "zellij", "herdr"].iter().map(|kind| Tool { kind: kind.to_string(), state: "missing".into(), ..Default::default() }).collect();
    let minimum = |kind: &str| match kind { "zellij" => (0, 44), "herdr" => (0, 9), _ => (0, 0) };
    for (head, body) in parts {
        let mut words = head.splitn(2, ' ');
        let (key, argument) = (words.next().unwrap_or(""), words.next().unwrap_or(""));
        match key {
            "tmux" | "zellij" | "herdr" if argument == "yes" => {
                let tool = tools.iter_mut().find(|tool| tool.kind == key).unwrap();
                tool.version = body.trim().lines().next().unwrap_or("").to_string();
                let supported = key == "tmux" || parse_version(&tool.version).is_some_and(|version| version >= minimum(key));
                tool.state = if supported { "available" } else { "outdated" }.into();
            }
            "tmux-sessions" => tools[0].sessions = body.lines().filter_map(|line| {
                let fields: Vec<&str> = line.split('\t').collect();
                (fields.len() == 5).then(|| Session { id: fields[0].into(), name: fields[1].into(), running: true, windows: fields[2].parse().unwrap_or(0),
                    attached: fields[3].parse().unwrap_or(0), created: fields[4].parse().unwrap_or(0), renamable: true, panes: Vec::new(), directory: String::new() })
            }).collect(),
            "tmux-panes" => for line in body.lines() {
                let fields: Vec<&str> = line.split('\t').collect();
                if fields.len() != 8 { continue; }
                if let Some(session) = tools[0].sessions.iter_mut().find(|session| session.id == fields[1]) {
                    session.panes.push(Pane { id: fields[0].into(), group: fields[3].into(), command: fields[5].into(), directory: fields[6].into(), active: fields[7] == "1", ..Default::default() });
                }
            },
            "zellij-sessions" => tools[1].sessions = body.lines().filter_map(|line| {
                let line = line.trim();
                let position = line.rfind(" [Created ")?;
                let name = &line[..position];
                let running = !line[position..].contains("EXITED");
                (!name.is_empty() && !name.starts_with("No ")).then(|| Session { id: name.into(), name: name.into(), running, renamable: running, ..Default::default() })
            }).collect(),
            "zellij-panes" => if let Some(session) = tools[1].sessions.iter_mut().find(|session| session.name == argument) { session.panes = zellij_panes(body); },
            "herdr-sessions" => if let Ok(root) = serde_json::from_str::<Value>(body.trim()) {
                tools[2].sessions = root["sessions"].as_array().cloned().unwrap_or_default().iter().filter_map(|item| {
                    let name = item["name"].as_str()?;
                    validate_name("herdr", name).ok()?;
                    let (running, directory) = (item["running"].as_bool().unwrap_or(false), item["session_dir"].as_str().unwrap_or("").to_string());
                    Some(Session { id: name.into(), name: name.into(), running, renamable: herdr_renamable(running, &directory, name), directory, ..Default::default() })
                }).collect();
            },
            _ => {}
        }
    }
    let running: Vec<String> = tools[2].sessions.iter().filter(|session| session.running).map(|session| session.name.clone()).collect();
    if tools[2].state == "available" && !running.is_empty() {
        let m = marker();
        let body: String = running.iter().enumerate().map(|(index, name)| {
            let name = quote(name);
            format!("printf '\\n%s %s\\n' '{m}' {index}; \"$exe\" --session {name} workspace list 2>/dev/null; printf '\\n%s-\\n' '{m}'; \"$exe\" --session {name} pane list 2>/dev/null\n")
        }).collect();
        if let Ok(output) = ssh::sh(host, &(discover("herdr") + &body + ":"), None, Duration::from_secs(30), None) {
            let text = output.text();
            for (head, body) in sections(&text, &m) {
                let (Ok(index), Some((workspaces, panes))) = (head.trim().parse::<usize>(), body.split_once(&format!("\n{m}-\n"))) else { continue };
                if let Some(session) = running.get(index).and_then(|name| tools[2].sessions.iter_mut().find(|session| &session.name == name)) { session.panes = herdr_panes(workspaces, panes); }
            }
        }
    }
    Ok(tools)
}

/// 本机的 herdr.exe：先找 PATH，再找官方安装目录。Windows 原生没有 tmux 与 Zellij。
pub fn local_herdr() -> Option<std::path::PathBuf> {
    let from_path = std::env::var_os("PATH").into_iter().flat_map(|path| std::env::split_paths(&path).collect::<Vec<_>>()).map(|directory| directory.join("herdr.exe"));
    let installed = std::env::var_os("LOCALAPPDATA").map(|root| std::path::PathBuf::from(root).join("Programs\\Herdr\\bin\\herdr.exe"));
    from_path.chain(installed).find(|candidate| candidate.is_absolute() && candidate.is_file())
}

fn local_run(exe: &std::path::Path, arguments: &[&str], seconds: u64) -> Result<ssh::Output, Failure> {
    use std::os::windows::process::CommandExt;
    let mut command = std::process::Command::new(exe);
    command.args(arguments).creation_flags(0x0800_0000);
    // 不继承外层会话的环境变量，避免 herdr 误判为嵌套。
    for (key, _) in std::env::vars_os() { if key.to_string_lossy().starts_with("HERDR_") { command.env_remove(key); } }
    ssh::run_process(command, None, Duration::from_secs(seconds), None)
}

/// 本机（Windows）的会话：只有 herdr。
pub fn overview_local() -> Result<Vec<Tool>, Failure> {
    let mut tool = Tool { kind: "herdr".into(), state: "missing".into(), ..Default::default() };
    let Some(exe) = local_herdr() else { return Ok(vec![tool]) };
    tool.version = local_run(&exe, &["--version"], 15)?.checked()?.text().trim().lines().next().unwrap_or("").to_string();
    if !parse_version(&tool.version).is_some_and(|version| version >= (0, 9)) { tool.state = "outdated".into(); return Ok(vec![tool]); }
    tool.state = "available".into();
    let root: Value = serde_json::from_str(local_run(&exe, &["session", "list", "--json"], 20)?.checked()?.text().trim()).map_err(|_| "herdr 的会话列表无法识别。".to_string())?;
    for item in root["sessions"].as_array().cloned().unwrap_or_default() {
        let Some(name) = item["name"].as_str().filter(|name| validate_name("herdr", name).is_ok()) else { continue };
        let (running, directory) = (item["running"].as_bool().unwrap_or(false), item["session_dir"].as_str().unwrap_or("").to_string());
        let mut session = Session { id: name.into(), name: name.into(), running, renamable: herdr_renamable(running, &directory, name), directory, ..Default::default() };
        if session.running {
            // 单个会话读取失败时该会话没有窗格，不影响其他会话。
            let workspaces = local_run(&exe, &["--session", name, "workspace", "list"], 15).map(|output| output.text()).unwrap_or_default();
            if let Ok(panes) = local_run(&exe, &["--session", name, "pane", "list"], 15) { session.panes = herdr_panes(&workspaces, &panes.text()); }
        }
        tool.sessions.push(session);
    }
    Ok(vec![tool])
}

pub fn action_local(action: &str, session: &str, name: &str) -> Result<(), Failure> {
    let exe = local_herdr().ok_or("本机没有找到 herdr。")?;
    validate_name("herdr", session)?;
    match action {
        // herdr 没有重命名命令：已停止会话的数据只在 sessions/<名称> 目录里，移动目录即改名；之后核对列表。
        "rename" => {
            validate_name("herdr", name)?;
            let tools = overview_local()?;
            let tool = tools.first().ok_or("本机没有找到 herdr。")?;
            if !tool.version.contains(" 0.9") && !tool.version.starts_with("0.9") { return Err("当前 herdr 版本未验证重命名（仅支持 0.9.x），未改动会话。".into()); }
            if tool.sessions.iter().any(|item| item.name == name) { return Err("已存在同名会话，请换一个名称。".into()); }
            let source = tool.sessions.iter().find(|item| item.name == session).ok_or("herdr 会话已不存在，请刷新后重试。")?;
            if source.running { return Err("herdr 只能重命名已停止的会话，请先停止会话。".into()); }
            if !source.renamable { return Err("herdr 的 default 会话不能重命名。".into()); }
            let from = std::path::PathBuf::from(&source.directory);
            let to = from.parent().ok_or("会话目录不正确。")?.join(name);
            if !from.join("session.json").is_file() || to.exists() { return Err("会话目录状态不符合预期，未改动。".into()); }
            std::fs::rename(&from, &to).map_err(|e| format!("无法重命名会话目录：{e}"))?;
            if overview_local()?.first().is_some_and(|tool| tool.sessions.iter().any(|item| item.name == name && !item.running)) { Ok(()) } else { Err("herdr 会话重命名后列表未更新，请刷新后确认。".into()) }
        }
        "stop" => local_run(&exe, &["session", "stop", session, "--json"], 20)?.checked().map(|_| ()),
        "kill" => { let _ = local_run(&exe, &["session", "stop", session, "--json"], 20); local_run(&exe, &["session", "delete", session, "--json"], 20)?.checked().map(|_| ()) }
        _ => Err("herdr 不支持这个操作。".into()),
    }
}

/// 会话管理操作。`session` 为会话 ID，`pane` 为窗格 ID，`name` 为新名称。
pub fn action(host: &Host, kind: &str, action: &str, session: &str, pane: &str, name: &str) -> Result<(), Failure> {
    if kind == "herdr" && is_windows(host) { return action_windows(host, action, session, name); }
    let (s, p, n) = (quote(session), quote(pane), quote(name));
    if matches!(action, "create" | "rename") { validate_name(kind, name)?; }
    let body = match (kind, action) {
        ("tmux", "create") => format!("\"$exe\" -u new-session -d -s {n}"),
        ("tmux", "rename") => format!("\"$exe\" -u rename-session -t {s} {n}"),
        ("tmux", "kill") => format!("\"$exe\" -u kill-session -t {s}"),
        ("tmux", "window") => format!("\"$exe\" -u new-window -t {s}"),
        ("tmux", "split") => format!("\"$exe\" -u split-window -h -t {p}"),
        ("tmux", "select") => format!("\"$exe\" -u select-window -t {p} \\; select-pane -t {p}"),
        ("zellij", "create") => format!("\"$exe\" attach -b {n}"),
        ("zellij", "rename") => format!("\"$exe\" --session {s} action rename-session {n}"),
        ("zellij", "kill") => format!("\"$exe\" delete-session --force {s}"),
        ("herdr", "stop") => format!("\"$exe\" session stop {s} --json"),
        ("herdr", "rename") => {
            let tools = overview(host)?;
            let tool = tools.iter().find(|tool| tool.kind == "herdr").ok_or("这台主机上没有找到 herdr。")?;
            if !parse_version(&tool.version).is_some_and(|version| version == (0, 9)) { return Err("当前 herdr 版本未验证重命名（仅支持 0.9.x），未改动会话。".into()); }
            if tool.sessions.iter().any(|item| item.name == name) { return Err("已存在同名会话，请换一个名称。".into()); }
            let source = tool.sessions.iter().find(|item| item.name == session).ok_or("herdr 会话已不存在，请刷新后重试。")?;
            if source.running { return Err("herdr 只能重命名已停止的会话，请先停止会话。".into()); }
            if !source.renamable || !source.directory.starts_with('/') { return Err("herdr 的 default 会话不能重命名。".into()); }
            let (from, to) = (quote(&source.directory), quote(&format!("{}/{name}", source.directory.rsplit_once('/').map(|(parent, _)| parent).unwrap_or(""))));
            format!("[ -d {from} ] && [ -f {from}/session.json ] && [ ! -e {to} ] && [ ! -L {to} ] || exit 3; mv {from} {to}")
        }
        ("tmux", "mouse") => format!("\"$exe\" -u set-option -t {s} mouse on"),
        // 让 tmux 接收窗格程序发出的 OSC 52：只对当前运行的 tmux 服务生效，不改配置文件。
        ("tmux", "clipboard") => "\"$exe\" -u set-option -s set-clipboard on".to_string(),
        ("herdr", "kill") => format!("\"$exe\" session stop {s} --json >/dev/null 2>&1; \"$exe\" session delete {s} --json"),
        _ => return Err(format!("{} 不支持这个操作。", title(kind))),
    };
    ssh::sh(host, &(discover(kind) + &body), None, Duration::from_secs(20), None)?.checked().map(|_| ())
}

/// tmux 会话当前窗格的工作目录（用于定位目录与分屏继承）。
pub fn tmux_directory(host: &Host, session: &str) -> Result<String, Failure> {
    let script = discover("tmux") + &format!("\"$exe\" -u display-message -p -t {} '#{{pane_current_path}}'", quote(session));
    let path = ssh::sh(host, &script, None, Duration::from_secs(15), None)?.checked()?.text().trim().to_string();
    if path.starts_with('/') { Ok(path) } else { Err("无法读取 tmux 窗格的当前目录。".into()) }
}

/// 窗格前台程序是否处于容器、嵌套 SSH 等环境，以及 tmux 是否接收窗格程序发出的 OSC 52（set-clipboard 为 on）。
/// 嵌套环境里程序的复制请求在 set-clipboard 不是 on 时会被 tmux 拦下。
pub fn tmux_clipboard_relay(host: &Host, session: &str) -> Result<(bool, bool), Failure> {
    let script = discover("tmux") + &format!("\"$exe\" -u display-message -p -t {} '#{{pane_current_command}}' && \"$exe\" -u show-options -s -v set-clipboard", quote(session));
    let text = ssh::sh(host, &script, None, Duration::from_secs(15), None)?.checked()?.text();
    let lines: Vec<&str> = text.lines().map(str::trim).filter(|line| !line.is_empty()).collect();
    if lines.len() != 2 { return Ok((false, true)); }
    Ok((["ssh", "mosh", "docker", "podman", "su", "sudo"].contains(&lines[0]), lines[1] == "on"))
}

/// 读取 tmux 会话当前窗格在复制模式下的选区（不改动选区，不写 tmux 的剪贴板）。没有选区时返回 None。
/// 做法与 Mac 版一致：用 copy-selection-no-clear 写入一次性缓冲区，读出后删除；读取前后核对窗格与选区未变。
pub fn tmux_selection(host: &Host, session: &str) -> Result<Option<String>, Failure> {
    let format = "#{session_id}\t#{pane_id}\t#{pane_mode}\t#{selection_present}\t#{selection_start_x}\t#{selection_start_y}\t#{selection_end_x}\t#{selection_end_y}\t#{pane_dead}\t#{version}\t#{set-clipboard}";
    let prefix = format!("farport-copy-{}-", uuid::Uuid::new_v4().simple());
    let m = marker();
    let script = discover("tmux") + &format!(r#"t={session}; f='{format}'
before=$("$exe" -u display-message -p -t "$t" "$f") || exit 4
printf '%s\n' "$before"
[ "$(printf '%s' "$before" | cut -f3)" = copy-mode ] && [ "$(printf '%s' "$before" | cut -f4)" = 1 ] && [ "$(printf '%s' "$before" | cut -f9)" = 0 ] || exit 0
pane=$(printf '%s' "$before" | cut -f2)
version=$(printf '%s' "$before" | cut -f10); major=${{version%%.*}}; minor=${{version#*.}}; minor=${{minor%%[!0-9]*}}
flag=; if [ "${{major:-0}}" -gt 3 ] || {{ [ "${{major:-0}}" -eq 3 ] && [ "${{minor:-0}}" -ge 6 ]; }}; then flag=-C; fi
if [ -z "$flag" ] && [ "$(printf '%s' "$before" | cut -f11)" != off ]; then exit 6; fi
"$exe" -u send-keys -t "$pane" -X copy-selection-no-clear $flag '{prefix}' || exit 5
name=$("$exe" -u list-buffers -F '#{{buffer_name}}' | grep -F '{prefix}' | head -1)
[ -n "$name" ] || exit 0
printf '{m}\n'
"$exe" -u save-buffer -b "$name" -
printf '\n{m}\n'
"$exe" -u display-message -p -t "$t" "$f"
"$exe" -u delete-buffer -b "$name"
"#, session = quote(session));
    let output = ssh::sh(host, &script, None, Duration::from_secs(15), None)?;
    if output.status == 6 { return Err("当前 tmux 无法独立读取选区；请按住 Shift 拖选后复制。".into()); }
    let text = output.checked()?.text();
    let Some((head, rest)) = text.split_once(&format!("{m}\n")) else { return Ok(None) };
    let Some((selection, after)) = rest.rsplit_once(&format!("\n{m}\n")) else { return Ok(None) };
    if head.trim_end() != after.trim_end() { return Err("tmux 窗格或选区已变化，请重新选择后复制。".into()); }
    if selection.len() > 1024 * 1024 { return Err("tmux 选区超过 1 MiB，未写入剪贴板。".into()); }
    Ok((!selection.is_empty()).then(|| selection.to_string()))
}
