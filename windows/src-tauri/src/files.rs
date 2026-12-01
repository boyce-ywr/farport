//! 文件访问：`Files` 统一本机磁盘与远端 SFTP。SFTP 为运行在 `ssh -s sftp` 上的 v3 协议客户端，读写均流水线化。
use crate::ssh;
use crate::store::{Failure, Host};
use serde::Serialize;
use std::collections::{HashMap, VecDeque};
use std::io::{Read, Write};
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};

#[derive(Serialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct Entry {
    pub name: String,
    pub path: String,
    pub size: u64,
    pub modified: u64,
    pub mode: u32,
    pub is_dir: bool,
    pub is_link: bool,
}

pub trait Files: Send {
    /// 规范化路径；空字符串表示默认位置（远端主目录、本机用户目录）。
    fn resolve(&mut self, path: &str) -> Result<String, Failure>;
    fn list(&mut self, path: &str) -> Result<Vec<Entry>, Failure>;
    fn stat(&mut self, path: &str) -> Result<Option<Entry>, Failure>;
    fn mkdir(&mut self, path: &str) -> Result<(), Failure>;
    fn remove_file(&mut self, path: &str) -> Result<(), Failure>;
    fn remove_dir(&mut self, path: &str) -> Result<(), Failure>;
    /// `replace` 为 true 时覆盖已有的普通文件。
    fn rename(&mut self, from: &str, to: &str, replace: bool) -> Result<(), Failure>;
    fn reader<'a>(&'a mut self, path: &str) -> Result<Box<dyn Read + 'a>, Failure> { self.reader_at(path, 0) }
    /// 从 `offset` 起顺序读取。
    fn reader_at<'a>(&'a mut self, path: &str, offset: u64) -> Result<Box<dyn Read + 'a>, Failure>;
    /// 向已有文件从 `offset` 起写入 `source` 的全部内容（断点续传）。
    fn append(&mut self, path: &str, offset: u64, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure>;
    /// 新建文件（已存在则失败）并写入 `source` 的全部内容；`progress` 收到每次写入的字节数，返回 false 时中止。
    fn write_new(&mut self, path: &str, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure>;
    fn join(&self, parent: &str, name: &str) -> String;
    fn parent(&self, path: &str) -> Option<String>;
    fn chmod(&mut self, _path: &str, _mode: u32) -> Result<(), Failure> { Ok(()) }
    /// 设置修改时间（秒）；不支持时忽略。
    fn set_modified(&mut self, _path: &str, _seconds: u64) -> Result<(), Failure> { Ok(()) }
    /// 上一次 `list` 中因文件名不是合法 UTF-8 或含控制字符而跳过的条目数。
    fn skipped(&self) -> u32 { 0 }
    /// 从 `offset` 起最多读取 `length` 字节。
    fn read_at(&mut self, path: &str, offset: u64, length: usize) -> Result<Vec<u8>, Failure>;
}

pub fn valid_name(name: &str) -> bool {
    !name.is_empty() && name != "." && name != ".." && !name.contains(['/', '\\', '\0', '\n'])
}

// ---------- 本机 ----------

pub struct Local;

fn local_entry(path: &std::path::Path) -> Option<Entry> {
    let link = std::fs::symlink_metadata(path).ok()?;
    let meta = std::fs::metadata(path).unwrap_or_else(|_| link.clone());
    let modified = meta.modified().ok().and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
    Some(Entry {
        name: path.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_else(|| path.to_string_lossy().into_owned()),
        path: path.to_string_lossy().into_owned(), size: if meta.is_dir() { 0 } else { meta.len() }, modified, mode: 0, is_dir: meta.is_dir(), is_link: link.file_type().is_symlink(),
    })
}

fn local_copy(file: &mut std::fs::File, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
    let mut buffer = vec![0u8; 256 * 1024];
    loop {
        let count = source.read(&mut buffer).map_err(|e| e.to_string())?;
        if count == 0 { break; }
        file.write_all(&buffer[..count]).map_err(|e| format!("写入失败：{e}"))?;
        if !progress(count as u64) { return Err(ssh::CANCELLED.into()); }
    }
    file.sync_all().map_err(|e| e.to_string())
}

impl Files for Local {
    fn resolve(&mut self, path: &str) -> Result<String, Failure> {
        if path.is_empty() { return std::env::var("USERPROFILE").map_err(|_| "找不到用户目录。".to_string()); }
        if path == "\\" { return Ok(path.into()); }
        if !std::path::Path::new(path).is_dir() { return Err(format!("目录不存在或无法访问：{path}")); }
        Ok(path.to_string())
    }
    fn list(&mut self, path: &str) -> Result<Vec<Entry>, Failure> {
        if path == "\\" {
            // 盘符列表
            return Ok(('A'..='Z').map(|letter| format!("{letter}:\\")).filter(|root| std::path::Path::new(root).exists())
                .map(|root| Entry { name: root.trim_end_matches('\\').into(), path: root, is_dir: true, ..Default::default() }).collect());
        }
        let mut entries = Vec::new();
        for item in std::fs::read_dir(path).map_err(|e| format!("无法读取目录：{e}"))? {
            if let Some(entry) = item.ok().and_then(|item| local_entry(&item.path())) { entries.push(entry); }
        }
        Ok(entries)
    }
    fn stat(&mut self, path: &str) -> Result<Option<Entry>, Failure> { Ok(local_entry(std::path::Path::new(path))) }
    fn mkdir(&mut self, path: &str) -> Result<(), Failure> { std::fs::create_dir(path).map_err(|e| format!("无法创建目录：{e}")) }
    fn set_modified(&mut self, path: &str, seconds: u64) -> Result<(), Failure> {
        // 目录要用 FILE_FLAG_BACKUP_SEMANTICS 才能打开；对文件加这个标志没有影响。
        use std::os::windows::fs::OpenOptionsExt;
        if let Ok(file) = std::fs::OpenOptions::new().write(true).custom_flags(0x0200_0000).open(path) { let _ = file.set_modified(std::time::UNIX_EPOCH + std::time::Duration::from_secs(seconds)); }
        Ok(())
    }
    fn remove_file(&mut self, path: &str) -> Result<(), Failure> { std::fs::remove_file(path).map_err(|e| format!("无法删除文件：{e}")) }
    fn remove_dir(&mut self, path: &str) -> Result<(), Failure> { std::fs::remove_dir(path).map_err(|e| format!("无法删除目录：{e}")) }
    fn rename(&mut self, from: &str, to: &str, replace: bool) -> Result<(), Failure> {
        if !replace && std::path::Path::new(to).exists() { return Err("目标已存在。".into()); }
        std::fs::rename(from, to).map_err(|e| format!("无法重命名：{e}"))
    }
    fn reader_at<'a>(&'a mut self, path: &str, offset: u64) -> Result<Box<dyn Read + 'a>, Failure> {
        use std::io::Seek;
        let mut file = std::fs::File::open(path).map_err(|e| format!("无法读取文件：{e}"))?;
        file.seek(std::io::SeekFrom::Start(offset)).map_err(|e| e.to_string())?;
        Ok(Box::new(file))
    }
    fn append(&mut self, path: &str, offset: u64, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
        use std::io::Seek;
        let mut file = std::fs::OpenOptions::new().write(true).open(path).map_err(|e| format!("无法写入文件：{e}"))?;
        file.set_len(offset).and_then(|_| file.seek(std::io::SeekFrom::Start(offset))).map_err(|e| e.to_string())?;
        local_copy(&mut file, source, progress)
    }
    fn read_at(&mut self, path: &str, offset: u64, length: usize) -> Result<Vec<u8>, Failure> {
        use std::io::Seek;
        let mut file = std::fs::File::open(path).map_err(|e| format!("无法读取文件：{e}"))?;
        file.seek(std::io::SeekFrom::Start(offset)).map_err(|e| e.to_string())?;
        let mut data = Vec::new();
        file.take(length as u64).read_to_end(&mut data).map_err(|e| format!("无法读取文件：{e}"))?;
        Ok(data)
    }
    fn write_new(&mut self, path: &str, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
        let mut file = std::fs::OpenOptions::new().write(true).create_new(true).open(path).map_err(|e| format!("无法创建文件：{e}"))?;
        local_copy(&mut file, source, progress)
    }
    fn join(&self, parent: &str, name: &str) -> String {
        if parent == "\\" { return name.to_string(); }
        if parent.ends_with('\\') || parent.ends_with('/') { format!("{parent}{name}") } else { format!("{parent}\\{name}") }
    }
    fn parent(&self, path: &str) -> Option<String> {
        if path == "\\" { return None; }
        match std::path::Path::new(path).parent() {
            Some(parent) if !parent.as_os_str().is_empty() => Some(parent.to_string_lossy().into_owned()),
            _ => Some("\\".into()),
        }
    }
}

// ---------- SFTP ----------

const CHUNK: usize = 32 * 1024;
const WINDOW: usize = 32;

struct Packet { kind: u8, id: u32, body: Vec<u8>, at: usize }

impl Packet {
    fn u32(&mut self) -> Result<u32, Failure> {
        let bytes = self.body.get(self.at..self.at + 4).ok_or("SFTP 协议错误：数据包过短。")?;
        self.at += 4;
        Ok(u32::from_be_bytes(bytes.try_into().unwrap()))
    }
    fn u64(&mut self) -> Result<u64, Failure> { Ok(((self.u32()? as u64) << 32) | self.u32()? as u64) }
    fn bytes(&mut self) -> Result<Vec<u8>, Failure> {
        let length = self.u32()? as usize;
        let bytes = self.body.get(self.at..self.at + length).ok_or("SFTP 协议错误：数据包过短。")?.to_vec();
        self.at += length;
        Ok(bytes)
    }
    fn string(&mut self) -> Result<String, Failure> { Ok(String::from_utf8_lossy(&self.bytes()?).into_owned()) }
    fn attrs(&mut self) -> Result<Entry, Failure> {
        let flags = self.u32()?;
        let mut entry = Entry::default();
        if flags & 1 != 0 { entry.size = self.u64()?; }
        if flags & 2 != 0 { self.u32()?; self.u32()?; }
        if flags & 4 != 0 { entry.mode = self.u32()?; }
        if flags & 8 != 0 { self.u32()?; entry.modified = self.u32()? as u64; }
        if flags & 0x8000_0000 != 0 { for _ in 0..self.u32()? { self.bytes()?; self.bytes()?; } }
        entry.is_dir = entry.mode & 0o170000 == 0o040000;
        entry.is_link = entry.mode & 0o170000 == 0o120000;
        Ok(entry)
    }
    /// STATUS 包转为结果；`Ok(false)` 表示 EOF。
    fn status(&mut self) -> Result<bool, Failure> {
        if self.kind != 101 { return Err(format!("SFTP 协议错误：意外的回应类型 {}。", self.kind)); }
        match self.u32()? {
            0 => Ok(true),
            1 => Ok(false),
            code => {
                let message = self.string().unwrap_or_default();
                Err(match code { 2 => "文件或目录不存在。".into(), 3 => "权限不足。".into(), _ if message.is_empty() => format!("SFTP 操作失败（{code}）。"), _ => message })
            }
        }
    }
}

fn put(buffer: &mut Vec<u8>, bytes: &[u8]) { buffer.extend((bytes.len() as u32).to_be_bytes()); buffer.extend(bytes); }

pub struct Sftp {
    child: Child,
    input: ChildStdin,
    output: std::io::BufReader<ChildStdout>,
    next: u32,
    posix_rename: bool,
    stray: HashMap<u32, Packet>,
    skipped: u32,
}

impl Drop for Sftp {
    fn drop(&mut self) { ssh::kill_tree(&mut self.child); }
}

impl Sftp {
    pub fn connect(host: &Host) -> Result<Sftp, Failure> {
        let mut command = Command::new(ssh::ssh_exe());
        command.args(ssh::options(host, false)?).args(["-s", &host.address, "sftp"]).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped());
        ssh::background(&mut command, host);
        let mut child = command.spawn().map_err(|e| format!("无法启动 ssh：{e}"))?;
        let (input, output) = (child.stdin.take().unwrap(), std::io::BufReader::with_capacity(256 * 1024, child.stdout.take().unwrap()));
        let mut client = Sftp { child, input, output, next: 0, posix_rename: false, stray: HashMap::new(), skipped: 0 };
        let handshake = (|| -> Result<(), Failure> {
            client.input.write_all(&[0, 0, 0, 5, 1, 0, 0, 0, 3]).and_then(|_| client.input.flush()).map_err(|e| e.to_string())?;
            let mut packet = client.read_packet(false)?;
            if packet.kind != 2 { return Err("SFTP 握手失败。".into()); }
            while packet.at < packet.body.len() {
                let (name, _) = (packet.string()?, packet.bytes()?);
                if name == "posix-rename@openssh.com" { client.posix_rename = true; }
            }
            Ok(())
        })();
        if let Err(error) = handshake {
            ssh::kill_tree(&mut client.child);
            let mut detail = String::new();
            if let Some(mut stderr) = client.child.stderr.take() { let _ = stderr.read_to_string(&mut detail); }
            return Err(if detail.trim().is_empty() { format!("无法建立 SFTP 连接：{error}") } else { detail.trim().to_string() });
        }
        Ok(client)
    }

    /// `with_id` 为 false 时（VERSION 包）类型字节后直接是正文。
    fn read_packet(&mut self, with_id: bool) -> Result<Packet, Failure> {
        let mut head = [0u8; 5];
        self.output.read_exact(&mut head).map_err(|_| "SFTP 连接已断开。".to_string())?;
        let length = u32::from_be_bytes(head[..4].try_into().unwrap()) as usize;
        if length == 0 || length > 4 * 1024 * 1024 { return Err("SFTP 协议错误：数据包长度不合法。".into()); }
        let mut body = vec![0u8; length - 1];
        self.output.read_exact(&mut body).map_err(|_| "SFTP 连接已断开。".to_string())?;
        let mut packet = Packet { kind: head[4], id: 0, body, at: 0 };
        if with_id { packet.id = packet.u32()?; } else { packet.at = 4; }
        Ok(packet)
    }
    fn send(&mut self, kind: u8, body: &[u8]) -> Result<u32, Failure> {
        self.next = self.next.wrapping_add(1);
        let mut packet = Vec::with_capacity(body.len() + 9);
        packet.extend(((body.len() + 5) as u32).to_be_bytes());
        packet.push(kind);
        packet.extend(self.next.to_be_bytes());
        packet.extend(body);
        self.input.write_all(&packet).map_err(|_| "SFTP 连接已断开。".to_string())?;
        Ok(self.next)
    }
    fn receive(&mut self, id: u32) -> Result<Packet, Failure> {
        self.input.flush().map_err(|_| "SFTP 连接已断开。".to_string())?;
        if let Some(packet) = self.stray.remove(&id) { return Ok(packet); }
        loop {
            let packet = self.read_packet(true)?;
            if packet.id == id { return Ok(packet); }
            self.stray.insert(packet.id, packet);
        }
    }
    fn call(&mut self, kind: u8, body: &[u8]) -> Result<Packet, Failure> { let id = self.send(kind, body)?; self.receive(id) }
    fn path_call(&mut self, kind: u8, path: &str) -> Result<Packet, Failure> { let mut body = Vec::new(); put(&mut body, path.as_bytes()); self.call(kind, &body) }
    fn handle(&mut self, mut packet: Packet) -> Result<Vec<u8>, Failure> {
        if packet.kind != 102 { packet.status()?; return Err("SFTP 协议错误：没有返回句柄。".into()); }
        packet.bytes()
    }
    fn close(&mut self, handle: &[u8]) { let mut body = Vec::new(); put(&mut body, handle); let _ = self.call(4, &body).and_then(|mut packet| packet.status()); }
    fn open(&mut self, path: &str, flags: u32, mode: Option<u32>) -> Result<Vec<u8>, Failure> {
        let mut body = Vec::new();
        put(&mut body, path.as_bytes());
        body.extend(flags.to_be_bytes());
        match mode { Some(mode) => { body.extend(4u32.to_be_bytes()); body.extend(mode.to_be_bytes()); } None => body.extend(0u32.to_be_bytes()) }
        let packet = self.call(3, &body)?;
        self.handle(packet)
    }
}

/// 流水线读取：同时保留 WINDOW 个未完成的 READ 请求，按偏移顺序交付。
struct SftpReader<'a> {
    client: &'a mut Sftp,
    handle: Vec<u8>,
    offset: u64,
    pending: VecDeque<(u32, u64, usize)>,
    buffer: Vec<u8>,
    at: usize,
    finished: bool,
}

impl SftpReader<'_> {
    fn request(&mut self, offset: u64, length: usize) -> Result<u32, Failure> {
        let mut body = Vec::new();
        put(&mut body, &self.handle);
        body.extend(offset.to_be_bytes());
        body.extend((length as u32).to_be_bytes());
        self.client.send(5, &body)
    }
    fn fill(&mut self) -> Result<(), Failure> {
        while !self.finished && self.pending.len() < WINDOW {
            let id = self.request(self.offset, CHUNK)?;
            self.pending.push_back((id, self.offset, CHUNK));
            self.offset += CHUNK as u64;
        }
        let Some((id, offset, length)) = self.pending.pop_front() else { return Ok(()) };
        let mut packet = self.client.receive(id)?;
        if packet.kind == 103 {
            let data = packet.bytes()?;
            if data.len() < length && !data.is_empty() {
                // 短读：补请求剩余部分并排在最前，保持顺序。
                let id = self.request(offset + data.len() as u64, length - data.len())?;
                self.pending.push_front((id, offset + data.len() as u64, length - data.len()));
            }
            self.buffer = data;
            self.at = 0;
        } else if !packet.status()? {
            self.finished = true;
            for (id, _, _) in std::mem::take(&mut self.pending) { let _ = self.client.receive(id); }
        }
        Ok(())
    }
}

impl Read for SftpReader<'_> {
    fn read(&mut self, target: &mut [u8]) -> std::io::Result<usize> {
        while self.at >= self.buffer.len() {
            if self.finished && self.pending.is_empty() { return Ok(0); }
            self.buffer.clear();
            self.at = 0;
            self.fill().map_err(std::io::Error::other)?;
            if self.finished && self.buffer.is_empty() { return Ok(0); }
        }
        let count = target.len().min(self.buffer.len() - self.at);
        target[..count].copy_from_slice(&self.buffer[self.at..self.at + count]);
        self.at += count;
        Ok(count)
    }
}

impl Drop for SftpReader<'_> {
    fn drop(&mut self) {
        for (id, _, _) in std::mem::take(&mut self.pending) { let _ = self.client.receive(id); }
        let handle = std::mem::take(&mut self.handle);
        self.client.close(&handle);
    }
}

fn remote_name(path: &str) -> String { path.trim_end_matches('/').rsplit('/').next().unwrap_or("").to_string() }

impl Files for Sftp {
    fn resolve(&mut self, path: &str) -> Result<String, Failure> {
        let mut packet = self.path_call(16, if path.is_empty() { "." } else { path })?;
        if packet.kind != 104 { packet.status()?; return Err("SFTP 协议错误：无法解析路径。".into()); }
        packet.u32()?;
        packet.string()
    }
    fn list(&mut self, path: &str) -> Result<Vec<Entry>, Failure> {
        let packet = self.path_call(11, path)?;
        let handle = self.handle(packet)?;
        let mut entries = Vec::new();
        let mut skipped = 0u32;
        let result = (|| -> Result<(), Failure> {
            loop {
                let mut body = Vec::new();
                put(&mut body, &handle);
                let mut packet = self.call(12, &body)?;
                if packet.kind != 104 { if packet.status()? { continue; } return Ok(()); }
                for _ in 0..packet.u32()? {
                    let (raw, _) = (packet.bytes()?, packet.bytes()?);
                    let mut entry = packet.attrs()?;
                    // 文件名不是合法 UTF-8 或含控制字符：不显示，避免按替代字符操作到别的路径。
                    let name = match String::from_utf8(raw) { Ok(name) if !name.chars().any(char::is_control) => name, _ => { skipped += 1; continue; } };
                    if name == "." || name == ".." { continue; }
                    entry.path = self.join(path, &name);
                    entry.name = name;
                    entries.push(entry);
                }
                if entries.len() > 200_000 { return Err("目录条目过多，已停止读取。".into()); }
            }
        })();
        self.close(&handle);
        result?;
        self.skipped = skipped;
        // 符号链接指向目录时按目录展示。
        for entry in entries.iter_mut().filter(|entry| entry.is_link) {
            if let Ok(mut packet) = self.path_call(17, &entry.path) { if packet.kind == 105 { if let Ok(target) = packet.attrs() { entry.is_dir = target.is_dir; entry.size = target.size; } } }
        }
        Ok(entries)
    }
    fn stat(&mut self, path: &str) -> Result<Option<Entry>, Failure> {
        let mut packet = self.path_call(17, path)?;
        if packet.kind != 105 {
            return match packet.status() { Err(message) if message == "文件或目录不存在。" => Ok(None), Err(message) => Err(message), Ok(_) => Ok(None) };
        }
        let mut entry = packet.attrs()?;
        entry.name = remote_name(path);
        entry.path = path.to_string();
        Ok(Some(entry))
    }
    fn mkdir(&mut self, path: &str) -> Result<(), Failure> {
        let mut body = Vec::new();
        put(&mut body, path.as_bytes());
        body.extend(0u32.to_be_bytes());
        self.call(14, &body)?.status().map(|_| ())
    }
    fn remove_file(&mut self, path: &str) -> Result<(), Failure> { self.path_call(13, path)?.status().map(|_| ()) }
    fn remove_dir(&mut self, path: &str) -> Result<(), Failure> { self.path_call(15, path)?.status().map(|_| ()) }
    fn rename(&mut self, from: &str, to: &str, replace: bool) -> Result<(), Failure> {
        let mut body = Vec::new();
        if replace && self.posix_rename {
            put(&mut body, b"posix-rename@openssh.com");
            put(&mut body, from.as_bytes());
            put(&mut body, to.as_bytes());
            return self.call(200, &body)?.status().map(|_| ());
        }
        if replace { if let Some(existing) = self.stat(to)? { if existing.is_dir { return Err("目标是目录，不能覆盖。".into()); } self.remove_file(to)?; } }
        put(&mut body, from.as_bytes());
        put(&mut body, to.as_bytes());
        self.call(18, &body)?.status().map(|_| ())
    }
    fn reader_at<'a>(&'a mut self, path: &str, offset: u64) -> Result<Box<dyn Read + 'a>, Failure> {
        let handle = self.open(path, 1, None)?;
        Ok(Box::new(SftpReader { client: self, handle, offset, pending: VecDeque::new(), buffer: Vec::new(), at: 0, finished: false }))
    }
    fn write_new(&mut self, path: &str, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
        // WRITE | CREAT | EXCL
        self.write_from(path, 0x2 | 0x8 | 0x20, 0, source, progress)
    }
    fn append(&mut self, path: &str, offset: u64, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
        self.write_from(path, 0x2, offset, source, progress)
    }
    fn read_at(&mut self, path: &str, offset: u64, length: usize) -> Result<Vec<u8>, Failure> {
        let handle = self.open(path, 1, None)?;
        let reader = SftpReader { client: self, handle, offset, pending: VecDeque::new(), buffer: Vec::new(), at: 0, finished: false };
        let mut data = Vec::new();
        reader.take(length as u64).read_to_end(&mut data).map_err(|e| e.to_string())?;
        Ok(data)
    }
    fn join(&self, parent: &str, name: &str) -> String { if parent.ends_with('/') { format!("{parent}{name}") } else { format!("{parent}/{name}") } }
    fn parent(&self, path: &str) -> Option<String> {
        let trimmed = path.trim_end_matches('/');
        if trimmed.is_empty() { return None; }
        match trimmed.rfind('/') { Some(0) | None => Some("/".into()), Some(index) => Some(trimmed[..index].to_string()) }
    }
    fn skipped(&self) -> u32 { self.skipped }
    fn set_modified(&mut self, path: &str, seconds: u64) -> Result<(), Failure> {
        let mut body = Vec::new();
        put(&mut body, path.as_bytes());
        // SSH_FILEXFER_ATTR_ACMODTIME：访问时间与修改时间。
        body.extend(8u32.to_be_bytes());
        body.extend((seconds as u32).to_be_bytes());
        body.extend((seconds as u32).to_be_bytes());
        self.call(9, &body)?.status().map(|_| ())
    }
    fn chmod(&mut self, path: &str, mode: u32) -> Result<(), Failure> {
        let mut body = Vec::new();
        put(&mut body, path.as_bytes());
        body.extend(4u32.to_be_bytes());
        body.extend(mode.to_be_bytes());
        self.call(9, &body)?.status().map(|_| ())
    }
}

impl Sftp {
    /// 流水线写入：从 `start` 偏移起写入 `source` 的全部内容。
    fn write_from(&mut self, path: &str, flags: u32, start: u64, source: &mut dyn Read, progress: &mut dyn FnMut(u64) -> bool) -> Result<(), Failure> {
        let handle = self.open(path, flags, None)?;
        let result = (|| -> Result<(), Failure> {
            let mut pending: VecDeque<(u32, u64)> = VecDeque::new();
            let (mut offset, mut buffer) = (start, vec![0u8; CHUNK]);
            loop {
                let mut count = 0;
                while count < CHUNK {
                    let read = source.read(&mut buffer[count..]).map_err(|e| e.to_string())?;
                    if read == 0 { break; }
                    count += read;
                }
                if count > 0 {
                    let mut body = Vec::with_capacity(count + 32);
                    put(&mut body, &handle);
                    body.extend(offset.to_be_bytes());
                    put(&mut body, &buffer[..count]);
                    pending.push_back((self.send(6, &body)?, count as u64));
                    offset += count as u64;
                }
                while pending.len() >= WINDOW || (count < CHUNK && !pending.is_empty()) {
                    let (id, size) = pending.pop_front().unwrap();
                    self.receive(id)?.status()?;
                    if !progress(size) { return Err(ssh::CANCELLED.into()); }
                }
                if count < CHUNK { return Ok(()); }
            }
        })();
        self.close(&handle);
        result
    }
}

/// `host` 为 None 时是本机。
pub fn open(host: Option<&Host>) -> Result<Box<dyn Files>, Failure> {
    match host { Some(host) => Ok(Box::new(Sftp::connect(host)?)), None => Ok(Box::new(Local)) }
}
