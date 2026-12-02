use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use url::Url;

use crate::error::ConfigError;

const CONFIG_FILE_NAME: &str = "config.toml";

/// 保存在 `{home}/config.toml` 的守护进程持久化配置。
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct AgentConfig {
    /// Flowloom Core 服务端连接配置。
    #[serde(default)]
    pub core: CoreConfig,
}

/// Flowloom Core 相关配置项。
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct CoreConfig {
    /// 已绑定的 Flowloom Core 基础访问 URL（不含末尾 `/`）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
}

/// 校验并规范化 Core 基础 URL（仅允许 `http` / `https`，去除末尾 `/`）。
pub fn normalize_core_url(raw: &str) -> Result<String, ConfigError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(ConfigError::InvalidCoreUrl {
            url: raw.to_string(),
            reason: "URL must not be empty".to_string(),
        });
    }

    let parsed = Url::parse(trimmed).map_err(|err| ConfigError::InvalidCoreUrl {
        url: trimmed.to_string(),
        reason: err.to_string(),
    })?;

    if !matches!(parsed.scheme(), "http" | "https") {
        return Err(ConfigError::InvalidCoreUrl {
            url: trimmed.to_string(),
            reason: "URL scheme must be http or https".to_string(),
        });
    }

    if parsed.host_str().is_none() {
        return Err(ConfigError::InvalidCoreUrl {
            url: trimmed.to_string(),
            reason: "URL must contain a valid host".to_string(),
        });
    }

    if parsed.query().is_some() || parsed.fragment().is_some() {
        return Err(ConfigError::InvalidCoreUrl {
            url: trimmed.to_string(),
            reason: "base URL must not include query parameters or fragments".to_string(),
        });
    }

    Ok(parsed.as_str().trim_end_matches('/').to_string())
}

impl AgentConfig {
    /// 返回 `{home}/config.toml` 的完整路径。
    pub fn file_path(home: &Path) -> PathBuf {
        home.join(CONFIG_FILE_NAME)
    }

    /// 读取 `{home}/config.toml`；若文件尚不存在则返回默认空配置。
    pub fn load_or_default(home: &Path) -> Result<Self, ConfigError> {
        let path = Self::file_path(home);
        match fs::read_to_string(&path) {
            Ok(content) => {
                toml::from_str(&content).map_err(|source| ConfigError::ParseConfig { path, source })
            }
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(err) => Err(ConfigError::Io(err)),
        }
    }

    /// 将规范化后的 Core URL 持久化写入 `{home}/config.toml`（不保存一次性注册 Token）。
    pub fn save_core_url(home: &Path, raw_url: &str) -> Result<(Self, PathBuf), ConfigError> {
        let normalized = normalize_core_url(raw_url)?;
        fs::create_dir_all(home)?;

        let mut config = Self::load_or_default(home)?;
        config.core.url = Some(normalized);

        let path = Self::file_path(home);
        let serialized = toml::to_string_pretty(&config)?;

        // 先写入同目录临时文件再原子重命名，避免写入中断留下损坏的 config.toml。
        let tmp_path = home.join(format!(".config.toml.tmp.{}", std::process::id()));
        fs::write(&tmp_path, serialized)?;
        if let Err(err) = fs::rename(&tmp_path, &path) {
            let _ = fs::remove_file(&tmp_path);
            return Err(ConfigError::Io(err));
        }

        Ok((config, path))
    }
}

#[cfg(test)]
mod tests {
    use std::env;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;

    fn temp_home(label: &str) -> PathBuf {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        env::temp_dir().join(format!(
            "flowloom-config-{label}-{}-{id}",
            std::process::id()
        ))
    }

    #[test]
    fn normalizes_and_persists_core_url_to_config_toml() {
        let home = temp_home("save");
        let (config, path) =
            AgentConfig::save_core_url(&home, " https://flowloom.example.com/ ").unwrap();

        assert_eq!(path, home.join("config.toml"));
        assert_eq!(
            config.core.url.as_deref(),
            Some("https://flowloom.example.com")
        );

        let content = fs::read_to_string(&path).unwrap();
        assert!(content.contains("[core]"));
        assert!(content.contains("url = \"https://flowloom.example.com\""));

        let reloaded = AgentConfig::load_or_default(&home).unwrap();
        assert_eq!(reloaded, config);

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn rejects_invalid_core_urls() {
        assert!(normalize_core_url("").is_err());
        assert!(normalize_core_url("ftp://example.com").is_err());
        assert!(normalize_core_url("not-a-url").is_err());
        assert!(normalize_core_url("https://example.com?foo=bar").is_err());
    }
}
