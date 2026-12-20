//! Farport 内嵌 RDP 的共享核心。
//!
//! Windows 版（`windows/src-tauri`）直接依赖这个包；Mac 版把它编成静态库，经 C ABI
//! （[`cabi`]，头文件 `include/farport_rdp.h`）使用。设计见
//! `docs/research/2026-12-16-内嵌RDP设计.md`。
//!
//! 分层：
//!
//! - [`engine`]：引擎接口，上层只认它；[`ironrdp_engine`] 是 IronRDP 0.18.0 的实现。
//! - [`session`]：一个会话的生命周期——连接、断线重连、画面节拍、分辨率、统计、连接记录。
//! - [`frame`]：帧缓冲、脏矩形合并、画面出口 [`frame::FrameSink`] 与二进制帧包。
//! - [`transport`]：连接路径。经 SSH 通道时用回环桥。
//! - [`preflight`]：连接前的协商探测，不发凭据。
//! - [`cert`]：证书指纹与首次确认后的记录。
//! - [`failure`]：失败归类与默认提示。
//! - [`wire`]：Windows 版界面与核心之间的二进制输入格式。

pub mod cabi;
pub mod cert;
pub mod channels;
#[cfg(windows)]
mod win_clipboard;
pub mod engine;
pub mod failure;
pub mod frame;
pub mod ironrdp_engine;
pub mod preflight;
pub mod session;
#[cfg(feature = "test-target")]
pub mod target;
pub mod transport;
pub mod wire;

pub use cert::{CertificateInfo, KnownCertificate, KnownHosts, Trust};
pub use engine::{Credentials, InputEvent, MouseButton, Pointer, RdpEngine};
pub use failure::{Failure, FailureKind};
pub use frame::{Frame, FrameSink, Framebuffer, Rect};
pub use ironrdp_engine::IronRdpEngine;
pub use session::{LifecycleEntry, Session, SessionConfig, SessionEvent, SessionObserver, SessionState, Snapshot, Status};
pub use transport::{LoopbackBridge, Route, TunnelCommand};
