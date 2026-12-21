//! [`RdpEngine`] 的 IronRDP 0.18.0 实现。
//!
//! 用的是上游的高层客户端 `ironrdp_client::RdpClient`：EGFX、H.264、动态分辨率这些通道的接线都在
//! 它里面，自己重接一遍代价很大。它只认地址、不收现成的字节流，所以经 SSH 通道时由
//! [`crate::transport::LoopbackBridge`] 在回环地址上开一个端口交给它。
//!
//! 每次连接起一个线程，跑自己的单线程运行时：高层客户端的 future 不是 `Send`。

use std::sync::{Arc, Mutex};
use std::time::Duration;

use ironrdp::client::config::{ConfigBuilder, Destination};
use ironrdp::client::output_channel::output_channel;
use ironrdp::client::rdp::{RdpClient, RdpInputEvent, RdpInputSender, RdpOutputEvent};
use ironrdp::connector::{ConnectorError, ConnectorErrorKind};
use ironrdp::input::{Database, MousePosition, Operation, Scancode, WheelRotations};
use ironrdp::pdu::geometry::Rectangle as _;
use ironrdp::pdu::input::fast_path::{FastPathInputEvent, KeyboardFlags};
use ironrdp::pdu::rdp::capability_sets::MajorPlatformType;
use ironrdp::pdu::rdp::session_info::LogonErrorNotificationType;
use ironrdp::session::{GracefulDisconnectReason, SessionError};
use tokio::sync::mpsc;

use crate::engine::{EngineConnection, EngineEvent, EngineInput, EngineRequest, InputEvent, MouseButton, Pointer, RdpEngine};
use crate::failure::{Failure, FailureKind, kind_for_negotiation_failure, kind_for_ntstatus};
use crate::frame::Rect;

/// IronRDP 引擎。没有状态，可以一直复用。
#[derive(Clone, Copy, Debug, Default)]
pub struct IronRdpEngine;

/// TCP 连接单次尝试的时限。总时限由 [`EngineRequest::connect_timeout`] 管。
const TCP_ATTEMPT_TIMEOUT: Duration = Duration::from_secs(8);

/// 给 rustls 定下进程级的加密实现。IronRDP 的 TLS 用 rustls 的默认实现；依赖图里同时开了 aws-lc-rs 和 ring 时
/// （Windows 版里 Tauri 的更新插件带进来 ring）rustls 选不出来，第一次握手就 panic。已经有人装过就沿用。
fn ensure_crypto_provider() {
    if rustls::crypto::CryptoProvider::get_default().is_none() {
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
    }
}

impl RdpEngine for IronRdpEngine {
    fn connect(&self, request: EngineRequest) -> EngineConnection {
        ensure_crypto_provider();
        let (events_tx, events_rx) = mpsc::channel(256);
        let config = match build_config(&request) {
            Ok(config) => config,
            Err(detail) => {
                let _ = events_tx.try_send(EngineEvent::Ended(Some(Failure::new(FailureKind::Protocol, detail))));
                return EngineConnection { events: events_rx, input: Arc::new(ClosedInput) };
            }
        };

        let (output_tx, output_rx) = output_channel(64);
        let client = RdpClient::new(config, output_tx).with_desktop_updates();
        let sender = client.input_sender();
        #[cfg(windows)]
        let (client, clipboard) = match crate::win_clipboard::attach(client, request.channels.clipboard) {
            Ok(pair) => pair,
            Err(detail) => {
                let _ = events_tx.try_send(EngineEvent::Ended(Some(Failure::new(FailureKind::Protocol, detail))));
                return EngineConnection { events: events_rx, input: Arc::new(ClosedInput) };
            }
        };
        let input = Arc::new(Input { sender: sender.clone(), keys: Mutex::new(Database::new()) });

        let timeout = request.connect_timeout;
        let failed_to_start = events_tx.clone();
        let spawned = std::thread::Builder::new().name("farport-rdp-engine".to_owned()).spawn(move || {
            #[cfg(windows)]
            let _clipboard = clipboard;
            let Ok(runtime) = tokio::runtime::Builder::new_current_thread().enable_all().build() else {
                let _ = events_tx.try_send(EngineEvent::Ended(Some(Failure::new(FailureKind::Protocol, "tokio runtime"))));
                return;
            };
            runtime.block_on(async {
                tokio::join!(client.run(), pump(output_rx, events_tx, sender, timeout));
            });
        });
        if let Err(error) = spawned {
            let _ = failed_to_start.try_send(EngineEvent::Ended(Some(Failure::new(FailureKind::Protocol, format!("spawn engine thread: {error}")))));
        }
        EngineConnection { events: events_rx, input }
    }
}

fn build_config(request: &EngineRequest) -> Result<ironrdp::client::config::Config, String> {
    let destination = Destination::new(request.endpoint.clone()).map_err(|error| format!("destination: {error:#}"))?;
    let certificate = Arc::clone(&request.certificate);
    let mut builder = ConfigBuilder::new()
        .with_destination(destination)
        .with_username(request.credentials.username.as_str())
        .with_password(request.credentials.password.as_str())
        .with_desktop_width(request.width)
        .with_desktop_height(request.height)
        .with_desktop_scale_factor(request.scale_percent.clamp(100, 500))
        .with_credssp(request.nla)
        .with_codecs(bitmap_codecs())
        // 没有 H.264 解码器的平台（Mac）也要图形管线：服务器默认发的 RemoteFX Progressive 走它。
        .with_graphics_pipeline(true)
        // 请服务器测往返时间与带宽，状态栏用。
        .with_connection_type(ironrdp::pdu::gcc::ConnectionType::Autodetect)
        .with_tcp_connect_attempt_timeout(TCP_ATTEMPT_TIMEOUT.min(request.connect_timeout))
        .with_client_build(0)
        .with_client_dir("C:\\Windows\\System32\\mstscax.dll")
        .with_client_name("Farport")
        .with_platform(if cfg!(windows) {
            MajorPlatformType::WINDOWS
        } else if cfg!(target_os = "macos") {
            MajorPlatformType::MACINTOSH
        } else {
            MajorPlatformType::UNIX
        })
        .with_certificate_validation_callback(Arc::new(move |der: &[u8], _endpoint: &str, _reason: &str| certificate(der)));
    #[cfg(windows)]
    {
        use crate::channels::Audio;
        use ironrdp::client::config::ClipboardType;
        use ironrdp_cfg::AudioMode;
        builder = builder
            .with_clipboard(if request.channels.clipboard.is_some() { ClipboardType::Enable } else { ClipboardType::Disable })
            .with_audio_capture(false)
            .with_audio_mode(match request.channels.audio {
                Audio::Local => AudioMode::RedirectToClient,
                Audio::Remote => AudioMode::PlayOnServer,
                Audio::Off => AudioMode::Disabled,
            })
            .with_audio_latency(request.channels.latency())
            .with_rdpdr(request.channels.audio == Audio::Local)
            .with_ports(false)
            .with_printers(false);
    }
    if let Some(domain) = request.credentials.domain.as_deref().filter(|domain| !domain.is_empty()) {
        builder = builder.with_domain(domain);
    }
    builder.build().map_err(|error| format!("config: {error:#}"))
}

/// 传统位图通道（非 EGFX）上通告哪些编码：只留 RemoteFX，把 QOI/QOIZ 明确关掉。
///
/// 不关会踩一个 Cargo 特性合并的坑：`ironrdp-pdu` 的 `qoi` 特性只要被依赖图里任何一个包打开，
/// 客户端就会通告 QOI；而 `ironrdp-session` 的解码要它自己的 `qoi` 特性，没开就只打一条警告，
/// 画面全黑。`qoi:off` 这个写法在特性没开时又会被当成未知编码报错，所以先探一下。
fn bitmap_codecs() -> Vec<String> {
    use ironrdp::pdu::rdp::capability_sets::client_codecs_capabilities;

    let mut codecs = vec!["remotefx:on".to_owned()];
    for off in ["qoi:off", "qoiz:off"] {
        if client_codecs_capabilities(&[off]).is_ok() {
            codecs.push(off.to_owned());
        }
    }
    codecs
}

/// 把高层客户端的事件翻译成引擎事件，直到这次连接结束。
async fn pump(mut output: ironrdp::client::output_channel::OutputEventReceiver, events: mpsc::Sender<EngineEvent>, sender: RdpInputSender, connect_timeout: Duration) {
    let deadline = tokio::time::sleep(connect_timeout);
    tokio::pin!(deadline);
    let mut connected = false;
    let mut authentication = (true, false);
    let mut ended = false;
    loop {
        let event = tokio::select! {
            () = &mut deadline, if !connected && !ended => {
                // 握手阶段对端不应答：高层客户端自己不会放弃。
                sender.request_close();
                ended = true;
                let detail = format!("no response within {} s", connect_timeout.as_secs());
                let _ = events.send(EngineEvent::Ended(Some(Failure::new(FailureKind::Unreachable, detail)))).await;
                continue;
            }
            event = output.recv() => match event {
                Some(event) => event,
                None => break,
            },
        };
        let translated = match event {
            RdpOutputEvent::Authentication { certificate, kerberos } => {
                authentication = (certificate, kerberos);
                continue;
            }
            RdpOutputEvent::Connected => {
                connected = true;
                // `certificate` 只说明走了 TLS；有没有做 NLA 看请求里开没开——服务器不选 CredSSP 时
                // 高层客户端在开着 NLA 的配置下会直接失败，走不到这里。
                EngineEvent::Connected { nla: authentication.0, kerberos: authentication.1 }
            }
            RdpOutputEvent::DesktopSize(size) => EngineEvent::DesktopSize { width: size.width, height: size.height },
            RdpOutputEvent::DesktopUpdate(update) => {
                let (pixels, width, height, region) = update.into_parts();
                let rect = Rect { x: region.left, y: region.top, width: region.width(), height: region.height() };
                EngineEvent::Region { framebuffer_width: width.get(), framebuffer_height: height.get(), rect, pixels }
            }
            RdpOutputEvent::PointerDefault => EngineEvent::Pointer(Pointer::Default),
            RdpOutputEvent::PointerHidden => EngineEvent::Pointer(Pointer::Hidden),
            RdpOutputEvent::PointerBitmap(pointer) => EngineEvent::Pointer(Pointer::Bitmap {
                width: pointer.width,
                height: pointer.height,
                hotspot_x: pointer.hotspot_x,
                hotspot_y: pointer.hotspot_y,
                rgba: pointer.bitmap_data.clone(),
            }),
            RdpOutputEvent::LoginComplete => EngineEvent::LoginComplete,
            RdpOutputEvent::NetworkCharacteristics { bandwidth_kbps, average_rtt_ms, .. } => EngineEvent::Network { rtt_ms: average_rtt_ms, bandwidth_kbps },
            RdpOutputEvent::DisplayResizeFallback(reason) => {
                tracing::warn!(?reason, "display resize fell back to reconnect");
                EngineEvent::ResizeFallback
            }
            RdpOutputEvent::LogonError(info) => match info.error_type {
                // 接回已有会话时服务器会发这一条，只是告知。
                LogonErrorNotificationType::SessionContinue => continue,
                other => EngineEvent::Notice(format!("logon notification {:#010x}", other.as_u32())),
            },
            RdpOutputEvent::ConnectionFailure(error) => {
                if ended {
                    continue;
                }
                ended = true;
                EngineEvent::Ended(Some(classify_connect_error(&error)))
            }
            RdpOutputEvent::Terminated(result) => {
                if ended {
                    continue;
                }
                ended = true;
                EngineEvent::Ended(match result {
                    Ok(GracefulDisconnectReason::UserInitiated) => None,
                    Ok(reason) => Some(classify_disconnect(&reason)),
                    Err(error) => Some(classify_session_error(&error)),
                })
            }
            _ => continue,
        };
        if events.send(translated).await.is_err() {
            // 会话那头不要了：让引擎停下。
            sender.request_close();
            break;
        }
    }
    if !ended {
        let _ = events.send(EngineEvent::Ended(Some(Failure::new(FailureKind::NetworkLost, "engine stopped without a result")))).await;
    }
}

/// 把错误连同它的来源链写成一行，给“详情”用。
fn chain(error: &dyn core::error::Error) -> String {
    let mut text = error.to_string();
    let mut source = error.source();
    while let Some(inner) = source {
        let inner_text = inner.to_string();
        if !text.contains(&inner_text) {
            text.push_str(": ");
            text.push_str(&inner_text);
        }
        source = inner.source();
    }
    text
}

/// 连接阶段的失败。证书被本端拒绝、SSH 通道断开这两种由会话再细分（引擎看不到原因）。
fn classify_connect_error(error: &ConnectorError) -> Failure {
    let detail = chain(error);
    match error.kind() {
        ConnectorErrorKind::Negotiation(failure) => {
            let code = u32::from(failure.code());
            Failure::new(kind_for_negotiation_failure(code), detail).with_code(code)
        }
        ConnectorErrorKind::Credssp(credssp) => match credssp.nstatus {
            Some(status) => Failure::new(kind_for_ntstatus(status.0), detail).with_code(status.0),
            None => Failure::new(FailureKind::Nla, detail),
        },
        // 提前授权结果（HYBRID_EX）里的拒绝：凭据对，但这个账户不许远程登录。
        ConnectorErrorKind::AccessDenied => Failure::new(FailureKind::NoRemoteLogonRight, detail),
        _ => {
            let lowered = detail.to_lowercase();
            // 高层客户端把出错的步骤写在错误的上下文里，显示成 `[TCP connect] …` 这样的前缀。
            let kind = if lowered.starts_with("[tcp connect]") {
                FailureKind::Unreachable
            } else if lowered.starts_with("[tls upgrade]") {
                FailureKind::Protocol
            } else if matches!(error.kind(), ConnectorErrorKind::Decode(_)) || lowered.contains("invalid") && lowered.contains("tpkt") {
                FailureKind::NotRdp
            } else if is_io_loss(&lowered) {
                // 握手到一半对端关了连接：多半不是 RDP 服务，或者被防火墙掐了。
                FailureKind::Unreachable
            } else {
                FailureKind::Protocol
            };
            Failure::new(kind, detail)
        }
    }
}

fn is_io_loss(lowered: &str) -> bool {
    ["eof", "not enough bytes", "connection reset", "broken pipe", "connection aborted", "timed out", "not connected", "forcibly closed", "os error", "closed"].iter().any(|needle| lowered.contains(needle))
}

/// 会话阶段出错。读写失败算断线，其余算协议错误。
fn classify_session_error(error: &SessionError) -> Failure {
    let detail = chain(error);
    let kind = if is_io_loss(&detail.to_lowercase()) || detail.contains("read frame") { FailureKind::NetworkLost } else { FailureKind::Protocol };
    Failure::new(kind, detail)
}

/// 服务器主动断开。0.18.0 只把断开原因交出来成一段英文描述（`ErrorInfo::description`），
/// 错误码拿不到，所以按描述里的固定措辞来分。版本是锁死的，措辞不会自己变；升级引擎时要对一遍。
fn classify_disconnect(reason: &GracefulDisconnectReason) -> Failure {
    let detail = reason.description();
    let kind = [
        ("Another user connected to the server", FailureKind::ReplacedByOtherConnection),
        ("idle session limit", FailureKind::SessionTimeout),
        ("active session limit", FailureKind::SessionTimeout),
        ("initiated by the user logging off", FailureKind::LoggedOff),
        ("administrative tool on the server running in the user's session", FailureKind::LoggedOff),
        ("initiated by an administrative tool", FailureKind::DisconnectedByAdministrator),
        ("forced logoff initiated by an administrative tool", FailureKind::DisconnectedByAdministrator),
        ("insufficient access privileges", FailureKind::NoRemoteLogonRight),
    ]
    .iter()
    .find(|(needle, _)| detail.contains(needle))
    .map(|(_, kind)| *kind)
    .unwrap_or(FailureKind::ServerDenied);
    Failure::new(kind, detail)
}

struct Input {
    sender: RdpInputSender,
    /// 记着哪些键和鼠标键按着，重复的按下/松开不会发两遍，`ReleaseAll` 知道该松哪些。
    keys: Mutex<Database>,
}

impl EngineInput for Input {
    fn send(&self, event: InputEvent) -> bool {
        let mut keys = self.keys.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let events = match event {
            InputEvent::Key { code, extended, pressed } => {
                let scancode = Scancode::from_u8(extended, code);
                if pressed && keys.is_key_pressed(scancode) {
                    // 按住不放的自动重复：只再发一次按下。状态库遇到重复按下会先补一个松开，
                    // 那样按住 Alt 会在远端变成一连串“点按 Alt”。
                    let flags = if extended { KeyboardFlags::EXTENDED } else { KeyboardFlags::empty() };
                    [FastPathInputEvent::KeyboardEvent(flags, code)].into_iter().collect()
                } else {
                    keys.apply([if pressed { Operation::KeyPressed(scancode) } else { Operation::KeyReleased(scancode) }])
                }
            }
            InputEvent::Unicode { character, pressed } => keys.apply([if pressed { Operation::UnicodeKeyPressed(character) } else { Operation::UnicodeKeyReleased(character) }]),
            InputEvent::MouseMove { x, y } => keys.apply([Operation::MouseMove(MousePosition { x, y })]),
            InputEvent::MouseButton { button, pressed } => {
                let button = match button {
                    MouseButton::Left => ironrdp::input::MouseButton::Left,
                    MouseButton::Middle => ironrdp::input::MouseButton::Middle,
                    MouseButton::Right => ironrdp::input::MouseButton::Right,
                    MouseButton::X1 => ironrdp::input::MouseButton::X1,
                    MouseButton::X2 => ironrdp::input::MouseButton::X2,
                };
                keys.apply([if pressed { Operation::MouseButtonPressed(button) } else { Operation::MouseButtonReleased(button) }])
            }
            InputEvent::Wheel { horizontal, delta } => keys.apply([Operation::WheelRotations(WheelRotations { is_vertical: !horizontal, rotation_units: delta })]),
            InputEvent::ReleaseAll => keys.release_all(),
        };
        events.is_empty() || self.sender.try_send(RdpInputEvent::FastPath(events)).is_ok()
    }

    fn resize(&self, width: u16, height: u16, scale_percent: u32) -> bool {
        self.sender.try_send(RdpInputEvent::Resize { width, height, scale_factor: scale_percent.clamp(100, 500), physical_size: None }).is_ok()
    }

    fn close(&self) {
        self.sender.request_close();
    }
}

/// 配置都没建起来时给出去的输入端：什么都送不出去。
struct ClosedInput;

impl EngineInput for ClosedInput {
    fn send(&self, _: InputEvent) -> bool {
        false
    }

    fn resize(&self, _: u16, _: u16, _: u32) -> bool {
        false
    }

    fn close(&self) {}
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn server_disconnect_descriptions_map_to_the_kinds_in_the_design_table() {
        let kind = |text: &str| classify_disconnect(&GracefulDisconnectReason::Other(text.to_owned())).kind;
        assert_eq!(kind("[Protocol independent error] Another user connected to the server, forcing the disconnection of the current connection"), FailureKind::ReplacedByOtherConnection);
        assert_eq!(kind("[Protocol independent error] The idle session limit timer on the server has elapsed"), FailureKind::SessionTimeout);
        assert_eq!(kind("[Protocol independent error] The active session limit timer on the server has elapsed"), FailureKind::SessionTimeout);
        assert_eq!(kind("[Protocol independent error] The disconnection was initiated by an administrative tool on the server in another session"), FailureKind::DisconnectedByAdministrator);
        assert_eq!(kind("[Protocol independent error] The disconnection was due to a forced logoff initiated by an administrative tool on the server in another session"), FailureKind::DisconnectedByAdministrator);
        assert_eq!(kind("[Protocol independent error] The disconnection was initiated by an administrative tool on the server running in the user's session"), FailureKind::LoggedOff);
        assert_eq!(kind("[Protocol independent error] The disconnection was initiated by the user logging off his or her session on the server"), FailureKind::LoggedOff);
        assert_eq!(kind("[Protocol independent error] The user cannot connect to the server due to insufficient access privileges"), FailureKind::NoRemoteLogonRight);
        assert_eq!(classify_disconnect(&GracefulDisconnectReason::ServerInitiated).kind, FailureKind::ServerDenied);
    }

    /// 上面的归类靠的是上游 `ErrorInfo::description` 的措辞。这里直接拿上游的枚举生成描述来核对，
    /// 引擎升级后措辞要是变了，这条会先失败。
    #[test]
    fn the_descriptions_we_match_on_are_the_ones_the_pinned_engine_produces() {
        use ironrdp::pdu::rdp::server_error_info::{ErrorInfo, ProtocolIndependentCode as Code};
        let kind = |code: Code| classify_disconnect(&GracefulDisconnectReason::Other(ErrorInfo::ProtocolIndependentCode(code).description())).kind;
        assert_eq!(kind(Code::DisconnectedByOtherconnection), FailureKind::ReplacedByOtherConnection);
        assert_eq!(kind(Code::IdleTimeout), FailureKind::SessionTimeout);
        assert_eq!(kind(Code::LogonTimeout), FailureKind::SessionTimeout);
        assert_eq!(kind(Code::RpcInitiatedDisconnect), FailureKind::DisconnectedByAdministrator);
        assert_eq!(kind(Code::RpcInitiatedLogoff), FailureKind::DisconnectedByAdministrator);
        assert_eq!(kind(Code::RpcInitiatedDisconnectByuser), FailureKind::LoggedOff);
        assert_eq!(kind(Code::LogoffByUser), FailureKind::LoggedOff);
        assert_eq!(kind(Code::ServerInsufficientPrivileges), FailureKind::NoRemoteLogonRight);
        assert_eq!(kind(Code::ServerDeniedConnection), FailureKind::ServerDenied);
    }

    #[cfg(windows)]
    #[test]
    fn only_local_audio_enables_rdpsnd_and_empty_rdpdr() {
        use crate::channels::{Audio, Channels};
        for audio in [Audio::Local, Audio::Remote, Audio::Off] {
            let request = EngineRequest {
                channels: Channels { audio, latency_ms: Some(160), ..Default::default() },
                endpoint: "127.0.0.1:3389".to_owned(),
                credentials: crate::engine::Credentials { username: "u".to_owned(), password: "p".to_owned(), domain: None },
                width: 1280,
                height: 800,
                scale_percent: 100,
                nla: true,
                connect_timeout: Duration::from_secs(5),
                certificate: Arc::new(|_: &[u8]| true),
            };
            let config = build_config(&request).unwrap();
            let channels = config.channels();
            assert_eq!(channels.sound, audio == Audio::Local, "{audio:?}");
            assert_eq!(channels.rdpdr.enabled, audio == Audio::Local, "{audio:?}");
            assert!(!channels.audio_capture && !channels.rdpdr.ports && !channels.rdpdr.printers);
            assert!(channels.rdpdr.drives.is_empty());
            assert_eq!(channels.audio.latency, Some(Duration::from_millis(160)));
        }
    }

    #[test]
    fn qoi_is_never_advertised_on_the_legacy_bitmap_path() {
        let codecs = bitmap_codecs();
        assert_eq!(codecs[0], "remotefx:on");
        assert!(codecs.iter().all(|codec| !codec.starts_with("qoi") || codec.ends_with(":off")));
    }
}
