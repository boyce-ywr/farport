//! 连接状态机不碰任何 I/O：喂字节、取字节。
//!
//! 这几条测试没有套接字、没有运行时，证明 IronRDP 的连接器可以被任何传输驱动。

use core::net::{Ipv4Addr, SocketAddr};

use ironrdp::connector::{ClientConnector, ConnectorErrorKind, Sequence as _};
use ironrdp::core::{WriteBuf, decode, encode_vec};
use ironrdp::pdu::nego::{ConnectionConfirm, ConnectionRequest, FailureCode, ResponseFlags, SecurityProtocol};
use ironrdp::pdu::x224::X224;
use ironrdp_probe::connector_config;

fn connector(enable_credssp: bool) -> ClientConnector {
    let mut config = connector_config("user", "password", Some("CORP"), 1920, 1080);
    config.enable_credssp = enable_credssp;
    ClientConnector::new(config, SocketAddr::from((Ipv4Addr::UNSPECIFIED, 0)))
}

/// 第一步不需要任何输入，产出 X.224 Connection Request；里面带着客户端愿意用的安全协议。
fn first_request(connector: &mut ClientConnector) -> ConnectionRequest {
    let mut output = WriteBuf::new();
    let written = connector.step_no_input(&mut output).expect("第一步不应失败");
    let size = written.size().expect("第一步必须产出字节");
    let X224(request) = decode::<X224<ConnectionRequest>>(&output[..size]).expect("产出应是合法的 Connection Request");
    request
}

#[test]
fn client_offers_nla_by_default() {
    let request = first_request(&mut connector(true));
    assert!(
        request.protocol.contains(SecurityProtocol::HYBRID),
        "应提出 CredSSP：{:?}",
        request.protocol
    );
    assert!(
        request.protocol.contains(SecurityProtocol::HYBRID_EX),
        "应提出 CredSSP + 提前授权结果"
    );
    assert!(
        request.protocol.contains(SecurityProtocol::SSL),
        "应同时接受纯 TLS，由服务器选"
    );
}

#[test]
fn nla_can_be_turned_off_and_only_tls_is_offered() {
    let request = first_request(&mut connector(false));
    assert_eq!(request.protocol, SecurityProtocol::SSL);
}

#[test]
fn server_choice_moves_the_state_machine_to_the_tls_upgrade() {
    let mut connector = connector(true);
    let _ = first_request(&mut connector);
    assert!(!connector.should_perform_security_upgrade());

    let confirm = encode_vec(&X224(ConnectionConfirm::Response {
        flags: ResponseFlags::empty(),
        protocol: SecurityProtocol::HYBRID,
    }))
    .unwrap();
    let mut output = WriteBuf::new();
    connector
        .step(&confirm, None, &mut output)
        .expect("服务器选了客户端提出过的协议");

    // 到这里状态机停下，等调用方自己做 TLS 升级——用哪条流、哪个 TLS 库都由调用方定。
    assert!(connector.should_perform_security_upgrade());
}

/// 服务器在协商阶段拒绝时带一个失败码。产品要把它们翻成不同的人话，所以先确认能分得开。
#[test]
fn negotiation_failures_keep_their_code() {
    for code in [
        FailureCode::SSL_REQUIRED_BY_SERVER,
        FailureCode::SSL_NOT_ALLOWED_BY_SERVER,
        FailureCode::SSL_CERT_NOT_ON_SERVER,
        FailureCode::HYBRID_REQUIRED_BY_SERVER,
        FailureCode::SSL_WITH_USER_AUTH_REQUIRED_BY_SERVER,
    ] {
        let mut connector = connector(true);
        let _ = first_request(&mut connector);
        let failure = encode_vec(&X224(ConnectionConfirm::Failure { code })).unwrap();
        let mut output = WriteBuf::new();
        let error = connector
            .step(&failure, None, &mut output)
            .expect_err("失败码必须变成错误");
        let ConnectorErrorKind::Negotiation(failure) = error.kind() else {
            panic!("失败码 {code:?} 没有落到 Negotiation 分类：{error}");
        };
        assert_eq!(failure.code(), code);
    }
}

/// 服务器选了客户端没提出的协议（这里：客户端关了 NLA，服务器却选 CredSSP），连接器必须拒绝，
/// 不能悄悄跟着走。
#[test]
fn server_cannot_pick_a_protocol_the_client_did_not_offer() {
    let mut connector = connector(false);
    let _ = first_request(&mut connector);
    let confirm = encode_vec(&X224(ConnectionConfirm::Response {
        flags: ResponseFlags::empty(),
        protocol: SecurityProtocol::HYBRID,
    }))
    .unwrap();
    let mut output = WriteBuf::new();
    assert!(connector.step(&confirm, None, &mut output).is_err());
}
