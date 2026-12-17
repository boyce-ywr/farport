//! 连接失败与断开的归类。
//!
//! 引擎给出的是英文原始错误；界面要的是“发生了什么、能做什么”。这里定下归类（[`FailureKind`]）、
//! 每一类要不要自动重连、默认的中文提示。原始错误留在 [`Failure::detail`] 里，只进“详情”。

use serde::Serialize;

/// 失败的种类。界面按它决定提示和后续动作（重新问密码、问证书、自动重连、停下）。
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum FailureKind {
    /// TCP 连不上，或握手一直没有应答。
    Unreachable,
    /// SSH 通道（回环桥背后的 `ssh -W`）建不起来。
    Tunnel,
    /// 对端端口上跑的不是 RDP。
    NotRdp,
    /// 服务器要求 NLA，本端关了（协商失败码 5）。
    NlaRequired,
    /// 本端要做 NLA，服务器没开：密码会在远端的登录界面里输入。要用户确认后才继续。
    NlaNotEnabled,
    /// 服务器只支持旧式 RDP 安全（协商失败码 2）。
    LegacySecurity,
    /// 服务器没有可用证书（协商失败码 3）。
    ServerCertificateMissing,
    /// 证书过不了系统信任链，也不是已记录的那张：要用户确认。
    CertificateUnknown,
    /// 证书和上次记录的不一样。
    CertificateChanged,
    /// 用户名或密码错（`0xC000006D`；用户不存在也是这个码）。
    Credentials,
    /// 账户被锁定（`0xC0000234`）。
    AccountLocked,
    /// 账户被禁用（`0xC0000072`）。
    AccountDisabled,
    /// 密码过期或必须先改密码（`0xC0000071`、`0xC0000224`）。
    PasswordExpired,
    /// 账户受限：空密码、登录时段、指定工作站（`0xC000006E`、`0xC000006F`、`0xC0000070`）。
    AccountRestricted,
    /// 没有远程登录权限（`0xC000015B`，或登录后被服务器以权限不足断开）。
    NoRemoteLogonRight,
    /// NLA 失败，但不是上面任何一种。
    Nla,
    /// 被别处的登录顶掉。
    ReplacedByOtherConnection,
    /// 空闲或会话时长超限。
    SessionTimeout,
    /// 管理员断开或注销了会话。
    DisconnectedByAdministrator,
    /// 用户在远端注销。
    LoggedOff,
    /// 服务器拒绝连接（许可、资源不足等）。
    ServerDenied,
    /// 连接中断（读写失败、对端关闭）。
    NetworkLost,
    /// 引擎内部或协议错误。
    Protocol,
}

/// 一次失败：种类、可选的状态码、给“详情”看的原始错误。
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Failure {
    pub kind: FailureKind,
    /// NTSTATUS 或协商失败码，有就带上。
    pub code: Option<u32>,
    /// 引擎给出的原始错误（英文）。不含密码。
    pub detail: String,
}

impl Failure {
    pub fn new(kind: FailureKind, detail: impl Into<String>) -> Self {
        Self { kind, code: None, detail: detail.into() }
    }

    pub fn with_code(mut self, code: u32) -> Self {
        self.code = Some(code);
        self
    }

    /// 断线后值不值得自动重连。认证、证书、配置类的失败一律不重试：
    /// 带着同一个密码再试只会把域账户锁掉，证书问题要人来确认。
    pub fn retryable(&self) -> bool {
        matches!(self.kind, FailureKind::NetworkLost | FailureKind::Unreachable | FailureKind::Tunnel)
    }

    /// 失败后要不要丢掉内存里的密码并重新询问。
    pub fn asks_for_credentials(&self) -> bool {
        matches!(
            self.kind,
            FailureKind::Credentials
                | FailureKind::AccountLocked
                | FailureKind::AccountDisabled
                | FailureKind::PasswordExpired
                | FailureKind::AccountRestricted
                | FailureKind::NoRemoteLogonRight
                | FailureKind::Nla
        )
    }

    /// 默认的中文提示：一句话说清发生了什么，再给一个能做的动作。`target` 是“地址:端口”。
    pub fn message(&self, target: &str) -> String {
        self.template().replace("{0}", target)
    }

    /// 提示的模板，`{0}` 处填“地址:端口”。两端的壳以这段中文为词条的键，英文在各自的词条表里。
    pub fn template(&self) -> &'static str {
        match self.kind {
            FailureKind::Unreachable => "连不上 {0}。请确认主机已开机、远程桌面已开启、防火墙放行了这个端口。",
            FailureKind::Tunnel => "经 SSH 通道连不到 {0}。",
            FailureKind::NotRdp => "{0} 上运行的不是远程桌面服务。",
            FailureKind::NlaRequired => "这台主机要求网络级别身份验证，请在主机设置里打开。",
            FailureKind::NlaNotEnabled => "这台主机没有启用网络级别身份验证，密码将在远端登录界面输入。是否继续？",
            FailureKind::LegacySecurity => "这台主机的远程桌面安全设置太旧，Farport 不支持。可以改用系统远程桌面打开。",
            FailureKind::ServerCertificateMissing => "这台主机的远程桌面证书有问题，需要管理员处理。",
            FailureKind::CertificateUnknown => "这台主机的证书需要你确认。",
            FailureKind::CertificateChanged => "这台主机的证书变了。如果你没有重装系统或更换证书，可能有人在冒充它。",
            FailureKind::Credentials => "用户名或密码不正确。域账户请确认域填对了。",
            FailureKind::AccountLocked => "账户已被锁定，请联系管理员或稍后再试。",
            FailureKind::AccountDisabled => "账户已被禁用。",
            FailureKind::PasswordExpired => "密码已过期，需要先在别处修改密码。",
            FailureKind::AccountRestricted => match self.code {
                Some(0xC000_006F) => "这个账户不允许这样登录：当前不在允许登录的时段内。",
                Some(0xC000_0070) => "这个账户不允许这样登录：不允许从这台电脑登录。",
                _ => "这个账户不允许这样登录：账户有限制（例如空密码不能远程登录）。",
            },
            FailureKind::NoRemoteLogonRight => "这个账户没有远程桌面登录权限，需要加入“Remote Desktop Users”组。",
            FailureKind::Nla => "网络级别身份验证没有通过。",
            FailureKind::ReplacedByOtherConnection => "这个账户在别处登录了，当前连接已断开。",
            FailureKind::SessionTimeout => "会话因空闲或时长限制被服务器断开。",
            FailureKind::DisconnectedByAdministrator => "会话被管理员断开。",
            FailureKind::LoggedOff => "已从远端注销。",
            FailureKind::ServerDenied => "服务器拒绝了这次连接。",
            FailureKind::NetworkLost => "连接中断。",
            FailureKind::Protocol => "远程桌面连接出错。",
        }
    }
}

/// CredSSP 阶段服务器给的 NTSTATUS 归到哪一类。没列到的归 [`FailureKind::Nla`]。
pub fn kind_for_ntstatus(status: u32) -> FailureKind {
    match status {
        // STATUS_LOGON_FAILURE、STATUS_WRONG_PASSWORD、STATUS_NO_SUCH_USER
        0xC000_006D | 0xC000_006A | 0xC000_0064 => FailureKind::Credentials,
        // STATUS_ACCOUNT_LOCKED_OUT
        0xC000_0234 => FailureKind::AccountLocked,
        // STATUS_ACCOUNT_DISABLED
        0xC000_0072 => FailureKind::AccountDisabled,
        // STATUS_PASSWORD_EXPIRED、STATUS_PASSWORD_MUST_CHANGE、STATUS_ACCOUNT_EXPIRED
        0xC000_0071 | 0xC000_0224 | 0xC000_0193 => FailureKind::PasswordExpired,
        // STATUS_ACCOUNT_RESTRICTION、STATUS_INVALID_LOGON_HOURS、STATUS_INVALID_WORKSTATION
        0xC000_006E | 0xC000_006F | 0xC000_0070 => FailureKind::AccountRestricted,
        // STATUS_LOGON_TYPE_NOT_GRANTED
        0xC000_015B => FailureKind::NoRemoteLogonRight,
        _ => FailureKind::Nla,
    }
}

/// X.224 协商失败码（[MS-RDPBCGR] 2.2.1.2.2）归到哪一类。
pub fn kind_for_negotiation_failure(code: u32) -> FailureKind {
    match code {
        // SSL_NOT_ALLOWED_BY_SERVER
        2 => FailureKind::LegacySecurity,
        // SSL_CERT_NOT_ON_SERVER
        3 => FailureKind::ServerCertificateMissing,
        // HYBRID_REQUIRED_BY_SERVER；1 = SSL_REQUIRED_BY_SERVER 在本端只提出旧式安全时才会出现，同样提示打开 NLA
        1 | 5 => FailureKind::NlaRequired,
        _ => FailureKind::Protocol,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_network_failures_are_retried() {
        let retried: Vec<FailureKind> = ALL.iter().copied().filter(|kind| Failure::new(*kind, "").retryable()).collect();
        assert_eq!(retried, vec![FailureKind::Unreachable, FailureKind::Tunnel, FailureKind::NetworkLost]);
    }

    #[test]
    fn credential_failures_ask_again_and_never_retry() {
        for status in [0xC000_006Du32, 0xC000_0234, 0xC000_0072, 0xC000_0071, 0xC000_0224, 0xC000_006E, 0xC000_015B, 0xC000_9999] {
            let failure = Failure::new(kind_for_ntstatus(status), "").with_code(status);
            assert!(failure.asks_for_credentials(), "{status:#x}");
            assert!(!failure.retryable(), "{status:#x}");
        }
    }

    #[test]
    fn the_status_codes_in_the_design_table_map_to_distinct_messages() {
        let message = |status: u32| Failure::new(kind_for_ntstatus(status), "").with_code(status).message("10.0.0.5:3389");
        let all = [message(0xC000_006D), message(0xC000_0234), message(0xC000_0072), message(0xC000_0071), message(0xC000_006E), message(0xC000_006F), message(0xC000_0070), message(0xC000_015B)];
        for (index, text) in all.iter().enumerate() {
            assert!(!text.is_ascii(), "提示应是中文：{text}");
            assert!(all.iter().skip(index + 1).all(|other| other != text), "重复的提示：{text}");
        }
        assert_eq!(message(0xC000_0224), message(0xC000_0071), "必须改密码与密码过期是同一句提示");
    }

    #[test]
    fn negotiation_failure_codes_separate_nla_from_legacy_security() {
        assert_eq!(kind_for_negotiation_failure(5), FailureKind::NlaRequired);
        assert_eq!(kind_for_negotiation_failure(2), FailureKind::LegacySecurity);
        assert_eq!(kind_for_negotiation_failure(3), FailureKind::ServerCertificateMissing);
        assert_eq!(kind_for_negotiation_failure(4), FailureKind::Protocol);
    }

    #[test]
    fn every_kind_has_a_chinese_message_that_names_no_raw_error() {
        for kind in ALL {
            let text = Failure::new(*kind, "connection reset by peer (os error 54)").message("host:3389");
            assert!(!text.contains("os error"), "{kind:?} 的提示带出了原始错误");
            assert!(text.chars().any(|c| ('\u{4e00}'..='\u{9fff}').contains(&c)), "{kind:?}");
        }
    }

    const ALL: &[FailureKind] = &[
        FailureKind::Unreachable,
        FailureKind::Tunnel,
        FailureKind::NotRdp,
        FailureKind::NlaRequired,
        FailureKind::NlaNotEnabled,
        FailureKind::LegacySecurity,
        FailureKind::ServerCertificateMissing,
        FailureKind::CertificateUnknown,
        FailureKind::CertificateChanged,
        FailureKind::Credentials,
        FailureKind::AccountLocked,
        FailureKind::AccountDisabled,
        FailureKind::PasswordExpired,
        FailureKind::AccountRestricted,
        FailureKind::NoRemoteLogonRight,
        FailureKind::Nla,
        FailureKind::ReplacedByOtherConnection,
        FailureKind::SessionTimeout,
        FailureKind::DisconnectedByAdministrator,
        FailureKind::LoggedOff,
        FailureKind::ServerDenied,
        FailureKind::NetworkLost,
        FailureKind::Protocol,
    ];
}
