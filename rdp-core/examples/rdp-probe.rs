//! 用产品同一套会话代码连一台真实的 RDP 主机，把过程打出来。不显示画面，只在结束时可存一张截图。
//! 实机验证用，不进产品。
//!
//! ```text
//! FARPORT_PROBE_PASSWORD=… cargo run --release --example rdp-probe -- 10.0.0.5 --user alice --trust-first
//! … -- 10.0.0.5 --user alice --domain CORP --seconds 30 --screenshot out.bmp --trust-first
//! … -- 10.0.0.5 --user alice --via "ssh -W %h:%p jump" --trust-first        经回环桥
//! … -- 10.0.0.5 --user alice --resize 1600x900 --trust-first                连上 6 秒后改分辨率
//! … -- 10.0.0.5 --user alice --stir --trust-first                           让远端画面动起来
//! … -- 10.0.0.5 --user alice --pin <sha256>                                 只认这个指纹
//! … -- 10.0.0.5 --user alice --seconds 3600 --stdin --trust-first             连上后从标准输入读命令
//! ```
//!
//! `--stdin` 的命令，一行一条：`win`、`alt+tab`、`ctrl+shift+esc` 这类组合（依次按下、逆序松开）；
//! `run <命令>`（Win+R 后敲进去回车）；`text <文字>`（Unicode 字符事件）；`shot <路径>`（存当前画面）；
//! `click <x> <y>`（左键单击）；`wait <毫秒>`；`quit`。用它从“外层客户端”往一个会话里送按键，验证嵌套远程桌面里的按键路径。
//!
//! 密码只从环境变量 `FARPORT_PROBE_PASSWORD` 读。不带 `--trust-first` 也不带 `--pin` 时，
//! 遇到系统不信任的证书会像产品一样停下并打印指纹。

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use farport_rdp_core::frame::encode_frame_packet;
use farport_rdp_core::{Credentials, FailureKind, Frame, FrameSink, InputEvent, IronRdpEngine, Route, Session, SessionConfig, SessionEvent, SessionObserver, SessionState, TunnelCommand};

#[derive(Default)]
struct Screen {
    width: u16,
    height: u16,
    pixels: Vec<u32>,
}

#[derive(Clone, Default)]
struct Counting {
    screen: Arc<Mutex<Screen>>,
    frames: Arc<AtomicU64>,
    full_frames: Arc<AtomicU64>,
    rects: Arc<AtomicU64>,
    bytes: Arc<AtomicU64>,
    encode_micros: Arc<AtomicU64>,
}

impl FrameSink for Counting {
    fn present(&mut self, frame: &Frame<'_>) {
        let started = Instant::now();
        let mut packet = Vec::new();
        encode_frame_packet(frame, &mut packet);
        self.encode_micros.fetch_add(started.elapsed().as_micros() as u64, Ordering::Relaxed);
        self.frames.fetch_add(1, Ordering::Relaxed);
        self.full_frames.fetch_add(u64::from(frame.full), Ordering::Relaxed);
        self.rects.fetch_add(frame.rects.len() as u64, Ordering::Relaxed);
        self.bytes.fetch_add(packet.len() as u64, Ordering::Relaxed);
        // 像界面那样只按包里的内容更新本地画面。
        let mut screen = self.screen.lock().unwrap();
        let word = |offset: usize| u16::from_le_bytes([packet[offset], packet[offset + 1]]);
        let (count, width, height) = (usize::from(word(2)), word(8), word(10));
        if (width, height) != (screen.width, screen.height) {
            (screen.width, screen.height) = (width, height);
            screen.pixels = vec![0; usize::from(width) * usize::from(height)];
        }
        let mut offset = 16 + count * 8;
        for index in 0..count {
            let table = 16 + index * 8;
            let (x, y, w, h) = (usize::from(word(table)), usize::from(word(table + 2)), usize::from(word(table + 4)), usize::from(word(table + 6)));
            for row in 0..h {
                let start = (y + row) * usize::from(width) + x;
                for column in 0..w {
                    screen.pixels[start + column] = u32::from_le_bytes(packet[offset..offset + 4].try_into().unwrap());
                    offset += 4;
                }
            }
        }
    }
}

struct Printer {
    started: Instant,
    states: Arc<Mutex<Vec<SessionState>>>,
}

impl SessionObserver for Printer {
    fn event(&mut self, event: SessionEvent) {
        let at = self.started.elapsed().as_millis();
        match event {
            SessionEvent::State(state) => {
                match &state {
                    SessionState::Connecting { attempt } => println!("[{at:>6}ms] connecting attempt={attempt}"),
                    SessionState::Connected { width, height, nla, kerberos } => println!("[{at:>6}ms] connected {width}x{height} nla={nla} kerberos={kerberos}"),
                    SessionState::Reconnecting { retry, limit, delay_ms, failure } => println!("[{at:>6}ms] reconnecting retry={retry}/{limit} delay={delay_ms}ms because {:?}: {}", failure.kind, failure.detail),
                    SessionState::Failed { failure, certificate } => {
                        println!("[{at:>6}ms] failed kind={:?} code={:?}", failure.kind, failure.code.map(|code| format!("{code:#010x}")));
                        println!("           message: {}", failure.message("<target>"));
                        println!("           detail: {}", failure.detail);
                        if let Some(certificate) = certificate {
                            println!("           certificate sha256={} subject={:?} issuer={:?} valid={}..{}", certificate.sha256, certificate.subject, certificate.issuer, certificate.not_before, certificate.not_after);
                        }
                    }
                    SessionState::Closed => println!("[{at:>6}ms] closed"),
                }
                self.states.lock().unwrap().push(state);
            }
            SessionEvent::Status(status) => println!(
                "[{at:>6}ms] status fps={} updates={} rtt={:?}ms live={} link={:?}kbps rx={:?}kbps tx={:?}kbps size={}x{}",
                status.fps, status.updates, status.rtt_ms, status.rtt_live, status.link_kbps, status.received_kbps, status.sent_kbps, status.width, status.height
            ),
            SessionEvent::Pointer(pointer) => match pointer {
                farport_rdp_core::Pointer::Bitmap { width, height, hotspot_x, hotspot_y, .. } => println!("[{at:>6}ms] pointer bitmap {width}x{height} hotspot={hotspot_x},{hotspot_y}"),
                other => println!("[{at:>6}ms] pointer {other:?}"),
            },
            SessionEvent::ResizeRolledBack { width, height } => println!("[{at:>6}ms] resize rolled back; remote stays {width}x{height}"),
        }
    }
}

struct Args {
    host: String,
    port: u16,
    user: String,
    domain: Option<String>,
    via: Option<String>,
    seconds: u64,
    width: u16,
    height: u16,
    nla: bool,
    pin: Option<String>,
    trust_first: bool,
    resize: Vec<(u16, u16)>,
    stir: Option<String>,
    screenshot: Option<std::path::PathBuf>,
    pause: bool,
    stdin: bool,
}

const DEFAULT_STIR: &str = "powershell -NoProfile -Command \"mode con cols=200 lines=60; 1..4000 | % { Write-Host ('#' * (($_ * 7) % 190)) -ForegroundColor ($_ % 15) -BackgroundColor (($_ + 5) % 15) }\"";

fn parse() -> Result<Args, String> {
    let mut args = std::env::args().skip(1);
    let mut parsed = Args { host: String::new(), port: 3389, user: String::new(), domain: None, via: None, seconds: 10, width: 1920, height: 1080, nla: true, pin: None, trust_first: false, resize: Vec::new(), stir: None, screenshot: None, pause: false, stdin: false };
    let mut target = None;
    let size = |text: String| -> Result<(u16, u16), String> {
        let (width, height) = text.split_once('x').ok_or("尺寸的格式是 宽x高")?;
        Ok((width.parse().map_err(|_| "宽不是数字")?, height.parse().map_err(|_| "高不是数字")?))
    };
    while let Some(arg) = args.next() {
        let mut value = |name: &str| args.next().ok_or(format!("{name} 后面缺少值"));
        match arg.as_str() {
            "--user" => parsed.user = value("--user")?,
            "--domain" => parsed.domain = Some(value("--domain")?),
            "--via" => parsed.via = Some(value("--via")?),
            "--seconds" => parsed.seconds = value("--seconds")?.parse().map_err(|_| "--seconds 不是数字")?,
            "--size" => (parsed.width, parsed.height) = size(value("--size")?)?,
            "--resize" => parsed.resize.push(size(value("--resize")?)?),
            "--no-nla" => parsed.nla = false,
            "--pin" => parsed.pin = Some(value("--pin")?),
            "--trust-first" => parsed.trust_first = true,
            "--stir" => parsed.stir = Some(DEFAULT_STIR.to_owned()),
            "--run" => parsed.stir = Some(value("--run")?),
            "--pause" => parsed.pause = true,
            "--stdin" => parsed.stdin = true,
            "--screenshot" => parsed.screenshot = Some(value("--screenshot")?.into()),
            other if other.starts_with("--") => return Err(format!("不认识的参数 {other}")),
            other => target = Some(other.to_owned()),
        }
    }
    let target = target.ok_or("用法：rdp-probe <主机[:端口]> --user <用户名> [--trust-first] [--via \"ssh -W %h:%p 跳板\"] …")?;
    match target.rsplit_once(':') {
        Some((host, port)) if !host.contains(':') => {
            parsed.host = host.to_owned();
            parsed.port = port.parse().map_err(|_| "端口不是数字")?;
        }
        _ => parsed.host = target,
    }
    if parsed.user.is_empty() {
        return Err("缺少 --user".into());
    }
    Ok(parsed)
}

fn config(args: &Args, password: &str, pin: Option<String>) -> SessionConfig {
    let mut config = SessionConfig::new(args.host.clone(), args.port, Credentials { username: args.user.clone(), password: password.to_owned(), domain: args.domain.clone() });
    (config.width, config.height) = (args.width, args.height);
    config.nla = args.nla;
    config.pinned_certificate = pin;
    if let Some(template) = &args.via {
        let command = template.replace("%h", &args.host).replace("%p", &args.port.to_string());
        let mut words = command.split_whitespace();
        let program = words.next().expect("--via 是空的");
        config.route = Route::Tunnel(TunnelCommand { program: program.into(), args: words.map(Into::into).collect(), label: command.clone(), ..Default::default() });
    }
    config
}

fn wait_end(states: &Arc<Mutex<Vec<SessionState>>>, timeout: Duration, until: impl Fn(&SessionState) -> bool) -> Option<SessionState> {
    let deadline = Instant::now() + timeout;
    while Instant::now() < deadline {
        if let Some(state) = states.lock().unwrap().iter().find(|state| until(state)) {
            return Some(state.clone());
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    None
}

fn main() {
    let args = match parse() {
        Ok(args) => args,
        Err(message) => {
            eprintln!("{message}");
            std::process::exit(2);
        }
    };
    let Ok(password) = std::env::var("FARPORT_PROBE_PASSWORD") else {
        eprintln!("密码从环境变量 FARPORT_PROBE_PASSWORD 读，未设置");
        std::process::exit(2);
    };
    let started = Instant::now();
    let mut pin = args.pin.clone();
    println!("target {}:{} route={} nla={} size={}x{}", args.host, args.port, args.via.as_deref().unwrap_or("direct"), args.nla, args.width, args.height);

    let outcome = loop {
        let states = Arc::new(Mutex::new(Vec::new()));
        let sink = Counting::default();
        let session = Session::start(Arc::new(IronRdpEngine), config(&args, &password, pin.clone()), Box::new(sink.clone()), Box::new(Printer { started, states: Arc::clone(&states) }));
        let first = wait_end(&states, Duration::from_secs(90), |state| state.is_terminal() || matches!(state, SessionState::Connected { .. }));
        match first {
            Some(SessionState::Failed { failure, certificate: Some(certificate) }) if failure.kind == FailureKind::CertificateUnknown && args.trust_first && pin.is_none() => {
                println!("trust-first: pinning {}", certificate.sha256);
                pin = Some(certificate.sha256);
                drop(session);
                continue;
            }
            Some(SessionState::Connected { .. }) => {}
            _ => {
                print_log(&session);
                break false;
            }
        }

        let connected = Instant::now();
        let mut resizes = args.resize.iter().copied().enumerate().map(|(index, size)| (Duration::from_secs(6 + 8 * index as u64), size)).collect::<Vec<_>>();
        let mut stirred = args.stir.is_none();
        let mut paused = !args.pause;
        let mut ended = false;
        let commands = args.stdin.then(|| {
            let (sender, receiver) = std::sync::mpsc::channel::<String>();
            std::thread::spawn(move || {
                for line in std::io::stdin().lines().map_while(Result::ok) {
                    if sender.send(line).is_err() {
                        break;
                    }
                }
            });
            receiver
        });
        while connected.elapsed() < Duration::from_secs(args.seconds) {
            std::thread::sleep(Duration::from_millis(100));
            if let Some(line) = commands.as_ref().and_then(|commands| commands.try_recv().ok()) {
                let line = line.trim();
                println!("[{:>6}ms] command {line}", started.elapsed().as_millis());
                if line == "quit" {
                    break;
                }
                command(&session, &sink, line);
            }
            if states.lock().unwrap().iter().any(SessionState::is_terminal) {
                ended = true;
                break;
            }
            if let Some(&(at, (width, height))) = resizes.first() {
                if connected.elapsed() >= at {
                    println!("[{:>6}ms] resize requested {width}x{height}", started.elapsed().as_millis());
                    session.resize(width, height, 100);
                    resizes.remove(0);
                }
            }
            if !stirred && connected.elapsed() >= Duration::from_secs(5) {
                stirred = true;
                stir(&session, args.stir.as_deref().unwrap());
            }
            // --pause：第 4 到第 8 秒暂停出帧，看恢复后是不是先来整帧。
            if !paused && connected.elapsed() >= Duration::from_secs(4) {
                paused = true;
                let before = (sink.frames.load(Ordering::Relaxed), sink.full_frames.load(Ordering::Relaxed));
                session.set_paused(true);
                std::thread::sleep(Duration::from_secs(4));
                let during = sink.frames.load(Ordering::Relaxed) - before.0;
                session.set_paused(false);
                std::thread::sleep(Duration::from_millis(300));
                println!("[{:>6}ms] pause: frames while paused={during} full frames after resume={}", started.elapsed().as_millis(), sink.full_frames.load(Ordering::Relaxed) - before.1);
            }
        }

        if let Some(path) = &args.screenshot {
            let screen = sink.screen.lock().unwrap();
            match write_bmp(path, &screen.pixels, (usize::from(screen.width), usize::from(screen.height))) {
                Ok(()) => println!("screenshot {} {}x{}", path.display(), screen.width, screen.height),
                Err(error) => println!("screenshot failed: {error}"),
            }
        }
        let active = connected.elapsed().as_secs_f64();
        session.close();
        print_log(&session);
        let (frames, bytes) = (sink.frames.load(Ordering::Relaxed), sink.bytes.load(Ordering::Relaxed));
        let nonblack = sink.screen.lock().unwrap().pixels.iter().filter(|pixel| **pixel & 0x00ff_ffff != 0).count();
        println!(
            "summary connected=true ended-early={ended} seconds={active:.1} frames={frames} full-frames={} rects={} frames-per-second={:.1} packet-megabytes={:.1} megabytes-per-second={:.2} encode-ms-per-frame={:.3} nonblack-pixels={nonblack}",
            sink.full_frames.load(Ordering::Relaxed),
            sink.rects.load(Ordering::Relaxed),
            frames as f64 / active,
            bytes as f64 / 1e6,
            bytes as f64 / 1e6 / active,
            if frames > 0 { sink.encode_micros.load(Ordering::Relaxed) as f64 / frames as f64 / 1000.0 } else { 0.0 },
        );
        break !ended;
    };
    if !outcome {
        std::process::exit(1);
    }
}

fn print_log(session: &Session) {
    println!("lifecycle:");
    let log = session.lifecycle();
    let origin = log.first().map(|entry| entry.at_ms).unwrap_or(0);
    for entry in log {
        println!("  +{:>6}ms {:<16} {}", entry.at_ms - origin, entry.phase, entry.detail);
    }
}

/// 组合键里的一个键：名字 → 扫描码（Set 1）与 E0 前缀。
fn named_key(name: &str) -> Option<(u8, bool)> {
    Some(match name {
        "ctrl" => (0x1d, false),
        "alt" => (0x38, false),
        "shift" => (0x2a, false),
        "win" => (0x5b, true),
        "rwin" => (0x5c, true),
        "tab" => (0x0f, false),
        "esc" => (0x01, false),
        "enter" => (0x1c, false),
        "space" => (0x39, false),
        "del" => (0x53, true),
        "end" => (0x4f, true),
        "f4" => (0x3e, false),
        "r" => (0x13, false),
        "d" => (0x20, false),
        "e" => (0x12, false),
        "l" => (0x26, false),
        "x" => (0x2d, false),
        "s" => (0x1f, false),
        _ => return None,
    })
}

/// 执行一条 `--stdin` 命令。
fn command(session: &Session, sink: &Counting, line: &str) {
    let (verb, rest) = line.split_once(' ').unwrap_or((line, ""));
    match verb {
        "run" => stir(session, rest),
        "text" => {
            for character in rest.chars() {
                session.input(InputEvent::Unicode { character, pressed: true });
                session.input(InputEvent::Unicode { character, pressed: false });
                std::thread::sleep(Duration::from_millis(8));
            }
        }
        "wait" => std::thread::sleep(Duration::from_millis(rest.parse().unwrap_or(0))),
        "click" => {
            let mut numbers = rest.split_whitespace().filter_map(|value| value.parse::<u16>().ok());
            let (Some(x), Some(y)) = (numbers.next(), numbers.next()) else {
                println!("用法：click <x> <y>");
                return;
            };
            session.input(InputEvent::MouseMove { x, y });
            std::thread::sleep(Duration::from_millis(50));
            session.input(InputEvent::MouseButton { button: farport_rdp_core::MouseButton::Left, pressed: true });
            std::thread::sleep(Duration::from_millis(50));
            session.input(InputEvent::MouseButton { button: farport_rdp_core::MouseButton::Left, pressed: false });
        }
        "shot" => {
            let screen = sink.screen.lock().unwrap();
            match write_bmp(std::path::Path::new(rest), &screen.pixels, (usize::from(screen.width), usize::from(screen.height))) {
                Ok(()) => println!("screenshot {rest} {}x{}", screen.width, screen.height),
                Err(error) => println!("screenshot failed: {error}"),
            }
        }
        chord => {
            let Some(keys) = chord.split('+').map(named_key).collect::<Option<Vec<_>>>() else {
                println!("不认识的命令 {line}");
                return;
            };
            for &(code, extended) in &keys {
                session.input(InputEvent::Key { code, extended, pressed: true });
                std::thread::sleep(Duration::from_millis(60));
            }
            for &(code, extended) in keys.iter().rev() {
                session.input(InputEvent::Key { code, extended, pressed: false });
                std::thread::sleep(Duration::from_millis(60));
            }
        }
    }
}

/// 让远端桌面动起来：Win+R 打开“运行”，把 `command` 用 Unicode 字符事件敲进去，回车。只发按键。
fn stir(session: &Session, command: &str) {
    let key = |code: u8, extended: bool, pressed: bool| {
        session.input(InputEvent::Key { code, extended, pressed });
    };
    key(0x5B, true, true);
    key(0x13, false, true);
    key(0x13, false, false);
    key(0x5B, true, false);
    std::thread::sleep(Duration::from_secs(2));
    for character in command.chars() {
        session.input(InputEvent::Unicode { character, pressed: true });
        session.input(InputEvent::Unicode { character, pressed: false });
        std::thread::sleep(Duration::from_millis(8));
    }
    std::thread::sleep(Duration::from_millis(500));
    key(0x1C, false, true);
    key(0x1C, false, false);
}

/// 把 `0x00RRGGBB` 帧缓冲存成 32 位 BMP（自上而下）。不为一张截图引入图像库。
fn write_bmp(path: &std::path::Path, pixels: &[u32], (width, height): (usize, usize)) -> Result<(), String> {
    if width == 0 || height == 0 {
        return Err("还没有收到画面".into());
    }
    let data_len = (pixels.len() * 4) as u32;
    let mut file = Vec::with_capacity(54 + pixels.len() * 4);
    file.extend_from_slice(b"BM");
    file.extend_from_slice(&(54 + data_len).to_le_bytes());
    file.extend_from_slice(&[0; 4]);
    file.extend_from_slice(&54u32.to_le_bytes());
    file.extend_from_slice(&40u32.to_le_bytes());
    file.extend_from_slice(&(width as i32).to_le_bytes());
    file.extend_from_slice(&(-(height as i32)).to_le_bytes());
    file.extend_from_slice(&1u16.to_le_bytes());
    file.extend_from_slice(&32u16.to_le_bytes());
    file.extend_from_slice(&[0; 4]);
    file.extend_from_slice(&data_len.to_le_bytes());
    file.extend_from_slice(&[0; 16]);
    for pixel in pixels {
        file.extend_from_slice(&pixel.to_le_bytes());
    }
    std::fs::write(path, file).map_err(|error| error.to_string())
}
