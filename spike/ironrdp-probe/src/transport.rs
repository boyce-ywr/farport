//! 不是套接字的传输。
//!
//! Farport 经 SSH 连远程桌面时有两种拿到字节流的办法：
//!
//! - Mac 版现状：起一个 `ssh -W host:port jump` 子进程，它的标准输入输出就是到目标端口的流；
//! - Windows 版将来可能直接在 SSH 库里开 `direct-tcpip` 通道。
//!
//! 两者对 RDP 引擎来说都只是 `AsyncRead + AsyncWrite`。这里的 [`ChildPipe`] 对应前者。

use core::pin::Pin;
use core::task::{Context, Poll};
use std::io;
use std::process::Stdio;

use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::process::{Child, ChildStdin, ChildStdout, Command};

/// 子进程的标准输入输出拼成的一条双向流。丢弃时杀掉子进程。
pub struct ChildPipe {
    child: Child,
    stdin: ChildStdin,
    stdout: ChildStdout,
}

impl ChildPipe {
    /// 启动 `program args…`，把它的标准输入输出当作传输。标准错误原样透给父进程，
    /// 产品里要接到日志并做脱敏，这里不处理。
    pub fn spawn(program: &std::ffi::OsStr, args: &[std::ffi::OsString]) -> io::Result<Self> {
        let mut child = Command::new(program)
            .args(args)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .kill_on_drop(true)
            .spawn()?;
        let stdin = child
            .stdin
            .take()
            .ok_or_else(|| io::Error::other("子进程没有标准输入"))?;
        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| io::Error::other("子进程没有标准输出"))?;
        Ok(Self { child, stdin, stdout })
    }

    pub fn id(&self) -> Option<u32> {
        self.child.id()
    }
}

impl AsyncRead for ChildPipe {
    fn poll_read(mut self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &mut ReadBuf<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.stdout).poll_read(cx, buf)
    }
}

impl AsyncWrite for ChildPipe {
    fn poll_write(mut self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &[u8]) -> Poll<io::Result<usize>> {
        Pin::new(&mut self.stdin).poll_write(cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.stdin).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.stdin).poll_shutdown(cx)
    }
}

/// 把一条任意字节流挂到回环地址的一个临时端口上，只接一条连接。
///
/// 0.18.0 的高层客户端（`ironrdp_client::RdpClient`）只认地址，不收现成的流（`Transport` 枚举里
/// 没有这一项）。不改上游代码又想用高层客户端走 SSH 通道，就只能这样绕一下。代价：
/// 端口对本机其他进程可见（所以只接一条连接、接完立刻关监听），TLS 与 CredSSP 看到的目标名
/// 变成 `127.0.0.1`。
pub struct LoopbackBridge {
    pub addr: core::net::SocketAddr,
    task: tokio::task::JoinHandle<io::Result<()>>,
}

impl LoopbackBridge {
    pub async fn bind<S>(mut upstream: S) -> io::Result<Self>
    where
        S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    {
        let listener = tokio::net::TcpListener::bind((core::net::Ipv4Addr::LOCALHOST, 0)).await?;
        let addr = listener.local_addr()?;
        let task = tokio::spawn(async move {
            let (mut local, _) = listener.accept().await?;
            drop(listener);
            local.set_nodelay(true)?;
            tokio::io::copy_bidirectional(&mut local, &mut upstream).await?;
            Ok(())
        });
        Ok(Self { addr, task })
    }
}

impl Drop for LoopbackBridge {
    fn drop(&mut self) {
        self.task.abort();
    }
}
