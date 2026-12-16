//! Farport 内嵌 RDP 的可行性探针。
//!
//! 只回答三个问题，不是产品代码：
//!
//! 1. IronRDP 0.18.0 在本仓库的工具链上能不能编过；
//! 2. 连接状态机能不能脱离套接字单独驱动（`tests/sans_io.rs`）；
//! 3. 一条不是 `TcpStream` 的字节流（子进程管道、内存管道）能不能走完整个连接序列
//!    （`tests/byte_stream.rs`），也就是 `ssh -W` / SSH `direct-tcpip` 通道那条路。

pub mod cabi;
pub mod observe;
pub mod sink;
#[cfg(feature = "test-target")]
pub mod target;
pub mod transport;

use core::net::{Ipv4Addr, SocketAddr};

use ironrdp::connector::{self, ConnectionResult, Credentials};
use ironrdp::pdu::gcc;
use ironrdp::pdu::rdp::capability_sets::MajorPlatformType;
use ironrdp::session::{ActiveStage, ActiveStageBuilder};
use ironrdp_tokio::TokioFramed;
use tokio::io::{AsyncRead, AsyncWrite};

/// 连接序列跑完后，调用方拿到的东西：TLS 之上的成帧流与协商结果。
pub struct Connected<S> {
    pub framed: TokioFramed<ironrdp_tls::TlsStream<S>>,
    pub result: ConnectionResult,
    /// 服务器叶子证书的 DER，供调用方算指纹、做首次确认。
    pub server_certificate_der: Vec<u8>,
}

/// 证书策略。产品里只会用 `Pinned`（首次确认后固定指纹）；`AcceptAny` 仅供探针打日志。
#[derive(Clone)]
pub enum CertificatePolicy {
    /// 系统信任链校验失败时，回调收到叶子证书 DER，返回是否接受。
    Callback(ironrdp_tls::CertificateValidationCallback),
    /// 不校验。只用于抓协商日志。
    AcceptAny,
}

/// 连接失败落在哪个阶段。产品里的人话提示从这里往下细分。
#[derive(Debug)]
pub enum ConnectError {
    /// X.224 协商阶段：服务器不接受客户端提出的安全协议，或对端根本不是 RDP。
    Negotiation(connector::ConnectorError),
    /// TLS 握手或证书被拒。
    Tls(std::io::Error),
    /// TLS 之后：CredSSP/NLA、许可、能力交换等。
    Finalize(connector::ConnectorError),
}

impl core::fmt::Display for ConnectError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            Self::Negotiation(e) => write!(f, "negotiation: {e}"),
            Self::Tls(e) => write!(f, "tls: {e}"),
            Self::Finalize(e) => write!(f, "finalize: {e}"),
        }
    }
}

impl core::error::Error for ConnectError {}

/// 探针用的连接参数：NLA 开，RemoteFX/位图走默认，其余取 IronRDP 自己测试里的常用值。
pub fn connector_config(
    username: &str,
    password: &str,
    domain: Option<&str>,
    width: u16,
    height: u16,
) -> connector::Config {
    #[expect(deprecated, reason = "0.13 起改用 audio_playback_mode，但字段还在，必须给值")]
    connector::Config {
        desktop_size: connector::DesktopSize { width, height },
        monitor_layout: None,
        desktop_scale_factor: 0,
        desktop_physical_size: None,
        desktop_orientation: None,
        device_scale_factor: None,
        monitor_extended_layout: None,
        relative_mouse_input: false,
        enable_tls: true,
        enable_credssp: true,
        enable_standard_rdp_security: false,
        credentials: Credentials::UsernamePassword {
            username: username.to_owned(),
            password: password.to_owned(),
        },
        domain: domain.map(str::to_owned),
        client_build: 0,
        client_name: "farport-probe".to_owned(),
        keyboard_type: gcc::KeyboardType::IBM_ENHANCED,
        keyboard_subtype: 0,
        keyboard_functional_keys_count: 12,
        keyboard_layout: 0,
        connection_type: gcc::ConnectionType::Lan,
        ime_file_name: String::new(),
        bitmap: None,
        dig_product_id: String::new(),
        client_dir: "C:\\Windows\\System32\\mstscax.dll".to_owned(),
        alternate_shell: String::new(),
        work_dir: String::new(),
        remote_application_mode: false,
        rail_support_level: ironrdp::pdu::rdp::capability_sets::RailSupportLevel::SUPPORTED,
        platform: if cfg!(windows) {
            MajorPlatformType::WINDOWS
        } else if cfg!(target_os = "macos") {
            MajorPlatformType::MACINTOSH
        } else {
            MajorPlatformType::UNIX
        },
        hardware_id: None,
        request_data: None,
        autologon: false,
        enable_audio_playback: false,
        enable_audio_capture: false,
        audio_playback_mode: None,
        performance_flags: Default::default(),
        license_cache: None,
        timezone_info: Default::default(),
        compression_type: None,
        enable_server_pointer: true,
        pointer_software_rendering: true,
        multitransport_flags: None,
        support_dyn_vc_gfx_protocol: false,
        rdp_version: gcc::RdpVersion::V5_PLUS,
    }
}

/// 在任意字节流上跑完 RDP 连接序列：X.224 协商 → TLS → CredSSP → 能力交换。
///
/// `stream` 只要求 `AsyncRead + AsyncWrite`，不要求是套接字。`server_name` 是 TLS 与 CredSSP
/// 用的目标主机名，和流实际连到哪里无关——经 SSH 通道时流的对端是跳板，这里仍填目标机。
pub async fn connect_over_stream<S>(
    stream: S,
    config: connector::Config,
    server_name: &str,
    certificate_policy: CertificatePolicy,
) -> Result<Connected<S>, ConnectError>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + Sync + 'static,
{
    // 连接器要一个“客户端地址”写进 Client Info PDU。管道没有地址，填未指定地址即可，
    // 服务器只把它当展示信息。
    let client_addr = SocketAddr::from((Ipv4Addr::UNSPECIFIED, 0));
    let mut connector = connector::ClientConnector::new(config, client_addr);

    let mut framed = TokioFramed::new(stream);
    let should_upgrade = ironrdp_tokio::connect_begin(&mut framed, &mut connector)
        .await
        .map_err(ConnectError::Negotiation)?;

    let (initial_stream, leftover) = framed.into_inner();
    debug_assert!(leftover.is_empty(), "X.224 协商后不应有多读的字节");

    let (tls_stream, certificate) = match certificate_policy {
        CertificatePolicy::Callback(callback) => {
            ironrdp_tls::upgrade_with_certificate_validation_callback_for_endpoint(
                initial_stream,
                server_name,
                server_name,
                callback,
            )
            .await
        }
        CertificatePolicy::AcceptAny => {
            ironrdp_tls::upgrade_with_certificate_validation(
                initial_stream,
                server_name,
                ironrdp_tls::CertificateValidation::DangerouslyAcceptInvalidCertificate,
            )
            .await
        }
    }
    .map_err(ConnectError::Tls)?;

    let server_certificate_der = {
        use x509_cert::der::Encode as _;
        certificate
            .to_der()
            .map_err(|e| ConnectError::Tls(std::io::Error::other(e)))?
    };
    let server_public_key = ironrdp_tls::extract_tls_server_public_key(&certificate)
        .ok_or_else(|| ConnectError::Tls(std::io::Error::other("证书里没有公钥")))?
        .to_owned();

    let upgraded = ironrdp_tokio::mark_as_upgraded(should_upgrade, &mut connector);
    let mut framed = TokioFramed::new(tls_stream);
    let result = ironrdp_tokio::connect_finalize(
        upgraded,
        connector,
        &mut framed,
        &mut ironrdp_tokio::reqwest::ReqwestNetworkClient::new(),
        server_name.into(),
        server_public_key,
        None,
    )
    .await
    .and_then(connector::ConnectionOutcome::into_connected)
    .map_err(ConnectError::Finalize)?;

    Ok(Connected {
        framed,
        result,
        server_certificate_der,
    })
}

/// 用协商结果建会话阶段的状态机。
pub fn active_stage(result: ConnectionResult) -> ActiveStage {
    ActiveStageBuilder {
        static_channels: result.static_channels,
        user_channel_id: result.user_channel_id,
        io_channel_id: result.io_channel_id,
        message_channel_id: result.message_channel_id,
        share_id: result.share_id,
        compression_type: result.compression_type,
        enable_server_pointer: result.enable_server_pointer,
        pointer_software_rendering: result.pointer_software_rendering,
    }
    .build()
}

/// 证书指纹：SHA-256，小写十六进制。两端 UI 与 hosts.json 都用这个形式。
pub fn sha256_fingerprint(der: &[u8]) -> String {
    use sha2::Digest as _;
    sha2::Sha256::digest(der).iter().map(|b| format!("{b:02x}")).collect()
}

/// 传统位图通道（非 EGFX）上通告哪些编码：只留 RemoteFX，把 QOI/QOIZ 明确关掉。
///
/// 不关会踩一个 Cargo 特性合并的坑：`ironrdp-pdu` 的 `qoi` 特性只要被依赖图里任何一个包打开
/// （`ironrdp-server` 默认就开），客户端就会通告 QOI；而 `ironrdp-session` 的解码要它自己的 `qoi`
/// 特性，没开就只打一条 “Unsupported codec ID” 警告，画面全黑。`qoi:off` 这个写法在特性没开时
/// 又会被当成未知编码报错，所以先探一下。
pub fn bitmap_codecs() -> Vec<String> {
    use ironrdp::pdu::rdp::capability_sets::client_codecs_capabilities;

    let mut codecs = vec!["remotefx:on".to_owned()];
    for off in ["qoi:off", "qoiz:off"] {
        if client_codecs_capabilities(&[off]).is_ok() {
            codecs.push(off.to_owned());
        }
    }
    codecs
}
