//! 应用数据目录与主机配置。`hosts.json` 与 Mac 版 `HostProfile` 字段一致，未识别字段原样保留，便于两端互相导入。
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::path::PathBuf;

pub type Failure = String;

fn default_port() -> u16 { 22 }
fn default_group() -> String { "我的主机".into() }
fn default_color() -> String { "mint".into() }

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Host {
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub address: String,
    #[serde(default = "default_port")]
    pub port: u16,
    #[serde(default)]
    pub username: String,
    #[serde(default = "default_group")]
    pub group: String,
    #[serde(default)]
    pub identity_file: String,
    #[serde(default)]
    pub jump_host: String,
    #[serde(default)]
    pub prefers_tmux: bool,
    #[serde(default)]
    pub last_session: String,
    #[serde(default = "default_color")]
    pub color: String,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

fn unsafe_text(value: &str) -> bool { value.chars().any(|c| c.is_whitespace() || c.is_control()) }

impl Host {
    pub fn validate(&self) -> Result<(), Failure> {
        if self.name.trim().is_empty() { return Err("请输入主机名称。".into()); }
        if self.address.is_empty() || self.address.starts_with('-') || unsafe_text(&self.address) || self.address.contains('@') || self.address.contains('/') {
            return Err("主机地址应为 IP、域名或 SSH 配置别名，不能包含空格、@ 或 /。".into());
        }
        if self.port == 0 { return Err("端口必须在 1–65535 之间。".into()); }
        if unsafe_text(&self.username) || self.username.starts_with('-') { return Err("用户名格式不正确。".into()); }
        if self.identity_file.contains('\0') || self.identity_file.contains('\n') || self.jump_host.starts_with('-') || unsafe_text(&self.jump_host) {
            return Err("密钥路径或跳板机格式不正确。".into());
        }
        Ok(())
    }
}

/// 默认 `%APPDATA%\Farport`；验收时用 `FARPORT_DATA_DIR` 指向隔离目录。
pub fn data_dir() -> Result<PathBuf, Failure> {
    let root = match std::env::var_os("FARPORT_DATA_DIR") {
        Some(value) if !value.is_empty() => PathBuf::from(value),
        _ => PathBuf::from(std::env::var_os("APPDATA").ok_or("找不到 APPDATA 目录。")?).join("Farport"),
    };
    std::fs::create_dir_all(&root).map_err(|e| format!("无法创建应用数据目录：{e}"))?;
    Ok(root)
}

pub fn known_hosts() -> Result<PathBuf, Failure> {
    let path = data_dir()?.join("known_hosts");
    if !path.exists() { std::fs::write(&path, b"").map_err(|e| e.to_string())?; }
    Ok(path)
}

pub fn load_hosts() -> Result<Vec<Host>, Failure> {
    let path = data_dir()?.join("hosts.json");
    if !path.exists() { return Ok(Vec::new()); }
    let text = std::fs::read_to_string(&path).map_err(|e| format!("无法读取主机配置：{e}"))?;
    serde_json::from_str(&text).map_err(|e| format!("主机配置格式不正确：{e}"))
}

pub fn save_hosts(hosts: &[Host]) -> Result<(), Failure> {
    for host in hosts { host.validate()?; }
    let path = data_dir()?.join("hosts.json");
    let partial = path.with_extension("json.part");
    let text = serde_json::to_string_pretty(hosts).map_err(|e| e.to_string())?;
    std::fs::write(&partial, text).map_err(|e| format!("无法保存主机配置：{e}"))?;
    std::fs::rename(&partial, &path).map_err(|e| format!("无法保存主机配置：{e}"))
}

pub fn host(id: &str) -> Result<Host, Failure> {
    load_hosts()?.into_iter().find(|host| host.id == id).ok_or_else(|| "主机不存在，请刷新后重试。".into())
}

/// 从 OpenSSH 配置文件导入主机：每个不含通配符的 Host 别名一台，用 `ssh -G` 解析实际的用户、端口。
/// 地址保留别名并记录配置文件路径，连接时由 ssh 按该配置解析（HostName、ProxyJump、IdentityFile 等都生效）。
pub fn import_ssh_config(path: &str) -> Result<usize, Failure> {
    use std::os::windows::process::CommandExt;
    let text = std::fs::read_to_string(path).map_err(|e| format!("无法读取 SSH 配置：{e}"))?;
    let aliases: Vec<String> = text.lines().filter_map(|line| {
        let line = line.trim();
        let (key, rest) = line.split_once(|c: char| c.is_whitespace() || c == '=')?;
        key.eq_ignore_ascii_case("host").then(|| rest.split_whitespace().map(String::from).collect::<Vec<_>>())
    }).flatten().filter(|alias| !alias.contains(['*', '?', '!']) && !alias.starts_with('-')).collect();
    let mut hosts = load_hosts()?;
    let mut added = 0;
    for alias in aliases {
        if hosts.iter().any(|host| host.address == alias && host.extra.get("configFile").and_then(|v| v.as_str()) == Some(path)) { continue; }
        let output = std::process::Command::new(crate::ssh::ssh_exe()).args(["-F", path, "-G", &alias]).creation_flags(0x0800_0000).output().map_err(|e| e.to_string())?;
        if !output.status.success() { continue; }
        let resolved = String::from_utf8_lossy(&output.stdout).into_owned();
        let value = |key: &str| resolved.lines().find_map(|line| line.strip_prefix(key).and_then(|rest| rest.strip_prefix(' '))).unwrap_or("").to_string();
        let mut extra = Map::new();
        extra.insert("configFile".into(), Value::String(path.to_string()));
        let host = Host { id: uuid::Uuid::new_v4().to_string().to_uppercase(), name: alias.clone(), address: alias, port: value("port").parse().unwrap_or(22), username: value("user"),
                          group: "SSH 配置".into(), identity_file: String::new(), jump_host: String::new(), prefers_tmux: false, last_session: String::new(), color: "mint".into(), extra };
        if host.validate().is_ok() { hosts.push(host); added += 1; }
    }
    save_hosts(&hosts)?;
    Ok(added)
}
