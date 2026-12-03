use sha2::{Digest, Sha256};

use crate::config::{ConfigError, format_tags_for_core};

const MAX_HOSTNAME_LENGTH: usize = 255;

/// 设备元信息快照，供注册确认与心跳指纹校验使用。
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct DeviceMetadata {
    pub(crate) hostname: Option<String>,
    pub(crate) tag: Option<String>,
    pub(crate) agent_version: &'static str,
    pub(crate) os: &'static str,
    pub(crate) arch: &'static str,
}

impl DeviceMetadata {
    /// 从当前操作系统环境与配置标签实时采集设备元数据。
    pub(crate) fn collect(tags: &[String]) -> Result<Self, ConfigError> {
        let joined_tag = format_tags_for_core(tags)?;
        Ok(Self {
            hostname: current_hostname(),
            tag: joined_tag,
            agent_version: env!("CARGO_PKG_VERSION"),
            os: std::env::consts::OS,
            arch: std::env::consts::ARCH,
        })
    }

    /// 基于设备组合信息（`hostname`、`tag`、`agentVersion`、`os`、`arch`）计算规范化 SHA-256 设备指纹。
    pub(crate) fn fingerprint(&self) -> String {
        let mut hasher = Sha256::new();
        let fields: [(&str, Option<&str>); 5] = [
            ("hostname", self.hostname.as_deref()),
            ("tag", self.tag.as_deref()),
            ("agentVersion", Some(self.agent_version)),
            ("os", Some(self.os)),
            ("arch", Some(self.arch)),
        ];
        for (name, value) in fields {
            hasher.update(name.as_bytes());
            hasher.update([0u8]);
            match value {
                None => {
                    hasher.update([0u8]);
                }
                Some(text) => {
                    let bytes = text.as_bytes();
                    let len = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
                    hasher.update([1u8]);
                    hasher.update(len.to_be_bytes());
                    hasher.update(bytes);
                }
            }
        }
        let digest = hasher.finalize();
        let mut out = String::with_capacity(digest.len() * 2);
        for byte in digest {
            use std::fmt::Write as _;
            let _ = write!(out, "{byte:02x}");
        }
        out
    }
}

fn current_hostname() -> Option<String> {
    #[cfg(unix)]
    {
        unsafe extern "C" {
            fn gethostname(name: *mut std::ffi::c_char, len: usize) -> std::ffi::c_int;
        }
        let mut buf = [0u8; 256];
        // SAFETY: `buf` 是长度为 256 的可写缓冲区，指针在调用期间有效。
        let rc = unsafe { gethostname(buf.as_mut_ptr().cast::<std::ffi::c_char>(), buf.len()) };
        if rc == 0 {
            let text = match std::ffi::CStr::from_bytes_until_nul(&buf) {
                Ok(cstr) => cstr.to_string_lossy().into_owned(),
                Err(_) => String::from_utf8_lossy(&buf).into_owned(),
            };
            if let Some(hostname) = sanitize_metadata_text(&text, MAX_HOSTNAME_LENGTH) {
                return Some(hostname);
            }
        }
    }

    #[cfg(windows)]
    if let Ok(name) = std::env::var("COMPUTERNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    if let Ok(name) = std::env::var("HOSTNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    None
}

fn sanitize_metadata_text(raw: &str, max_chars: usize) -> Option<String> {
    let cleaned: String = raw
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(max_chars)
        .collect();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}
