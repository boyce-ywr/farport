//! 连接前的探测：只做 X.224 协商这一步，不发任何凭据。
//!
//! 高层客户端连上以后不告诉壳“服务器选了哪种安全协议”，而“对端没开 NLA”必须在把密码交出去之前
//! 问用户。所以正式连接之前先单独连一次，发一个协商请求、读一个应答就断开。顺带得到三样东西：
//! 对端是不是 RDP、协商失败码（要求 NLA、只支持旧式安全）、一次往返的耗时。
//!
//! 报文格式见 [MS-RDPBCGR] 2.2.1.1（X.224 Connection Request）与 2.2.1.2（Connection Confirm）。

use std::time::{Duration, Instant};

use tokio::io::{AsyncRead, AsyncReadExt as _, AsyncWrite, AsyncWriteExt as _};

use crate::failure::{Failure, FailureKind, kind_for_negotiation_failure};

/// 安全协议位（`requestedProtocols` / `selectedProtocol`）。
pub const PROTOCOL_SSL: u32 = 0x1;
pub const PROTOCOL_HYBRID: u32 = 0x2;
pub const PROTOCOL_HYBRID_EX: u32 = 0x8;

/// 探测结果。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Negotiated {
    /// 服务器选的安全协议。0 是旧式 RDP 安全。
    pub selected: u32,
    /// 从发出请求到收到应答的时间。
    pub round_trip: Duration,
}

impl Negotiated {
    /// 服务器选了 CredSSP，也就是会做 NLA。
    pub fn nla(&self) -> bool {
        self.selected & (PROTOCOL_HYBRID | PROTOCOL_HYBRID_EX) != 0
    }
}

/// 协商请求：TPKT 头、X.224 CR、RDP_NEG_REQ。
fn request(protocols: u32) -> [u8; 19] {
    let mut packet = [0u8; 19];
    // TPKT：版本 3，总长 19。
    packet[..4].copy_from_slice(&[0x03, 0x00, 0x00, 19]);
    // X.224 Connection Request：长度指示 14、类型 0xE0、目的引用 0、源引用 0、类别 0。
    packet[4..11].copy_from_slice(&[14, 0xE0, 0, 0, 0, 0, 0]);
    // RDP_NEG_REQ：类型 1、标志 0、长度 8、请求的协议。
    packet[11..15].copy_from_slice(&[0x01, 0x00, 0x08, 0x00]);
    packet[15..19].copy_from_slice(&protocols.to_le_bytes());
    packet
}

/// 在一条已经连到目标端口的流上做一次协商。`nla` 为假时只提出 TLS。
pub async fn negotiate<S>(stream: &mut S, nla: bool) -> Result<Negotiated, Failure>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let protocols = if nla { PROTOCOL_SSL | PROTOCOL_HYBRID | PROTOCOL_HYBRID_EX } else { PROTOCOL_SSL };
    let lost = |error: std::io::Error| Failure::new(FailureKind::Unreachable, format!("negotiation: {error}"));
    let started = Instant::now();
    stream.write_all(&request(protocols)).await.map_err(lost)?;
    stream.flush().await.map_err(lost)?;

    let mut header = [0u8; 4];
    stream.read_exact(&mut header).await.map_err(lost)?;
    let length = usize::from(u16::from_be_bytes([header[2], header[3]]));
    // 不是 TPKT，或长度离谱：对端说的不是 RDP（比如端口上是 SSH，回的是 "SSH-"）。
    if header[0] != 0x03 || !(11..=512).contains(&length) {
        return Err(Failure::new(FailureKind::NotRdp, format!("unexpected reply {header:02x?}")));
    }
    let mut body = vec![0u8; length - 4];
    stream.read_exact(&mut body).await.map_err(lost)?;
    let round_trip = started.elapsed();
    // X.224 Connection Confirm 的类型码是 0xD0。
    if body[1] & 0xF0 != 0xD0 {
        return Err(Failure::new(FailureKind::NotRdp, format!("unexpected X.224 TPDU {:#04x}", body[1])));
    }
    // 固定部分 7 字节，后面是协商应答；没有应答说明服务器只会旧式安全。
    let Some(response) = body.get(7..15) else {
        return Ok(Negotiated { selected: 0, round_trip });
    };
    let value = u32::from_le_bytes([response[4], response[5], response[6], response[7]]);
    match response[0] {
        0x02 => Ok(Negotiated { selected: value, round_trip }),
        0x03 => Err(Failure::new(kind_for_negotiation_failure(value), format!("negotiation failure code {value}")).with_code(value)),
        other => Err(Failure::new(FailureKind::NotRdp, format!("unexpected negotiation message {other:#04x}"))),
    }
}

/// 连到 `endpoint`（`主机:端口`）做一次协商。整个过程限时 `timeout`。
pub async fn probe(endpoint: &str, nla: bool, timeout: Duration) -> Result<Negotiated, Failure> {
    let attempt = async {
        let mut stream = tokio::net::TcpStream::connect(endpoint).await.map_err(|error| Failure::new(FailureKind::Unreachable, format!("TCP connect: {error}")))?;
        let _ = stream.set_nodelay(true);
        negotiate(&mut stream, nla).await
    };
    match tokio::time::timeout(timeout, attempt).await {
        Ok(result) => result,
        Err(_) => Err(Failure::new(FailureKind::Unreachable, format!("no response within {} s", timeout.as_secs()))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn against(reply: &'static [u8], nla: bool) -> (Result<Negotiated, Failure>, Vec<u8>) {
        let (mut client, mut server) = tokio::io::duplex(1024);
        let peer = tokio::spawn(async move {
            let mut received = [0u8; 19];
            server.read_exact(&mut received).await.unwrap();
            server.write_all(reply).await.unwrap();
            drop(server);
            received.to_vec()
        });
        let result = negotiate(&mut client, nla).await;
        (result, peer.await.unwrap())
    }

    #[tokio::test]
    async fn the_request_asks_for_nla_and_tls_and_carries_no_credentials() {
        let confirm: &[u8] = &[0x03, 0, 0, 19, 14, 0xD0, 0, 0, 0x12, 0x34, 0, 0x02, 0x1F, 0x08, 0, 0x08, 0, 0, 0];
        let (result, sent) = against(confirm, true).await;
        assert_eq!(sent, vec![0x03, 0, 0, 19, 14, 0xE0, 0, 0, 0, 0, 0, 0x01, 0, 0x08, 0, 0x0B, 0, 0, 0]);
        let negotiated = result.unwrap();
        assert_eq!(negotiated.selected, PROTOCOL_HYBRID_EX);
        assert!(negotiated.nla());
    }

    #[tokio::test]
    async fn a_server_that_selects_plain_tls_is_reported_as_no_nla() {
        let confirm: &[u8] = &[0x03, 0, 0, 19, 14, 0xD0, 0, 0, 0x12, 0x34, 0, 0x02, 0x00, 0x08, 0, 0x01, 0, 0, 0];
        let negotiated = against(confirm, true).await.0.unwrap();
        assert_eq!(negotiated.selected, PROTOCOL_SSL);
        assert!(!negotiated.nla());
    }

    #[tokio::test]
    async fn with_nla_off_only_tls_is_requested() {
        let confirm: &[u8] = &[0x03, 0, 0, 19, 14, 0xD0, 0, 0, 0x12, 0x34, 0, 0x02, 0x00, 0x08, 0, 0x01, 0, 0, 0];
        let (_, sent) = against(confirm, false).await;
        assert_eq!(&sent[15..], &[0x01, 0, 0, 0]);
    }

    #[tokio::test]
    async fn negotiation_failure_codes_become_the_matching_kinds() {
        // 失败码 5：服务器要求 NLA。
        let required: &[u8] = &[0x03, 0, 0, 19, 14, 0xD0, 0, 0, 0x12, 0x34, 0, 0x03, 0x00, 0x08, 0, 0x05, 0, 0, 0];
        let failure = against(required, false).await.0.unwrap_err();
        assert_eq!((failure.kind, failure.code), (FailureKind::NlaRequired, Some(5)));
        // 失败码 2：服务器只支持旧式安全。
        let legacy: &[u8] = &[0x03, 0, 0, 19, 14, 0xD0, 0, 0, 0x12, 0x34, 0, 0x03, 0x00, 0x08, 0, 0x02, 0, 0, 0];
        assert_eq!(against(legacy, true).await.0.unwrap_err().kind, FailureKind::LegacySecurity);
    }

    #[tokio::test]
    async fn a_confirm_without_a_negotiation_response_means_legacy_security() {
        let confirm: &[u8] = &[0x03, 0, 0, 11, 6, 0xD0, 0, 0, 0x12, 0x34, 0];
        let negotiated = against(confirm, true).await.0.unwrap();
        assert_eq!(negotiated.selected, 0);
        assert!(!negotiated.nla());
    }

    #[tokio::test]
    async fn an_ssh_banner_is_not_rdp() {
        let failure = against(b"SSH-2.0-OpenSSH_9.6\r\n", true).await.0.unwrap_err();
        assert_eq!(failure.kind, FailureKind::NotRdp);
    }

    #[tokio::test]
    async fn a_peer_that_closes_without_answering_is_unreachable() {
        let failure = against(b"", true).await.0.unwrap_err();
        assert_eq!(failure.kind, FailureKind::Unreachable);
    }

    #[tokio::test]
    async fn a_closed_port_is_unreachable() {
        let port = {
            let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
            listener.local_addr().unwrap().port()
        };
        let failure = probe(&format!("127.0.0.1:{port}"), true, Duration::from_secs(5)).await.unwrap_err();
        assert_eq!(failure.kind, FailureKind::Unreachable);
        assert!(failure.detail.starts_with("TCP connect"), "{}", failure.detail);
    }

    #[tokio::test]
    async fn a_silent_peer_times_out() {
        let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let hold = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            tokio::time::sleep(Duration::from_secs(5)).await;
            drop(stream);
        });
        let started = Instant::now();
        let failure = probe(&format!("127.0.0.1:{port}"), true, Duration::from_millis(300)).await.unwrap_err();
        assert_eq!(failure.kind, FailureKind::Unreachable);
        assert!(started.elapsed() < Duration::from_secs(3));
        hold.abort();
    }
}
