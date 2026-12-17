//! 回环桥：只绑回环地址、随机端口、每条连接新开一个通道子进程、同一时刻只服务一条、结束时关端口并结束子进程。

mod common;

use std::io::{Read as _, Write as _};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::sync::mpsc;
use std::time::Duration;

use farport_rdp_core::LoopbackBridge;

/// 回声服务：每条连接把收到的原样写回；连接结束时往 `closed` 里报一声。
fn echo_server() -> (u16, mpsc::Receiver<()>) {
    let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let (closed_tx, closed_rx) = mpsc::channel();
    std::thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let closed = closed_tx.clone();
            std::thread::spawn(move || {
                let mut stream = stream;
                let mut buffer = [0u8; 4096];
                while let Ok(count) = stream.read(&mut buffer) {
                    if count == 0 || stream.write_all(&buffer[..count]).is_err() {
                        break;
                    }
                }
                let _ = closed.send(());
            });
        }
    });
    (port, closed_rx)
}

fn round_trip(stream: &mut TcpStream, message: &[u8]) -> Vec<u8> {
    stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
    stream.write_all(message).unwrap();
    let mut reply = vec![0u8; message.len()];
    stream.read_exact(&mut reply).unwrap();
    reply
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn bytes_cross_the_bridge_through_a_tunnel_process_and_are_counted() {
    let (port, _closed) = echo_server();
    let bridge = LoopbackBridge::start(common::relay_to(port)).await.unwrap();
    assert!(bridge.addr().ip().is_loopback(), "只绑回环地址");
    assert_ne!(bridge.addr().port(), 0);
    assert_eq!(bridge.opened(), 0, "没有连接时不起子进程");

    let addr = bridge.addr();
    let reply = tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        round_trip(&mut stream, b"hello through the tunnel")
    })
    .await
    .unwrap();
    assert_eq!(reply, b"hello through the tunnel");
    assert_eq!(bridge.opened(), 1);
    let traffic = bridge.traffic();
    assert_eq!((traffic.sent, traffic.received), (24, 24));
    assert_eq!(bridge.take_error(), None);
    bridge.close().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn each_connection_gets_its_own_tunnel_and_only_one_is_served_at_a_time() {
    let (port, closed) = echo_server();
    let bridge = LoopbackBridge::start(common::relay_to(port)).await.unwrap();
    let addr = bridge.addr();

    let first = tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        assert_eq!(round_trip(&mut stream, b"one"), b"one");
        stream
    })
    .await
    .unwrap();

    // 第一条还连着：第二条连接被直接关掉，不会再起一个通道。
    let second = tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let _ = stream.write_all(b"intruder");
        let mut buffer = [0u8; 16];
        // 对端已经关闭：读到 0 字节或连接被重置。
        matches!(stream.read(&mut buffer), Ok(0) | Err(_))
    })
    .await
    .unwrap();
    assert!(second, "多出来的连接应被拒绝");
    assert_eq!(bridge.opened(), 1);

    // 第一条断开后（引擎重连时就是这样），新连接得到一条新通道。
    first.shutdown(Shutdown::Both).unwrap();
    drop(first);
    tokio::task::spawn_blocking(move || closed.recv_timeout(Duration::from_secs(10)).expect("第一条通道应随连接结束")).await.unwrap();
    let reply = tokio::task::spawn_blocking(move || {
        // 旧中继收场要一点时间。
        for _ in 0..100 {
            let mut stream = TcpStream::connect(addr).unwrap();
            stream.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
            if stream.write_all(b"two").is_ok() {
                let mut reply = [0u8; 3];
                if stream.read_exact(&mut reply).is_ok() {
                    return reply.to_vec();
                }
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        panic!("重连后没有拿到新通道");
    })
    .await
    .unwrap();
    assert_eq!(reply, b"two");
    assert!(bridge.opened() >= 2);
    bridge.close().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn closing_the_bridge_closes_the_port_and_ends_the_tunnel_process() {
    let (port, closed) = echo_server();
    let bridge = LoopbackBridge::start(common::relay_to(port)).await.unwrap();
    let addr = bridge.addr();
    let mut stream = tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        assert_eq!(round_trip(&mut stream, b"ping"), b"ping");
        stream
    })
    .await
    .unwrap();

    bridge.close().await;

    // 端口已经关了。
    assert!(TcpStream::connect_timeout(&addr, Duration::from_secs(2)).is_err(), "会话结束后回环端口应已关闭");
    // 子进程已经结束：回声服务那头看到连接断开。
    tokio::task::spawn_blocking(move || closed.recv_timeout(Duration::from_secs(10)).expect("通道子进程应已结束")).await.unwrap();
    // 引擎这头的连接也断了。
    let ended = tokio::task::spawn_blocking(move || {
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut buffer = [0u8; 8];
        matches!(stream.read(&mut buffer), Ok(0) | Err(_))
    })
    .await
    .unwrap();
    assert!(ended);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_tunnel_that_cannot_reach_the_target_leaves_its_error_text() {
    let bridge = LoopbackBridge::start(common::relay_to(common::closed_port())).await.unwrap();
    let addr = bridge.addr();
    tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut buffer = [0u8; 8];
        assert!(matches!(stream.read(&mut buffer), Ok(0) | Err(_)), "通道建不起来时连接应被关闭");
    })
    .await
    .unwrap();
    let mut reason = None;
    for _ in 0..100 {
        reason = bridge.take_error();
        if reason.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    let reason = reason.expect("应留下通道失败的原因");
    assert!(reason.contains("connect failed"), "{reason}");
    assert_eq!(bridge.take_error(), None, "原因只取一次");
    bridge.close().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_missing_tunnel_program_is_reported_by_name() {
    let command = farport_rdp_core::TunnelCommand { program: "farport-no-such-ssh".into(), ..Default::default() };
    let bridge = LoopbackBridge::start(command).await.unwrap();
    let addr = bridge.addr();
    tokio::task::spawn_blocking(move || {
        let mut stream = TcpStream::connect(addr).unwrap();
        stream.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut buffer = [0u8; 8];
        let _ = stream.read(&mut buffer);
    })
    .await
    .unwrap();
    let mut reason = None;
    for _ in 0..100 {
        reason = bridge.take_error();
        if reason.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert!(reason.expect("应留下原因").contains("farport-no-such-ssh"));
    bridge.close().await;
}
