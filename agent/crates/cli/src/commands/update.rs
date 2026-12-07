use std::env;
use std::fs::{self, File};
use std::io::{self, Cursor, Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use agent_core::{IpcAddr, IpcRequest, IpcResponse};
use flate2::read::GzDecoder;
use semver::Version;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use tar::Archive;
use thiserror::Error;
use zip::ZipArchive;

use crate::ipc::{IpcClientError, send_request};

const DEFAULT_API_LATEST_URL: &str =
    "https://api.github.com/repos/HualiNox/Flowloom/releases/latest";
const DEFAULT_RELEASE_BASE_URL: &str = "https://github.com/HualiNox/Flowloom/releases";
const API_URL_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_API_URL";
const RELEASE_BASE_OVERRIDE_ENV: &str = "FLOWLOOM_UPDATE_BASE_URL";
const IN_DOCKER_ENV: &str = "FLOWLOOM_AGENT_IN_DOCKER";
const HTTP_TIMEOUT: Duration = Duration::from_secs(120);
const DAEMON_RESTART_POLL_ATTEMPTS: usize = 32;
const DAEMON_RESTART_POLL_INTERVAL: Duration = Duration::from_millis(250);

/// `flowloom update` 子命令参数。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdateOptions {
    pub check: bool,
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

    #[error("{0}")]
    ManagedInstall(String),

    #[error(
        "permission denied writing to {path}: {source} (try running with elevated privileges / sudo)"
    )]
    PermissionDenied {
        path: PathBuf,
        #[source]
        source: io::Error,
    },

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
enum ArchiveKind {
    TarGz,
    Zip,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct ReleaseAsset {
    filename: String,
    kind: ArchiveKind,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum PackageManager {
    Homebrew,
    Scoop,
}

#[derive(Deserialize)]
struct GitHubLatestRelease {
    tag_name: String,
}

struct UpdateEndpoints {
    api_latest_url: String,
    release_base_url: String,
}

impl UpdateEndpoints {
    fn from_env() -> Self {
        let api_latest_url = env::var(API_URL_OVERRIDE_ENV)
            .ok()
            .filter(|v| !v.trim().is_empty())
            .unwrap_or_else(|| DEFAULT_API_LATEST_URL.to_string());
        let release_base_url = env::var(RELEASE_BASE_OVERRIDE_ENV)
            .ok()
            .filter(|v| !v.trim().is_empty())
            .unwrap_or_else(|| DEFAULT_RELEASE_BASE_URL.to_string());
        Self {
            api_latest_url,
            release_base_url: release_base_url.trim_end_matches('/').to_string(),
        }
    }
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
}

enum UpdateOutcome {
    Checked {
        current: Version,
        target: Version,
    },
    AlreadyUpToDate {
        version: Version,
    },
    Updated {
        previous: Version,
        target: Version,
        updated_daemon: bool,
        restart: DaemonRestartOutcome,
    },
}

/// 执行 `flowloom update`：检查或从 GitHub Releases 下载、校验并替换本地二进制，随后重启 `flowloomd`。
pub async fn execute(addr: &IpcAddr, options: UpdateOptions) -> Result<(), UpdateError> {
    let endpoints = UpdateEndpoints::from_env();
    let targets = InstallTargets::from_current_exe()?;
    let current = parse_version(env!("CARGO_PKG_VERSION"))?;

    let outcome = execute_with_context(
        addr,
        &options,
        &current,
        &endpoints,
        &targets,
        env::consts::OS,
        env::consts::ARCH,
    )
    .await?;

    match outcome {
        UpdateOutcome::Checked { current, target } => {
            if target > current {
                println!("Update available: v{current} -> v{target}");
            } else if target == current {
                println!("Flowloom agent is up to date (v{current})");
            } else {
                println!("Target version v{target} is older than current v{current}");
            }
        }
        UpdateOutcome::AlreadyUpToDate { version } => {
            println!("Already up to date (v{version})");
        }
        UpdateOutcome::Updated {
            previous,
            target,
            updated_daemon,
            restart,
        } => {
            let action = if target < previous {
                format!("Switched flowloom from v{previous} to v{target}")
            } else if target == previous {
                format!("Reinstalled flowloom v{target}")
            } else {
                format!("Updated flowloom from v{previous} to v{target}")
            };
            let components = if updated_daemon {
                "cli + daemon"
            } else {
                "cli only"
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
            };
            println!("{action} [{components}]{suffix}");
        }
    }

    Ok(())
}

async fn execute_with_context(
    addr: &IpcAddr,
    options: &UpdateOptions,
    current: &Version,
    endpoints: &UpdateEndpoints,
    targets: &InstallTargets,
    os: &'static str,
    arch: &'static str,
) -> Result<UpdateOutcome, UpdateError> {
    let http = build_http_client()?;

    let target = match &options.version {
        Some(raw) => parse_version(raw)?,
        None => resolve_latest_version(&http, endpoints).await?,
    };

    if options.check {
        return Ok(UpdateOutcome::Checked {
            current: current.clone(),
            target,
        });
    }

    if target == *current && !options.force {
        return Ok(UpdateOutcome::AlreadyUpToDate {
            version: current.clone(),
        });
    }

    ensure_updatable_environment(&targets.cli_path, options.force)?;

    let asset = resolve_platform_asset(os, arch, &target)?;
    let tag = format!("v{target}");
    let sums_url = format!(
        "{}/download/{tag}/SHA256SUMS.txt",
        endpoints.release_base_url
    );
    let asset_url = format!(
        "{}/download/{tag}/{}",
        endpoints.release_base_url, asset.filename
    );

    let sums_text = fetch_text(&http, &sums_url).await?;
    let expected_sha = parse_sha256_for_asset(&sums_text, &asset.filename)?;
    let archive_bytes = fetch_bytes(&http, &asset_url).await?;
    verify_sha256(&archive_bytes, &expected_sha, &asset.filename)?;

    let update_daemon = targets.daemon_path.exists();
    install_binaries_from_archive(&archive_bytes, &asset, os, targets, update_daemon)?;

    let restart = if options.no_restart || !update_daemon {
        if options.no_restart {
            DaemonRestartOutcome::SkippedByFlag
        } else {
            DaemonRestartOutcome::NotRunning
        }
    } else {
        restart_running_daemon(addr).await?
    };

    Ok(UpdateOutcome::Updated {
        previous: current.clone(),
        target,
        updated_daemon: update_daemon,
        restart,
    })
}

fn build_http_client() -> Result<reqwest::Client, UpdateError> {
    reqwest::Client::builder()
        .timeout(HTTP_TIMEOUT)
        .user_agent(format!("flowloom-cli/{}", env!("CARGO_PKG_VERSION")))
        .build()
        .map_err(UpdateError::Http)
}

fn parse_version(raw: &str) -> Result<Version, UpdateError> {
    let normalized = raw.trim().trim_start_matches(['v', 'V']);
    Version::parse(normalized).map_err(|_| UpdateError::InvalidVersion(raw.to_string()))
}

async fn resolve_latest_version(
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

fn resolve_platform_asset(
    os: &'static str,
    arch: &'static str,
    version: &Version,
) -> Result<ReleaseAsset, UpdateError> {
    match (os, arch) {
        ("linux", "x86_64") => Ok(ReleaseAsset {
            filename: format!("flowloom-agent-{version}-linux-x86_64.tar.gz"),
            kind: ArchiveKind::TarGz,
        }),
        ("linux", "aarch64") => Ok(ReleaseAsset {
            filename: format!("flowloom-agent-{version}-linux-arm64.tar.gz"),
            kind: ArchiveKind::TarGz,
        }),
        ("macos", "aarch64") => Ok(ReleaseAsset {
            filename: format!("flowloom-agent-{version}-macos-arm64.tar.gz"),
            kind: ArchiveKind::TarGz,
        }),
        ("macos", "x86_64") => Ok(ReleaseAsset {
            filename: format!("flowloom-agent-{version}-macos-x86_64.tar.gz"),
            kind: ArchiveKind::TarGz,
        }),
        ("windows", "x86_64") => Ok(ReleaseAsset {
            filename: format!("flowloom-agent-{version}-windows-x86_64.zip"),
            kind: ArchiveKind::Zip,
        }),
        _ => Err(UpdateError::UnsupportedPlatform { os, arch }),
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

fn ensure_updatable_environment(cli_path: &Path, force: bool) -> Result<(), UpdateError> {
    if force {
        return Ok(());
    }

    if is_running_in_container() {
        return Err(UpdateError::ManagedInstall(
            "running inside a container; pull the latest ghcr.io/hualinox/flowloom-agent image instead (or pass --force to replace binaries in-place)".to_string(),
        ));
    }

    match detect_package_manager(cli_path) {
        Some(PackageManager::Homebrew) => Err(UpdateError::ManagedInstall(
            "flowloom is managed by Homebrew; run 'brew upgrade flowloom-agent' (or pass --force to replace binaries directly)".to_string(),
        )),
        Some(PackageManager::Scoop) => Err(UpdateError::ManagedInstall(
            "flowloom is managed by Scoop; run 'scoop update flowloom-agent' (or pass --force to replace binaries directly)".to_string(),
        )),
        None => Ok(()),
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
    None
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
        ArchiveKind::TarGz => {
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
        ArchiveKind::Zip => {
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

#[cfg(test)]
mod tests {
    use super::*;
    use agent_core::IpcListener;
    use std::io::Write;
    use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
    use tokio::net::TcpListener;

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
    fn resolves_platform_asset_filenames() {
        let ver = Version::new(1, 0, 2);
        assert_eq!(
            resolve_platform_asset("linux", "x86_64", &ver).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-linux-x86_64.tar.gz".to_string(),
                kind: ArchiveKind::TarGz,
            }
        );
        assert_eq!(
            resolve_platform_asset("linux", "aarch64", &ver).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-linux-arm64.tar.gz".to_string(),
                kind: ArchiveKind::TarGz,
            }
        );
        assert_eq!(
            resolve_platform_asset("macos", "aarch64", &ver).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-macos-arm64.tar.gz".to_string(),
                kind: ArchiveKind::TarGz,
            }
        );
        assert_eq!(
            resolve_platform_asset("macos", "x86_64", &ver).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-macos-x86_64.tar.gz".to_string(),
                kind: ArchiveKind::TarGz,
            }
        );
        assert_eq!(
            resolve_platform_asset("windows", "x86_64", &ver).unwrap(),
            ReleaseAsset {
                filename: "flowloom-agent-1.0.2-windows-x86_64.zip".to_string(),
                kind: ArchiveKind::Zip,
            }
        );
        assert!(matches!(
            resolve_platform_asset("freebsd", "x86_64", &ver),
            Err(UpdateError::UnsupportedPlatform { .. })
        ));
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
            kind: ArchiveKind::TarGz,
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
            kind: ArchiveKind::Zip,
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
        let endpoints = UpdateEndpoints {
            api_latest_url: format!("http://{server_addr}/api/releases/latest"),
            release_base_url: format!("http://{server_addr}/releases"),
        };

        let resolved = resolve_latest_version(&http, &endpoints).await.unwrap();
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
            let mut line = String::new();
            BufReader::new(reader).read_line(&mut line).await.unwrap();
            let req: IpcRequest = serde_json::from_str(line.trim()).unwrap();
            assert_eq!(req, IpcRequest::Restart);

            let reply = serde_json::to_string(&IpcResponse::Restarting { pid: 9876 }).unwrap();
            writer.write_all(reply.as_bytes()).await.unwrap();
            writer.write_all(b"\n").await.unwrap();
            writer.flush().await.unwrap();
            drop(writer);
            drop(old_listener);

            let mut new_listener = IpcListener::bind(&server_addr).await.unwrap();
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
        let asset =
            resolve_platform_asset(env::consts::OS, env::consts::ARCH, &target_ver).unwrap();
        let archive_bytes = match asset.kind {
            ArchiveKind::TarGz => build_tar_gz(&[
                (cli_binary_name(env::consts::OS), b"v2-cli"),
                (daemon_binary_name(env::consts::OS), b"v2-daemon"),
            ]),
            ArchiveKind::Zip => build_zip(&[
                (cli_binary_name(env::consts::OS), b"v2-cli"),
                (daemon_binary_name(env::consts::OS), b"v2-daemon"),
            ]),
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

        let endpoints = UpdateEndpoints {
            api_latest_url: format!("http://{server_addr}/api/releases/latest"),
            release_base_url: format!("http://{server_addr}/releases"),
        };
        let targets = InstallTargets {
            cli_path: cli_path.clone(),
            daemon_path: daemon_path.clone(),
        };
        let unused_ipc = IpcAddr::UnixSocket(dir.join("missing.sock"));
        let current = Version::new(1, 0, 2);

        let checked = execute_with_context(
            &unused_ipc,
            &UpdateOptions {
                check: true,
                version: None,
                force: false,
                no_restart: true,
            },
            &current,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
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
                version: None,
                force: false,
                no_restart: true,
            },
            &current,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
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
                version: Some("2.0.0".to_string()),
                force: false,
                no_restart: true,
            },
            &target_ver,
            &endpoints,
            &targets,
            env::consts::OS,
            env::consts::ARCH,
        )
        .await
        .unwrap();
        assert!(matches!(skipped, UpdateOutcome::AlreadyUpToDate { .. }));

        server_task.abort();
        let _ = fs::remove_dir_all(&dir);
    }
}
