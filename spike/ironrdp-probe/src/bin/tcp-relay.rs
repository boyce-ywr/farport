//! `ssh -W host:port` 的替身：把标准输入输出接到一条 TCP 连接上。
//!
//! 测试用它证明“RDP 跑在子进程管道上”这条路，不依赖本机有没有 sshd。
//! 用法：`tcp-relay 127.0.0.1 3389`

use tokio::io::AsyncWriteExt as _;
use tokio::net::TcpStream;

#[tokio::main(flavor = "current_thread")]
async fn main() -> anyhow::Result<()> {
    let mut args = std::env::args().skip(1);
    let host = args.next().ok_or_else(|| anyhow::anyhow!("缺少主机"))?;
    let port: u16 = args.next().ok_or_else(|| anyhow::anyhow!("缺少端口"))?.parse()?;

    let tcp = TcpStream::connect((host.as_str(), port)).await?;
    tcp.set_nodelay(true)?;
    let (mut tcp_read, mut tcp_write) = tcp.into_split();

    let upstream = async {
        let mut stdin = tokio::io::stdin();
        tokio::io::copy(&mut stdin, &mut tcp_write).await?;
        tcp_write.shutdown().await
    };
    let downstream = async {
        let mut stdout = tokio::io::stdout();
        tokio::io::copy(&mut tcp_read, &mut stdout).await?;
        stdout.flush().await
    };

    // 任一方向结束就退出，和 `ssh -W` 在对端关闭时的行为一致。
    tokio::select! {
        r = upstream => r?,
        r = downstream => r?,
    }
    Ok(())
}
