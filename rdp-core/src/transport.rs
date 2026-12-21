//! 经 SSH 通道的传输：回环桥。
//!
//! 引擎只认地址，不收现成的字节流。要让它走 SSH 通道，就在 `127.0.0.1` 上开一个临时端口，
//! 每接到一条连接就起一个通道子进程（`ssh -W 目标:端口 跳板`），把两头接起来，再把这个地址交给引擎。
//!
//! 这是带一点安全让步的做法（用户已确认）：端口在本机上可见。这里把口子收到最小——
//! 只绑回环地址、端口随机、同一时刻只服务一条连接、会话结束就关。本机其他进程就算抢到这条连接，
//! 拿到的也只是一条到目标 3389 的裸通道，没有凭据。

use std::ffi::OsString;
use std::io;
use std::net::SocketAddr;
use std::process::Stdio;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use tokio::io::{AsyncRead, AsyncReadExt as _, AsyncWrite, AsyncWriteExt as _};
use tokio::net::{TcpListener, TcpStream};
use tokio::process::{Child, Command};
use tokio::sync::watch;

/// 通道子进程怎么起。标准输入输出就是到目标端口的字节流，和 `ssh -W` 一样。
#[derive(Clone, Debug, Default)]
pub struct TunnelCommand {
    pub program: OsString,
    pub args: Vec<OsString>,
    /// 额外的环境变量（Windows 版用它把认证提示交给主窗口）。
    pub envs: Vec<(OsString, OsString)>,
    /// 要去掉的环境变量。
    pub env_remove: Vec<OsString>,
    /// 每起一个子进程都要换一个新值的环境变量名。Windows 版的认证提示靠它区分“同一条连接第二次来问密码”
    /// （上次给的密码被拒了）和“另一条连接来问”。
    pub per_spawn_env: Vec<OsString>,
    /// 界面上显示的路径说明，例如“经 jump.example”。不参与连接。
    pub label: String,
}

/// 桌面连接走哪条路。
#[derive(Clone, Debug)]
pub enum Route {
    /// 直连目标的远程桌面端口。
    Direct,
    /// 经回环桥接到一个通道子进程。
    Tunnel(TunnelCommand),
}

/// 桥上累计的字节数。
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Traffic {
    /// 从远端收到的。
    pub received: u64,
    /// 发给远端的。
    pub sent: u64,
}

#[derive(Default)]
struct Shared {
    received: AtomicU64,
    sent: AtomicU64,
    active: AtomicUsize,
    /// 已经接进来、但结果（失败原因）还没记下的中继数。会话据此等到原因落地再归类失败。
    unsettled: AtomicUsize,
    opened: AtomicU64,
    /// 最近一次通道失败的原因（子进程的标准错误，或退出码）。
    error: Mutex<Option<String>>,
}

/// 新连接进来时上一条还没断干净，最多等这么久。
const PREVIOUS_RELAY_GRACE_MS: u64 = 500;

/// 回环桥：常驻监听，每条连接新开一个通道子进程。
pub struct LoopbackBridge {
    addr: SocketAddr,
    shared: Arc<Shared>,
    shutdown: watch::Sender<bool>,
    accept: Option<tokio::task::JoinHandle<()>>,
}

impl LoopbackBridge {
    /// 在回环地址的随机端口上开始监听。要在 tokio 运行时里调用。
    pub async fn start(command: TunnelCommand) -> io::Result<Self> {
        let listener = TcpListener::bind((core::net::Ipv4Addr::LOCALHOST, 0)).await?;
        let addr = listener.local_addr()?;
        let shared = Arc::new(Shared::default());
        let (shutdown, closed) = watch::channel(false);
        let accept = tokio::spawn(accept_loop(listener, command, Arc::clone(&shared), closed));
        Ok(Self { addr, shared, shutdown, accept: Some(accept) })
    }

    /// 交给引擎的地址：`127.0.0.1:临时端口`。
    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    pub fn traffic(&self) -> Traffic {
        Traffic { received: self.shared.received.load(Ordering::Relaxed), sent: self.shared.sent.load(Ordering::Relaxed) }
    }

    /// 一共开过几条通道。
    pub fn opened(&self) -> u64 {
        self.shared.opened.load(Ordering::Relaxed)
    }

    /// 取走最近一次通道失败的原因。
    pub fn take_error(&self) -> Option<String> {
        self.shared.error.lock().unwrap_or_else(std::sync::PoisonError::into_inner).take()
    }

    /// 等所有已接进来的中继把结果记下（最多等 `within`），再取走失败原因。
    ///
    /// 引擎看到连接断开时，通道子进程的退出码和标准错误往往还没收齐：Windows 上连一个关闭的端口
    /// 要重试约 2 秒才报错，收场时还要跑一次 `taskkill`。不等这一下，“通道建不起来”会被报成“连不上”。
    pub async fn settled_error(&self, within: std::time::Duration) -> Option<String> {
        let deadline = tokio::time::Instant::now() + within;
        while self.shared.unsettled.load(Ordering::Acquire) > 0 && tokio::time::Instant::now() < deadline {
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }
        self.take_error()
    }

    /// 关监听、断开现有连接、结束通道子进程。返回后端口已经关闭。
    pub async fn close(mut self) {
        let _ = self.shutdown.send(true);
        if let Some(accept) = self.accept.take() {
            let _ = accept.await;
        }
    }
}

impl Drop for LoopbackBridge {
    fn drop(&mut self) {
        // 没来得及 close 就被丢弃：通知各任务收场，监听随 accept 任务结束而关闭。
        let _ = self.shutdown.send(true);
        if let Some(accept) = self.accept.take() {
            accept.abort();
        }
    }
}

async fn accept_loop(listener: TcpListener, command: TunnelCommand, shared: Arc<Shared>, mut closed: watch::Receiver<bool>) {
    let mut relays = tokio::task::JoinSet::new();
    loop {
        let stream = tokio::select! {
            _ = closed.changed() => break,
            accepted = listener.accept() => match accepted {
                Ok((stream, _)) => stream,
                Err(_) => continue,
            },
            // 收掉已经结束的中继任务，免得越积越多。
            Some(_) = relays.join_next(), if !relays.is_empty() => continue,
        };
        // 同一时刻只服务一条连接：多出来的连接不是引擎的。引擎自己重连、或探测完紧接着正式连接时，
        // 旧连接刚断、中继还没来得及收场，所以先等一小会儿再决定拒不拒。
        let mut waited = 0;
        while shared.active.load(Ordering::Acquire) >= 1 && waited < PREVIOUS_RELAY_GRACE_MS {
            tokio::time::sleep(std::time::Duration::from_millis(5)).await;
            waited += 5;
        }
        if shared.active.load(Ordering::Acquire) >= 1 {
            drop(stream);
            continue;
        }
        shared.active.fetch_add(1, Ordering::AcqRel);
        shared.unsettled.fetch_add(1, Ordering::AcqRel);
        shared.opened.fetch_add(1, Ordering::Relaxed);
        let shared = Arc::clone(&shared);
        let command = command.clone();
        let closed = closed.clone();
        relays.spawn(async move {
            let (result, leftover) = relay(stream, &command, &shared, closed).await;
            // 先记原因、再报“已落地”，最后才去收拾子进程树：收拾可能要几百毫秒，不能让会话干等。
            if let Err(reason) = result {
                *shared.error.lock().unwrap_or_else(std::sync::PoisonError::into_inner) = Some(reason);
            }
            shared.unsettled.fetch_sub(1, Ordering::AcqRel);
            if let Some(mut child) = leftover {
                kill(&mut child).await;
            }
        });
    }
    drop(listener);
    // 关闭信号已经发出，各中继会自己收场（结束子进程）；等它们结束再返回。
    while relays.join_next().await.is_some() {}
}

fn spawn(command: &TunnelCommand) -> io::Result<Child> {
    let mut process = Command::new(&command.program);
    process.args(&command.args).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true);
    for name in &command.env_remove {
        process.env_remove(name);
    }
    process.envs(command.envs.iter().map(|(name, value)| (name, value)));
    for name in &command.per_spawn_env {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let nanos = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|elapsed| elapsed.as_nanos()).unwrap_or(0);
        process.env(name, format!("{}-{}-{nanos:x}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
    }
    // 后台进程不弹控制台窗口（CREATE_NO_WINDOW）。
    #[cfg(windows)]
    process.creation_flags(0x0800_0000);
    process.spawn()
}

/// 接一条连接：起子进程，两个方向各拷各的，任一方向结束就收场。
/// 子进程以非零状态退出时返回它的标准错误（没有就返回退出码），供界面说明“通道为什么建不起来”。
/// 子进程自己退出时把它交回给调用方，在记下原因之后再收拾它可能留下的子进程（认证提示）。
async fn relay(local: TcpStream, command: &TunnelCommand, shared: &Shared, mut closed: watch::Receiver<bool>) -> (Result<(), String>, Option<Child>) {
    let _ = local.set_nodelay(true);
    let mut child = match spawn(command) {
        Ok(child) => child,
        Err(error) => {
            shared.active.fetch_sub(1, Ordering::AcqRel);
            return (Err(format!("{}: {error}", command.program.to_string_lossy())), None);
        }
    };
    let (Some(stdin), Some(stdout), Some(mut stderr)) = (child.stdin.take(), child.stdout.take(), child.stderr.take()) else {
        shared.active.fetch_sub(1, Ordering::AcqRel);
        kill(&mut child).await;
        return (Err("tunnel process has no standard streams".to_owned()), None);
    };
    let errors = tokio::spawn(async move {
        // 只留末尾 2 KiB：ssh 的报错在最后几行。
        let (mut tail, mut buffer) = (Vec::new(), [0u8; 1024]);
        while let Ok(count) = stderr.read(&mut buffer).await {
            if count == 0 {
                break;
            }
            tail.extend_from_slice(&buffer[..count]);
            if tail.len() > 2048 {
                tail.drain(..tail.len() - 2048);
            }
        }
        String::from_utf8_lossy(&tail).trim().to_owned()
    });

    let (local_read, local_write) = local.into_split();
    let outcome = tokio::select! {
        _ = closed.changed() => None,
        _ = copy_counted(local_read, stdin, &shared.sent) => None,
        _ = copy_counted(stdout, local_write, &shared.received) => None,
        status = child.wait() => status.ok(),
    };
    // 这条连接到此为止，下一条可以进来了；子进程的收场在后面慢慢做。
    shared.active.fetch_sub(1, Ordering::AcqRel);
    // 先看子进程是不是自己退出的：通道建不起来时，ssh 先写标准错误再退出，标准输出的结束往往先被看到。
    let status = match outcome {
        Some(status) => Some(status),
        None => match tokio::time::timeout(std::time::Duration::from_millis(200), child.wait()).await {
            Ok(status) => status.ok(),
            Err(_) => None,
        },
    };
    if status.is_none() {
        kill(&mut child).await;
    }
    let stderr_text = tokio::time::timeout(std::time::Duration::from_millis(500), errors).await.ok().and_then(Result::ok).unwrap_or_default();
    let result = match status {
        Some(status) if !status.success() => Err(if stderr_text.is_empty() { format!("tunnel process exited with {status}") } else { stderr_text }),
        _ => Ok(()),
    };
    (result, status.is_some().then_some(child))
}

/// 结束通道子进程。Windows 上连它的子进程一起结束：ssh 可能正挂着一个认证提示进程。
async fn kill(child: &mut Child) {
    #[cfg(windows)]
    if let Some(pid) = child.id() {
        let _ = Command::new("taskkill").args(["/PID", &pid.to_string(), "/T", "/F"]).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).creation_flags(0x0800_0000).status().await;
    }
    let _ = child.kill().await;
}

async fn copy_counted<R, W>(mut from: R, mut to: W, counter: &AtomicU64) -> io::Result<()>
where
    R: AsyncRead + Unpin,
    W: AsyncWrite + Unpin,
{
    let mut buffer = vec![0u8; 64 * 1024];
    loop {
        let count = from.read(&mut buffer).await?;
        if count == 0 {
            let _ = to.shutdown().await;
            return Ok(());
        }
        to.write_all(&buffer[..count]).await?;
        to.flush().await?;
        counter.fetch_add(count as u64, Ordering::Relaxed);
    }
}
