use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use url::Url;

use thiserror::Error;

/// 持久化配置文件（`config.toml`）读写与校验错误。
#[derive(Debug, Error)]
pub enum ConfigError {
    /// Core URL 格式不合法或不受支持。
    #[error("invalid Core URL '{url}': {reason}")]
    InvalidCoreUrl { url: String, reason: String },

    /// 设备标签不合法。
    #[error("invalid device tag: {0}")]
    InvalidTag(&'static str),

    /// 解析已有 `config.toml` 失败。
    #[error("failed to parse config file {}: {source}", path.display())]
    ParseConfig {
        path: PathBuf,
        #[source]
        source: toml::de::Error,
    },

    /// 序列化 `config.toml` 失败。
    #[error("failed to serialize config.toml: {0}")]
    SerializeConfig(#[from] toml::ser::Error),

    /// 底层配置文件读写错误。
    #[error("config I/O error: {0}")]
    Io(#[from] std::io::Error),
}

const CONFIG_FILE_NAME: &str = "config.toml";
const MAX_TAG_LENGTH: usize = 128;

/// 保存在 `{home}/config.toml` 的守护进程持久化配置。
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct AgentConfig {
    /// Flowloom Core 服务端连接配置。
    #[serde(default)]
    pub core: CoreConfig,
    /// Agent 设备元数据配置（始终写入 `config.toml`，`tag` 为必填列表，可为空 `[]`）。
    #[serde(default)]
    pub agent: AgentMetadataConfig,
}

/// Flowloom Core 相关配置项。
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct CoreConfig {
    /// 已绑定的 Flowloom Core 基础访问 URL（不含末尾 `/`）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
}

/// Agent 设备元数据配置项。
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct AgentMetadataConfig {
    /// 设备标签列表（不可缺失，可为空数组 `[]`）。
    pub tag: Vec<String>,
}

/// 校验并规范化设备标签列表（每项去除首尾空白、禁止空串/逗号/控制字符，拼接后总长不超过 128 字符）。
pub fn normalize_tags(raw_tags: &[String]) -> Result<Vec<String>, ConfigError> {
    let mut normalized = Vec::with_capacity(raw_tags.len());
    for raw in raw_tags {
        if raw.chars().any(char::is_control) {
            return Err(ConfigError::InvalidTag(
                "tag items must not contain control characters",
            ));
        }
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return Err(ConfigError::InvalidTag("tag items must not be empty"));
        }
        if trimmed.contains(',') {
            return Err(ConfigError::InvalidTag("tag items must not contain ','"));
        }
        normalized.push(trimmed.to_string());
    }

    let joined_len: usize = normalized
        .iter()
        .map(|item| item.chars().count())
        .sum::<usize>()
        + normalized.len().saturating_sub(1);
    if joined_len > MAX_TAG_LENGTH {
        return Err(ConfigError::InvalidTag("joined tags exceed 128 characters"));
    }

    Ok(normalized)
}

/// 将 `config.toml` 中的 `tag` 列表转换为上报给 Core 的字段（空列表返回 `None`，非空列表以 `,` 拼接）。
pub fn format_tags_for_core(raw_tags: &[String]) -> Result<Option<String>, ConfigError> {
    let normalized = normalize_tags(raw_tags)?;
    if normalized.is_empty() {
        Ok(None)
    } else {
        Ok(Some(normalized.join(",")))
    }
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

    /// 读取 `{home}/config.toml` 并校验、规范化其中配置字段；若文件尚不存在则返回默认空配置。
    pub fn load_or_default(home: &Path) -> Result<Self, ConfigError> {
        let path = Self::file_path(home);
        match fs::read_to_string(&path) {
            Ok(content) => {
                let mut config: Self = toml::from_str(&content)
                    .map_err(|source| ConfigError::ParseConfig { path, source })?;
                if let Some(raw_url) = config.core.url.as_deref() {
                    config.core.url = Some(normalize_core_url(raw_url)?);
                }
                config.agent.tag = normalize_tags(&config.agent.tag)?;
                Ok(config)
            }
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(err) => Err(ConfigError::Io(err)),
        }
    }

    /// 将规范化后的 Core URL 持久化写入 `{home}/config.toml`（始终保留 `[agent].tag` 列表，不保存一次性注册 Token）。
    pub fn save_core_url(home: &Path, raw_url: &str) -> Result<(Self, PathBuf), ConfigError> {
        let normalized_url = normalize_core_url(raw_url)?;
        fs::create_dir_all(home)?;

        let mut config = Self::load_or_default(home)?;
        config.core.url = Some(normalized_url);
        config.agent.tag = normalize_tags(&config.agent.tag)?;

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
    fn normalizes_and_persists_core_url_with_empty_tag_list() {
        let home = temp_home("save");
        let (config, path) =
            AgentConfig::save_core_url(&home, " https://flowloom.example.com/ ").unwrap();

        assert_eq!(path, home.join("config.toml"));
        assert_eq!(
            config.core.url.as_deref(),
            Some("https://flowloom.example.com")
        );
        assert!(config.agent.tag.is_empty());

        let content = fs::read_to_string(&path).unwrap();
        assert!(content.contains("[core]"));
        assert!(content.contains("url = \"https://flowloom.example.com\""));
        assert!(content.contains("[agent]"));
        assert!(content.contains("tag = []"));

        let reloaded = AgentConfig::load_or_default(&home).unwrap();
        assert_eq!(reloaded, config);

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn preserves_and_formats_agent_tag_list() {
        let home = temp_home("tag");
        fs::create_dir_all(&home).unwrap();
        fs::write(
            home.join("config.toml"),
            "[agent]\ntag = [\"  edge-mac  \", \"prod\"]\n",
        )
        .unwrap();

        let (config, _) =
            AgentConfig::save_core_url(&home, "https://flowloom.example.com").unwrap();
        assert_eq!(config.agent.tag, vec!["edge-mac", "prod"]);
        assert_eq!(
            format_tags_for_core(&config.agent.tag).unwrap().as_deref(),
            Some("edge-mac,prod")
        );
        assert_eq!(format_tags_for_core(&[]).unwrap(), None);

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn load_or_default_normalizes_and_validates_file_contents() {
        let home = temp_home("load-normalize");
        fs::create_dir_all(&home).unwrap();
        fs::write(
            home.join("config.toml"),
            "[core]\nurl = \" https://core.example.com/ \"\n\n[agent]\ntag = [\"  edge  \", \"gpu\"]\n",
        )
        .unwrap();

        let loaded = AgentConfig::load_or_default(&home).unwrap();
        assert_eq!(loaded.core.url.as_deref(), Some("https://core.example.com"));
        assert_eq!(loaded.agent.tag, vec!["edge", "gpu"]);

        fs::write(
            home.join("config.toml"),
            "[core]\nurl = \"ftp://core.example.com\"\n\n[agent]\ntag = []\n",
        )
        .unwrap();
        assert!(matches!(
            AgentConfig::load_or_default(&home),
            Err(ConfigError::InvalidCoreUrl { .. })
        ));

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn requires_tag_field_when_agent_section_exists() {
        let home = temp_home("missing-tag");
        fs::create_dir_all(&home).unwrap();
        fs::write(home.join("config.toml"), "[agent]\n").unwrap();

        assert!(matches!(
            AgentConfig::load_or_default(&home),
            Err(ConfigError::ParseConfig { .. })
        ));

        let _ = fs::remove_dir_all(&home);
    }

    #[test]
    fn rejects_invalid_core_urls_and_tags() {
        assert!(normalize_core_url("").is_err());
        assert!(normalize_core_url("ftp://example.com").is_err());
        assert!(normalize_core_url("not-a-url").is_err());
        assert!(normalize_core_url("https://example.com?foo=bar").is_err());

        assert!(normalize_tags(&["".to_string()]).is_err());
        assert!(normalize_tags(&["   ".to_string()]).is_err());
        assert!(normalize_tags(&["bad\ntag".to_string()]).is_err());
        assert!(normalize_tags(&["a,b".to_string()]).is_err());
        assert!(normalize_tags(&["a".repeat(129)]).is_err());
        assert!(normalize_tags(&["a".repeat(64), "b".repeat(64)]).is_err());
    }
}
