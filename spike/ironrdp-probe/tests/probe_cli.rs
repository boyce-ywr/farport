//! `rdp-probe` 这个命令行本身能不能用。靶机恢复前先在进程内靶机上跑通，免得到时候才发现工具有问题。

use std::process::Stdio;
use std::time::Duration;

use ironrdp_probe::target::{DOMAIN, PASSWORD, Security, USER, solid, target};
use tokio::net::TcpListener;
use tokio::process::Command;

/// 起靶机，返回端口；靶机在后台线程里服务一条连接，并在连上后画一块。
async fn spawn_target() -> u16 {
    let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let listener = listener.into_std().unwrap();
    std::thread::spawn(move || {
        let ironrdp_probe::target::Target {
            mut server, display, ..
        } = target(Security::Nla);
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        runtime.block_on(async move {
            let listener = TcpListener::from_std(listener).unwrap();
            let (stream, _) = listener.accept().await.unwrap();
            display.send(solid(0, 0, 64, 64, [0, 0, 0xff, 0xff])).unwrap();
            let _ = server.run_connection(stream).await;
            drop(display);
        });
    });
    port
}

async fn probe(args: &[String], password: &str) -> (bool, String) {
    let output = tokio::time::timeout(
        Duration::from_secs(40),
        Command::new(env!("CARGO_BIN_EXE_rdp-probe"))
            .args(args)
            .env("FARPORT_PROBE_PASSWORD", password)
            .env("PROBE_LOG", "error")
            .stdin(Stdio::null())
            .output(),
    )
    .await
    .expect("rdp-probe 超时")
    .expect("启动 rdp-probe");
    (
        output.status.success(),
        String::from_utf8_lossy(&output.stdout).into_owned(),
    )
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn probe_reports_a_direct_connection() {
    let port = spawn_target().await;
    let args = [
        format!("127.0.0.1:{port}"),
        "--user".into(),
        USER.into(),
        "--domain".into(),
        DOMAIN.into(),
        "--seconds".into(),
        "1".into(),
    ];
    let (ok, stdout) = probe(&args, PASSWORD).await;
    assert!(ok, "{stdout}");
    assert!(
        stdout.contains(&format!("transport direct=127.0.0.1:{port}")),
        "{stdout}"
    );
    assert!(stdout.contains("certificate sha256="), "{stdout}");
    assert!(stdout.contains("connected after="), "{stdout}");
    assert!(stdout.contains("first-frame after="), "{stdout}");
    assert!(stdout.contains("summary connected=true"), "{stdout}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn probe_reports_a_connection_through_a_relay_command() {
    let port = spawn_target().await;
    let relay = env!("CARGO_BIN_EXE_tcp-relay");
    assert!(!relay.contains(' '), "测试用空白切分命令，路径里不能有空格：{relay}");
    let args = [
        format!("127.0.0.1:{port}"),
        "--user".into(),
        USER.into(),
        "--domain".into(),
        DOMAIN.into(),
        "--seconds".into(),
        "1".into(),
        "--via".into(),
        format!("{relay} %h %p"),
    ];
    let (ok, stdout) = probe(&args, PASSWORD).await;
    assert!(ok, "{stdout}");
    assert!(stdout.contains("transport via="), "{stdout}");
    assert!(stdout.contains("summary connected=true"), "{stdout}");
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn probe_exits_nonzero_and_names_credssp_on_a_wrong_password() {
    let port = spawn_target().await;
    let args = [
        format!("127.0.0.1:{port}"),
        "--user".into(),
        USER.into(),
        "--domain".into(),
        DOMAIN.into(),
    ];
    let (ok, stdout) = probe(&args, "wrong").await;
    assert!(!ok, "{stdout}");
    assert!(stdout.contains("failed kind=Credssp"), "{stdout}");
    assert!(stdout.contains("summary connected=false"), "{stdout}");
}

/// `--low-level`：中转子进程的管道直接当传输，本机不开端口，目标名就是命令行里的主机。
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn probe_low_level_runs_the_session_on_the_relay_pipe_itself() {
    let port = spawn_target().await;
    let relay = env!("CARGO_BIN_EXE_tcp-relay");
    assert!(!relay.contains(' '), "测试用空白切分命令，路径里不能有空格：{relay}");
    let args = [
        format!("127.0.0.1:{port}"),
        "--user".into(),
        USER.into(),
        "--domain".into(),
        DOMAIN.into(),
        "--seconds".into(),
        "1".into(),
        "--low-level".into(),
        "--via".into(),
        format!("{relay} %h %p"),
    ];
    let (ok, stdout) = probe(&args, PASSWORD).await;
    assert!(ok, "{stdout}");
    assert!(stdout.contains("transport low-level pipe="), "{stdout}");
    assert!(
        stdout.contains("endpoint=127.0.0.1 "),
        "证书回调看到的应是目标名，不是回环桥地址：{stdout}"
    );
    assert!(stdout.contains("selected-protocol=SecurityProtocol(HYBRID"), "{stdout}");
    assert!(stdout.contains("kerberos=false"), "{stdout}");
    assert!(stdout.contains("summary connected=true"), "{stdout}");
}
