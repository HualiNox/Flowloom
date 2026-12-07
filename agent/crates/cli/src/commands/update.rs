use std::env;
use std::fs::{self, File};
use std::io::{self, Cursor, Read, Write};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Duration;

use agent_core::{IpcAddr, IpcRequest, IpcResponse};
use flate2::read::GzDecoder;
use semver::Version;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use tar::Archive;
use thiserror::Error;
use zip::ZipArchive;

use crate::args::UpdateChannel;
use crate::ipc::{IpcClientError, send_request};

const DEFAULT_API_LATEST_URL: &str =
    "https://api.github.com/repos/HualiNox/Flowloom/releases/latest";
const DEFAULT_RELEASE_BASE_URL: &str = "https://github.com/HualiNox/Flowloom/releases";
const DEV_RELEASE_TAG: &str = "dev";
const API_URL_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_API_URL";
const RELEASES_API_URL_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_RELEASES_API_URL";
const RELEASE_BASE_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_BASE_URL";
const CHANNEL_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_CHANNEL";
const IN_DOCKER_ENV: &str = "FLOWLOOM_AGENT_IN_DOCKER";
const HTTP_TIMEOUT: Duration = Duration::from_secs(120);
const DAEMON_RESTART_POLL_ATTEMPTS: usize = 32;
const DAEMON_RESTART_POLL_INTERVAL: Duration = Duration::from_millis(250);

/// `flowloom update` 子命令参数。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdateOptions {
    pub check: bool,
    pub channel: Option<UpdateChannel>,
    pub version: Option<String>,
    pub force: bool,
    pub no_restart: bool,
}

/// `flowloom update` 子命令执行错误。
#[derive(Debug, Error)]
pub enum UpdateError {
    #[error("self-update is not supported on platform {os}/{arch}")]
    UnsupportedPlatform {
        os: &'static str,
        arch: &'static str,
    },

    #[error("invalid version '{0}' (expected semver such as 1.0.2)")]
    InvalidVersion(String),

    #[error("invalid update channel '{0}' (expected 'stable' or 'dev')")]
    InvalidChannel(String),

    #[error("{0}")]
    ManagedInstall(String),

    #[error("{0}")]
    InsufficientPrivileges(String),

    #[error(
        "permission denied writing to {path}: {source} (try running with elevated privileges / sudo)"
    )]
    PermissionDenied {
        path: PathBuf,
        #[source]
        source: io::Error,
    },

    #[error("required system package manager '{tool}' was not found: {reason}")]
    MissingPackageManager { tool: &'static str, reason: String },

    #[error("system package manager '{command}' failed: {details}")]
    PackageManagerFailed { command: String, details: String },

    #[error("HTTP request failed: {0}")]
    Http(#[from] reqwest::Error),

    #[error("unexpected HTTP status {status} from {url}")]
    HttpStatus { url: String, status: u16 },

    #[error("failed to resolve latest release version: {0}")]
    ResolveLatest(String),

    #[error("SHA256SUMS.txt does not contain checksum for {asset}")]
    ChecksumMissing { asset: String },

    #[error("SHA-256 mismatch for {asset}: expected {expected}, got {actual}")]
    ChecksumMismatch {
        asset: String,
        expected: String,
        actual: String,
    },

    #[error("failed to extract archive {archive}: {reason}")]
    Archive { archive: String, reason: String },

    #[error("archive {archive} did not contain required binary '{binary}'")]
    MissingBinary { archive: String, binary: String },

    #[error("I/O error: {0}")]
    Io(#[from] io::Error),

    #[error("failed to restart flowloomd: {0}")]
    DaemonRestart(String),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum AssetKind {
    TarGz,
    Zip,
    Deb,
    Rpm,
    ArchPkg,
    Msi,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct ReleaseAsset {
    filename: String,
    kind: AssetKind,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum PackageManager {
    Homebrew,
    Scoop,
    WinGet,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[allow(dead_code)]
enum SystemPackageKind {
    Deb,
    Rpm,
    ArchPkg,
    WindowsMsi,
}

impl SystemPackageKind {
    fn label(self) -> &'static str {
        match self {
            Self::Deb => "deb",
            Self::Rpm => "rpm",
            Self::ArchPkg => "arch-pkg",
            Self::WindowsMsi => "msi",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum InstallStrategy {
    Archive,
    SystemPackage(SystemPackageKind),
}

#[derive(Deserialize)]
struct GitHubLatestRelease {
    tag_name: String,
}

#[derive(Deserialize)]
struct GitHubReleaseAsset {
    name: String,
}

#[derive(Deserialize)]
struct GitHubRelease {
    tag_name: String,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    assets: Vec<GitHubReleaseAsset>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct ResolvedRelease {
    version: Version,
    tag: String,
    channel: UpdateChannel,
    prefetched_sums: Option<String>,
}

struct UpdateEndpoints {
    api_latest_url: String,
    api_releases_url: String,
    release_base_url: String,
}

impl UpdateEndpoints {
    fn from_urls(api_latest_url: String, release_base_url: String) -> Self {
        let trimmed_latest = api_latest_url.trim_end_matches('/').to_string();
        let api_releases_url = derive_releases_api_url(&trimmed_latest);
        Self {
            api_latest_url: trimmed_latest,
            api_releases_url,
            release_base_url: release_base_url.trim_end_matches('/').to_string(),
        }
    }

    fn from_env() -> Self {
        let api_latest_url = env::var(API_URL_OVERRIDE_ENV)
            .ok()
            .filter(|v| !v.trim().is_empty())
            .unwrap_or_else(|| DEFAULT_API_LATEST_URL.to_string());
        let release_base_url = env::var(RELEASE_BASE_OVERRIDE_ENV)
            .ok()
            .filter(|v| !v.trim().is_empty())
            .unwrap_or_else(|| DEFAULT_RELEASE_BASE_URL.to_string());
        let mut endpoints = Self::from_urls(api_latest_url, release_base_url);
        if let Ok(explicit_releases) = env::var(RELEASES_API_URL_OVERRIDE_ENV)
            && !explicit_releases.trim().is_empty()
        {
            endpoints.api_releases_url = explicit_releases.trim().trim_end_matches('/').to_string();
        }
        endpoints
    }
}

fn derive_releases_api_url(api_latest_url: &str) -> String {
    api_latest_url
        .strip_suffix("/latest")
        .unwrap_or(api_latest_url)
        .to_string()
}

struct InstallTargets {
    cli_path: PathBuf,
    daemon_path: PathBuf,
}

impl InstallTargets {
    fn from_current_exe() -> Result<Self, UpdateError> {
        let exe = env::current_exe()?;
        let canonical = fs::canonicalize(&exe).unwrap_or(exe);
        Self::from_cli_path(canonical)
    }

    fn from_cli_path(cli_path: PathBuf) -> Result<Self, UpdateError> {
        let daemon_name = daemon_binary_name(env::consts::OS);
        let daemon_path = cli_path
            .parent()
            .ok_or_else(|| {
                io::Error::new(
                    io::ErrorKind::NotFound,
                    format!(
                        "cannot determine parent directory of {}",
                        cli_path.display()
                    ),
                )
            })?
            .join(daemon_name);
        Ok(Self {
            cli_path,
            daemon_path,
        })
    }
}

#[derive(Debug, PartialEq, Eq)]
enum DaemonRestartOutcome {
    SkippedByFlag,
    NotRunning,
    Restarted { previous_pid: u32 },
    StillRestarting { previous_pid: u32 },
    ManagedBySystemd,
}

enum UpdateOutcome {
    Checked {
        channel: UpdateChannel,
        current: Version,
        target: Version,
    },
    AlreadyUpToDate {
        channel: UpdateChannel,
        version: Version,
    },
    Updated {
        channel: UpdateChannel,
        previous: Version,
        target: Version,
        strategy: InstallStrategy,
        updated_daemon: bool,
        restart: DaemonRestartOutcome,
    },
}

trait SystemAdapter {
    fn is_running_in_container(&self) -> bool;
    fn detect_system_package(&self, cli_path: &Path, os: &str) -> Option<SystemPackageKind>;
    fn is_privileged_for_system_package(&self, kind: SystemPackageKind) -> bool;
    fn has_package_manager_tool(&self, kind: SystemPackageKind) -> Result<(), UpdateError>;
    fn install_system_package(
        &self,
        kind: SystemPackageKind,
        package_path: &Path,
        targets: &InstallTargets,
        current: &Version,
        target: &Version,
    ) -> Result<(), UpdateError>;
    fn is_systemd_service_active(&self) -> bool;
}

struct HostSystemAdapter;

impl SystemAdapter for HostSystemAdapter {
    fn is_running_in_container(&self) -> bool {
        is_running_in_container()
    }

    fn detect_system_package(&self, cli_path: &Path, os: &str) -> Option<SystemPackageKind> {
        detect_system_package_kind(cli_path, os)
    }

    fn is_privileged_for_system_package(&self, kind: SystemPackageKind) -> bool {
        match kind {
            SystemPackageKind::Deb | SystemPackageKind::Rpm | SystemPackageKind::ArchPkg => {
                is_effective_root()
            }
            SystemPackageKind::WindowsMsi => is_windows_elevated(),
        }
    }

    fn has_package_manager_tool(&self, kind: SystemPackageKind) -> Result<(), UpdateError> {
        match kind {
            SystemPackageKind::Deb => {
                if find_executable("apt-get").is_some() || find_executable("dpkg").is_some() {
                    Ok(())
                } else {
                    Err(UpdateError::MissingPackageManager {
                        tool: "apt-get",
                        reason: "neither 'apt-get' nor 'dpkg' is available on PATH".to_string(),
                    })
                }
            }
            SystemPackageKind::Rpm => {
                if find_executable("dnf").is_some()
                    || find_executable("yum").is_some()
                    || find_executable("rpm").is_some()
                {
                    Ok(())
                } else {
                    Err(UpdateError::MissingPackageManager {
                        tool: "dnf",
                        reason: "none of 'dnf', 'yum', or 'rpm' is available on PATH".to_string(),
                    })
                }
            }
            SystemPackageKind::ArchPkg => {
                if find_executable("pacman").is_some() {
                    Ok(())
                } else {
                    Err(UpdateError::MissingPackageManager {
                        tool: "pacman",
                        reason: "'pacman' is not available on PATH".to_string(),
                    })
                }
            }
            SystemPackageKind::WindowsMsi => {
                if find_executable("msiexec.exe").is_some() || find_executable("msiexec").is_some()
                {
                    Ok(())
                } else {
                    Err(UpdateError::MissingPackageManager {
                        tool: "msiexec.exe",
                        reason: "'msiexec.exe' is not available on PATH".to_string(),
                    })
                }
            }
        }
    }

    fn install_system_package(
        &self,
        kind: SystemPackageKind,
        package_path: &Path,
        targets: &InstallTargets,
        current: &Version,
        target: &Version,
    ) -> Result<(), UpdateError> {
        match kind {
            SystemPackageKind::Deb => install_deb_package(package_path),
            SystemPackageKind::Rpm => install_rpm_package(package_path, current, target),
            SystemPackageKind::ArchPkg => install_arch_package(package_path),
            SystemPackageKind::WindowsMsi => {
                install_windows_msi_package(package_path, targets, current, target)
            }
        }
    }

    fn is_systemd_service_active(&self) -> bool {
        check_systemd_service_active()
    }
}

/// 执行 `flowloom update`：检查或从 GitHub Releases 下载、校验并替换本地二进制，随后重启 `flowloomd`。
pub async fn execute(addr: &IpcAddr, options: UpdateOptions) -> Result<(), UpdateError> {
    let endpoints = UpdateEndpoints::from_env();
    let targets = InstallTargets::from_current_exe()?;
    let current = parse_version(agent_core::AGENT_VERSION)?;
    let system = HostSystemAdapter;

    let outcome = execute_with_context(
        addr,
        &options,
        &current,
        &endpoints,
        &targets,
        env::consts::OS,
        env::consts::ARCH,
        &system,
    )
    .await?;

    match outcome {
        UpdateOutcome::Checked {
            channel,
            current,
            target,
        } => {
            if target == current {
                match channel {
                    UpdateChannel::Stable => println!("Flowloom agent is up to date (v{current})"),
                    UpdateChannel::Dev => {
                        println!("Flowloom agent is up to date on dev channel (v{current})")
                    }
                }
            } else if channel == UpdateChannel::Dev && current.pre.is_empty() {
                println!("Dev channel build available: v{target} (current: v{current})");
            } else if channel == UpdateChannel::Stable && !current.pre.is_empty() {
                println!("Stable channel release available: v{target} (current: v{current})");
            } else if target > current {
                match channel {
                    UpdateChannel::Stable => println!("Update available: v{current} -> v{target}"),
                    UpdateChannel::Dev => {
                        println!("Update available (dev): v{current} -> v{target}")
                    }
                }
            } else {
                println!(
                    "Target version v{target} ({}) is older than current v{current}",
                    channel.as_str()
                );
            }
        }
        UpdateOutcome::AlreadyUpToDate { channel, version } => match channel {
            UpdateChannel::Stable => println!("Already up to date (v{version})"),
            UpdateChannel::Dev => println!("Already up to date on dev channel (v{version})"),
        },
        UpdateOutcome::Updated {
            channel,
            previous,
            target,
            strategy,
            updated_daemon,
            restart,
        } => {
            let channel_tag = if channel == UpdateChannel::Dev {
                " [channel: dev]"
            } else {
                ""
            };
            let action = if target == previous {
                format!("Reinstalled flowloom v{target}{channel_tag}")
            } else if (channel == UpdateChannel::Dev && previous.pre.is_empty())
                || (channel == UpdateChannel::Stable && !previous.pre.is_empty())
            {
                format!(
                    "Switched flowloom to {} channel (v{previous} -> v{target})",
                    channel.as_str()
                )
            } else if target < previous {
                format!("Switched flowloom from v{previous} to v{target}{channel_tag}")
            } else {
                format!("Updated flowloom from v{previous} to v{target}{channel_tag}")
            };
            let via = match strategy {
                InstallStrategy::Archive => {
                    if updated_daemon {
                        "cli + daemon".to_string()
                    } else {
                        "cli only".to_string()
                    }
                }
                InstallStrategy::SystemPackage(kind) => {
                    format!("package: {}", kind.label())
                }
            };
            let suffix = match restart {
                DaemonRestartOutcome::SkippedByFlag => {
                    " (skipped daemon restart due to --no-restart)".to_string()
                }
                DaemonRestartOutcome::NotRunning => {
                    " (flowloomd is not running; skipped daemon restart)".to_string()
                }
                DaemonRestartOutcome::Restarted { previous_pid } => {
                    format!(" (restarted flowloomd, previous pid {previous_pid})")
                }
                DaemonRestartOutcome::StillRestarting { previous_pid } => {
                    format!(
                        " (requested flowloomd restart from pid {previous_pid}; daemon is still starting)"
                    )
                }
                DaemonRestartOutcome::ManagedBySystemd => {
                    " (restarted flowloomd.service via systemd)".to_string()
                }
            };
            println!("{action} [{via}]{suffix}");
        }
    }

    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn execute_with_context(
    addr: &IpcAddr,
    options: &UpdateOptions,
    current: &Version,
    endpoints: &UpdateEndpoints,
    targets: &InstallTargets,
    os: &'static str,
    arch: &'static str,
    system: &dyn SystemAdapter,
) -> Result<UpdateOutcome, UpdateError> {
    let http = build_http_client()?;
    let resolved = resolve_target_release(&http, endpoints, options).await?;
    let target = resolved.version;
    let channel = resolved.channel;

    if options.check {
        return Ok(UpdateOutcome::Checked {
            channel,
            current: current.clone(),
            target,
        });
    }

    if target == *current && !options.force {
        return Ok(UpdateOutcome::AlreadyUpToDate {
            channel,
            version: current.clone(),
        });
    }

    let strategy = resolve_install_strategy(&targets.cli_path, os, options.force, system)?;
    let expected_asset = resolve_release_asset(os, arch, &target, strategy)?;
    check_install_permissions(targets, strategy, system)?;

    let tag = resolved.tag;
    let sums_text = match resolved.prefetched_sums {
        Some(text) => text,
        None => {
            let sums_url = format!(
                "{}/download/{tag}/SHA256SUMS.txt",
                endpoints.release_base_url
            );
            fetch_text(&http, &sums_url).await?
        }
    };
    let (asset, expected_sha) =
        resolve_asset_and_checksum(&sums_text, expected_asset, os, arch, &target, strategy)?;
    let asset_url = format!(
        "{}/download/{tag}/{}",
        endpoints.release_base_url, asset.filename
    );

    let payload_bytes = fetch_bytes(&http, &asset_url).await?;
    verify_sha256(&payload_bytes, &expected_sha, &asset.filename)?;

    let (updated_daemon, restart) = match strategy {
        InstallStrategy::Archive => {
            let update_daemon = targets.daemon_path.exists();
            install_binaries_from_archive(&payload_bytes, &asset, os, targets, update_daemon)?;
            let restart = if options.no_restart {
                DaemonRestartOutcome::SkippedByFlag
            } else if !update_daemon {
                DaemonRestartOutcome::NotRunning
            } else {
                restart_running_daemon(addr).await?
            };
            (update_daemon, restart)
        }
        InstallStrategy::SystemPackage(kind) => {
            let pkg_dir = create_package_staging_dir(kind)?;
            let _cleanup = DirCleanupGuard(pkg_dir.clone());
            let pkg_path = pkg_dir.join(&asset.filename);
            write_staged_package(&pkg_path, &payload_bytes, kind)?;

            system.install_system_package(kind, &pkg_path, targets, current, &target)?;

            let restart = match kind {
                SystemPackageKind::Deb | SystemPackageKind::Rpm | SystemPackageKind::ArchPkg => {
                    if options.no_restart {
                        DaemonRestartOutcome::SkippedByFlag
                    } else if system.is_systemd_service_active() {
                        wait_for_daemon_ready(addr).await;
                        DaemonRestartOutcome::ManagedBySystemd
                    } else if targets.daemon_path.exists() {
                        restart_running_daemon(addr).await?
                    } else {
                        DaemonRestartOutcome::NotRunning
                    }
                }
                SystemPackageKind::WindowsMsi => {
                    let has_daemon = targets.daemon_path.exists();
                    if options.no_restart {
                        DaemonRestartOutcome::SkippedByFlag
                    } else if !has_daemon {
                        DaemonRestartOutcome::NotRunning
                    } else {
                        restart_running_daemon(addr).await?
                    }
                }
            };
            (true, restart)
        }
    };

    Ok(UpdateOutcome::Updated {
        channel,
        previous: current.clone(),
        target,
        strategy,
        updated_daemon,
        restart,
    })
}

fn build_http_client() -> Result<reqwest::Client, UpdateError> {
    reqwest::Client::builder()
        .timeout(HTTP_TIMEOUT)
        .user_agent(format!("flowloom-cli/{}", agent_core::AGENT_VERSION))
        .build()
        .map_err(UpdateError::Http)
}

fn parse_version(raw: &str) -> Result<Version, UpdateError> {
    let normalized = raw.trim().trim_start_matches(['v', 'V']);
    Version::parse(normalized).map_err(|_| {
        if normalized.eq_ignore_ascii_case(DEV_RELEASE_TAG) {
            UpdateError::InvalidVersion(format!(
                "{raw} (expected semver such as 1.0.2; use '--channel dev' to update from the dev channel)"
            ))
        } else {
            UpdateError::InvalidVersion(raw.to_string())
        }
    })
}

fn resolve_channel_with_env(
    options: &UpdateOptions,
    env_channel: Option<&str>,
) -> Result<UpdateChannel, UpdateError> {
    if let Some(ch) = options.channel {
        return Ok(ch);
    }
    let Some(raw) = env_channel else {
        return Ok(UpdateChannel::Stable);
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(UpdateChannel::Stable);
    }
    if trimmed.eq_ignore_ascii_case("stable") {
        Ok(UpdateChannel::Stable)
    } else if trimmed.eq_ignore_ascii_case("dev") {
        Ok(UpdateChannel::Dev)
    } else {
        Err(UpdateError::InvalidChannel(raw.to_string()))
    }
}

async fn resolve_target_release(
    http: &reqwest::Client,
    endpoints: &UpdateEndpoints,
    options: &UpdateOptions,
) -> Result<ResolvedRelease, UpdateError> {
    if let Some(raw) = &options.version {
        let version = parse_version(raw)?;
        let channel = if version.pre.is_empty() {
            UpdateChannel::Stable
        } else {
            UpdateChannel::Dev
        };
        return Ok(ResolvedRelease {
            tag: format!("v{version}"),
            version,
            channel,
            prefetched_sums: None,
        });
    }

    let channel = resolve_channel_with_env(
        options,
        env::var(CHANNEL_OVERRIDE_ENV).ok().as_deref(),
    )?;
    match channel {
        UpdateChannel::Stable => {
            let version = resolve_latest_stable_version(http, endpoints).await?;
            Ok(ResolvedRelease {
                tag: format!("v{version}"),
                version,
                channel: UpdateChannel::Stable,
                prefetched_sums: None,
            })
        }
        UpdateChannel::Dev => resolve_latest_dev_release(http, endpoints).await,
    }
}

async fn resolve_latest_stable_version(
    http: &reqwest::Client,
    endpoints: &UpdateEndpoints,
) -> Result<Version, UpdateError> {
    if let Ok(resp) = http
        .get(&endpoints.api_latest_url)
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        && resp.status().is_success()
        && let Ok(parsed) = resp.json::<GitHubLatestRelease>().await
        && let Ok(ver) = parse_version(&parsed.tag_name)
    {
        return Ok(ver);
    }

    let latest_url = format!("{}/latest", endpoints.release_base_url);
    let resp = http.get(&latest_url).send().await?;
    if !resp.status().is_success() {
        return Err(UpdateError::HttpStatus {
            url: latest_url,
            status: resp.status().as_u16(),
        });
    }

    let final_url = resp.url().clone();
    if let Some(version) = extract_version_from_release_url(&final_url) {
        return Ok(version);
    }

    Err(UpdateError::ResolveLatest(format!(
        "could not determine tag from redirected URL {final_url}"
    )))
}

async fn resolve_latest_dev_release(
    http: &reqwest::Client,
    endpoints: &UpdateEndpoints,
) -> Result<ResolvedRelease, UpdateError> {
    let list_url = if endpoints.api_releases_url.contains('?') {
        endpoints.api_releases_url.clone()
    } else {
        format!("{}?per_page=20", endpoints.api_releases_url)
    };

    if let Ok(resp) = http
        .get(&list_url)
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        && resp.status().is_success()
        && let Ok(releases) = resp.json::<Vec<GitHubRelease>>().await
        && let Some(selected) = select_best_dev_release(&releases)
    {
        return Ok(selected);
    }

    // API 被限流、失败或未在前 20 条记录找到滚动 dev 时，直接读取固定 `dev` tag 下的 SHA256SUMS.txt。
    let sums_url = format!(
        "{}/download/{DEV_RELEASE_TAG}/SHA256SUMS.txt",
        endpoints.release_base_url
    );
    let resp = http.get(&sums_url).send().await?;
    let status = resp.status();
    if !status.is_success() {
        return Err(UpdateError::ResolveLatest(format!(
            "no pre-release or dev release found (fallback {sums_url} returned HTTP {})",
            status.as_u16()
        )));
    }
    let sums_text = resp.text().await.map_err(UpdateError::Http)?;
    let version = extract_version_from_checksums(&sums_text).ok_or_else(|| {
        UpdateError::ResolveLatest(format!(
            "could not determine dev build version from {sums_url}"
        ))
    })?;

    Ok(ResolvedRelease {
        version,
        tag: DEV_RELEASE_TAG.to_string(),
        channel: UpdateChannel::Dev,
        prefetched_sums: Some(sums_text),
    })
}

fn select_best_dev_release(releases: &[GitHubRelease]) -> Option<ResolvedRelease> {
    let mut best: Option<(Version, bool, Option<&str>, String)> = None;
    for release in releases {
        if release.draft || !release.prerelease {
            continue;
        }
        let version = parse_version(&release.tag_name)
            .ok()
            .or_else(|| {
                release
                    .assets
                    .iter()
                    .find_map(|asset| parse_version_from_asset_name(&asset.name))
            })
            .or_else(|| release.name.as_deref().and_then(parse_version_from_release_name));
        let Some(version) = version else {
            continue;
        };
        let is_rolling_dev = release.tag_name == DEV_RELEASE_TAG;
        let published_at = release.published_at.as_deref();
        let replace = match &best {
            None => true,
            Some((best_ver, best_is_dev, best_pub, _)) => {
                (&version, is_rolling_dev, published_at)
                    > (best_ver, *best_is_dev, *best_pub)
            }
        };
        if replace {
            best = Some((version, is_rolling_dev, published_at, release.tag_name.clone()));
        }
    }
    best.map(|(version, _, _, tag)| ResolvedRelease {
        version,
        tag,
        channel: UpdateChannel::Dev,
        prefetched_sums: None,
    })
}

fn parse_version_from_asset_name(filename: &str) -> Option<Version> {
    const AGENT_SUFFIXES: &[&str] = &[
        "-linux-x86_64.tar.gz",
        "-linux-arm64.tar.gz",
        "-macos-arm64.tar.gz",
        "-macos-x86_64.tar.gz",
        "-windows-x86_64.zip",
        "-windows-x86_64.msi",
    ];
    if let Some(rest) = filename.strip_prefix("flowloom-agent-") {
        for suffix in AGENT_SUFFIXES {
            if let Some(ver) = rest.strip_suffix(suffix)
                && let Ok(parsed) = Version::parse(ver)
            {
                return Some(parsed);
            }
        }
    }
    if let Some(rest) = filename.strip_prefix("flowloom-core-")
        && let Some(ver) = rest.strip_suffix(".jar")
        && let Ok(parsed) = Version::parse(ver)
    {
        return Some(parsed);
    }
    if let Some(rest) = filename.strip_prefix("flowloom-web-")
        && let Some(ver) = rest.strip_suffix(".tar.gz")
        && let Ok(parsed) = Version::parse(ver)
    {
        return Some(parsed);
    }
    None
}

fn parse_version_from_release_name(name: &str) -> Option<Version> {
    name.split(|ch: char| ch.is_whitespace() || matches!(ch, '(' | ')' | '[' | ']' | ','))
        .filter(|token| !token.is_empty())
        .find_map(|token| parse_version(token).ok())
}

fn extract_version_from_checksums(sums_text: &str) -> Option<Version> {
    for raw_line in sums_text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let mut parts = line.splitn(2, char::is_whitespace);
        let Some(_hash) = parts.next() else {
            continue;
        };
        let Some(rest) = parts.next() else {
            continue;
        };
        let file_part = rest.trim().trim_start_matches('*').trim_start_matches("./");
        if let Some(ver) = parse_version_from_asset_name(file_part) {
            return Some(ver);
        }
    }
    None
}

fn extract_version_from_release_url(url: &reqwest::Url) -> Option<Version> {
    let segment = url.path_segments()?.rfind(|s| !s.is_empty())?;
    parse_version(segment).ok()
}

async fn fetch_text(http: &reqwest::Client, url: &str) -> Result<String, UpdateError> {
    let resp = http.get(url).send().await?;
    let status = resp.status();
    if !status.is_success() {
        return Err(UpdateError::HttpStatus {
            url: url.to_string(),
            status: status.as_u16(),
        });
    }
    resp.text().await.map_err(UpdateError::Http)
}

async fn fetch_bytes(http: &reqwest::Client, url: &str) -> Result<Vec<u8>, UpdateError> {
    let resp = http.get(url).send().await?;
    let status = resp.status();
    if !status.is_success() {
        return Err(UpdateError::HttpStatus {
            url: url.to_string(),
            status: status.as_u16(),
        });
    }
    let bytes = resp.bytes().await?;
    Ok(bytes.to_vec())
}

fn format_linux_pkg_version(version: &Version) -> String {
    if version.pre.is_empty() {
        format!("{}.{}.{}", version.major, version.minor, version.patch)
    } else {
        format!(
            "{}.{}.{}.{}",
            version.major,
            version.minor,
            version.patch,
            version.pre.as_str().replace('-', ".")
        )
    }
}

fn compare_rpm_versions(current: &Version, target: &Version) -> std::cmp::Ordering {
    let cur_str = format_linux_pkg_version(current);
    let tgt_str = format_linux_pkg_version(target);
    let mut cur_parts = cur_str.split('.');
    let mut tgt_parts = tgt_str.split('.');
    loop {
        match (cur_parts.next(), tgt_parts.next()) {
            (None, None) => return std::cmp::Ordering::Equal,
            (None, Some(_)) => return std::cmp::Ordering::Less,
            (Some(_), None) => return std::cmp::Ordering::Greater,
            (Some(c), Some(t)) => {
                let ord = match (c.parse::<u64>(), t.parse::<u64>()) {
                    (Ok(cn), Ok(tn)) => cn.cmp(&tn),
                    (Ok(_), Err(_)) => std::cmp::Ordering::Greater,
                    (Err(_), Ok(_)) => std::cmp::Ordering::Less,
                    (Err(_), Err(_)) => c.cmp(t),
                };
                if ord != std::cmp::Ordering::Equal {
                    return ord;
                }
            }
        }
    }
}

fn resolve_release_asset(
    os: &'static str,
    arch: &'static str,
    version: &Version,
    strategy: InstallStrategy,
) -> Result<ReleaseAsset, UpdateError> {
    let pkg_ver = format_linux_pkg_version(version);
    match strategy {
        InstallStrategy::Archive => match (os, arch) {
            ("linux", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-linux-x86_64.tar.gz"),
                kind: AssetKind::TarGz,
            }),
            ("linux", "aarch64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-linux-arm64.tar.gz"),
                kind: AssetKind::TarGz,
            }),
            ("macos", "aarch64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-macos-arm64.tar.gz"),
                kind: AssetKind::TarGz,
            }),
            ("macos", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-macos-x86_64.tar.gz"),
                kind: AssetKind::TarGz,
            }),
            ("windows", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-windows-x86_64.zip"),
                kind: AssetKind::Zip,
            }),
            _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
        },
        InstallStrategy::SystemPackage(SystemPackageKind::Deb) => match (os, arch) {
            ("linux", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent_{pkg_ver}-1_amd64.deb"),
                kind: AssetKind::Deb,
            }),
            ("linux", "aarch64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent_{pkg_ver}-1_arm64.deb"),
                kind: AssetKind::Deb,
            }),
            _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
        },
        InstallStrategy::SystemPackage(SystemPackageKind::Rpm) => match (os, arch) {
            ("linux", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{pkg_ver}-1.x86_64.rpm"),
                kind: AssetKind::Rpm,
            }),
            ("linux", "aarch64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{pkg_ver}-1.aarch64.rpm"),
                kind: AssetKind::Rpm,
            }),
            _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
        },
        InstallStrategy::SystemPackage(SystemPackageKind::ArchPkg) => match (os, arch) {
            ("linux", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{pkg_ver}-1-x86_64.pkg.tar.zst"),
                kind: AssetKind::ArchPkg,
            }),
            ("linux", "aarch64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{pkg_ver}-1-aarch64.pkg.tar.zst"),
                kind: AssetKind::ArchPkg,
            }),
            _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
        },
        InstallStrategy::SystemPackage(SystemPackageKind::WindowsMsi) => match (os, arch) {
            ("windows", "x86_64") => Ok(ReleaseAsset {
                filename: format!("flowloom-agent-{version}-windows-x86_64.msi"),
                kind: AssetKind::Msi,
            }),
            _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
        },
    }
}

fn expected_asset_pattern(
    os: &'static str,
    arch: &'static str,
    strategy: InstallStrategy,
) -> Option<(&'static str, &'static str)> {
    match (strategy, os, arch) {
        (InstallStrategy::SystemPackage(SystemPackageKind::Deb), "linux", "x86_64") => {
            Some(("flowloom-agent_", "-1_amd64.deb"))
        }
        (InstallStrategy::SystemPackage(SystemPackageKind::Deb), "linux", "aarch64") => {
            Some(("flowloom-agent_", "-1_arm64.deb"))
        }
        (InstallStrategy::SystemPackage(SystemPackageKind::Rpm), "linux", "x86_64") => {
            Some(("flowloom-agent-", "-1.x86_64.rpm"))
        }
        (InstallStrategy::SystemPackage(SystemPackageKind::Rpm), "linux", "aarch64") => {
            Some(("flowloom-agent-", "-1.aarch64.rpm"))
        }
        (InstallStrategy::SystemPackage(SystemPackageKind::ArchPkg), "linux", "x86_64") => {
            Some(("flowloom-agent-", "-1-x86_64.pkg.tar.zst"))
        }
        (InstallStrategy::SystemPackage(SystemPackageKind::ArchPkg), "linux", "aarch64") => {
            Some(("flowloom-agent-", "-1-aarch64.pkg.tar.zst"))
        }
        _ => None,
    }
}

fn resolve_asset_and_checksum(
    sums_text: &str,
    expected_asset: ReleaseAsset,
    os: &'static str,
    arch: &'static str,
    target: &Version,
    strategy: InstallStrategy,
) -> Result<(ReleaseAsset, String), UpdateError> {
    match parse_sha256_for_asset(sums_text, &expected_asset.filename) {
        Ok(sha) => Ok((expected_asset, sha)),
        Err(UpdateError::ChecksumMissing { .. }) if !target.pre.is_empty() => {
            if let Some((prefix, suffix)) = expected_asset_pattern(os, arch, strategy) {
                for raw_line in sums_text.lines() {
                    let line = raw_line.trim();
                    if line.is_empty() || line.starts_with('#') {
                        continue;
                    }
                    let mut parts = line.splitn(2, char::is_whitespace);
                    let Some(hash_part) = parts.next() else {
                        continue;
                    };
                    let Some(rest) = parts.next() else {
                        continue;
                    };
                    let file_part = rest.trim().trim_start_matches('*').trim_start_matches("./");
                    if file_part.starts_with(prefix)
                        && file_part.ends_with(suffix)
                        && hash_part.len() == 64
                        && hash_part.bytes().all(|b| b.is_ascii_hexdigit())
                    {
                        return Ok((
                            ReleaseAsset {
                                filename: file_part.to_string(),
                                kind: expected_asset.kind,
                            },
                            hash_part.to_ascii_lowercase(),
                        ));
                    }
                }
            }
            Err(UpdateError::ChecksumMissing {
                asset: expected_asset.filename,
            })
        }
        Err(err) => Err(err),
    }
}

fn cli_binary_name(os: &str) -> &'static str {
    if os == "windows" {
        "flowloom.exe"
    } else {
        "flowloom"
    }
}

fn daemon_binary_name(os: &str) -> &'static str {
    if os == "windows" {
        "flowloomd.exe"
    } else {
        "flowloomd"
    }
}

fn parse_sha256_for_asset(sums_text: &str, asset_name: &str) -> Result<String, UpdateError> {
    for raw_line in sums_text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let mut parts = line.splitn(2, char::is_whitespace);
        let Some(hash_part) = parts.next() else {
            continue;
        };
        let Some(rest) = parts.next() else {
            continue;
        };
        let file_part = rest.trim().trim_start_matches('*').trim_start_matches("./");
        if file_part == asset_name
            && hash_part.len() == 64
            && hash_part.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return Ok(hash_part.to_ascii_lowercase());
        }
    }

    Err(UpdateError::ChecksumMissing {
        asset: asset_name.to_string(),
    })
}

fn verify_sha256(bytes: &[u8], expected_hex: &str, asset_name: &str) -> Result<(), UpdateError> {
    let digest = Sha256::digest(bytes);
    let actual_hex = digest
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect::<String>();
    if actual_hex != expected_hex {
        return Err(UpdateError::ChecksumMismatch {
            asset: asset_name.to_string(),
            expected: expected_hex.to_string(),
            actual: actual_hex,
        });
    }
    Ok(())
}

fn resolve_install_strategy(
    cli_path: &Path,
    os: &str,
    force: bool,
    system: &dyn SystemAdapter,
) -> Result<InstallStrategy, UpdateError> {
    if !force {
        if system.is_running_in_container() {
            return Err(UpdateError::ManagedInstall(
                "running inside a container; pull the latest ghcr.io/hualinox/flowloom-agent image instead (or pass --force to update in-place)".to_string(),
            ));
        }

        match detect_package_manager(cli_path) {
            Some(PackageManager::Homebrew) => {
                return Err(UpdateError::ManagedInstall(
                    "flowloom is managed by Homebrew; run 'brew upgrade flowloom-agent' (or pass --force to replace binaries directly)".to_string(),
                ));
            }
            Some(PackageManager::Scoop) => {
                return Err(UpdateError::ManagedInstall(
                    "flowloom is managed by Scoop; run 'scoop update flowloom-agent' (or pass --force to replace binaries directly)".to_string(),
                ));
            }
            Some(PackageManager::WinGet) => {
                return Err(UpdateError::ManagedInstall(
                    "flowloom is managed by WinGet; run 'winget upgrade HualiNox.FlowloomAgent' (or pass --force to replace binaries directly)".to_string(),
                ));
            }
            None => {}
        }
    }

    if let Some(kind) = system.detect_system_package(cli_path, os) {
        return Ok(InstallStrategy::SystemPackage(kind));
    }

    Ok(InstallStrategy::Archive)
}

fn check_install_permissions(
    targets: &InstallTargets,
    strategy: InstallStrategy,
    system: &dyn SystemAdapter,
) -> Result<(), UpdateError> {
    let install_dir = targets.cli_path.parent().ok_or_else(|| {
        io::Error::new(
            io::ErrorKind::NotFound,
            format!(
                "cannot resolve install directory for {}",
                targets.cli_path.display()
            ),
        )
    })?;

    match strategy {
        InstallStrategy::Archive => check_dir_writable(install_dir),
        InstallStrategy::SystemPackage(kind) => {
            if !system.is_privileged_for_system_package(kind) {
                let message = match kind {
                    SystemPackageKind::Deb
                    | SystemPackageKind::Rpm
                    | SystemPackageKind::ArchPkg => {
                        format!(
                            "updating system package ({}) requires root privileges; re-run with elevated privileges (e.g. 'sudo flowloom update')",
                            kind.label()
                        )
                    }
                    SystemPackageKind::WindowsMsi => {
                        "updating the Windows MSI installation requires Administrator privileges; run from an elevated Administrator terminal".to_string()
                    }
                };
                return Err(UpdateError::InsufficientPrivileges(message));
            }
            system.has_package_manager_tool(kind)?;
            check_dir_writable(install_dir)
        }
    }
}

fn check_dir_writable(dir: &Path) -> Result<(), UpdateError> {
    let probe = dir.join(format!(".flowloom.permcheck.{}.tmp", std::process::id()));
    match File::create(&probe) {
        Ok(file) => {
            drop(file);
            let _ = fs::remove_file(&probe);
            Ok(())
        }
        Err(err) => Err(map_dir_io_err(dir, err)),
    }
}

fn is_running_in_container() -> bool {
    let env_flag = env::var_os(IN_DOCKER_ENV).is_some_and(|v| v == "1" || v == "true");
    #[cfg(target_os = "linux")]
    {
        env_flag || Path::new("/.dockerenv").exists()
    }
    #[cfg(not(target_os = "linux"))]
    {
        env_flag
    }
}

fn detect_package_manager(cli_path: &Path) -> Option<PackageManager> {
    let normalized = cli_path
        .to_string_lossy()
        .replace('\\', "/")
        .to_ascii_lowercase();
    if normalized.contains("/cellar/flowloom-agent/") {
        return Some(PackageManager::Homebrew);
    }
    if normalized.contains("/scoop/apps/flowloom-agent/") {
        return Some(PackageManager::Scoop);
    }
    if normalized.contains("/winget/packages/hualinox.flowloomagent") {
        return Some(PackageManager::WinGet);
    }
    None
}

fn detect_system_package_kind(cli_path: &Path, os: &str) -> Option<SystemPackageKind> {
    match os {
        "linux" => {
            #[cfg(target_os = "linux")]
            {
                detect_linux_system_package(cli_path)
            }
            #[cfg(not(target_os = "linux"))]
            {
                let _ = cli_path;
                None
            }
        }
        "windows" => {
            #[cfg(windows)]
            {
                detect_windows_msi_install(cli_path)
            }
            #[cfg(not(windows))]
            {
                if looks_like_windows_msi_path(cli_path) {
                    Some(SystemPackageKind::WindowsMsi)
                } else {
                    None
                }
            }
        }
        _ => None,
    }
}

fn looks_like_windows_msi_path(cli_path: &Path) -> bool {
    let normalized = cli_path
        .to_string_lossy()
        .replace('\\', "/")
        .to_ascii_lowercase();
    normalized.ends_with("/program files/flowloom/flowloom.exe")
        || normalized.ends_with("/program files (x86)/flowloom/flowloom.exe")
}

#[cfg(any(target_os = "linux", test))]
fn parse_dpkg_query_owner(stdout: &str) -> Option<SystemPackageKind> {
    for line in stdout.lines() {
        let Some((pkg_part, _)) = line.split_once(':') else {
            continue;
        };
        let pkg_name = pkg_part.split(',').next()?.trim();
        let pkg_base = pkg_name.split(':').next().unwrap_or(pkg_name);
        if pkg_base == "flowloom-agent" {
            return Some(SystemPackageKind::Deb);
        }
    }
    None
}

#[cfg(any(target_os = "linux", test))]
fn parse_rpm_owner(stdout: &str) -> Option<SystemPackageKind> {
    let trimmed = stdout.trim();
    if trimmed == "flowloom-agent" {
        Some(SystemPackageKind::Rpm)
    } else {
        None
    }
}

#[cfg(any(target_os = "linux", test))]
fn parse_pacman_owner(stdout: &str) -> Option<SystemPackageKind> {
    let trimmed = stdout.trim();
    if trimmed == "flowloom-agent" || trimmed == "flowloom-agent-bin" {
        Some(SystemPackageKind::ArchPkg)
    } else {
        None
    }
}

#[cfg(target_os = "linux")]
fn detect_linux_system_package(cli_path: &Path) -> Option<SystemPackageKind> {
    let mut candidate_paths = vec![cli_path.to_path_buf()];
    if let Ok(raw_exe) = env::current_exe()
        && raw_exe != cli_path
    {
        candidate_paths.push(raw_exe);
    }

    for candidate in candidate_paths {
        if find_executable("dpkg-query").is_some()
            && let Ok(output) = Command::new("dpkg-query")
                .arg("-S")
                .arg(&candidate)
                .output()
            && output.status.success()
            && let Some(kind) = parse_dpkg_query_owner(&String::from_utf8_lossy(&output.stdout))
        {
            return Some(kind);
        }

        if find_executable("rpm").is_some()
            && let Ok(output) = Command::new("rpm")
                .args(["-qf", "--qf", "%{NAME}\n"])
                .arg(&candidate)
                .output()
            && output.status.success()
            && let Some(kind) = parse_rpm_owner(&String::from_utf8_lossy(&output.stdout))
        {
            return Some(kind);
        }

        if find_executable("pacman").is_some()
            && let Ok(output) = Command::new("pacman").arg("-Qoq").arg(&candidate).output()
            && output.status.success()
            && let Some(kind) = parse_pacman_owner(&String::from_utf8_lossy(&output.stdout))
        {
            return Some(kind);
        }
    }

    None
}

#[cfg(windows)]
fn detect_windows_msi_install(cli_path: &Path) -> Option<SystemPackageKind> {
    if looks_like_windows_msi_path(cli_path) {
        return Some(SystemPackageKind::WindowsMsi);
    }
    if let Ok(program_files) = env::var("ProgramFiles") {
        let default_msi_cli = PathBuf::from(program_files)
            .join("Flowloom")
            .join("flowloom.exe");
        if cli_path
            .to_string_lossy()
            .eq_ignore_ascii_case(&default_msi_cli.to_string_lossy())
        {
            return Some(SystemPackageKind::WindowsMsi);
        }
    }
    if find_windows_msi_product_code().is_some()
        && let Some(parent) = cli_path.parent()
        && parent
            .file_name()
            .is_some_and(|name| name.eq_ignore_ascii_case("Flowloom"))
    {
        return Some(SystemPackageKind::WindowsMsi);
    }
    None
}

#[cfg(any(windows, test))]
fn parse_msi_product_code_from_reg_output(stdout: &str) -> Option<String> {
    for raw_line in stdout.lines() {
        let line = raw_line.trim();
        if !line.starts_with("HKEY_") {
            continue;
        }
        let Some(subkey) = line.rsplit('\\').next() else {
            continue;
        };
        if subkey.starts_with('{') && subkey.ends_with('}') && subkey.len() == 38 {
            return Some(subkey.to_string());
        }
    }
    None
}

#[cfg(windows)]
fn find_windows_msi_product_code() -> Option<String> {
    for root in [
        r"HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall",
        r"HKLM\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall",
    ] {
        let Ok(output) = Command::new("reg.exe")
            .args(["query", root, "/s", "/f", "Flowloom Agent", "/e", "/d"])
            .output()
        else {
            continue;
        };
        if !output.status.success() {
            continue;
        }
        if let Some(code) =
            parse_msi_product_code_from_reg_output(&String::from_utf8_lossy(&output.stdout))
        {
            let key = format!(r"{root}\{code}");
            if let Ok(ver_out) = Command::new("reg.exe")
                .args(["query", &key, "/v", "WindowsInstaller"])
                .output()
                && ver_out.status.success()
                && String::from_utf8_lossy(&ver_out.stdout).contains("0x1")
            {
                return Some(code);
            }
        }
    }
    None
}

fn is_effective_root() -> bool {
    #[cfg(unix)]
    {
        unsafe { libc::geteuid() == 0 }
    }
    #[cfg(not(unix))]
    {
        false
    }
}

#[cfg(windows)]
fn is_windows_elevated() -> bool {
    use std::mem::size_of;
    use std::ptr;
    use windows_sys::Win32::Foundation::{CloseHandle, HANDLE};
    use windows_sys::Win32::Security::{
        GetTokenInformation, TOKEN_ELEVATION, TOKEN_QUERY, TokenElevation,
    };
    use windows_sys::Win32::System::Threading::{GetCurrentProcess, OpenProcessToken};

    unsafe {
        let mut token: HANDLE = ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return false;
        }
        let mut elevation = TOKEN_ELEVATION { TokenIsElevated: 0 };
        let mut return_len = 0u32;
        let ok = GetTokenInformation(
            token,
            TokenElevation,
            (&mut elevation as *mut TOKEN_ELEVATION).cast(),
            size_of::<TOKEN_ELEVATION>() as u32,
            &mut return_len,
        );
        CloseHandle(token);
        ok != 0 && elevation.TokenIsElevated != 0
    }
}

#[cfg(not(windows))]
fn is_windows_elevated() -> bool {
    false
}

fn find_executable(name: &str) -> Option<PathBuf> {
    if let Some(path_env) = env::var_os("PATH") {
        for dir in env::split_paths(&path_env) {
            let candidate = dir.join(name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    #[cfg(unix)]
    {
        for dir in ["/usr/local/bin", "/usr/bin", "/bin", "/usr/sbin", "/sbin"] {
            let candidate = Path::new(dir).join(name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    #[cfg(windows)]
    {
        if let Some(windir) = env::var_os("SystemRoot") {
            let candidate = PathBuf::from(windir).join("System32").join(name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    None
}

fn create_package_staging_dir(kind: SystemPackageKind) -> Result<PathBuf, UpdateError> {
    let dir = env::temp_dir().join(format!(
        "flowloom-update-{}-{}",
        kind.label(),
        std::process::id()
    ));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir)?;

    #[cfg(unix)]
    if kind == SystemPackageKind::Deb {
        use std::os::unix::fs::PermissionsExt;
        // apt-get 的 _apt 沙箱用户在读取本地 .deb 时需穿越临时目录。
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o755))?;
    }

    Ok(dir)
}

fn write_staged_package(
    path: &Path,
    bytes: &[u8],
    kind: SystemPackageKind,
) -> Result<(), UpdateError> {
    let mut file = File::create(path)?;
    file.write_all(bytes)?;
    file.sync_all()?;

    #[cfg(unix)]
    if kind == SystemPackageKind::Deb {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o644))?;
    }
    #[cfg(not(unix))]
    let _ = kind;

    Ok(())
}

fn run_package_command(mut cmd: Command, display: String) -> Result<(), UpdateError> {
    let output = cmd
        .output()
        .map_err(|err| UpdateError::PackageManagerFailed {
            command: display.clone(),
            details: err.to_string(),
        })?;
    if output.status.success() {
        return Ok(());
    }
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    let details = match (stderr.is_empty(), stdout.is_empty()) {
        (false, _) => stderr,
        (true, false) => stdout,
        (true, true) => format!("exited with status {}", output.status),
    };
    Err(UpdateError::PackageManagerFailed {
        command: display,
        details,
    })
}

fn install_deb_package(package_path: &Path) -> Result<(), UpdateError> {
    if let Some(apt_get) = find_executable("apt-get") {
        let mut cmd = Command::new(apt_get);
        cmd.env("DEBIAN_FRONTEND", "noninteractive")
            .args(["install", "-y", "--allow-downgrades"])
            .arg(package_path);
        return run_package_command(
            cmd,
            format!(
                "apt-get install -y --allow-downgrades {}",
                package_path.display()
            ),
        );
    }

    let dpkg = find_executable("dpkg").ok_or_else(|| UpdateError::MissingPackageManager {
        tool: "apt-get",
        reason: "neither 'apt-get' nor 'dpkg' is available on PATH".to_string(),
    })?;
    let mut cmd = Command::new(dpkg);
    cmd.env("DEBIAN_FRONTEND", "noninteractive")
        .arg("-i")
        .arg(package_path);
    run_package_command(cmd, format!("dpkg -i {}", package_path.display()))
}

fn install_rpm_package(
    package_path: &Path,
    current: &Version,
    target: &Version,
) -> Result<(), UpdateError> {
    let ord = compare_rpm_versions(current, target);
    if let Some(mgr) = find_executable("dnf").or_else(|| find_executable("yum")) {
        let subcmd = match ord {
            std::cmp::Ordering::Greater => "downgrade",
            std::cmp::Ordering::Equal => "reinstall",
            std::cmp::Ordering::Less => "install",
        };
        let mgr_name = mgr
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("dnf")
            .to_string();
        let mut cmd = Command::new(&mgr);
        cmd.args([subcmd, "-y"]).arg(package_path);
        return run_package_command(
            cmd,
            format!("{mgr_name} {subcmd} -y {}", package_path.display()),
        );
    }

    let rpm = find_executable("rpm").ok_or_else(|| UpdateError::MissingPackageManager {
        tool: "dnf",
        reason: "none of 'dnf', 'yum', or 'rpm' is available on PATH".to_string(),
    })?;
    let mut cmd = Command::new(rpm);
    cmd.arg("-Uvh");
    match ord {
        std::cmp::Ordering::Greater => {
            cmd.arg("--oldpackage");
        }
        std::cmp::Ordering::Equal => {
            cmd.arg("--replacepkgs");
        }
        std::cmp::Ordering::Less => {}
    }
    cmd.arg(package_path);
    run_package_command(cmd, format!("rpm -Uvh {}", package_path.display()))
}

fn install_arch_package(package_path: &Path) -> Result<(), UpdateError> {
    let pacman = find_executable("pacman").ok_or_else(|| UpdateError::MissingPackageManager {
        tool: "pacman",
        reason: "'pacman' is not available on PATH".to_string(),
    })?;
    let mut cmd = Command::new(pacman);
    cmd.args(["-U", "--noconfirm"]).arg(package_path);
    run_package_command(
        cmd,
        format!("pacman -U --noconfirm {}", package_path.display()),
    )
}

#[cfg(windows)]
fn install_windows_msi_package(
    package_path: &Path,
    targets: &InstallTargets,
    current: &Version,
    target: &Version,
) -> Result<(), UpdateError> {
    let msiexec = find_executable("msiexec.exe")
        .or_else(|| find_executable("msiexec"))
        .ok_or_else(|| UpdateError::MissingPackageManager {
            tool: "msiexec.exe",
            reason: "'msiexec.exe' is not available on PATH".to_string(),
        })?;
    let install_dir = targets.cli_path.parent().ok_or_else(|| {
        io::Error::new(
            io::ErrorKind::NotFound,
            format!(
                "cannot resolve install directory for {}",
                targets.cli_path.display()
            ),
        )
    })?;

    cleanup_stale_files(install_dir);

    let pid = std::process::id();
    let cli_backup = install_dir.join(format!(".flowloom.old.{pid}"));
    let daemon_backup = install_dir.join(format!(".flowloomd.old.{pid}"));

    // Windows 禁止直接覆写运行中的 exe，但允许在同目录内改名移开，避免 msiexec 触发文件占用锁或重启提示。
    let moved_cli = if targets.cli_path.exists() {
        let _ = fs::remove_file(&cli_backup);
        fs::rename(&targets.cli_path, &cli_backup)
            .map_err(|err| map_dir_io_err(install_dir, err))?;
        true
    } else {
        false
    };
    let moved_daemon = if targets.daemon_path.exists() {
        let _ = fs::remove_file(&daemon_backup);
        match fs::rename(&targets.daemon_path, &daemon_backup) {
            Ok(()) => true,
            Err(err) => {
                if moved_cli {
                    let _ = fs::rename(&cli_backup, &targets.cli_path);
                }
                return Err(map_dir_io_err(install_dir, err));
            }
        }
    } else {
        false
    };

    let installed_product = find_windows_msi_product_code();
    let mut install_result: Result<(), UpdateError> = Ok(());

    let needs_uninstall_first = target != current
        && (target.major, target.minor, target.patch)
            <= (current.major, current.minor, current.patch);
    if needs_uninstall_first
        && let Some(ref product_code) = installed_product
    {
        let mut uninstall_cmd = Command::new(&msiexec);
        uninstall_cmd.args(["/x", product_code, "/qn", "/norestart"]);
        if let Err(err) = run_msiexec_command(
            uninstall_cmd,
            format!("msiexec.exe /x {product_code} /qn /norestart"),
            &[0, 1605, 3010],
        ) {
            install_result = Err(err);
        }
    }

    if install_result.is_ok() {
        let mut install_cmd = Command::new(&msiexec);
        install_cmd.arg("/i").arg(package_path);
        let mut display = format!("msiexec.exe /i {} /qn /norestart", package_path.display());
        if target == current && installed_product.is_some() {
            install_cmd.args(["REINSTALL=ALL", "REINSTALLMODE=vomus"]);
            display = format!(
                "msiexec.exe /i {} REINSTALL=ALL REINSTALLMODE=vomus /qn /norestart",
                package_path.display()
            );
        }
        install_cmd.args(["/qn", "/norestart"]);
        install_result = run_msiexec_command(install_cmd, display, &[0, 3010]);
    }

    if let Err(err) = install_result {
        if moved_daemon && !targets.daemon_path.exists() {
            let _ = fs::rename(&daemon_backup, &targets.daemon_path);
        }
        if moved_cli && !targets.cli_path.exists() {
            let _ = fs::rename(&cli_backup, &targets.cli_path);
        }
        return Err(err);
    }

    if moved_cli {
        let _ = fs::remove_file(&cli_backup);
    }
    if moved_daemon {
        let _ = fs::remove_file(&daemon_backup);
    }

    Ok(())
}

#[cfg(not(windows))]
fn install_windows_msi_package(
    _package_path: &Path,
    _targets: &InstallTargets,
    _current: &Version,
    _target: &Version,
) -> Result<(), UpdateError> {
    Err(UpdateError::UnsupportedPlatform {
        os: env::consts::OS,
        arch: env::consts::ARCH,
    })
}

#[cfg(windows)]
fn run_msiexec_command(
    mut cmd: Command,
    display: String,
    allowed_codes: &[i32],
) -> Result<(), UpdateError> {
    let output = cmd
        .output()
        .map_err(|err| UpdateError::PackageManagerFailed {
            command: display.clone(),
            details: err.to_string(),
        })?;
    if output.status.success()
        || output
            .status
            .code()
            .is_some_and(|code| allowed_codes.contains(&code))
    {
        return Ok(());
    }
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    let details = match (stderr.is_empty(), stdout.is_empty()) {
        (false, _) => stderr,
        (true, false) => stdout,
        (true, true) => format!("exited with status {}", output.status),
    };
    Err(UpdateError::PackageManagerFailed {
        command: display,
        details,
    })
}

fn check_systemd_service_active() -> bool {
    #[cfg(target_os = "linux")]
    {
        let Some(systemctl) = find_executable("systemctl") else {
            return false;
        };
        if !Path::new("/run/systemd/system").is_dir() {
            return false;
        }
        Command::new(systemctl)
            .args(["is-active", "--quiet", "flowloomd.service"])
            .status()
            .is_ok_and(|s| s.success())
    }
    #[cfg(not(target_os = "linux"))]
    {
        false
    }
}

struct ExtractedBinaries {
    cli: Vec<u8>,
    daemon: Option<Vec<u8>>,
}

fn extract_binaries(
    archive_bytes: &[u8],
    asset: &ReleaseAsset,
    os: &str,
    need_daemon: bool,
) -> Result<ExtractedBinaries, UpdateError> {
    let cli_name = cli_binary_name(os);
    let daemon_name = daemon_binary_name(os);
    let mut cli_bytes = None;
    let mut daemon_bytes = None;

    match asset.kind {
        AssetKind::TarGz => {
            let decoder = GzDecoder::new(Cursor::new(archive_bytes));
            let mut archive = Archive::new(decoder);
            let entries = archive.entries().map_err(|err| UpdateError::Archive {
                archive: asset.filename.clone(),
                reason: err.to_string(),
            })?;
            for entry in entries {
                let mut entry = entry.map_err(|err| UpdateError::Archive {
                    archive: asset.filename.clone(),
                    reason: err.to_string(),
                })?;
                if !entry.header().entry_type().is_file() {
                    continue;
                }
                let path = entry.path().map_err(|err| UpdateError::Archive {
                    archive: asset.filename.clone(),
                    reason: err.to_string(),
                })?;
                let Some(file_name) = path.file_name().and_then(|n| n.to_str()) else {
                    continue;
                };
                if file_name == cli_name {
                    let mut buf = Vec::new();
                    entry.read_to_end(&mut buf)?;
                    cli_bytes = Some(buf);
                } else if need_daemon && file_name == daemon_name {
                    let mut buf = Vec::new();
                    entry.read_to_end(&mut buf)?;
                    daemon_bytes = Some(buf);
                }
            }
        }
        AssetKind::Zip => {
            let mut zip = ZipArchive::new(Cursor::new(archive_bytes)).map_err(|err| {
                UpdateError::Archive {
                    archive: asset.filename.clone(),
                    reason: err.to_string(),
                }
            })?;
            for i in 0..zip.len() {
                let mut entry = zip.by_index(i).map_err(|err| UpdateError::Archive {
                    archive: asset.filename.clone(),
                    reason: err.to_string(),
                })?;
                if !entry.is_file() {
                    continue;
                }
                let Some(enclosed) = entry.enclosed_name() else {
                    continue;
                };
                let Some(file_name) = enclosed.file_name().and_then(|n| n.to_str()) else {
                    continue;
                };
                if file_name == cli_name {
                    let mut buf = Vec::new();
                    entry.read_to_end(&mut buf)?;
                    cli_bytes = Some(buf);
                } else if need_daemon && file_name == daemon_name {
                    let mut buf = Vec::new();
                    entry.read_to_end(&mut buf)?;
                    daemon_bytes = Some(buf);
                }
            }
        }
        AssetKind::Deb | AssetKind::Rpm | AssetKind::ArchPkg | AssetKind::Msi => {
            return Err(UpdateError::Archive {
                archive: asset.filename.clone(),
                reason: "expected archive payload rather than system installer package".to_string(),
            });
        }
    }

    let cli = cli_bytes.ok_or_else(|| UpdateError::MissingBinary {
        archive: asset.filename.clone(),
        binary: cli_name.to_string(),
    })?;

    let daemon = if need_daemon {
        Some(daemon_bytes.ok_or_else(|| UpdateError::MissingBinary {
            archive: asset.filename.clone(),
            binary: daemon_name.to_string(),
        })?)
    } else {
        None
    };

    Ok(ExtractedBinaries { cli, daemon })
}

struct CleanupGuard(Vec<PathBuf>);

impl Drop for CleanupGuard {
    fn drop(&mut self) {
        for path in &self.0 {
            let _ = fs::remove_file(path);
        }
    }
}

struct DirCleanupGuard(PathBuf);

impl Drop for DirCleanupGuard {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn install_binaries_from_archive(
    archive_bytes: &[u8],
    asset: &ReleaseAsset,
    os: &str,
    targets: &InstallTargets,
    update_daemon: bool,
) -> Result<(), UpdateError> {
    let extracted = extract_binaries(archive_bytes, asset, os, update_daemon)?;
    let install_dir = targets.cli_path.parent().ok_or_else(|| {
        io::Error::new(
            io::ErrorKind::NotFound,
            format!(
                "cannot resolve install directory for {}",
                targets.cli_path.display()
            ),
        )
    })?;

    cleanup_stale_files(install_dir);

    let pid = std::process::id();
    let cli_stage = install_dir.join(format!(".flowloom.update.{pid}.tmp"));
    let daemon_stage = install_dir.join(format!(".flowloomd.update.{pid}.tmp"));
    let cli_backup = install_dir.join(format!(".flowloom.old.{pid}"));
    let daemon_backup = install_dir.join(format!(".flowloomd.old.{pid}"));

    let mut temp_guard = CleanupGuard(vec![cli_stage.clone()]);
    write_staged_binary(&cli_stage, &extracted.cli, install_dir)?;

    if let Some(ref daemon_bytes) = extracted.daemon {
        temp_guard.0.push(daemon_stage.clone());
        write_staged_binary(&daemon_stage, daemon_bytes, install_dir)?;
    }

    replace_binaries(
        install_dir,
        &targets.cli_path,
        &cli_stage,
        &cli_backup,
        extracted.daemon.is_some().then_some((
            targets.daemon_path.as_path(),
            daemon_stage.as_path(),
            daemon_backup.as_path(),
        )),
    )?;

    temp_guard.0.clear();
    Ok(())
}

fn cleanup_stale_files(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        let is_stale = (name_str.starts_with(".flowloom.") || name_str.starts_with(".flowloomd."))
            && (name_str.contains(".old.") || name_str.ends_with(".tmp"));
        if is_stale {
            let _ = fs::remove_file(entry.path());
        }
    }
}

fn write_staged_binary(
    stage_path: &Path,
    bytes: &[u8],
    install_dir: &Path,
) -> Result<(), UpdateError> {
    let mut file = File::create(stage_path).map_err(|err| map_dir_io_err(install_dir, err))?;
    file.write_all(bytes)
        .map_err(|err| map_dir_io_err(install_dir, err))?;
    file.sync_all()
        .map_err(|err| map_dir_io_err(install_dir, err))?;

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(stage_path, fs::Permissions::from_mode(0o755))
            .map_err(|err| map_dir_io_err(install_dir, err))?;
    }

    Ok(())
}

fn replace_binaries(
    install_dir: &Path,
    cli_target: &Path,
    cli_stage: &Path,
    cli_backup: &Path,
    daemon: Option<(&Path, &Path, &Path)>,
) -> Result<(), UpdateError> {
    #[cfg(unix)]
    {
        let has_cli_backup = if cli_target.exists() {
            fs::hard_link(cli_target, cli_backup).is_ok()
        } else {
            false
        };

        if let Err(err) = fs::rename(cli_stage, cli_target) {
            if has_cli_backup {
                let _ = fs::remove_file(cli_backup);
            }
            return Err(map_dir_io_err(install_dir, err));
        }

        if let Some((daemon_target, daemon_stage, _)) = daemon
            && let Err(err) = fs::rename(daemon_stage, daemon_target)
        {
            if has_cli_backup {
                let _ = fs::rename(cli_backup, cli_target);
            }
            return Err(map_dir_io_err(install_dir, err));
        }

        if has_cli_backup {
            let _ = fs::remove_file(cli_backup);
        }
        Ok(())
    }

    #[cfg(windows)]
    {
        let moved_old_cli = if cli_target.exists() {
            let _ = fs::remove_file(cli_backup);
            fs::rename(cli_target, cli_backup).map_err(|err| map_dir_io_err(install_dir, err))?;
            true
        } else {
            false
        };

        if let Err(err) = fs::rename(cli_stage, cli_target) {
            if moved_old_cli {
                let _ = fs::rename(cli_backup, cli_target);
            }
            return Err(map_dir_io_err(install_dir, err));
        }

        if let Some((daemon_target, daemon_stage, daemon_backup)) = daemon {
            let moved_old_daemon = if daemon_target.exists() {
                let _ = fs::remove_file(daemon_backup);
                if let Err(err) = fs::rename(daemon_target, daemon_backup) {
                    if moved_old_cli {
                        let _ = fs::rename(cli_backup, cli_target);
                    }
                    return Err(map_dir_io_err(install_dir, err));
                }
                true
            } else {
                false
            };

            if let Err(err) = fs::rename(daemon_stage, daemon_target) {
                if moved_old_daemon {
                    let _ = fs::rename(daemon_backup, daemon_target);
                }
                if moved_old_cli {
                    let _ = fs::rename(cli_backup, cli_target);
                }
                return Err(map_dir_io_err(install_dir, err));
            }
        }

        Ok(())
    }
}

fn map_dir_io_err(dir: &Path, err: io::Error) -> UpdateError {
    if err.kind() == io::ErrorKind::PermissionDenied {
        UpdateError::PermissionDenied {
            path: dir.to_path_buf(),
            source: err,
        }
    } else {
        UpdateError::Io(err)
    }
}

async fn restart_running_daemon(addr: &IpcAddr) -> Result<DaemonRestartOutcome, UpdateError> {
    let previous_pid = match send_request(addr, &IpcRequest::Restart).await {
        Ok(IpcResponse::Restarting { pid }) => pid,
        Ok(IpcResponse::Error { error }) => return Err(UpdateError::DaemonRestart(error)),
        Ok(other) => {
            return Err(UpdateError::DaemonRestart(format!(
                "unexpected IPC response: {other:?}"
            )));
        }
        Err(IpcClientError::ConnectDaemon { .. }) => return Ok(DaemonRestartOutcome::NotRunning),
        Err(err) => return Err(UpdateError::DaemonRestart(err.to_string())),
    };

    for _ in 0..DAEMON_RESTART_POLL_ATTEMPTS {
        tokio::time::sleep(DAEMON_RESTART_POLL_INTERVAL).await;
        if let Ok(IpcResponse::Pong) = send_request(addr, &IpcRequest::Ping).await {
            return Ok(DaemonRestartOutcome::Restarted { previous_pid });
        }
    }

    Ok(DaemonRestartOutcome::StillRestarting { previous_pid })
}

async fn wait_for_daemon_ready(addr: &IpcAddr) {
    for _ in 0..DAEMON_RESTART_POLL_ATTEMPTS {
        if let Ok(IpcResponse::Pong) = send_request(addr, &IpcRequest::Ping).await {
            return;
        }
        tokio::time::sleep(DAEMON_RESTART_POLL_INTERVAL).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use agent_core::IpcListener;
    use std::io::Write;
    use std::sync::Mutex;
    use std::sync::atomic::{AtomicBool, Ordering};
    use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
    use tokio::net::TcpListener;

    struct FakeSystemAdapter {
        in_container: bool,
        system_package: Option<SystemPackageKind>,
        privileged: bool,
        tool_ok: bool,
        systemd_active: bool,
        installed_packages: Mutex<Vec<(SystemPackageKind, String, Vec<u8>)>>,
    }

    impl FakeSystemAdapter {
        fn archive_default() -> Self {
            Self {
                in_container: false,
                system_package: None,
                privileged: true,
                tool_ok: true,
                systemd_active: false,
                installed_packages: Mutex::new(Vec::new()),
            }
        }
    }

    impl SystemAdapter for FakeSystemAdapter {
        fn is_running_in_container(&self) -> bool {
            self.in_container
        }

        fn detect_system_package(&self, _cli_path: &Path, _os: &str) -> Option<SystemPackageKind> {
            self.system_package
        }

        fn is_privileged_for_system_package(&self, _kind: SystemPackageKind) -> bool {
            self.privileged
        }

        fn has_package_manager_tool(&self, kind: SystemPackageKind) -> Result<(), UpdateError> {
            if self.tool_ok {
                Ok(())
            } else {
                Err(UpdateError::MissingPackageManager {
                    tool: kind.label(),
                    reason: "mock missing tool".to_string(),
                })
            }
        }

        fn install_system_package(
            &self,
            kind: SystemPackageKind,
            package_path: &Path,
            _targets: &InstallTargets,
            _current: &Version,
            _target: &Version,
        ) -> Result<(), UpdateError> {
            let bytes = fs::read(package_path)?;
            let name = package_path
                .file_name()
                .and_then(|n| n.to_str())
                .unwrap_or_default()
                .to_string();
            self.installed_packages
                .lock()
                .unwrap()
                .push((kind, name, bytes));
            Ok(())
        }

        fn is_systemd_service_active(&self) -> bool {
            self.systemd_active
        }
    }

    #[test]
    fn parses_versions_with_or_without_prefix() {
        assert_eq!(parse_version("1.0.2").unwrap(), Version::new(1, 0, 2));
        assert_eq!(parse_version(" v1.0.2 ").unwrap(), Version::new(1, 0, 2));
        assert_eq!(parse_version("V2.1.0-rc.1").unwrap().major, 2);
        assert!(matches!(
            parse_version("not-a-version"),
            Err(UpdateError::InvalidVersion(_))
        ));
    }

    #[test]
    fn resolves_archive_and_system_package_asset_filenames() {
        let ver = Version::new(1, 0, 2);
        assert_eq!(
            resolve_release_asset("linux", "x86_64", &ver, InstallStrategy::Archive).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-linux-x86_64.tar.gz".to_string(),
                kind: AssetKind::TarGz,
            }
        );
        assert_eq!(
            resolve_release_asset("linux", "aarch64", &ver, InstallStrategy::Archive).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-linux-arm64.tar.gz".to_string(),
                kind: AssetKind::TarGz,
            }
        );
        assert_eq!(
            resolve_release_asset("macos", "aarch64", &ver, InstallStrategy::Archive).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-macos-arm64.tar.gz".to_string(),
                kind: AssetKind::TarGz,
            }
        );
        assert_eq!(
            resolve_release_asset("macos", "x86_64", &ver, InstallStrategy::Archive).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-macos-x86_64.tar.gz".to_string(),
                kind: AssetKind::TarGz,
            }
        );
        assert_eq!(
            resolve_release_asset("windows", "x86_64", &ver, InstallStrategy::Archive).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-windows-x86_64.zip".to_string(),
                kind: AssetKind::Zip,
            }
        );

        assert_eq!(
            resolve_release_asset(
                "linux",
                "x86_64",
                &ver,
                InstallStrategy::SystemPackage(SystemPackageKind::Deb)
            )
            .unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent_1.0.2-1_amd64.deb".to_string(),
                kind: AssetKind::Deb,
            }
        );
        assert_eq!(
            resolve_release_asset(
                "linux",
                "aarch64",
                &ver,
                InstallStrategy::SystemPackage(SystemPackageKind::Deb)
            )
            .unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent_1.0.2-1_arm64.deb".to_string(),
                kind: AssetKind::Deb,
            }
        );
        assert_eq!(
            resolve_release_asset(
                "linux",
                "x86_64",
                &ver,
                InstallStrategy::SystemPackage(SystemPackageKind::Rpm)
            )
            .unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-1.x86_64.rpm".to_string(),
                kind: AssetKind::Rpm,
            }
        );
        assert_eq!(
            resolve_release_asset(
                "linux",
                "aarch64",
                &ver,
                InstallStrategy::SystemPackage(SystemPackageKind::ArchPkg)
            )
            .unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-1-aarch64.pkg.tar.zst".to_string(),
                kind: AssetKind::ArchPkg,
            }
        );
        assert_eq!(
            resolve_release_asset(
                "windows",
                "x86_64",
                &ver,
                InstallStrategy::SystemPackage(SystemPackageKind::WindowsMsi)
            )
            .unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-windows-x86_64.msi".to_string(),
                kind: AssetKind::Msi,
            }
        );

        assert!(matches!(
            resolve_release_asset("freebsd", "x86_64", &ver, InstallStrategy::Archive),
            Err(UpdateError::UnsupportedPlatform { .. })
        ));
    }

    #[test]
    fn parses_linux_and_windows_package_manager_outputs() {
        assert_eq!(
            parse_dpkg_query_owner("flowloom-agent: /usr/bin/flowloom\n"),
            Some(SystemPackageKind::Deb)
        );
        assert_eq!(
            parse_dpkg_query_owner("flowloom-agent:amd64: /usr/bin/flowloom\n"),
            Some(SystemPackageKind::Deb)
        );
        assert_eq!(parse_dpkg_query_owner("bash: /usr/bin/bash\n"), None);

        assert_eq!(
            parse_rpm_owner("flowloom-agent\n"),
            Some(SystemPackageKind::Rpm)
        );
        assert_eq!(parse_rpm_owner("other-pkg\n"), None);

        assert_eq!(
            parse_pacman_owner("flowloom-agent\n"),
            Some(SystemPackageKind::ArchPkg)
        );
        assert_eq!(
            parse_pacman_owner("flowloom-agent-bin\n"),
            Some(SystemPackageKind::ArchPkg)
        );
        assert_eq!(parse_pacman_owner("coreutils\n"), None);

        assert_eq!(
            parse_msi_product_code_from_reg_output(
                "\nHKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{12345678-1234-1234-1234-1234567890AB}\n    DisplayName    REG_SZ    Flowloom Agent\n"
            ),
            Some("{12345678-1234-1234-1234-1234567890AB}".to_string())
        );
        assert!(looks_like_windows_msi_path(Path::new(
            r"C:\Program Files\Flowloom\flowloom.exe"
        )));
        assert!(!looks_like_windows_msi_path(Path::new(
            r"C:\Users\alice\AppData\Local\Flowloom\bin\flowloom.exe"
        )));
    }

    #[test]
    fn parses_and_verifies_sha256sums() {
        let data = b"hello flowloom binary";
        let expected = Sha256::digest(data)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let sums = format!(
            "{expected}  flowloom-agent-1.0.2-linux-x86_64.tar.gz\n\
             0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef *./flowloom-agent-1.0.2-windows-x86_64.zip\n"
        );

        assert_eq!(
            parse_sha256_for_asset(&sums, "flowloom-agent-1.0.2-linux-x86_64.tar.gz").unwrap(),
            expected
        );
        assert_eq!(
            parse_sha256_for_asset(&sums, "flowloom-agent-1.0.2-windows-x86_64.zip").unwrap(),
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        );
        assert!(matches!(
            parse_sha256_for_asset(&sums, "missing.tar.gz"),
            Err(UpdateError::ChecksumMissing { .. })
        ));

        verify_sha256(data, &expected, "flowloom-agent-1.0.2-linux-x86_64.tar.gz").unwrap();
        assert!(matches!(
            verify_sha256(
                b"tampered",
                &expected,
                "flowloom-agent-1.0.2-linux-x86_64.tar.gz"
            ),
            Err(UpdateError::ChecksumMismatch { .. })
        ));
    }

    #[test]
    fn detects_managed_install_paths() {
        assert_eq!(
            detect_package_manager(Path::new(
                "/opt/homebrew/Cellar/flowloom-agent/1.0.2/bin/flowloom"
            )),
            Some(PackageManager::Homebrew)
        );
        assert_eq!(
            detect_package_manager(Path::new(
                r"C:\Users\alice\scoop\apps\flowloom-agent\1.0.2\flowloom.exe"
            )),
            Some(PackageManager::Scoop)
        );
        assert_eq!(
            detect_package_manager(Path::new(
                r"C:\Users\alice\AppData\Local\Microsoft\WinGet\Packages\HualiNox.FlowloomAgent_Microsoft.Winget.Source_8wekyb3d8bbwe\flowloom.exe"
            )),
            Some(PackageManager::WinGet)
        );
        assert_eq!(
            detect_package_manager(Path::new("/usr/local/bin/flowloom")),
            None
        );
    }

    fn build_tar_gz(files: &[(&str, &[u8])]) -> Vec<u8> {
        let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        {
            let mut builder = tar::Builder::new(&mut gz);
            for (name, content) in files {
                let mut header = tar::Header::new_gnu();
                header.set_size(content.len() as u64);
                header.set_mode(0o755);
                header.set_cksum();
                builder.append_data(&mut header, *name, *content).unwrap();
            }
            builder.finish().unwrap();
        }
        gz.finish().unwrap()
    }

    fn build_zip(files: &[(&str, &[u8])]) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = zip::ZipWriter::new(&mut cursor);
            let options = zip::write::SimpleFileOptions::default();
            for (name, content) in files {
                writer.start_file(*name, options).unwrap();
                writer.write_all(content).unwrap();
            }
            writer.finish().unwrap();
        }
        cursor.into_inner()
    }

    #[test]
    fn extracts_and_installs_tar_gz_and_zip_archives() {
        let dir = std::env::temp_dir().join(format!(
            "flowloom-update-archive-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cli_path = dir.join("flowloom");
        let daemon_path = dir.join("flowloomd");
        fs::write(&cli_path, b"old-cli").unwrap();
        fs::write(&daemon_path, b"old-daemon").unwrap();

        let tgz = build_tar_gz(&[
            ("flowloom", b"new-cli-tgz"),
            ("flowloomd", b"new-daemon-tgz"),
        ]);
        let asset_unix = ReleaseAsset {
            filename: "flowloom-agent-1.0.2-linux-x86_64.tar.gz".to_string(),
            kind: AssetKind::TarGz,
        };
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };

        install_binaries_from_archive(&tgz, &asset_unix, "linux", &targets, true).unwrap();
        assert_eq!(fs::read(&cli_path).unwrap(), b"new-cli-tgz");
        assert_eq!(fs::read(&daemon_path).unwrap(), b"new-daemon-tgz");

        let zip_bytes = build_zip(&[
            ("flowloom.exe", b"new-cli-zip"),
            ("flowloomd.exe", b"new-daemon-zip"),
        ]);
        let win_asset = ReleaseAsset {
            filename: "flowloom-agent-1.0.2-windows-x86_64.zip".to_string(),
            kind: AssetKind::Zip,
        };
        let win_cli = dir.join("flowloom.exe");
        let win_daemon = dir.join("flowloomd.exe");
        fs::write(&win_cli, b"old-win-cli").unwrap();
        fs::write(&win_daemon, b"old-win-daemon").unwrap();
        let win_targets = InstallTargets {
            cli_path: win_cli.clone(),
            daemon_path: win_daemon.clone(),
        };
        install_binaries_from_archive(&zip_bytes, &win_asset, "windows", &win_targets, true)
            .unwrap();
        assert_eq!(fs::read(&win_cli).unwrap(), b"new-cli-zip");
        assert_eq!(fs::read(&win_daemon).unwrap(), b"new-daemon-zip");

        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn resolves_latest_version_via_redirect_fallback_when_api_fails() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();

        let server_task = tokio::spawn(async move {
            for _ in 0..4 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path == "/api/releases/latest" {
                        let _ = socket
                            .write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .await;
                    } else if path == "/releases/latest" {
                        let resp = format!(
                            "HTTP/1.1 302 Found\r\nLocation: http://{server_addr}/releases/tag/v2.1.0\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                    } else if path == "/releases/tag/v2.1.0" {
                        let _ = socket
                            .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
                            .await;
                    }
                });
            }
        });

        let http = build_http_client().unwrap();
        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );

        let resolved = resolve_latest_stable_version(&http, &endpoints)
            .await
            .unwrap();
        assert_eq!(resolved, Version::new(2, 1, 0));

        server_task.abort();
    }

    #[tokio::test]
    async fn restarts_running_daemon_over_ipc_and_waits_for_pong() {
        let dir = std::env::temp_dir().join(format!(
            "flowloom-update-ipc-restart-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        #[cfg(unix)]
        let addr = IpcAddr::UnixSocket(dir.join("daemon.sock"));
        #[cfg(windows)]
        let addr = IpcAddr::NamedPipe(format!(
            r"\\.\pipe\flowloom-update-test-{}",
            std::process::id()
        ));

        let mut old_listener = IpcListener::bind(&addr).await.unwrap();
        let server_addr = addr.clone();

        let daemon_task = tokio::spawn(async move {
            let stream = old_listener.accept().await.unwrap();
            let (reader, mut writer) = tokio::io::split(stream);
            let mut reader = BufReader::new(reader);
            let mut line = String::new();
            reader.read_line(&mut line).await.unwrap();
            let req: IpcRequest = serde_json::from_str(line.trim()).unwrap();
            assert_eq!(req, IpcRequest::Restart);

            let reply = serde_json::to_string(&IpcResponse::Restarting { pid: 9876 }).unwrap();
            writer.write_all(reply.as_bytes()).await.unwrap();
            writer.write_all(b"\n").await.unwrap();
            writer.flush().await.unwrap();
            drop(writer);
            drop(reader);
            drop(old_listener);

            // Windows 命名管道需等客户端读取响应并关闭句柄后才能以 first_pipe_instance 重新绑定。
            let mut new_listener = {
                let mut attempt = 0usize;
                loop {
                    match IpcListener::bind(&server_addr).await {
                        Ok(listener) => break listener,
                        Err(agent_core::IpcError::AlreadyInUse(_)) if attempt < 49 => {
                            attempt += 1;
                            tokio::time::sleep(Duration::from_millis(20)).await;
                        }
                        Err(err) => panic!("failed to rebind IPC listener: {err}"),
                    }
                }
            };
            let stream = new_listener.accept().await.unwrap();
            let (reader, mut writer) = tokio::io::split(stream);
            let mut line = String::new();
            BufReader::new(reader).read_line(&mut line).await.unwrap();
            let req: IpcRequest = serde_json::from_str(line.trim()).unwrap();
            assert_eq!(req, IpcRequest::Ping);

            let pong = serde_json::to_string(&IpcResponse::Pong).unwrap();
            writer.write_all(pong.as_bytes()).await.unwrap();
            writer.write_all(b"\n").await.unwrap();
            writer.flush().await.unwrap();
        });

        let outcome = restart_running_daemon(&addr).await.unwrap();
        assert_eq!(
            outcome,
            DaemonRestartOutcome::Restarted { previous_pid: 9876 }
        );

        daemon_task.await.unwrap();
        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn fails_permission_check_before_downloading_package_or_archive() {
        let dir =
            std::env::temp_dir().join(format!("flowloom-update-perm-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cli_path = dir.join("flowloom");
        let daemon_path = dir.join("flowloomd");
        fs::write(&cli_path, b"old-cli").unwrap();
        fs::write(&daemon_path, b"old-daemon").unwrap();

        let fetched_payload = std::sync::Arc::new(AtomicBool::new(false));
        let fetched_flag = std::sync::Arc::clone(&fetched_payload);

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();

        let server_task = tokio::spawn(async move {
            for _ in 0..4 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let fetched_flag = std::sync::Arc::clone(&fetched_flag);
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path == "/api/releases/latest" {
                        let body = br#"{"tag_name":"v2.0.0"}"#;
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(body).await;
                    } else {
                        fetched_flag.store(true, Ordering::SeqCst);
                        let _ = socket
                            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .await;
                    }
                });
            }
        });

        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        let unused_ipc = IpcAddr::UnixSocket(dir.join("missing.sock"));
        let current = Version::new(1, 0, 2);

        let unprivileged_sys = FakeSystemAdapter {
            in_container: false,
            system_package: Some(SystemPackageKind::Deb),
            privileged: false,
            tool_ok: true,
            systemd_active: false,
            installed_packages: Mutex::new(Vec::new()),
        };

        let err = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: None,
                version: None,
                force: false,
                no_restart: false,
            },
            &current,
            &endpoints,
            &targets,
            "linux",
            "x86_64",
            &unprivileged_sys,
        )
        .await
        .err()
        .unwrap();
        assert!(matches!(err, UpdateError::InsufficientPrivileges(_)));
        assert!(!fetched_payload.load(Ordering::SeqCst));

        #[cfg(unix)]
        if !is_effective_root() {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&dir, fs::Permissions::from_mode(0o555)).unwrap();

            let archive_sys = FakeSystemAdapter::archive_default();
            let err = execute_with_context(
                &unused_ipc,
                &UpdateOptions {
                    check: false,
                    channel: None,
                    version: None,
                    force: false,
                    no_restart: true,
                },
                &current,
                &endpoints,
                &targets,
                "linux",
                "x86_64",
                &archive_sys,
            )
            .await
            .err()
            .unwrap();
            assert!(matches!(err, UpdateError::PermissionDenied { .. }));
            assert!(!fetched_payload.load(Ordering::SeqCst));

            fs::set_permissions(&dir, fs::Permissions::from_mode(0o755)).unwrap();
        }

        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn downloads_verifies_and_invokes_system_package_installer() {
        let dir = std::env::temp_dir().join(format!(
            "flowloom-update-syspkg-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cli_path = dir.join("flowloom");
        let daemon_path = dir.join("flowloomd");
        fs::write(&cli_path, b"old-cli").unwrap();
        fs::write(&daemon_path, b"old-daemon").unwrap();

        let deb_name = "flowloom-agent_2.0.0-1_amd64.deb";
        let deb_bytes = b"fake-deb-package-bytes".to_vec();
        let sha_hex = Sha256::digest(&deb_bytes)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let sums_body = format!("{sha_hex}  {deb_name}\n");

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();

        let deb_path = format!("/releases/download/v2.0.0/{deb_name}");
        let sums_path = "/releases/download/v2.0.0/SHA256SUMS.txt".to_string();

        let server_task = tokio::spawn(async move {
            for _ in 0..6 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let sums_body = sums_body.clone();
                let deb_bytes = deb_bytes.clone();
                let deb_path = deb_path.clone();
                let sums_path = sums_path.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path == "/api/releases/latest" {
                        let body = br#"{"tag_name":"v2.0.0"}"#;
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(body).await;
                    } else if path == sums_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            sums_body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(sums_body.as_bytes()).await;
                    } else if path == deb_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            deb_bytes.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(&deb_bytes).await;
                    }
                });
            }
        });

        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        #[cfg(unix)]
        let ipc_addr = IpcAddr::UnixSocket(dir.join("daemon.sock"));
        #[cfg(windows)]
        let ipc_addr = IpcAddr::NamedPipe(format!(r"\\.\pipe\flowloom-syspkg-test-{}", std::process::id()));

        let mut ipc_listener = IpcListener::bind(&ipc_addr).await.unwrap();
        let ipc_task = tokio::spawn(async move {
            let stream = ipc_listener.accept().await.unwrap();
            let (reader, mut writer) = tokio::io::split(stream);
            let mut line = String::new();
            BufReader::new(reader).read_line(&mut line).await.unwrap();
            let req: IpcRequest = serde_json::from_str(line.trim()).unwrap();
            assert_eq!(req, IpcRequest::Ping);
            let pong = serde_json::to_string(&IpcResponse::Pong).unwrap();
            writer.write_all(pong.as_bytes()).await.unwrap();
            writer.write_all(b"\n").await.unwrap();
            writer.flush().await.unwrap();
        });

        let current = Version::new(1, 0, 2);

        let sys = FakeSystemAdapter {
            in_container: false,
            system_package: Some(SystemPackageKind::Deb),
            privileged: true,
            tool_ok: true,
            systemd_active: true,
            installed_packages: Mutex::new(Vec::new()),
        };

        let outcome = execute_with_context(
            &ipc_addr,
            &UpdateOptions {
                check: false,
                channel: None,
                version: None,
                force: false,
                no_restart: false,
            },
            &current,
            &endpoints,
            &targets,
            "linux",
            "x86_64",
            &sys,
        )
        .await
        .unwrap();

        assert!(matches!(
            outcome,
            UpdateOutcome::Updated {
                strategy: InstallStrategy::SystemPackage(SystemPackageKind::Deb),
                restart: DaemonRestartOutcome::ManagedBySystemd,
                ..
            }
        ));

        ipc_task.await.unwrap();

        let installed = sys.installed_packages.lock().unwrap();
        assert_eq!(installed.len(), 1);
        assert_eq!(installed[0].0, SystemPackageKind::Deb);
        assert_eq!(installed[0].1, deb_name);
        assert_eq!(installed[0].2, b"fake-deb-package-bytes");
        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn end_to_end_check_and_install_against_mock_release_server() {
        let dir =
            std::env::temp_dir().join(format!("flowloom-update-e2e-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cli_path = dir.join(cli_binary_name(env::consts::OS));
        let daemon_path = dir.join(daemon_binary_name(env::consts::OS));
        fs::write(&cli_path, b"old-cli").unwrap();
        fs::write(&daemon_path, b"old-daemon").unwrap();

        let target_ver = Version::new(2, 0, 0);
        let asset = resolve_release_asset(
            env::consts::OS,
            env::consts::ARCH,
            &target_ver,
            InstallStrategy::Archive,
        )
        .unwrap();
        let archive_bytes = match asset.kind {
            AssetKind::TarGz => build_tar_gz(&[
                (cli_binary_name(env::consts::OS), b"v2-cli"),
                (daemon_binary_name(env::consts::OS), b"v2-daemon"),
            ]),
            AssetKind::Zip => build_zip(&[
                (cli_binary_name(env::consts::OS), b"v2-cli"),
                (daemon_binary_name(env::consts::OS), b"v2-daemon"),
            ]),
            _ => unreachable!(),
        };
        let sha_hex = Sha256::digest(&archive_bytes)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let sums_body = format!("{sha_hex}  {}\n", asset.filename);

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();

        let asset_path = format!("/releases/download/v2.0.0/{}", asset.filename);
        let sums_path = "/releases/download/v2.0.0/SHA256SUMS.txt".to_string();

        let server_task = tokio::spawn(async move {
            for _ in 0..8 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let sums_body = sums_body.clone();
                let archive_bytes = archive_bytes.clone();
                let asset_path = asset_path.clone();
                let sums_path = sums_path.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path == "/api/releases/latest" {
                        let body = br#"{"tag_name":"v2.0.0"}"#;
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(body).await;
                    } else if path == sums_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            sums_body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(sums_body.as_bytes()).await;
                    } else if path == asset_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            archive_bytes.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(&archive_bytes).await;
                    } else {
                        let _ = socket
                            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .await;
                    }
                });
            }
        });

        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        let unused_ipc = IpcAddr::UnixSocket(dir.join("missing.sock"));
        let current = Version::new(1, 0, 2);
        let sys = FakeSystemAdapter::archive_default();

        let checked = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: true,
                channel: None,
                version: None,
                force: false,
                no_restart: true,
            },
            &current,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(
            checked,
            UpdateOutcome::Checked { ref target, .. } if *target == target_ver
        ));

        let updated = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: None,
                version: None,
                force: false,
                no_restart: true,
            },
            &current,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(
            updated,
            UpdateOutcome::Updated {
                ref target,
                updated_daemon: true,
                restart: DaemonRestartOutcome::SkippedByFlag,
                ..
            } if *target == target_ver
        ));
        assert_eq!(fs::read(&cli_path).unwrap(), b"v2-cli");
        assert_eq!(fs::read(&daemon_path).unwrap(), b"v2-daemon");

        let skipped = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: None,
                version: Some("2.0.0".to_string()),
                force: false,
                no_restart: true,
            },
            &target_ver,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(skipped, UpdateOutcome::AlreadyUpToDate { .. }));

        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }
    #[test]
    fn resolves_channel_precedence_and_env_validation() {
        let base_opts = UpdateOptions {
            check: false,
            channel: None,
            version: None,
            force: false,
            no_restart: false,
        };
        assert_eq!(
            resolve_channel_with_env(&base_opts, None).unwrap(),
            UpdateChannel::Stable
        );
        assert_eq!(
            resolve_channel_with_env(&base_opts, Some(" dev ")).unwrap(),
            UpdateChannel::Dev
        );
        assert_eq!(
            resolve_channel_with_env(&base_opts, Some("STABLE")).unwrap(),
            UpdateChannel::Stable
        );
        assert!(matches!(
            resolve_channel_with_env(&base_opts, Some("nightly")),
            Err(UpdateError::InvalidChannel(_))
        ));

        let explicit_stable = UpdateOptions {
            channel: Some(UpdateChannel::Stable),
            ..base_opts
        };
        assert_eq!(
            resolve_channel_with_env(&explicit_stable, Some("dev")).unwrap(),
            UpdateChannel::Stable
        );
    }

    #[test]
    fn parses_dev_versions_from_assets_and_formats_linux_pkg_versions() {
        let dev_ver = Version::parse("1.0.2-dev.42.g1a2b3c4").unwrap();
        assert_eq!(
            format_linux_pkg_version(&dev_ver),
            "1.0.2.dev.42.g1a2b3c4"
        );
        assert_eq!(format_linux_pkg_version(&Version::new(1, 0, 2)), "1.0.2");

        assert_eq!(
            parse_version_from_asset_name(
                "flowloom-agent-1.0.2-dev.42.g1a2b3c4-linux-x86_64.tar.gz"
            ),
            Some(dev_ver.clone())
        );
        assert_eq!(
            parse_version_from_asset_name(
                "flowloom-agent-1.0.2-dev.42.g1a2b3c4-windows-x86_64.msi"
            ),
            Some(dev_ver.clone())
        );
        assert_eq!(
            parse_version_from_release_name("Flowloom Dev (1.0.2-dev.42.g1a2b3c4)"),
            Some(dev_ver.clone())
        );

        let deb = resolve_release_asset(
            "linux",
            "x86_64",
            &dev_ver,
            InstallStrategy::SystemPackage(SystemPackageKind::Deb),
        )
        .unwrap();
        assert_eq!(
            deb.filename,
            "flowloom-agent_1.0.2.dev.42.g1a2b3c4-1_amd64.deb"
        );

        let rpm = resolve_release_asset(
            "linux",
            "x86_64",
            &dev_ver,
            InstallStrategy::SystemPackage(SystemPackageKind::Rpm),
        )
        .unwrap();
        assert_eq!(
            rpm.filename,
            "flowloom-agent-1.0.2.dev.42.g1a2b3c4-1.x86_64.rpm"
        );

        let stable = Version::new(1, 0, 2);
        let newer_dev = Version::parse("1.0.2-dev.43.g9f8e7d6").unwrap();
        assert_eq!(
            compare_rpm_versions(&stable, &dev_ver),
            std::cmp::Ordering::Less
        );
        assert_eq!(
            compare_rpm_versions(&dev_ver, &newer_dev),
            std::cmp::Ordering::Less
        );
        assert_eq!(
            compare_rpm_versions(&dev_ver, &stable),
            std::cmp::Ordering::Greater
        );
    }

    #[tokio::test]
    async fn resolves_and_installs_from_rolling_dev_channel_and_switches_back_to_stable() {
        let dir = std::env::temp_dir().join(format!(
            "flowloom-update-dev-channel-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let cli_path = dir.join(cli_binary_name(env::consts::OS));
        let daemon_path = dir.join(daemon_binary_name(env::consts::OS));
        fs::write(&cli_path, b"stable-cli").unwrap();
        fs::write(&daemon_path, b"stable-daemon").unwrap();

        let dev_ver = Version::parse("1.0.2-dev.42.g1a2b3c4").unwrap();
        let dev_asset = resolve_release_asset(
            env::consts::OS,
            env::consts::ARCH,
            &dev_ver,
            InstallStrategy::Archive,
        )
        .unwrap();
        let dev_archive = match dev_asset.kind {
            AssetKind::TarGz => build_tar_gz(&[
                (cli_binary_name(env::consts::OS), b"dev-cli"),
                (daemon_binary_name(env::consts::OS), b"dev-daemon"),
            ]),
            AssetKind::Zip => build_zip(&[
                (cli_binary_name(env::consts::OS), b"dev-cli"),
                (daemon_binary_name(env::consts::OS), b"dev-daemon"),
            ]),
            _ => unreachable!(),
        };
        let dev_sha = Sha256::digest(&dev_archive)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let dev_sums = format!("{dev_sha}  {}\n", dev_asset.filename);

        let stable_ver = Version::new(1, 0, 2);
        let stable_asset = resolve_release_asset(
            env::consts::OS,
            env::consts::ARCH,
            &stable_ver,
            InstallStrategy::Archive,
        )
        .unwrap();
        let stable_archive = match stable_asset.kind {
            AssetKind::TarGz => build_tar_gz(&[
                (cli_binary_name(env::consts::OS), b"v102-cli"),
                (daemon_binary_name(env::consts::OS), b"v102-daemon"),
            ]),
            AssetKind::Zip => build_zip(&[
                (cli_binary_name(env::consts::OS), b"v102-cli"),
                (daemon_binary_name(env::consts::OS), b"v102-daemon"),
            ]),
            _ => unreachable!(),
        };
        let stable_sha = Sha256::digest(&stable_archive)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let stable_sums = format!("{stable_sha}  {}\n", stable_asset.filename);

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();

        let dev_sums_path = "/releases/download/dev/SHA256SUMS.txt".to_string();
        let dev_asset_path = format!("/releases/download/dev/{}", dev_asset.filename);
        let stable_sums_path = "/releases/download/v1.0.2/SHA256SUMS.txt".to_string();
        let stable_asset_path = format!("/releases/download/v1.0.2/{}", stable_asset.filename);
        let api_releases_body = format!(
            r#"[{{"tag_name":"dev","name":"Flowloom Dev (1.0.2-dev.42.g1a2b3c4)","prerelease":true,"draft":false,"published_at":"2026-12-07T05:00:00Z","assets":[{{"name":"{}"}}]}}]"#,
            dev_asset.filename
        );

        let server_task = tokio::spawn(async move {
            for _ in 0..12 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let dev_sums = dev_sums.clone();
                let dev_archive = dev_archive.clone();
                let dev_sums_path = dev_sums_path.clone();
                let dev_asset_path = dev_asset_path.clone();
                let stable_sums = stable_sums.clone();
                let stable_archive = stable_archive.clone();
                let stable_sums_path = stable_sums_path.clone();
                let stable_asset_path = stable_asset_path.clone();
                let api_releases_body = api_releases_body.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path.starts_with("/api/releases?") || path == "/api/releases" {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            api_releases_body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(api_releases_body.as_bytes()).await;
                    } else if path == "/api/releases/latest" {
                        let body = br#"{"tag_name":"v1.0.2"}"#;
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            body.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(body).await;
                    } else if path == dev_sums_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            dev_sums.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(dev_sums.as_bytes()).await;
                    } else if path == dev_asset_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            dev_archive.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(&dev_archive).await;
                    } else if path == stable_sums_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            stable_sums.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(stable_sums.as_bytes()).await;
                    } else if path == stable_asset_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            stable_archive.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(&stable_archive).await;
                    } else {
                        let _ = socket
                            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .await;
                    }
                });
            }
        });

        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        let unused_ipc = IpcAddr::UnixSocket(dir.join("missing.sock"));
        let sys = FakeSystemAdapter::archive_default();

        // 从 stable 1.0.2 切换到 dev 通道
        let switched_to_dev = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: Some(UpdateChannel::Dev),
                version: None,
                force: false,
                no_restart: true,
            },
            &stable_ver,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(
            switched_to_dev,
            UpdateOutcome::Updated {
                channel: UpdateChannel::Dev,
                ref target,
                ..
            } if *target == dev_ver
        ));
        assert_eq!(fs::read(&cli_path).unwrap(), b"dev-cli");
        assert_eq!(fs::read(&daemon_path).unwrap(), b"dev-daemon");

        // 从 dev 切换回 stable 通道
        let switched_to_stable = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: Some(UpdateChannel::Stable),
                version: None,
                force: false,
                no_restart: true,
            },
            &dev_ver,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(
            switched_to_stable,
            UpdateOutcome::Updated {
                channel: UpdateChannel::Stable,
                ref target,
                ..
            } if *target == stable_ver
        ));
        assert_eq!(fs::read(&cli_path).unwrap(), b"v102-cli");
        assert_eq!(fs::read(&daemon_path).unwrap(), b"v102-daemon");

        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn dev_channel_falls_back_to_checksums_when_api_is_rate_limited() {
        let dir = std::env::temp_dir().join(format!(
            "flowloom-update-dev-fallback-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let dev_ver = Version::parse("1.0.2-dev.55.gabcdef1").unwrap();
        let asset_name = "flowloom-agent-1.0.2-dev.55.gabcdef1-linux-x86_64.tar.gz";
        let archive = build_tar_gz(&[("flowloom", b"dev55-cli"), ("flowloomd", b"dev55-daemon")]);
        let sha_hex = Sha256::digest(&archive)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>();
        let sums = format!("{sha_hex}  {asset_name}\n");

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let server_addr = listener.local_addr().unwrap();
        let asset_path = format!("/releases/download/dev/{asset_name}");

        let server_task = tokio::spawn(async move {
            for _ in 0..6 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let sums = sums.clone();
                let archive = archive.clone();
                let asset_path = asset_path.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let Ok(n) = socket.read(&mut buf).await else {
                        return;
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let path = req
                        .lines()
                        .next()
                        .and_then(|line| line.split_whitespace().nth(1))
                        .unwrap_or("/");

                    if path.starts_with("/api/releases") {
                        let _ = socket
                            .write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .await;
                    } else if path == "/releases/download/dev/SHA256SUMS.txt" {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            sums.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(sums.as_bytes()).await;
                    } else if path == asset_path {
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            archive.len()
                        );
                        let _ = socket.write_all(resp.as_bytes()).await;
                        let _ = socket.write_all(&archive).await;
                    }
                });
            }
        });

        let cli_path = dir.join("flowloom");
        let daemon_path = dir.join("flowloomd");
        fs::write(&cli_path, b"old").unwrap();
        fs::write(&daemon_path, b"old").unwrap();

        let endpoints = UpdateEndpoints::from_urls(
            format!("http://{server_addr}/api/releases/latest"),
            format!("http://{server_addr}/releases"),
        );
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        let unused_ipc = IpcAddr::UnixSocket(dir.join("missing.sock"));
        let sys = FakeSystemAdapter::archive_default();

        let updated = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: false,
                channel: Some(UpdateChannel::Dev),
                version: None,
                force: false,
                no_restart: true,
            },
            &Version::new(1, 0, 2),
            &endpoints,
            &targets,
            "linux",
            "x86_64",
            &sys,
        )
        .await
        .unwrap();
        assert!(matches!(
            updated,
            UpdateOutcome::Updated {
                channel: UpdateChannel::Dev,
                ref target,
                ..
            } if *target == dev_ver
        ));
        assert_eq!(fs::read(&cli_path).unwrap(), b"dev55-cli");
        assert_eq!(fs::read(&daemon_path).unwrap(), b"dev55-daemon");

        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }
}
