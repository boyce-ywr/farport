//! Agent 会话：读取 SSH 主机上 Claude Code、Codex、Pi 的会话元数据，并在新终端标签中新建或恢复。
//! 扫描脚本与 Mac 版共用（`agent_sessions.py`），在目标机登录 Shell 里用 python3 执行；只回传元数据，不传聊天正文，不改写历史。
use crate::ssh::{self, quote};
use crate::store::{Failure, Host};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;

const SCRIPT: &str = include_str!("../../../Sources/OpenSSHBackend/Resources/agent_sessions.py");

#[derive(Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Record {
    pub tool: String,
    #[serde(rename = "sessionID")]
    pub session_id: String,
    pub directory: String,
    pub file: String,
    pub data_root: String,
    pub modified: f64,
    #[serde(default)]
    pub last_active: Option<f64>,
    #[serde(default)]
    pub activity_source: Option<String>,
    #[serde(default)]
    pub title: String,
}

/// 新终端标签要执行的 Agent 启动请求。
#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Launch {
    pub tool: String,
    pub directory: String,
    pub executable: String,
    /// new、picker、resume、shell
    pub action: String,
    #[serde(default)]
    pub record: Option<Record>,
    /// 放进这个名字的新 tmux 会话里运行（主机“连接时进入”为 tmux 时）；之后重连只附着该会话，不重跑命令。
    #[serde(default)]
    pub tmux: Option<String>,
}

fn valid_path(path: &str) -> bool { path.starts_with('/') && path.len() <= 8192 && !path.chars().any(char::is_control) }

fn login(command: &str) -> String { format!("\"${{SHELL:-/bin/sh}}\" -l -c {}", quote(command)) }

fn query(host: &Host, arguments: &[&str]) -> Result<String, Failure> {
    // 脚本经标准输入交给 `python3 -`：Windows 的命令行长度上限放不下整份脚本。
    let command = ["python3", "-"].iter().chain(arguments).map(|part| quote(part)).collect::<Vec<_>>().join(" ");
    let output = ssh::run(host, &login(&command), Some(SCRIPT.as_bytes().to_vec()), Duration::from_secs(90), None)?;
    if output.status == 255 { return Err(output.checked().err().unwrap_or_default()); }
    if output.status != 0 { return Err("无法读取该设备的会话：需要可用的 Python 3、工具数据权限和有效工作目录；不会安装依赖或修改历史。".into()); }
    Ok(output.text())
}

/// 读取所选工具的全部会话记录与正在运行的 Agent 进程；返回脚本输出的 JSON。
/// `tool` 为空时读取全部工具；`recent` 大于 0 时每个工具只解析最近这么多个会话文件。
pub fn listing(host: &Host, tool: &str, recent: u32) -> Result<Value, Failure> {
    if !["", "claude", "codex", "pi"].contains(&tool) { return Err("不支持的 Agent 工具。".into()); }
    let probe = ssh::run(host, &login("if command -v python3 >/dev/null 2>&1; then printf '\\nFARPORT_PYTHON=1\\n'; else printf '\\nFARPORT_PYTHON=0\\n'; fi; printf 'FARPORT_HOME=%s\\n' \"$HOME\""), None, Duration::from_secs(30), None)?.checked()?.text();
    if !probe.lines().any(|line| line == "FARPORT_PYTHON=1") {
        let home = probe.lines().find_map(|line| line.strip_prefix("FARPORT_HOME=")).unwrap_or("");
        return Ok(serde_json::json!({ "home": home, "tools": [], "sessions": [], "notices": ["python3-unavailable"], "truncated": false, "live": [] }));
    }
    let count = recent.to_string();
    let mut arguments = vec!["--history"];
    if !tool.is_empty() { arguments.extend(["--tool", tool]); }
    if recent > 0 { arguments.extend(["--recent", count.as_str()]); }
    let text = query(host, &arguments)?;
    // 登录 Shell 的启动脚本可能先输出别的内容：取最后一个以 { 开头的行。
    let line = text.lines().rev().find(|line| line.starts_with('{')).ok_or("会话读取结果无法识别。")?;
    serde_json::from_str(line).map_err(|_| "会话读取结果无法识别。".into())
}

/// 终端标签中由 ssh 执行的启动命令。恢复前在目标机复核会话记录仍与列表一致。
pub fn command(host: &Host, launch: &Launch) -> Result<String, Failure> {
    if !valid_path(&launch.directory) || (launch.action != "shell" && !valid_path(&launch.executable)) { return Err("工作目录或工具路径无效。".into()); }
    let prefix = format!("cd -- {} && ", quote(&launch.directory));
    if launch.action == "shell" { return Ok(login(&(prefix + "exec \"${SHELL:-/bin/sh}\" -l"))); }
    let mut arguments: Vec<String> = Vec::new();
    let mut guard = String::new();
    match (launch.action.as_str(), launch.tool.as_str()) {
        ("new", "claude" | "codex" | "pi") => {}
        ("picker", "codex") => arguments.push("resume".into()),
        ("picker", "claude" | "pi") => arguments.push("--resume".into()),
        ("resume", tool) => {
            let record = launch.record.as_ref().ok_or("会话记录无效或不兼容，未启动恢复。")?;
            let valid = record.tool == tool && uuid::Uuid::parse_str(&record.session_id).is_ok() && valid_path(&record.directory) && valid_path(&record.file)
                && valid_path(&record.data_root) && record.file.ends_with(".jsonl");
            if !valid { return Err("会话记录无效或不兼容，未启动恢复。".into()); }
            if record.directory != launch.directory { return Err("会话与目标工作目录不一致，未启动恢复。".into()); }
            let verify = serde_json::to_string(record).map_err(|e| e.to_string())?;
            query(host, &["--verify", &verify]).map_err(|_| "会话记录已变化或不可用，未启动恢复。请刷新列表后重试。".to_string())?;
            let parent = record.data_root.rsplit_once('/').map(|(parent, _)| parent).unwrap_or("/");
            let (key, root) = match tool {
                "claude" => ("CLAUDE_CONFIG_DIR", parent), "codex" => ("CODEX_HOME", parent), "pi" => ("PI_CODING_AGENT_SESSION_DIR", record.data_root.as_str()),
                _ => return Err("不支持的 Agent 工具。".into()),
            };
            guard = format!("test -r {} && export {key}={} && ", quote(&record.file), quote(root));
            arguments = match tool {
                "claude" => vec!["--resume".into(), record.session_id.clone()],
                "codex" => vec!["resume".into(), record.session_id.clone(), "--cd".into(), launch.directory.clone()],
                _ => vec!["--session".into(), record.file.clone()],
            };
        }
        _ => return Err("不支持的 Agent 操作。".into()),
    }
    // 启动前在目标机确认目录与工具还在；带参数启动（恢复、原生选择器）时再确认这个版本的工具支持所需参数（与 Mac 版一致）。
    let ready = format!("test -d {} && test -x {}", quote(&launch.directory), quote(&launch.executable));
    if ssh::run(host, &login(&ready), None, Duration::from_secs(30), None)?.status != 0 { return Err("工具或工作目录已不存在，未启动会话。".into()); }
    if !arguments.is_empty() {
        let help: Vec<&str> = if launch.tool == "codex" { vec![&launch.executable, "resume", "--help"] } else { vec![&launch.executable, "--help"] };
        let output = ssh::run(host, &login(&(help.iter().map(|part| quote(part)).collect::<Vec<_>>().join(" ") + " 2>&1")), None, Duration::from_secs(40), None)?;
        let text = output.text();
        let required = if launch.tool == "codex" { "--last" } else if launch.tool == "pi" && launch.record.is_some() { "--session" } else { "--resume" };
        if output.status != 0 || !text.contains(required) || (launch.tool == "codex" && launch.record.is_some() && !text.contains("--cd")) {
            return Err("当前工具版本未确认支持此恢复方式，请使用其原生界面或更新后重试。".into());
        }
    }
    let exec = std::iter::once(&launch.executable).chain(&arguments).map(|part| quote(part)).collect::<Vec<_>>().join(" ");
    let inner = login(&format!("{prefix}{guard}exec {exec}"));
    match &launch.tmux {
        Some(session) => {
            crate::mux::validate_name("tmux", session)?;
            // 在新的独立 tmux 会话里启动；同名会话已存在时失败，不覆盖。
            Ok(login(&format!("exec tmux new-session -s {} {}", quote(session), quote(&inner))))
        }
        None => Ok(inner),
    }
}

/// 只读取正在运行的 Agent 进程（用于定时刷新运行状态，不重新扫描历史）。
pub fn live(host: &Host) -> Result<Value, Failure> {
    let text = query(host, &["--live"])?;
    let line = text.lines().rev().find(|line| line.starts_with('{')).ok_or("会话读取结果无法识别。")?;
    serde_json::from_str::<Value>(line).map(|root| root["live"].clone()).map_err(|_| "会话读取结果无法识别。".into())
}
