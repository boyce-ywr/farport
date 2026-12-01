//! 传输队列：本机与远端、远端与远端之间复制文件和目录。先完整扫描再开始；文件写入临时名，校验大小后改名发布；
//! 目标已有同名文件时暂停等待确认，不静默覆盖。最多 2 个任务并行。队列只在内存中，应用重启后不恢复。
use crate::files::{self, Files};
use crate::ssh::CANCELLED;
use crate::store::{self, Failure};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use tauri::{AppHandle, Emitter};

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Endpoint {
    pub host_id: Option<String>,
    pub path: String,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Job {
    pub id: String,
    pub name: String,
    pub source: Endpoint,
    /// 目标目录。
    pub destination: Endpoint,
    pub source_label: String,
    pub destination_label: String,
    /// queued、running、awaitingConfirmation、completed、failed、cancelled
    pub status: String,
    pub total: u64,
    pub done: u64,
    pub message: String,
    pub conflicts: Vec<String>,
    pub overwrite: bool,
    /// copy 或 move（剪切后粘贴）。
    pub operation: String,
    /// 冲突类型：replace（替换同名文件）或 merge（合并进已有文件夹，其中的同名文件被替换）。
    #[serde(default)]
    pub conflict_kind: String,
    /// 等待确认时目标同名文件的大小与修改时间摘要；确认后开始覆盖前再核对，变了就重新确认。
    #[serde(default)]
    pub conflict_stamp: String,
}

struct State {
    jobs: Vec<Job>,
    /// 各任务已发布的文件（相对路径）：重试时跳过，也不再当作冲突。
    finished: HashMap<String, HashSet<Vec<String>>>,
    /// 各任务留下的未完成临时文件，重试时用于续传；清除记录时删除。
    partials: HashMap<String, (Endpoint, String)>,
    cancels: HashMap<String, Arc<AtomicBool>>,
    /// 正在被暂停（而不是取消）的任务。
    pausing: HashSet<String>,
    running: usize,
    emitted: Instant,
}

#[derive(Clone)]
pub struct Transfers {
    state: Arc<Mutex<State>>,
    app: AppHandle,
}

struct Item { relative: Vec<String>, is_dir: bool, size: u64, mode: u32, modified: u64 }

/// 写入 `transfers.json` 的内容：任务记录与续传所需的信息。
#[derive(Serialize, Deserialize, Default)]
struct Saved {
    jobs: Vec<Job>,
    #[serde(default)]
    finished: HashMap<String, HashSet<Vec<String>>>,
    #[serde(default)]
    partials: HashMap<String, (Endpoint, String)>,
}

fn label(host_id: &Option<String>) -> String {
    match host_id { None => "此电脑".into(), Some(id) => store::host(id).map(|host| host.name).unwrap_or_else(|_| "未知主机".into()) }
}

fn open(endpoint: &Endpoint) -> Result<Box<dyn Files>, Failure> {
    match &endpoint.host_id { Some(id) => files::open(Some(&store::host(id)?)), None => files::open(None) }
}

fn nested(fs: &dyn Files, root: &str, relative: &[String]) -> String { relative.iter().fold(root.to_string(), |path, part| fs.join(&path, part)) }

/// 递归列出 `root` 下的条目（不含 root 自身）；符号链接计入 `skipped`。
fn scan(fs: &mut dyn Files, root: &str, cancel: &AtomicBool, skipped: &mut u32) -> Result<Vec<Item>, Failure> {
    let (mut items, mut stack) = (Vec::new(), vec![Vec::<String>::new()]);
    while let Some(relative) = stack.pop() {
        if cancel.load(Ordering::Relaxed) { return Err(CANCELLED.into()); }
        if relative.len() >= 64 { return Err("目录层级过深，已停止。".into()); }
        let directory = nested(fs, root, &relative);
        for entry in fs.list(&directory)? {
            let mut path = relative.clone();
            path.push(entry.name.clone());
            // 符号链接，以及设备、管道、套接字等特殊文件都不复制。
            let kind = entry.mode & 0o170000;
            if entry.is_link || (kind != 0 && kind != 0o100000 && kind != 0o040000) { *skipped += 1; continue; }
            if entry.is_dir { stack.push(path.clone()); }
            items.push(Item { relative: path, is_dir: entry.is_dir, size: entry.size, mode: entry.mode, modified: entry.modified });
            if items.len() > 100_000 { return Err("条目超过 10 万个，请分批传输。".into()); }
        }
    }
    items.sort_by(|a, b| a.relative.cmp(&b.relative));
    Ok(items)
}

impl Transfers {
    /// 读取上次保存的记录。退出时没传完的任务标为失败，由用户决定是否重试；重试时已完成的文件跳过，中断的文件核对后续传。
    pub fn new(app: AppHandle) -> Transfers {
        let mut saved: Saved = store::data_dir().ok().and_then(|root| std::fs::read_to_string(root.join("transfers.json")).ok())
            .and_then(|text| serde_json::from_str(&text).ok()).unwrap_or_default();
        for job in saved.jobs.iter_mut().filter(|job| matches!(job.status.as_str(), "queued" | "running")) {
            job.status = "paused".into();
            job.message = "应用上次退出时传输尚未完成，已暂停；继续时已传的部分会先核对。".into();
        }
        Transfers { state: Arc::new(Mutex::new(State { jobs: saved.jobs, finished: saved.finished, partials: saved.partials, cancels: HashMap::new(), pausing: HashSet::new(), running: 0, emitted: Instant::now() })), app }
    }
    /// 任务状态变化时保存；进度更新不写盘。
    fn persist(&self) {
        let text = {
            let state = self.state.lock().unwrap();
            let mut jobs = state.jobs.clone();
            if jobs.len() > 200 { jobs.drain(..jobs.len() - 200); }
            serde_json::to_string(&Saved { jobs, finished: state.finished.clone(), partials: state.partials.clone() })
        };
        if let (Ok(text), Ok(root)) = (text, store::data_dir()) {
            let partial = root.join("transfers.json.part");
            if std::fs::write(&partial, text).is_ok() { let _ = std::fs::rename(&partial, root.join("transfers.json")); }
        }
    }
    pub fn list(&self) -> Vec<Job> { self.state.lock().unwrap().jobs.clone() }
    fn emit(&self, force: bool) {
        let jobs = {
            let mut state = self.state.lock().unwrap();
            if !force && state.emitted.elapsed().as_millis() < 150 { return; }
            state.emitted = Instant::now();
            state.jobs.clone()
        };
        if force { self.persist(); }
        let _ = self.app.emit("transfers", jobs);
    }
    fn update(&self, id: &str, change: impl FnOnce(&mut Job)) {
        if let Some(job) = self.state.lock().unwrap().jobs.iter_mut().find(|job| job.id == id) { change(job); }
    }
    /// `rename`：只传一项时可指定保存名称。
    pub fn enqueue(&self, sources: Vec<Endpoint>, destination: Endpoint, operation: &str, rename: Option<String>) -> Result<(), Failure> {
        if let Some(name) = &rename { if sources.len() != 1 || !files::valid_name(name) { return Err("保存名称不正确，或一次只能为一项指定名称。".into()); } }
        if !["copy", "move"].contains(&operation) { return Err("不支持的传输操作。".into()); }
        if sources.is_empty() { return Err("没有选择要传输的项目。".into()); }
        {
            let mut state = self.state.lock().unwrap();
            for source in sources {
                let name = source.path.trim_end_matches(['/', '\\']).rsplit(['/', '\\']).next().unwrap_or("").to_string();
                if !files::valid_name(&name) { return Err(format!("不能传输这个路径：{}", source.path)); }
                let name = rename.clone().unwrap_or(name);
                state.jobs.push(Job {
                    id: uuid::Uuid::new_v4().to_string(), name, source_label: label(&source.host_id), destination_label: label(&destination.host_id),
                    source, destination: destination.clone(), status: "queued".into(), total: 0, done: 0, message: String::new(), conflicts: Vec::new(), overwrite: false, operation: operation.into(),
                    conflict_kind: String::new(), conflict_stamp: String::new(),
                });
            }
        }
        self.pump();
        Ok(())
    }
    /// 确认覆盖并继续。
    pub fn approve(&self, id: &str) {
        self.update(id, |job| if job.status == "awaitingConfirmation" { job.overwrite = true; job.status = "queued".into(); job.message.clear(); });
        self.pump();
    }
    /// 暂停并保留断点：排队中的直接暂停，运行中的在当前写入批次后停下。
    pub fn pause(&self, id: &str) {
        {
            let mut state = self.state.lock().unwrap();
            if let Some(flag) = state.cancels.get(id).cloned() { state.pausing.insert(id.to_string()); flag.store(true, Ordering::Relaxed); }
            if let Some(job) = state.jobs.iter_mut().find(|job| job.id == id) {
                if job.status == "queued" { job.status = "paused".into(); job.message = "已暂停。".into(); }
            }
        }
        self.emit(true);
    }
    pub fn retry(&self, id: &str) {
        self.update(id, |job| if matches!(job.status.as_str(), "failed" | "cancelled" | "paused") { job.status = "queued".into(); job.message.clear(); job.done = 0; });
        self.pump();
    }
    pub fn cancel(&self, id: &str) {
        {
            let mut state = self.state.lock().unwrap();
            if let Some(flag) = state.cancels.get(id) { flag.store(true, Ordering::Relaxed); }
            if let Some(job) = state.jobs.iter_mut().find(|job| job.id == id) {
                if matches!(job.status.as_str(), "queued" | "awaitingConfirmation") { job.status = "cancelled".into(); job.message = "已取消。".into(); }
            }
        }
        self.emit(true);
    }
    /// 清除单条已结束的记录。
    pub fn remove(&self, id: &str) {
        let leftover = {
            let mut state = self.state.lock().unwrap();
            let Some(index) = state.jobs.iter().position(|job| job.id == id && matches!(job.status.as_str(), "completed" | "failed" | "cancelled" | "paused")) else { return };
            state.jobs.remove(index);
            state.finished.remove(id);
            state.partials.remove(id)
        };
        self.emit(true);
        if let Some((endpoint, path)) = leftover { std::thread::spawn(move || { if let Ok(mut fs) = open(&endpoint) { let _ = fs.remove_file(&path); } }); }
    }
    /// 仍在排队、运行或等待确认的任务涉及的主机。
    pub fn busy_hosts(&self) -> Vec<String> {
        self.state.lock().unwrap().jobs.iter().filter(|job| matches!(job.status.as_str(), "queued" | "running" | "awaitingConfirmation"))
            .flat_map(|job| [job.source.host_id.clone(), job.destination.host_id.clone()]).flatten().collect()
    }
    /// `failed_only`：只清除失败和已取消的记录。
    pub fn clear(&self, failed_only: bool) {
        let leftovers: Vec<(Endpoint, String)> = {
            let mut state = self.state.lock().unwrap();
            let ended: Vec<String> = state.jobs.iter().filter(|job| matches!(job.status.as_str(), "failed" | "cancelled") || (!failed_only && job.status == "completed")).map(|job| job.id.clone()).collect();
            state.jobs.retain(|job| !ended.contains(&job.id));
            for id in &ended { state.finished.remove(id); }
            ended.iter().filter_map(|id| state.partials.remove(id)).collect()
        };
        self.emit(true);
        // 不再重试的任务：删除它留下的临时文件。
        if !leftovers.is_empty() {
            std::thread::spawn(move || for (endpoint, path) in leftovers { if let Ok(mut fs) = open(&endpoint) { let _ = fs.remove_file(&path); } });
        }
    }
    fn pump(&self) {
        loop {
            let (id, cancel) = {
                let mut state = self.state.lock().unwrap();
                if state.running >= 2 { break; }
                let Some(job) = state.jobs.iter_mut().find(|job| job.status == "queued") else { break };
                job.status = "running".into();
                let id = job.id.clone();
                let cancel = Arc::new(AtomicBool::new(false));
                state.cancels.insert(id.clone(), cancel.clone());
                state.running += 1;
                (id, cancel)
            };
            let manager = self.clone();
            std::thread::spawn(move || {
                let result = manager.run(&id, &cancel);
                let paused = manager.state.lock().unwrap().pausing.remove(&id);
                manager.update(&id, |job| match result {
                    Ok(Some(note)) => { job.status = "completed".into(); job.done = job.total; job.message = note; }
                    Ok(None) => {}
                    Err(error) if error == CANCELLED && paused => { job.status = "paused".into(); job.message = "已暂停，断点已保留；继续时会先核对已传的部分。".into(); }
                    Err(error) if error == CANCELLED => { job.status = "cancelled".into(); job.message = "已取消。".into(); }
                    Err(error) => { job.status = "failed".into(); job.message = error; }
                });
                { let mut state = manager.state.lock().unwrap(); state.running -= 1; state.cancels.remove(&id); }
                manager.emit(true);
                manager.pump();
            });
        }
        self.emit(true);
    }

    /// 返回 `Ok(None)` 表示已转入等待确认。
    fn run(&self, id: &str, cancel: &AtomicBool) -> Result<Option<String>, Failure> {
        let job = self.list().into_iter().find(|job| job.id == id).ok_or("任务不存在。")?;
        let (mut source, mut target) = (open(&job.source)?, open(&job.destination)?);
        let root = source.stat(&job.source.path)?.ok_or("源文件已不存在。")?;
        let destination = target.join(&job.destination.path, &job.name);
        if job.source.host_id == job.destination.host_id && (destination == job.source.path || (root.is_dir && destination.starts_with(&(job.source.path.clone() + if job.source.host_id.is_some() { "/" } else { "\\" })))) {
            return Err("源和目标相同，或目标位于源目录内。".into());
        }
        // 同一端点内的移动：目标不存在时直接重命名，不经本机中转。
        if job.operation == "move" && job.source.host_id == job.destination.host_id && target.stat(&destination)?.is_none() {
            source.rename(&job.source.path, &destination, false)?;
            return Ok(Some(String::new()));
        }
        // 同一台远端主机内的复制：目标不存在时在目标机执行 cp -a，不经本机中转。
        if job.operation == "copy" && job.source.host_id.is_some() && job.source.host_id == job.destination.host_id && target.stat(&destination)?.is_none() {
            let host = store::host(job.source.host_id.as_ref().unwrap())?;
            let script = format!("cp -a -- {} {}", crate::ssh::quote(&job.source.path), crate::ssh::quote(&destination));
            if let Ok(output) = crate::ssh::sh(&host, &script, None, std::time::Duration::from_secs(3600), None) {
                if output.status == 0 { return Ok(Some("已在目标主机上直接复制。".into())); }
                // cp 不可用或失败（例如 Windows 原生 Shell）：清掉可能留下的半成品，改走普通传输。
                let _ = crate::ssh::sh(&host, &format!("rm -rf -- {}", crate::ssh::quote(&destination)), None, std::time::Duration::from_secs(60), None);
            }
        }
        let mut skipped = 0;
        let items = if root.is_dir { scan(source.as_mut(), &job.source.path, cancel, &mut skipped)? } else { vec![Item { relative: Vec::new(), is_dir: false, size: root.size, mode: root.mode, modified: root.modified }] };
        let total = items.iter().map(|item| item.size).sum();
        let finished = self.state.lock().unwrap().finished.get(id).cloned().unwrap_or_default();
        let already: u64 = items.iter().filter(|item| finished.contains(&item.relative)).map(|item| item.size).sum();
        self.update(id, |job| { job.total = total; job.done = already; });
        self.emit(true);

        // 冲突预检：目标已有的同名文件需要确认；文件与目录类型不同直接失败。
        let existing = target.stat(&destination)?;
        let mut present: HashSet<Vec<String>> = HashSet::new();
        let mut stamps: Vec<String> = Vec::new();
        if let Some(existing) = &existing {
            if existing.is_dir != root.is_dir { return Err("目标已有同名项目，且类型不同（文件与目录），未传输。".into()); }
            if root.is_dir {
                for item in scan(target.as_mut(), &destination, cancel, &mut 0)? {
                    if let Some(incoming) = items.iter().find(|incoming| incoming.relative == item.relative) {
                        if incoming.is_dir != item.is_dir { return Err(format!("目标已有同名项目，且类型不同：{}", item.relative.join("/"))); }
                        if !item.is_dir && !finished.contains(&item.relative) { stamps.push(format!("{}:{}:{}", item.relative.join("/"), item.size, item.modified)); present.insert(item.relative); }
                    }
                }
            } else if !finished.contains(&Vec::new()) { stamps.push(format!(":{}:{}", existing.size, existing.modified)); present.insert(Vec::new()); }
        }
        stamps.sort();
        let stamp = stamps.join("|");
        // 已确认覆盖，但目标文件在确认之后又变了（大小或修改时间不同）：撤回确认，重新询问。
        // 逐项比较：续传时已完成的文件不再出现在冲突里，不算变化。
        let approved: HashSet<&str> = job.conflict_stamp.split('|').collect();
        let changed = job.overwrite && !job.conflict_stamp.is_empty() && stamps.iter().any(|entry| !approved.contains(entry.as_str()));
        if changed { self.update(id, |job| job.overwrite = false); }
        if !present.is_empty() && (!job.overwrite || changed) {
            let kind = if root.is_dir { "merge" } else { "replace" };
            let mut conflicts: Vec<String> = present.iter().map(|relative| if relative.is_empty() { job.name.clone() } else { relative.join("/") }).collect();
            conflicts.sort();
            let count = conflicts.len();
            conflicts.truncate(50);
            self.update(id, |job| {
                job.status = "awaitingConfirmation".into(); job.conflicts = conflicts; job.conflict_kind = kind.into(); job.conflict_stamp = stamp;
                job.message = if changed { format!("目标在确认后发生了变化：{count} 项需要重新确认，尚未覆盖。") } else { format!("目标已存在：{count} 项等待确认，尚未覆盖。") };
            });
            return Ok(None);
        }

        // 本次新建的目录（路径、源权限、源修改时间）：内容写完后再恢复属性；已有的目录不改。
        let mut created: Vec<(String, u32, u64)> = Vec::new();
        if root.is_dir && existing.is_none() { target.mkdir(&destination)?; created.push((destination.clone(), root.mode, root.modified)); }
        for item in &items {
            if cancel.load(Ordering::Relaxed) { return Err(CANCELLED.into()); }
            let to = nested(target.as_ref(), &destination, &item.relative);
            if item.is_dir {
                if target.stat(&to)?.is_none() { target.mkdir(&to)?; created.push((to, item.mode, item.modified)); }
                continue;
            }
            if finished.contains(&item.relative) { continue; }
            let from = nested(source.as_ref(), &job.source.path, &item.relative);
            let name = item.relative.last().cloned().unwrap_or_else(|| job.name.clone());
            let directory = target.parent(&to).ok_or("目标路径不正确。")?;
            let partial = target.join(&directory, &format!(".farport-part-{}-{name}", &id[..8]));
            // 断点续传：上次留下的临时文件若是源文件的前缀（逐字节哈希核对），从它的末尾继续；否则重新开始。
            let mut resume = 0u64;
            if let Some(existing) = target.stat(&partial)? {
                if existing.size > 0 && existing.size <= item.size && !existing.is_dir {
                    let mut left = Sha256::new();
                    let mut right = Sha256::new();
                    let copied = std::io::copy(&mut target.reader(&partial)?, &mut left).map_err(|e| e.to_string())?;
                    std::io::copy(&mut source.reader(&from)?.take(copied), &mut right).map_err(|e| e.to_string())?;
                    if copied == existing.size && left.finalize() == right.finalize() { resume = copied; }
                }
                if resume == 0 { target.remove_file(&partial)?; }
            }
            self.state.lock().unwrap().partials.insert(id.to_string(), (job.destination.clone(), partial.clone()));
            if resume > 0 { self.update(id, |job| { job.done += resume; job.message = "已核对断点，从中断处继续。".into(); }); self.emit(true); }
            let mut keep = false;
            let written = (|| -> Result<(), Failure> {
                let mut reader = source.reader_at(&from, resume)?;
                let mut progress = |bytes: u64| {
                    self.update(id, |job| job.done += bytes);
                    self.emit(false);
                    !cancel.load(Ordering::Relaxed)
                };
                // 写入阶段的失败（取消、断线）保留临时文件供续传。
                keep = true;
                if resume > 0 { target.append(&partial, resume, reader.as_mut(), &mut progress)?; } else { target.write_new(&partial, reader.as_mut(), &mut progress)?; }
                keep = false;
                drop(reader);
                let size = target.stat(&partial)?.map(|entry| entry.size);
                if size != Some(item.size) { return Err(format!("{name} 传输后大小不一致（源文件可能在传输中发生了变化），未发布。")); }
                // 源在远端时保留其权限位；源在本机时沿用目标的 umask。
                if item.mode & 0o777 != 0 { target.chmod(&partial, item.mode & 0o777)?; }
                target.rename(&partial, &to, present.contains(&item.relative))?;
                // 保留源文件的修改时间；目标不支持时不算失败。
                if item.modified > 0 { let _ = target.set_modified(&to, item.modified); }
                Ok(())
            })();
            if let Err(error) = written {
                if !keep { let _ = target.remove_file(&partial); self.state.lock().unwrap().partials.remove(id); }
                return Err(error);
            }
            let mut state = self.state.lock().unwrap();
            state.partials.remove(id);
            state.finished.entry(id.to_string()).or_default().insert(item.relative.clone());
        }
        self.state.lock().unwrap().finished.remove(id);
        // 移动：全部内容已传输并核对大小后才删除源；有跳过的符号链接时保留源，避免丢数据。
        // 目录：内容传完后恢复源目录的权限与修改时间（由深到浅）。
        for item in items.iter().rev().filter(|item| item.is_dir) {
            let to = nested(target.as_ref(), &destination, &item.relative);
            if item.mode & 0o777 != 0 { let _ = target.chmod(&to, item.mode & 0o777); }
            if item.modified > 0 { let _ = target.set_modified(&to, item.modified); }
        }
        // 由深到浅恢复新建目录的权限与修改时间：先改子目录，父目录的修改时间才不会被再次刷新。尽力而为，失败不影响结果。
        created.sort_by(|a, b| b.0.len().cmp(&a.0.len()));
        for (path, mode, modified) in &created {
            if mode & 0o777 != 0 { let _ = target.chmod(path, mode & 0o777); }
            if *modified > 0 { let _ = target.set_modified(path, *modified); }
        }
        if job.operation == "move" {
            if skipped > 0 { return Ok(Some(format!("已复制；因跳过 {skipped} 个符号链接或特殊文件，未删除源。"))); }
            // 删除源之前逐文件核对内容：源与目标的 SHA-256 必须一致。
            for item in items.iter().filter(|item| !item.is_dir) {
                if cancel.load(Ordering::Relaxed) { return Err(CANCELLED.into()); }
                let (from, to) = (nested(source.as_ref(), &job.source.path, &item.relative), nested(target.as_ref(), &destination, &item.relative));
                let (mut left, mut right) = (Sha256::new(), Sha256::new());
                std::io::copy(&mut source.reader(&from)?, &mut left).map_err(|e| e.to_string())?;
                std::io::copy(&mut target.reader(&to)?, &mut right).map_err(|e| e.to_string())?;
                if left.finalize() != right.finalize() { return Err(format!("{} 的源与目标内容不一致，未删除源。请检查后重试。", item.relative.last().cloned().unwrap_or_else(|| job.name.clone()))); }
            }
            for item in items.iter().filter(|item| !item.is_dir) { source.remove_file(&nested(source.as_ref(), &job.source.path, &item.relative))?; }
            for item in items.iter().rev().filter(|item| item.is_dir) { source.remove_dir(&nested(source.as_ref(), &job.source.path, &item.relative))?; }
            if root.is_dir { source.remove_dir(&job.source.path)?; }
        }
        Ok(Some(if skipped > 0 { format!("已完成；跳过 {skipped} 个符号链接或特殊文件。") } else { String::new() }))
    }
}
