//! 服务器证书：指纹、给用户看的摘要、首次确认后的记录。
//!
//! 策略是首次确认、之后固定指纹：系统信任链认的证书直接放行（引擎自己处理，不会问到这里）；
//! 不认的（自签证书是常态）由用户看过指纹后确认，记进数据目录下的 `rdp_known_hosts.json`，
//! 按“桌面地址:端口”索引。它和 SSH 的 `known_hosts` 一样是独立文件，不进 `hosts.json`——
//! 导入别人的主机配置不应该连带导入别人的信任。

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

/// 证书指纹：DER 的 SHA-256，小写十六进制，不带分隔符。
pub fn fingerprint(der: &[u8]) -> String {
    use sha2::Digest as _;
    sha2::Sha256::digest(der).iter().map(|byte| format!("{byte:02x}")).collect()
}

/// 给用户核对用的写法：两位一组，冒号隔开，大写。
pub fn display_fingerprint(fingerprint: &str) -> String {
    fingerprint.as_bytes().chunks(2).map(|pair| String::from_utf8_lossy(pair).to_uppercase()).collect::<Vec<_>>().join(":")
}

/// 服务器出示的证书里，确认框要显示的内容。
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CertificateInfo {
    pub sha256: String,
    /// 主题与签发者的可读写法，例如 `CN=WIN-ABC`。解析不了时为空。
    pub subject: String,
    pub issuer: String,
    /// 有效期起止，Unix 秒。解析不了时为 0。
    pub not_before: u64,
    pub not_after: u64,
}

impl CertificateInfo {
    pub fn from_der(der: &[u8]) -> Self {
        use x509_cert::der::Decode as _;
        let mut info = Self { sha256: fingerprint(der), subject: String::new(), issuer: String::new(), not_before: 0, not_after: 0 };
        if let Ok(certificate) = x509_cert::Certificate::from_der(der) {
            let body = certificate.tbs_certificate();
            info.subject = body.subject().to_string();
            info.issuer = body.issuer().to_string();
            info.not_before = body.validity().not_before.to_unix_duration().as_secs();
            info.not_after = body.validity().not_after.to_unix_duration().as_secs();
        }
        info
    }
}

/// 一条已确认的记录。
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KnownCertificate {
    pub sha256: String,
    #[serde(default)]
    pub subject: String,
    #[serde(default)]
    pub not_after: u64,
    /// 确认的时间，Unix 秒。
    #[serde(default)]
    pub added_at: u64,
}

/// 出示的证书和记录比对的结果。
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Trust {
    /// 和记录的指纹一致。
    Pinned,
    /// 这个目标还没有记录。
    Unknown,
    /// 有记录，但指纹不一样。
    Changed(KnownCertificate),
}

/// 索引键：`地址:端口`，地址转小写。经回环桥连接时也用 Farport 自己知道的桌面地址，
/// 不用引擎报告的端点（那是桥的 `127.0.0.1:临时端口`，每次都变）。
pub fn target_key(address: &str, port: u16) -> String {
    format!("{}:{port}", address.trim().to_lowercase())
}

/// `rdp_known_hosts.json` 的读写。每次操作都重新读文件，多个窗口、多个会话同时确认证书时不互相覆盖别的条目。
#[derive(Clone, Debug)]
pub struct KnownHosts {
    path: PathBuf,
}

impl KnownHosts {
    pub fn new(path: impl Into<PathBuf>) -> Self {
        Self { path: path.into() }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    fn load(&self) -> Result<BTreeMap<String, KnownCertificate>, String> {
        match std::fs::read_to_string(&self.path) {
            Ok(text) => serde_json::from_str(text.trim_start_matches('\u{feff}')).map_err(|error| format!("证书记录文件格式不正确：{error}")),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(BTreeMap::new()),
            Err(error) => Err(format!("无法读取证书记录：{error}")),
        }
    }

    fn store(&self, entries: &BTreeMap<String, KnownCertificate>) -> Result<(), String> {
        let text = serde_json::to_string_pretty(entries).map_err(|error| error.to_string())?;
        let partial = self.path.with_extension("json.part");
        std::fs::write(&partial, text).map_err(|error| format!("无法保存证书记录：{error}"))?;
        std::fs::rename(&partial, &self.path).map_err(|error| format!("无法保存证书记录：{error}"))
    }

    pub fn lookup(&self, key: &str) -> Result<Option<KnownCertificate>, String> {
        Ok(self.load()?.remove(key))
    }

    /// 出示的指纹和记录比对。
    pub fn check(&self, key: &str, sha256: &str) -> Result<Trust, String> {
        Ok(match self.lookup(key)? {
            None => Trust::Unknown,
            Some(known) if known.sha256.eq_ignore_ascii_case(sha256) => Trust::Pinned,
            Some(known) => Trust::Changed(known),
        })
    }

    /// 用户确认后记下（覆盖旧记录）。
    pub fn remember(&self, key: &str, info: &CertificateInfo) -> Result<(), String> {
        let mut entries = self.load()?;
        let added_at = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|elapsed| elapsed.as_secs()).unwrap_or(0);
        entries.insert(key.to_owned(), KnownCertificate { sha256: info.sha256.to_lowercase(), subject: info.subject.clone(), not_after: info.not_after, added_at });
        self.store(&entries)
    }

    pub fn forget(&self, key: &str) -> Result<(), String> {
        let mut entries = self.load()?;
        if entries.remove(key).is_some() {
            self.store(&entries)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> (KnownHosts, PathBuf) {
        let directory = std::env::temp_dir().join(format!("farport-rdp-cert-{}-{:?}", std::process::id(), std::thread::current().id()));
        let _ = std::fs::remove_dir_all(&directory);
        std::fs::create_dir_all(&directory).unwrap();
        (KnownHosts::new(directory.join("rdp_known_hosts.json")), directory)
    }

    fn info(sha256: &str) -> CertificateInfo {
        CertificateInfo { sha256: sha256.into(), subject: "CN=win".into(), issuer: "CN=win".into(), not_before: 1, not_after: 2 }
    }

    #[test]
    fn fingerprint_is_lowercase_sha256_and_has_a_readable_form() {
        let value = fingerprint(b"abc");
        assert_eq!(value, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assert!(display_fingerprint(&value).starts_with("BA:78:16:BF"));
        assert_eq!(display_fingerprint(&value).len(), 32 * 3 - 1);
    }

    #[test]
    fn first_use_is_unknown_then_pinned_then_changed() {
        let (hosts, directory) = store();
        let key = target_key("Win.Example ", 3389);
        assert_eq!(key, "win.example:3389");
        assert_eq!(hosts.check(&key, "aa").unwrap(), Trust::Unknown);

        hosts.remember(&key, &info("AA")).unwrap();
        assert_eq!(hosts.check(&key, "aa").unwrap(), Trust::Pinned);
        assert_eq!(hosts.check(&key, "AA").unwrap(), Trust::Pinned, "大小写不影响比对");
        // 同一地址的另一个端口是另一个目标。
        assert_eq!(hosts.check(&target_key("win.example", 3390), "aa").unwrap(), Trust::Unknown);

        let Trust::Changed(known) = hosts.check(&key, "bb").unwrap() else { panic!("指纹变了应报 Changed") };
        assert_eq!(known.sha256, "aa");
        assert_eq!(known.subject, "CN=win");
        assert!(known.added_at > 1_700_000_000);

        // 用户重新确认后以新的为准。
        hosts.remember(&key, &info("bb")).unwrap();
        assert_eq!(hosts.check(&key, "bb").unwrap(), Trust::Pinned);
        hosts.forget(&key).unwrap();
        assert_eq!(hosts.check(&key, "bb").unwrap(), Trust::Unknown);
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn entries_for_other_targets_survive_and_the_file_holds_no_secrets() {
        let (hosts, directory) = store();
        hosts.remember("a:3389", &info("11")).unwrap();
        hosts.remember("b:3389", &info("22")).unwrap();
        hosts.forget("a:3389").unwrap();
        assert_eq!(hosts.check("b:3389", "22").unwrap(), Trust::Pinned);
        let text = std::fs::read_to_string(hosts.path()).unwrap();
        assert!(text.contains("\"sha256\": \"22\"") && text.contains("\"addedAt\""), "{text}");
        assert!(!directory.join("rdp_known_hosts.json.part").exists());
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn a_damaged_file_is_reported_not_silently_replaced() {
        let (hosts, directory) = store();
        std::fs::write(hosts.path(), "{ not json").unwrap();
        assert!(hosts.check("a:3389", "11").is_err());
        assert!(hosts.remember("a:3389", &info("11")).is_err(), "不能在读不懂的文件上覆盖写");
        assert_eq!(std::fs::read_to_string(hosts.path()).unwrap(), "{ not json");
        let _ = std::fs::remove_dir_all(directory);
    }

    #[test]
    fn unparseable_der_still_yields_a_fingerprint() {
        let parsed = CertificateInfo::from_der(b"not a certificate");
        assert_eq!(parsed.sha256, fingerprint(b"not a certificate"));
        assert_eq!((parsed.subject.as_str(), parsed.not_after), ("", 0));
    }
}
