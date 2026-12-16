//! 对一台真实的 RDP 主机跑一次连接，把协商结果打出来。
//!
//! 靶机恢复后用它拿“实机协商日志”：选了哪种安全协议、EGFX 协商到哪个版本、有没有 AVC420/AVC444、
//! 首帧多久到、每秒多少更新。它不显示画面。
//!
//! ```text
//! FARPORT_PROBE_PASSWORD=… rdp-probe 10.0.0.5 --user Administrator
//! FARPORT_PROBE_PASSWORD=… rdp-probe 10.0.0.5:3389 --user alice --domain CORP --seconds 30
//! FARPORT_PROBE_PASSWORD=… rdp-probe 10.0.0.5 --user alice --via "ssh -W %h:%p jump"
//! FARPORT_PROBE_PASSWORD=… rdp-probe 10.0.0.5 --user alice --seconds 60 --stir
//! ```
//!
//! `--stir` 会在远端按 Win+R 起一个滚彩色字符的 PowerShell，让画面大面积高频变化；
//! `--run <命令>` 同样走 Win+R，但敲你给的命令（比如全屏打开一个动画网页）。
//! `--screenshot <文件.bmp>` 在结束时把收到的画面存下来。
//! `--no-avc444` 让客户端只通告 AVC420，用来单独验证 AVC420。
//! `--resize 宽x高` 连上 6 秒后请求改分辨率，看服务器是原地改还是要重连。
//! `--low-level` 不用高层客户端：直接在 `--via` 子进程的管道上跑连接序列（不经回环端口），
//! TLS 与 CredSSP 的目标名就是命令行给的主机。只有传统位图通道，没有 EGFX。
//!
//! 密码只从环境变量读，不接受命令行参数。屏幕日志级别用 `PROBE_LOG` 调，默认 warn。

use std::ffi::OsString;
use std::sync::Arc;
use std::time::{Duration, Instant};

use anyhow::{Context as _, bail};
use ironrdp::client::config::{ConfigBuilder, Destination};
use ironrdp::client::output_channel::output_channel;
use ironrdp::client::rdp::RdpInputEvent;
use ironrdp::client::rdp::{RdpClient, RdpOutputEvent};
use ironrdp::input::{Database, Operation, Scancode};
use ironrdp::pdu::geometry::Rectangle as _;
use ironrdp::pdu::rdp::capability_sets::MajorPlatformType;
use ironrdp_probe::observe::{CountingDecoder, DecodeStats, EgfxLog};
use ironrdp_probe::sha256_fingerprint;
use ironrdp_probe::transport::{ChildPipe, LoopbackBridge};
use std::sync::atomic::Ordering;
use tracing_subscriber::Layer as _;
use tracing_subscriber::layer::SubscriberExt as _;
use tracing_subscriber::util::SubscriberInitExt as _;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(45);

struct Args {
    host: String,
    port: u16,
    user: String,
    domain: Option<String>,
    via: Option<String>,
    seconds: u64,
    nla: bool,
    graphics_pipeline: Option<bool>,
    width: u16,
    height: u16,
    stir: Option<String>,
    screenshot: Option<std::path::PathBuf>,
    avc444: bool,
    resize: Option<(u16, u16)>,
    low_level: bool,
}

fn parse_args() -> anyhow::Result<Args> {
    let mut args = std::env::args().skip(1);
    let mut target = None;
    let mut parsed = Args {
        host: String::new(),
        port: 3389,
        user: String::new(),
        domain: None,
        via: None,
        seconds: 10,
        nla: true,
        graphics_pipeline: None,
        width: 1920,
        height: 1080,
        stir: None,
        screenshot: None,
        avc444: true,
        resize: None,
        low_level: false,
    };
    while let Some(arg) = args.next() {
        let mut value = |name: &str| args.next().with_context(|| format!("{name} 后面缺少值"));
        match arg.as_str() {
            "--user" => parsed.user = value("--user")?,
            "--domain" => parsed.domain = Some(value("--domain")?),
            "--via" => parsed.via = Some(value("--via")?),
            "--seconds" => parsed.seconds = value("--seconds")?.parse().context("--seconds 不是数字")?,
            "--width" => parsed.width = value("--width")?.parse().context("--width 不是数字")?,
            "--height" => parsed.height = value("--height")?.parse().context("--height 不是数字")?,
            "--no-nla" => parsed.nla = false,
            "--no-gfx" => parsed.graphics_pipeline = Some(false),
            "--gfx" => parsed.graphics_pipeline = Some(true),
            "--stir" => parsed.stir = Some(DEFAULT_STIR.to_owned()),
            "--run" => parsed.stir = Some(value("--run")?),
            "--no-avc444" => parsed.avc444 = false,
            "--low-level" => parsed.low_level = true,
            "--resize" => {
                let size = value("--resize")?;
                let (width, height) = size.split_once('x').context("--resize 的格式是 宽x高")?;
                parsed.resize = Some((
                    width.parse().context("宽不是数字")?,
                    height.parse().context("高不是数字")?,
                ));
            }
            "--screenshot" => parsed.screenshot = Some(value("--screenshot")?.into()),
            other if other.starts_with("--") => bail!("不认识的参数 {other}"),
            other => target = Some(other.to_owned()),
        }
    }
    let target =
        target.context("用法：rdp-probe <主机[:端口]> --user <用户名> [--domain D] [--via \"ssh -W %h:%p 跳板\"]")?;
    match target.rsplit_once(':') {
        Some((host, port)) if !host.contains(':') => {
            parsed.host = host.to_owned();
            parsed.port = port.parse().context("端口不是数字")?;
        }
        _ => parsed.host = target,
    }
    if parsed.user.is_empty() {
        bail!("缺少 --user");
    }
    Ok(parsed)
}

fn main() -> anyhow::Result<()> {
    let args = parse_args()?;
    let password =
        std::env::var("FARPORT_PROBE_PASSWORD").context("密码从环境变量 FARPORT_PROBE_PASSWORD 读，未设置")?;

    // 屏幕上的日志默认只留警告；EGFX 的协商与更新由 EgfxLog 单独听 trace 级别，不刷屏。
    let filter = std::env::var("PROBE_LOG").unwrap_or_else(|_| "warn".to_owned());
    let egfx = EgfxLog::default();
    tracing_subscriber::registry()
        .with(
            tracing_subscriber::fmt::layer()
                .with_writer(std::io::stderr)
                .with_filter(tracing_subscriber::EnvFilter::new(filter)),
        )
        .with(
            egfx.clone().with_filter(
                tracing_subscriber::filter::Targets::new().with_target("ironrdp_egfx", tracing::Level::TRACE),
            ),
        )
        .init();

    let runtime = tokio::runtime::Builder::new_multi_thread().enable_all().build()?;
    let connected = if args.low_level {
        runtime.block_on(run_low_level(args, password))?
    } else {
        runtime.block_on(run(args, password, egfx))?
    };
    if !connected {
        std::process::exit(1);
    }
    Ok(())
}

async fn run(args: Args, password: String, egfx: EgfxLog) -> anyhow::Result<bool> {
    // 经中转时，高层客户端只认地址，所以把中转子进程的管道挂到回环端口上。
    let (destination, _bridge) = match &args.via {
        Some(template) => {
            let command = template.replace("%h", &args.host).replace("%p", &args.port.to_string());
            let mut words = command.split_whitespace().map(OsString::from);
            let program = words.next().context("--via 是空的")?;
            let rest: Vec<OsString> = words.collect();
            let pipe = ChildPipe::spawn(&program, &rest).with_context(|| format!("启动 {command}"))?;
            let bridge = LoopbackBridge::bind(pipe).await?;
            println!("transport via=\"{command}\" bridge={}", bridge.addr);
            (bridge.addr.to_string(), Some(bridge))
        }
        None => {
            println!("transport direct={}:{}", args.host, args.port);
            (format!("{}:{}", args.host, args.port), None)
        }
    };

    let mut builder = ConfigBuilder::new()
        .with_destination(Destination::new(destination)?)
        .with_username(args.user.as_str())
        .with_password(password)
        .with_desktop_width(args.width)
        .with_desktop_height(args.height)
        .with_credssp(args.nla)
        .with_codecs(ironrdp_probe::bitmap_codecs())
        .with_client_build(0)
        .with_client_dir("C:\\Windows\\System32\\mstscax.dll")
        .with_client_name("farport-probe")
        .with_platform(if cfg!(windows) {
            MajorPlatformType::WINDOWS
        } else if cfg!(target_os = "macos") {
            MajorPlatformType::MACINTOSH
        } else {
            MajorPlatformType::UNIX
        })
        // 探针只记录指纹，一律放行。产品里这里是首次确认与指纹比对。
        .with_certificate_validation_callback(Arc::new(|der: &[u8], endpoint: &str, reason: &str| {
            println!(
                "certificate sha256={} endpoint={endpoint} untrusted-because=\"{reason}\"",
                sha256_fingerprint(der)
            );
            true
        }));
    if let Some(domain) = &args.domain {
        builder = builder.with_domain(domain.as_str());
    }
    if let Some(enabled) = args.graphics_pipeline {
        builder = builder.with_graphics_pipeline(enabled);
    }
    // 把平台默认的 H.264 解码器包一层计数。没有解码器时（非 Windows 且没开 openh264）保持没有。
    let decode_stats = Arc::new(DecodeStats::default());
    let platform_decoder = ironrdp::client::h264::H264DecoderFactory::platform_default();
    println!(
        "h264-decoder {}",
        match &platform_decoder {
            Some(_) if cfg!(feature = "h264-openh264") => "openh264",
            Some(_) => "media-foundation",
            None => "none（EGFX 默认不通告，AVC 不会被协商）",
        }
    );
    if let Some(platform) = platform_decoder {
        let stats = Arc::clone(&decode_stats);
        let avc444 = args.avc444;
        builder = builder.with_h264_decoder(Some(ironrdp::client::h264::H264DecoderFactory::new(move || {
            let inner = platform.create()?;
            Some(Box::new(CountingDecoder::new(inner, Arc::clone(&stats), avc444))
                as Box<dyn ironrdp_egfx::decode::H264Decoder>)
        })));
    }
    let config = builder.build().context("配置")?;
    println!("gfx-requested {}", config.connector().support_dyn_vc_gfx_protocol);

    let (output_tx, mut output_rx) = output_channel(64);
    let client = RdpClient::new(config, output_tx).with_desktop_updates();
    let input = client.input_sender();
    let started = Instant::now();
    let session = std::thread::spawn(move || {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .expect("运行时");
        runtime.block_on(client.run());
    });

    let mut connected_at = None;
    let mut first_frame_at = None;
    let mut updates = 0u64;
    let mut pixels = 0u64;
    // 壳侧帧缓冲：把脏矩形贴上去，结束时可存成图，确认拿到的确实是桌面。
    let mut framebuffer: Vec<u32> = Vec::new();
    let mut framebuffer_size = (0usize, 0usize);
    let connect_deadline = tokio::time::Instant::now() + CONNECT_TIMEOUT;
    let deadline = tokio::time::sleep(Duration::from_secs(args.seconds));
    tokio::pin!(deadline);
    loop {
        let event = tokio::select! {
            () = &mut deadline, if connected_at.is_some() => break,
            // 没连上也不能一直等：中转命令卡住时高层客户端自己不会超时。
            () = tokio::time::sleep_until(connect_deadline), if connected_at.is_none() => {
                println!("failed kind=Timeout");
                println!("failed detail={CONNECT_TIMEOUT:?} 内没有连上");
                break;
            }
            event = output_rx.recv() => match event {
                Some(event) => event,
                None => break,
            },
        };
        match event {
            RdpOutputEvent::Connected if connected_at.is_some() => {
                println!("reconnected at={}ms", started.elapsed().as_millis());
            }
            RdpOutputEvent::Connected => {
                connected_at = Some(started.elapsed());
                deadline
                    .as_mut()
                    .reset(tokio::time::Instant::now() + Duration::from_secs(args.seconds));
                println!("connected after={}ms", started.elapsed().as_millis());
                if let Some((width, height)) = args.resize {
                    // 登录后 6 秒改一次分辨率，模拟用户拖窗口。
                    let input = input.clone();
                    tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_secs(6)).await;
                        println!(
                            "resize-requested {width}x{height} at={}ms",
                            started.elapsed().as_millis()
                        );
                        let _ = input.try_send(RdpInputEvent::Resize {
                            width,
                            height,
                            scale_factor: 100,
                            physical_size: None,
                        });
                    });
                }
                if let Some(command) = args.stir.clone() {
                    tokio::spawn(stir(input.clone(), command));
                }
            }
            RdpOutputEvent::ConnectionFailure(error) => {
                println!("failed kind={:?}", error.kind());
                println!("failed detail={error:#}");
                break;
            }
            RdpOutputEvent::DesktopSize(size) => {
                println!(
                    "desktop-size {}x{} at={}ms",
                    size.width,
                    size.height,
                    started.elapsed().as_millis()
                )
            }
            RdpOutputEvent::DisplayResizeFallback(reason) => {
                println!("resize-fallback {reason:?}（要重连才能换分辨率）")
            }
            RdpOutputEvent::AutoReconnecting { attempt, .. } => println!("auto-reconnecting attempt={attempt}"),
            RdpOutputEvent::LoginComplete => println!("login-complete after={}ms", started.elapsed().as_millis()),
            RdpOutputEvent::LogonError(info) => println!("logon-error {info:?}"),
            RdpOutputEvent::NetworkCharacteristics {
                base_rtt_ms,
                bandwidth_kbps,
                average_rtt_ms,
            } => println!(
                "network base-rtt={base_rtt_ms:?}ms bandwidth={bandwidth_kbps:?}kbps average-rtt={average_rtt_ms}ms"
            ),
            RdpOutputEvent::DesktopUpdate(update) => {
                if first_frame_at.is_none() {
                    first_frame_at = Some(started.elapsed());
                    println!("first-frame after={}ms", started.elapsed().as_millis());
                }
                updates += 1;
                pixels += update.buffer().len() as u64;
                let size = (usize::from(update.width().get()), usize::from(update.height().get()));
                if size != framebuffer_size {
                    println!(
                        "framebuffer {}x{} at={}ms",
                        size.0,
                        size.1,
                        started.elapsed().as_millis()
                    );
                    framebuffer_size = size;
                    framebuffer = vec![0; size.0 * size.1];
                }
                let region = update.region();
                let width = usize::from(region.width());
                for (row, source) in update.buffer().chunks_exact(width).enumerate() {
                    let start = (usize::from(region.top) + row) * size.0 + usize::from(region.left);
                    framebuffer[start..start + width].copy_from_slice(source);
                }
            }
            RdpOutputEvent::Terminated(result) => {
                println!("terminated {result:?}");
                break;
            }
            _ => {}
        }
    }

    if let Some(path) = &args.screenshot {
        write_bmp(path, &framebuffer, framebuffer_size).with_context(|| format!("写 {}", path.display()))?;
        println!(
            "screenshot {} {}x{}",
            path.display(),
            framebuffer_size.0,
            framebuffer_size.1
        );
    }

    input.request_close();
    let _ = tokio::task::spawn_blocking(move || session.join()).await;

    {
        let observed = egfx.0.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        println!(
            "egfx advertised {}",
            observed.advertised.as_deref().unwrap_or("-（图形通道没有打开）")
        );
        println!(
            "egfx confirmed {}",
            observed.confirmed.as_deref().unwrap_or("-（服务器没有确认）")
        );
        println!(
            "egfx frames={} progressive-updates={} avc444-updates={} surfaces={}",
            observed.start_frames, observed.progressive_updates, observed.avc444_updates, observed.surfaces_created
        );
        println!(
            "egfx avc444 main-view-only={} auxiliary-view-only={} both-views={}",
            observed.avc444_luma_only, observed.avc444_chroma_only, observed.avc444_both
        );
        for warning in &observed.warnings {
            println!("egfx warning {warning}");
        }
    }
    let pictures = decode_stats.pictures.load(Ordering::Relaxed);
    println!(
        "h264 decoders={} pictures={pictures} errors={} bytes={} average-ms={:.2} max-ms={:.2}",
        decode_stats.decoders_created.load(Ordering::Relaxed),
        decode_stats.errors.load(Ordering::Relaxed),
        decode_stats.bytes.load(Ordering::Relaxed),
        if pictures > 0 {
            decode_stats.total_micros.load(Ordering::Relaxed) as f64 / pictures as f64 / 1000.0
        } else {
            0.0
        },
        decode_stats.max_micros.load(Ordering::Relaxed) as f64 / 1000.0,
    );

    let active = connected_at
        .map(|at| started.elapsed().saturating_sub(at).as_secs_f64())
        .unwrap_or(0.0);
    println!(
        "summary connected={} seconds={active:.1} updates={updates} updates-per-second={:.1} megapixels-per-second={:.2}",
        connected_at.is_some(),
        if active > 0.0 { updates as f64 / active } else { 0.0 },
        if active > 0.0 {
            pixels as f64 / active / 1e6
        } else {
            0.0
        },
    );
    Ok(connected_at.is_some())
}

/// `--stir` 默认在远端跑的命令：一个不停滚彩色字符的 PowerShell。
const DEFAULT_STIR: &str = "powershell -NoProfile -Command \"mode con cols=200 lines=60; 1..4000 | % { Write-Host ('#' * (($_ * 7) % 190)) -ForegroundColor ($_ % 15) -BackgroundColor (($_ + 5) % 15) }\"";

/// 让远端桌面动起来：Win+R 打开“运行”，把 `command` 敲进去回车。
/// 大面积、高频率的更新是服务器决定要不要用视频编码的依据。只发按键，不碰远端别的东西。
async fn stir(input: ironrdp::client::rdp::RdpInputSender, command: String) {
    let mut keys = Database::new();
    let mut send = |operations: Vec<Operation>| {
        let events = keys.apply(operations);
        let _ = input.try_send(RdpInputEvent::FastPath(events));
    };
    let win = Scancode::from_u8(true, 0x5B);
    let r = Scancode::from_u8(false, 0x13);
    let enter = Scancode::from_u8(false, 0x1C);

    // 等桌面出来。
    tokio::time::sleep(Duration::from_secs(8)).await;
    send(vec![Operation::KeyPressed(win), Operation::KeyPressed(r)]);
    send(vec![Operation::KeyReleased(r), Operation::KeyReleased(win)]);
    tokio::time::sleep(Duration::from_secs(2)).await;
    for character in command.chars() {
        send(vec![Operation::UnicodeKeyPressed(character)]);
        send(vec![Operation::UnicodeKeyReleased(character)]);
        tokio::time::sleep(Duration::from_millis(8)).await;
    }
    tokio::time::sleep(Duration::from_millis(500)).await;
    send(vec![Operation::KeyPressed(enter)]);
    send(vec![Operation::KeyReleased(enter)]);
}

/// 把 `0x00RRGGBB` 帧缓冲存成 32 位 BMP（自上而下）。不为一张截图引入图像库。
fn write_bmp(path: &std::path::Path, pixels: &[u32], (width, height): (usize, usize)) -> anyhow::Result<()> {
    if width == 0 || height == 0 {
        bail!("还没有收到画面");
    }
    let data_len = u32::try_from(pixels.len() * 4)?;
    let mut file = Vec::with_capacity(54 + pixels.len() * 4);
    file.extend_from_slice(b"BM");
    file.extend_from_slice(&(54 + data_len).to_le_bytes());
    file.extend_from_slice(&[0; 4]);
    file.extend_from_slice(&54u32.to_le_bytes());
    file.extend_from_slice(&40u32.to_le_bytes());
    file.extend_from_slice(&i32::try_from(width)?.to_le_bytes());
    file.extend_from_slice(&(-i32::try_from(height)?).to_le_bytes());
    file.extend_from_slice(&1u16.to_le_bytes());
    file.extend_from_slice(&32u16.to_le_bytes());
    file.extend_from_slice(&[0; 4]);
    file.extend_from_slice(&data_len.to_le_bytes());
    file.extend_from_slice(&[0; 16]);
    // 0x00RRGGBB 的小端字节序就是 BMP 要的 B、G、R、保留。
    for pixel in pixels {
        file.extend_from_slice(&pixel.to_le_bytes());
    }
    std::fs::write(path, file)?;
    Ok(())
}

/// 不经高层客户端：`--via` 子进程的标准输入输出直接当 RDP 的传输，本机不开任何端口。
async fn run_low_level(args: Args, password: String) -> anyhow::Result<bool> {
    use ironrdp::graphics::image_processing::PixelFormat;
    use ironrdp::session::ActiveStageOutput;
    use ironrdp::session::image::DecodedImage;
    use ironrdp_probe::{CertificatePolicy, active_stage, connect_over_stream, connector_config};
    use ironrdp_tokio::FramedWrite as _;

    let template = args.via.as_deref().context("--low-level 要和 --via 一起用")?;
    let command = template.replace("%h", &args.host).replace("%p", &args.port.to_string());
    let mut words = command.split_whitespace().map(OsString::from);
    let program = words.next().context("--via 是空的")?;
    let rest: Vec<OsString> = words.collect();
    let pipe = ChildPipe::spawn(&program, &rest).with_context(|| format!("启动 {command}"))?;
    println!("transport low-level pipe=\"{command}\" target-name={}", args.host);

    let mut config = connector_config(&args.user, &password, args.domain.as_deref(), args.width, args.height);
    config.enable_credssp = args.nla;
    let policy = CertificatePolicy::Callback(Arc::new(|der: &[u8], endpoint: &str, reason: &str| {
        println!(
            "certificate sha256={} endpoint={endpoint} untrusted-because=\"{reason}\"",
            sha256_fingerprint(der)
        );
        true
    }));
    let started = Instant::now();
    let connected =
        match tokio::time::timeout(CONNECT_TIMEOUT, connect_over_stream(pipe, config, &args.host, policy)).await {
            Ok(Ok(connected)) => connected,
            Ok(Err(error)) => {
                println!("failed stage={error}");
                return Ok(false);
            }
            Err(_) => {
                println!("failed kind=Timeout");
                return Ok(false);
            }
        };
    println!(
        "connected after={}ms selected-protocol={:?} kerberos={} desktop-size={}x{}",
        started.elapsed().as_millis(),
        connected.result.selected_protocol,
        connected.result.kerberos_authenticated,
        connected.result.desktop_size.width,
        connected.result.desktop_size.height,
    );

    let (width, height) = (
        connected.result.desktop_size.width,
        connected.result.desktop_size.height,
    );
    let mut framed = connected.framed;
    let mut stage = active_stage(connected.result);
    let mut image = DecodedImage::new(PixelFormat::RgbA32, width, height);
    let mut updates = 0u64;
    let mut pixels = 0u64;
    let end = tokio::time::Instant::now() + Duration::from_secs(args.seconds);
    loop {
        let (action, payload) = match tokio::time::timeout_at(end, framed.read_pdu()).await {
            Err(_) => break,
            Ok(frame) => frame.context("读帧")?,
        };
        for output in stage
            .process(&mut image, action, &payload, None)
            .context("会话状态机")?
        {
            match output {
                ActiveStageOutput::ResponseFrame(frame) => framed.write_all(&frame).await.context("写回应帧")?,
                ActiveStageOutput::GraphicsUpdate(region) => {
                    updates += 1;
                    pixels += u64::from(region.width()) * u64::from(region.height());
                }
                ActiveStageOutput::Terminate(reason) => {
                    println!("terminated {reason:?}");
                    return Ok(true);
                }
                _ => {}
            }
        }
    }
    let nonblack = image
        .data()
        .as_chunks::<4>()
        .0
        .iter()
        .filter(|p| p[0] != 0 || p[1] != 0 || p[2] != 0)
        .count();
    println!(
        "summary connected=true seconds={} updates={updates} megapixels={:.2} nonblack-pixels={nonblack}/{}",
        args.seconds,
        pixels as f64 / 1e6,
        usize::from(width) * usize::from(height),
    );
    Ok(true)
}
