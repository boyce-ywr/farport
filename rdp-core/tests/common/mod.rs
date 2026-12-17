//! 集成测试共用：记事件的观察者、把帧贴回一块本地帧缓冲的出口。
#![allow(dead_code)]

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use farport_rdp_core::frame::encode_frame_packet;
use farport_rdp_core::{Frame, FrameSink, Rect, SessionEvent, SessionObserver, SessionState};

#[derive(Clone, Default)]
pub struct Events(pub Arc<Mutex<Vec<SessionEvent>>>);

impl SessionObserver for Events {
    fn event(&mut self, event: SessionEvent) {
        self.0.lock().unwrap().push(event);
    }
}

impl Events {
    pub fn states(&self) -> Vec<SessionState> {
        self.0.lock().unwrap().iter().filter_map(|event| if let SessionEvent::State(state) = event { Some(state.clone()) } else { None }).collect()
    }

    pub fn all(&self) -> Vec<SessionEvent> {
        self.0.lock().unwrap().clone()
    }

    /// 等到 `done` 成立；超时就把已有的状态打出来再失败。
    pub fn wait(&self, what: &str, timeout: Duration, done: impl Fn(&[SessionEvent]) -> bool) {
        let deadline = Instant::now() + timeout;
        loop {
            if done(&self.0.lock().unwrap()) {
                return;
            }
            assert!(Instant::now() < deadline, "等“{what}”超时。已有状态：{:#?}", self.states());
            std::thread::sleep(Duration::from_millis(5));
        }
    }

    pub fn wait_state(&self, what: &str, timeout: Duration, wanted: impl Fn(&SessionState) -> bool) -> SessionState {
        self.wait(what, timeout, |events| events.iter().any(|event| matches!(event, SessionEvent::State(state) if wanted(state))));
        self.states().into_iter().find(|state| wanted(state)).unwrap()
    }
}

/// 一帧的概要。
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Presented {
    pub sequence: u32,
    pub full: bool,
    pub rects: Vec<Rect>,
    pub packet_len: usize,
}

#[derive(Default)]
pub struct Screen {
    pub width: u16,
    pub height: u16,
    pub pixels: Vec<u32>,
    pub frames: Vec<Presented>,
}

impl Screen {
    pub fn pixel(&self, x: u16, y: u16) -> u32 {
        self.pixels[usize::from(y) * usize::from(self.width) + usize::from(x)] & 0x00ff_ffff
    }

    /// RemoteFX 有损，块的边角上偏差更大（实测到每通道差 16），按每通道容差比较。
    pub fn is(&self, x: u16, y: u16, rgb: u32) -> bool {
        if self.pixels.is_empty() {
            return false;
        }
        let (have, want) = (self.pixel(x, y).to_be_bytes(), rgb.to_be_bytes());
        (1..4).all(|index| have[index].abs_diff(want[index]) <= 24)
    }
}

/// 像界面那样用帧包：只按包里的矩形表和像素更新本地画面，不偷看会话的帧缓冲。
#[derive(Clone, Default)]
pub struct Sink {
    pub screen: Arc<Mutex<Screen>>,
    pub blocked: Arc<AtomicBool>,
}

impl FrameSink for Sink {
    fn ready(&mut self) -> bool {
        !self.blocked.load(Ordering::Relaxed)
    }

    fn present(&mut self, frame: &Frame<'_>) {
        let mut packet = Vec::new();
        encode_frame_packet(frame, &mut packet);
        let mut screen = self.screen.lock().unwrap();
        let word = |offset: usize| u16::from_le_bytes([packet[offset], packet[offset + 1]]);
        let (count, width, height) = (usize::from(word(2)), word(8), word(10));
        if packet[1] & 1 == 1 || (width, height) != (screen.width, screen.height) {
            (screen.width, screen.height) = (width, height);
            screen.pixels = vec![0; usize::from(width) * usize::from(height)];
        }
        let mut offset = 16 + count * 8;
        let mut rects = Vec::new();
        for index in 0..count {
            let table = 16 + index * 8;
            let rect = Rect { x: word(table), y: word(table + 2), width: word(table + 4), height: word(table + 6) };
            for row in 0..usize::from(rect.height) {
                for column in 0..usize::from(rect.width) {
                    let pixel = u32::from_le_bytes(packet[offset..offset + 4].try_into().unwrap());
                    let at = (usize::from(rect.y) + row) * usize::from(width) + usize::from(rect.x) + column;
                    screen.pixels[at] = pixel;
                    offset += 4;
                }
            }
            rects.push(rect);
        }
        assert_eq!(offset, packet.len(), "帧包长度和矩形表对不上");
        screen.frames.push(Presented { sequence: frame.sequence, full: frame.full, rects, packet_len: packet.len() });
    }
}

impl Sink {
    pub fn wait(&self, what: &str, timeout: Duration, done: impl Fn(&Screen) -> bool) {
        let deadline = Instant::now() + timeout;
        loop {
            if done(&self.screen.lock().unwrap()) {
                return;
            }
            if Instant::now() >= deadline {
                let screen = self.screen.lock().unwrap();
                let lit: Vec<(usize, usize, u32)> = screen.pixels.iter().enumerate().filter(|(_, pixel)| **pixel & 0x00ff_ffff != 0).map(|(index, pixel)| (index % usize::from(screen.width.max(1)), index / usize::from(screen.width.max(1)), *pixel)).collect();
                panic!("等“{what}”超时。画面 {}x{}，{} 帧，非黑像素 {} 个，首尾：{:x?} {:x?}", screen.width, screen.height, screen.frames.len(), lit.len(), lit.first(), lit.last());
            }
            std::thread::sleep(Duration::from_millis(5));
        }
    }

    pub fn frames(&self) -> Vec<Presented> {
        self.screen.lock().unwrap().frames.clone()
    }
}

/// `ssh -W` 的替身：`tcp-relay 127.0.0.1 <端口>`。
pub fn relay_to(port: u16) -> farport_rdp_core::TunnelCommand {
    farport_rdp_core::TunnelCommand { program: env!("CARGO_BIN_EXE_tcp-relay").into(), args: vec!["127.0.0.1".into(), port.to_string().into()], label: "test relay".into(), ..Default::default() }
}

/// 绑一个端口再放掉，拿到一个大概率没人监听的端口。
pub fn closed_port() -> u16 {
    std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap().local_addr().unwrap().port()
}
