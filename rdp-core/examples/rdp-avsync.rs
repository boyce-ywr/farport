//! 量内嵌 RDP 的音画差：同一个进程里录本机声卡回采、看画面中心像素，按同一块时钟对齐。实机验证用，不进产品。
//!
//! 远端会话里要有一个程序每秒把窗口刷白、同时出一段 1 kHz 测试音，最好按自己的播放位置翻画面
//! （`examples/rdp-avsync-pulse.ps1`，做法见 `docs/issues/2026-12-22-Windows内嵌RDP音画同步.md`）。
//! 这里连上以后跑 `--trigger` 给的命令启动它，录 `--seconds` 秒，然后逐个脉冲配对：
//!
//! - 画面：会话把中心像素从暗变亮的那一帧交给出口（和 Windows 壳发帧包同一个点）的时刻；
//! - 声音：录音设备（默认找名字带 `CABLE Output` 的输入）里测试音起点的采集时刻。
//!
//! 声音减画面就是这一个脉冲的音画差，正数表示声音晚。录音链路（虚拟声卡、录音端）自身的开销也在里面，
//! 先用 `--calibrate` 不经 RDP 量出来再扣掉。只在 Windows 上能跑。
//!
//! ```text
//! FARPORT_PROBE_PASSWORD=… cargo run --release --example rdp-avsync -- 127.0.0.1 --user u --trust-first \
//!     --latency 100 --seconds 20 --trigger "schtasks /run /tn farport-avsync-pulse"
//! cargo run --release --example rdp-avsync -- --calibrate --seconds 12
//! ```

#[cfg(not(windows))]
fn main() {
    eprintln!("rdp-avsync 只在 Windows 上能跑");
    std::process::exit(2);
}

#[cfg(windows)]
fn main() {
    windows_main::run();
}

#[cfg(windows)]
mod windows_main {
    use std::sync::{Arc, Mutex};
    use std::time::{Duration, Instant};

    use cpal::traits::{DeviceTrait as _, HostTrait as _, StreamTrait as _};
    use farport_rdp_core::channels::Audio;
    use farport_rdp_core::{Credentials, FailureKind, Frame, FrameSink, IronRdpEngine, Session, SessionConfig, SessionEvent, SessionObserver, SessionState};

    /// 暗到亮的门限（中心像素三通道平均）。
    const BRIGHT: u32 = 200;
    const DARK: u32 = 60;
    /// 录音里认作测试音的幅度，和之前至少静了多久。
    const LOUD: i32 = 3000;
    const QUIET_BEFORE: Duration = Duration::from_millis(400);

    #[derive(Clone, Default)]
    struct Center {
        bright: Arc<Mutex<(bool, Vec<Instant>)>>,
    }

    impl FrameSink for Center {
        fn present(&mut self, frame: &Frame<'_>) {
            let buffer = frame.framebuffer;
            let (width, height) = (usize::from(buffer.width()), usize::from(buffer.height()));
            if width == 0 || height == 0 {
                return;
            }
            let pixel = buffer.pixels()[height / 2 * width + width / 2];
            let level = ((pixel >> 16) & 0xff) + ((pixel >> 8) & 0xff) + (pixel & 0xff);
            let mut state = self.bright.lock().unwrap();
            if !state.0 && level >= BRIGHT * 3 {
                state.0 = true;
                state.1.push(Instant::now());
            } else if state.0 && level <= DARK * 3 {
                state.0 = false;
            }
        }
    }

    struct States(Arc<Mutex<Vec<SessionState>>>);

    impl SessionObserver for States {
        fn event(&mut self, event: SessionEvent) {
            if let SessionEvent::State(state) = event {
                self.0.lock().unwrap().push(state);
            }
        }
    }

    /// 录音里检出的测试音起点。
    #[derive(Default)]
    struct Onsets {
        times: Vec<Instant>,
        last_loud: Option<Instant>,
        peak: i32,
    }

    struct Args {
        host: String,
        user: String,
        latency: Option<u16>,
        seconds: u64,
        trigger: Option<String>,
        input: String,
        settle: u64,
        port: u16,
        calibrate: bool,
    }

    fn parse() -> Result<Args, String> {
        let mut args = std::env::args().skip(1);
        let mut parsed = Args { host: String::new(), user: String::new(), latency: None, seconds: 20, trigger: None, input: "CABLE Output".to_owned(), settle: 8, port: 3389, calibrate: false };
        while let Some(arg) = args.next() {
            let mut value = |name: &str| args.next().ok_or(format!("{name} 后面缺少值"));
            match arg.as_str() {
                "--user" => parsed.user = value("--user")?,
                "--latency" => parsed.latency = Some(value("--latency")?.parse().map_err(|_| "--latency 不是数字")?),
                "--seconds" => parsed.seconds = value("--seconds")?.parse().map_err(|_| "--seconds 不是数字")?,
                "--settle" => parsed.settle = value("--settle")?.parse().map_err(|_| "--settle 不是数字")?,
                "--trigger" => parsed.trigger = Some(value("--trigger")?),
                "--input" => parsed.input = value("--input")?,
                "--port" => parsed.port = value("--port")?.parse().map_err(|_| "--port 不是数字")?,
                "--calibrate" => parsed.calibrate = true,
                "--trust-first" => {}
                other if other.starts_with("--") => return Err(format!("不认识的参数 {other}")),
                other => parsed.host = other.to_owned(),
            }
        }
        if !parsed.calibrate && (parsed.host.is_empty() || parsed.user.is_empty()) {
            return Err("用法：rdp-avsync <主机> --user <用户名> [--latency 毫秒] [--seconds 秒] [--trigger 命令]".into());
        }
        Ok(parsed)
    }

    fn record(name: &str, onsets: Arc<Mutex<Onsets>>) -> cpal::Stream {
        let host = cpal::default_host();
        let device = host
            .input_devices()
            .expect("列不出输入设备")
            .find(|device| device.description().map(|description| description.name().contains(name)).unwrap_or(false))
            .unwrap_or_else(|| panic!("找不到名字带 {name} 的输入设备"));
        let config = device.default_input_config().expect("输入设备没有默认格式");
        let rate = config.sample_rate();
        let channels = usize::from(config.channels());
        println!("record {:?} {rate} Hz {channels} ch {:?}", device.description().map(|d| d.name().to_owned()), config.sample_format());
        let format = config.sample_format();
        let config: cpal::StreamConfig = config.into();
        let handle = move |samples: &[f32], info: &cpal::InputCallbackInfo| {
            let now = Instant::now();
            let timestamp = info.timestamp();
            // 这一块第一帧的采集时刻：回调时刻往前推“回调减采集”。
            let lag = timestamp.callback.duration_since(&timestamp.capture).unwrap_or_default();
            let first = now.checked_sub(lag).unwrap_or(now);
            let mut onsets = onsets.lock().unwrap();
            for (index, frame) in samples.chunks(channels).enumerate() {
                let value = frame.iter().map(|sample| (sample * 32767.0) as i32).map(i32::abs).max().unwrap_or(0);
                if value < LOUD {
                    continue;
                }
                let at = first + Duration::from_micros(index as u64 * 1_000_000 / u64::from(rate));
                onsets.peak = onsets.peak.max(value);
                if onsets.last_loud.is_none_or(|last| at.duration_since(last) >= QUIET_BEFORE) {
                    onsets.times.push(at);
                }
                onsets.last_loud = Some(at);
            }
        };
        let stream = match format {
            cpal::SampleFormat::F32 => device.build_input_stream(&config, move |data: &[f32], info: &cpal::InputCallbackInfo| handle(data, info), |error| eprintln!("record error {error}"), None),
            cpal::SampleFormat::I16 => device.build_input_stream(
                &config,
                move |data: &[i16], info: &cpal::InputCallbackInfo| {
                    let floats: Vec<f32> = data.iter().map(|sample| f32::from(*sample) / 32767.0).collect();
                    handle(&floats, info)
                },
                |error| eprintln!("record error {error}"),
                None,
            ),
            other => panic!("不支持的录音格式 {other:?}"),
        }
        .expect("打不开录音流");
        stream.play().expect("录音流启动失败");
        stream
    }

    fn wait_for(states: &Arc<Mutex<Vec<SessionState>>>, timeout: Duration) -> Option<SessionState> {
        let deadline = Instant::now() + timeout;
        while Instant::now() < deadline {
            if let Some(state) = states.lock().unwrap().iter().find(|state| state.is_terminal() || matches!(state, SessionState::Connected { .. })) {
                return Some(state.clone());
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        None
    }

    fn summary(label: &str, values: &mut [f64]) {
        if values.is_empty() {
            println!("{label}: 无");
            return;
        }
        values.sort_by(f64::total_cmp);
        let median = if values.len() % 2 == 1 { values[values.len() / 2] } else { (values[values.len() / 2 - 1] + values[values.len() / 2]) / 2.0 };
        println!("{label}: n={} 中位数 {median:.0} ms，最小 {:.0}，最大 {:.0}", values.len(), values[0], values[values.len() - 1]);
    }

    /// 不经 RDP：本机直接往默认输出放同样的测试音，录回来，量“交给设备 + 设备自报延迟”到录到之间还差多少。
    /// 这一段是录音链路（虚拟声卡、录音端）本身的开销，RDP 测量里要扣掉它才是客户端真正加的延迟。
    fn calibrate(args: &Args) {
        let onsets = Arc::new(Mutex::new(Onsets::default()));
        let _recording = record(&args.input, Arc::clone(&onsets));
        let device = cpal::default_host().default_output_device().expect("没有默认输出设备");
        println!("play {:?}", device.description().map(|d| d.name().to_owned()));
        let config = cpal::StreamConfig { channels: 2, sample_rate: 44_100, buffer_size: cpal::BufferSize::Default };
        let sent = Arc::new(Mutex::new(Vec::<Instant>::new()));
        let mut frame: u64 = 0;
        let stream = {
            let sent = Arc::clone(&sent);
            device
                .build_output_stream(
                    &config,
                    move |data: &mut [i16], info: &cpal::OutputCallbackInfo| {
                        let now = Instant::now();
                        let timestamp = info.timestamp();
                        let ahead = timestamp.playback.duration_since(&timestamp.callback).unwrap_or_default();
                        for (index, out) in data.chunks_mut(2).enumerate() {
                            let position = frame % 44_100;
                            let tone = frame >= 44_100 && position < 13_230;
                            if frame >= 44_100 && position == 0 {
                                sent.lock().unwrap().push(now + ahead + Duration::from_micros(index as u64 * 1_000_000 / 44_100));
                            }
                            let value = if tone { (12_000.0 * (2.0 * std::f64::consts::PI * 1000.0 * position as f64 / 44_100.0).sin()) as i16 } else { 0 };
                            out.fill(value);
                            frame += 1;
                        }
                    },
                    |error| eprintln!("play error {error}"),
                    None,
                )
                .expect("打不开输出流")
        };
        stream.play().expect("输出流启动失败");
        std::thread::sleep(Duration::from_secs(args.seconds));
        drop(stream);
        let sent = sent.lock().unwrap().clone();
        let onsets = onsets.lock().unwrap();
        let mut gaps = Vec::new();
        for at in &sent {
            if let Some(onset) = onsets.times.iter().find(|onset| **onset >= *at && onset.duration_since(*at) < Duration::from_millis(700)) {
                gaps.push(onset.duration_since(*at).as_secs_f64() * 1000.0);
            }
        }
        println!("sent {} onsets {}", sent.len(), onsets.times.len());
        summary("录到比(交设备+设备自报延迟)晚", &mut gaps);
    }

    pub fn run() {
        let args = parse().unwrap_or_else(|message| {
            eprintln!("{message}");
            std::process::exit(2);
        });
        if args.calibrate {
            calibrate(&args);
            return;
        }
        let password = std::env::var("FARPORT_PROBE_PASSWORD").unwrap_or_else(|_| {
            eprintln!("密码从环境变量 FARPORT_PROBE_PASSWORD 读，未设置");
            std::process::exit(2);
        });
        let onsets = Arc::new(Mutex::new(Onsets::default()));
        let _recording = record(&args.input, Arc::clone(&onsets));

        let mut pin = None;
        let (session, center) = loop {
            let states = Arc::new(Mutex::new(Vec::new()));
            let center = Center::default();
            let mut config = SessionConfig::new(args.host.clone(), args.port, Credentials { username: args.user.clone(), password: password.clone(), domain: None });
            (config.width, config.height) = (1280, 800);
            config.pinned_certificate = pin.clone();
            config.channels.audio = Audio::Local;
            config.channels.latency_ms = args.latency;
            println!("latency setting {:?} -> {:?}", args.latency, config.channels.latency());
            let session = Session::start(Arc::new(IronRdpEngine), config, Box::new(center.clone()), Box::new(States(Arc::clone(&states))));
            match wait_for(&states, Duration::from_secs(90)) {
                Some(SessionState::Failed { failure, certificate: Some(certificate) }) if failure.kind == FailureKind::CertificateUnknown && pin.is_none() => {
                    pin = Some(certificate.sha256);
                    drop(session);
                }
                Some(SessionState::Connected { .. }) => break (session, center),
                other => {
                    eprintln!("连接失败 {other:?}");
                    std::process::exit(1);
                }
            }
        };
        println!("connected; settle {} s", args.settle);
        std::thread::sleep(Duration::from_secs(args.settle));
        center.bright.lock().unwrap().1.clear();
        onsets.lock().unwrap().times.clear();
        let started = Instant::now();
        // 和墙上时钟对一次表，好把别处按墙上时钟记的时刻换到同一条时间轴上。
        let anchor_us = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_micros()).unwrap_or(0);
        if let Some(trigger) = &args.trigger {
            let status = std::process::Command::new("cmd").args(["/C", trigger]).status();
            println!("trigger {status:?}");
        }
        std::thread::sleep(Duration::from_secs(args.seconds));
        session.close();

        let frames = center.bright.lock().unwrap().1.clone();
        let onsets = onsets.lock().unwrap();
        println!("frames {} onsets {} peak {}", frames.len(), onsets.times.len(), onsets.peak);
        let ms = |at: Instant| at.saturating_duration_since(started).as_secs_f64() * 1000.0;
        let mut gaps = Vec::new();
        for (index, &frame) in frames.iter().enumerate() {
            // 每个画面配它之后（或略早）最近的声音起点；脉冲间隔一秒，窗口取 -300..900 ms。
            let best = onsets.times.iter().copied().filter(|&onset| ms(onset) - ms(frame) > -300.0 && ms(onset) - ms(frame) < 900.0).min_by(|a, b| (ms(*a) - ms(frame)).abs().total_cmp(&(ms(*b) - ms(frame)).abs()));
            match best {
                Some(onset) => {
                    let gap = ms(onset) - ms(frame);
                    println!("pulse {index:>2} frame {:>8.1} audio {:>8.1} gap {gap:>6.1}", ms(frame), ms(onset));
                    gaps.push(gap);
                }
                None => println!("pulse {index:>2} frame {:>8.1} audio -", ms(frame)),
            }
        }
        summary("声音比画面晚", &mut gaps);
        if let Ok(path) = std::env::var("FARPORT_AVSYNC_TIMES") {
            let mut text = format!("anchor,{anchor_us}\n");
            for frame in &frames {
                text.push_str(&format!("frame,{:.3}\n", ms(*frame)));
            }
            for onset in &onsets.times {
                text.push_str(&format!("audio,{:.3}\n", ms(*onset)));
            }
            let _ = std::fs::write(path, text);
        }
    }
}
