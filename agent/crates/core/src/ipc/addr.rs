use std::env;
use std::fmt;
#[cfg(unix)]
use std::fs;
use std::io;
#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};

use crate::error::IpcError;

const APP_DIR_NAME: &str = "flowloom";
const SOCKET_FILE_NAME: &str = "flowloomd.sock";
const IPC_ADDR_ENV: &str = "FLOWLOOM_IPC_ADDR";
#[cfg_attr(not(target_os = "linux"), allow(dead_code))]
const LINUX_SYSTEM_SOCKET_PATH: &str = "/run/flowloom/flowloomd.sock";
#[cfg_attr(not(windows), allow(dead_code))]
const PIPE_SERVICE_SUFFIX: &str = "flowloomd";
#[cfg_attr(not(windows), allow(dead_code))]
const WINDOWS_PIPE_PREFIX: &str = r"\\.\pipe\";

/// 与具体平台解耦的本地 IPC 地址抽象。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IpcAddr {
    /// Linux / macOS 下使用的 Unix Domain Socket 文件路径。
    UnixSocket(PathBuf),
    /// Windows 下使用的命名管道名称（`\\.\pipe\...`）。
    NamedPipe(String),
}

impl fmt::Display for IpcAddr {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::UnixSocket(path) => write!(f, "{}", path.display()),
            Self::NamedPipe(name) => write!(f, "{name}"),
        }
    }
}

impl IpcAddr {
    /// 解析当前操作系统标准位置下的默认 IPC 地址（支持通过 `FLOWLOOM_IPC_ADDR` 显式覆写）：
    ///
    /// - **Linux**：`$XDG_RUNTIME_DIR/flowloom/flowloomd.sock`（缺失或非绝对路径时回退 `/tmp/flowloom-<user>/flowloomd.sock`）
    /// - **macOS**：`$TMPDIR/flowloom/flowloomd.sock`（缺失或非绝对路径时回退 `/tmp/flowloom-<user>/flowloomd.sock`）
    /// - **Windows**：`\\.\pipe\flowloom-<user>-flowloomd`
    pub fn resolve_default() -> Self {
        if let Some(override_addr) = env_override_addr() {
            return override_addr;
        }

        #[cfg(target_os = "linux")]
        {
            let xdg = env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from);
            let user = current_user_hint();
            Self::UnixSocket(resolve_linux_socket_path(xdg.as_deref(), user.as_deref()))
        }

        #[cfg(target_os = "macos")]
        {
            let tmpdir = env::var_os("TMPDIR").map(PathBuf::from);
            let user = current_user_hint();
            Self::UnixSocket(resolve_macos_socket_path(
                tmpdir.as_deref(),
                user.as_deref(),
            ))
        }

        #[cfg(all(unix, not(target_os = "linux"), not(target_os = "macos")))]
        {
            let xdg = env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from);
            let tmpdir = env::var_os("TMPDIR").map(PathBuf::from);
            let user = current_user_hint();
            let path = match xdg.as_deref().filter(|p| is_usable_abs_dir(p)) {
                Some(_) => resolve_linux_socket_path(xdg.as_deref(), user.as_deref()),
                None => resolve_macos_socket_path(tmpdir.as_deref(), user.as_deref()),
            };
            Self::UnixSocket(path)
        }

        #[cfg(windows)]
        {
            let user = current_user_hint();
            Self::NamedPipe(resolve_windows_pipe_name(user.as_deref()))
        }
    }

    /// 解析 `flowloom` CLI 连接守护进程时使用的 IPC 地址。
    ///
    /// 优先使用 `FLOWLOOM_IPC_ADDR` 或当前用户默认地址；在 Linux 下若用户级 socket 尚未存在且
    /// systemd 系统级 socket（`/run/flowloom/flowloomd.sock`）存在，则自动回退至系统级 socket。
    pub fn resolve_for_cli() -> Self {
        if let Some(override_addr) = env_override_addr() {
            return override_addr;
        }

        let default_addr = Self::resolve_default();
        #[cfg(target_os = "linux")]
        if let Self::UnixSocket(ref path) = default_addr
            && !path.exists()
        {
            let system_sock = Path::new(LINUX_SYSTEM_SOCKET_PATH);
            if system_sock.exists() {
                return Self::UnixSocket(system_sock.to_path_buf());
            }
        }

        default_addr
    }

    /// 绑定监听前准备地址前置条件（Unix 下自动创建不存在的父目录并设为 `0700`）。
    pub fn prepare(&self) -> Result<(), IpcError> {
        match self {
            #[cfg(unix)]
            Self::UnixSocket(path) => {
                // 仅在目录原本不存在时设置 0700，避免误改 /tmp 等系统公共目录的权限。
                if let Some(parent) = path.parent()
                    && !parent.as_os_str().is_empty()
                    && !parent.exists()
                {
                    fs::create_dir_all(parent)?;
                    fs::set_permissions(parent, fs::Permissions::from_mode(0o700))?;
                }
                Ok(())
            }
            #[cfg(windows)]
            Self::NamedPipe(_) => Ok(()),
            #[allow(unreachable_patterns)]
            _ => Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "unsupported IPC address for current platform",
            )
            .into()),
        }
    }
}

fn env_override_addr() -> Option<IpcAddr> {
    let raw = env::var(IPC_ADDR_ENV).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }

    #[cfg(unix)]
    {
        Some(IpcAddr::UnixSocket(PathBuf::from(trimmed)))
    }

    #[cfg(windows)]
    {
        Some(IpcAddr::NamedPipe(trimmed.to_string()))
    }
}

fn current_user_hint() -> Option<String> {
    ["USER", "LOGNAME", "USERNAME"]
        .into_iter()
        .find_map(|key| env::var(key).ok())
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
}

#[cfg_attr(not(unix), allow(dead_code))]
fn is_usable_abs_dir(path: &Path) -> bool {
    !path.as_os_str().is_empty() && path.is_absolute()
}

#[cfg_attr(not(unix), allow(dead_code))]
fn fallback_tmp_dir(user: Option<&str>) -> PathBuf {
    let dir_name = match user.map(str::trim).filter(|u| !u.is_empty()) {
        Some(u) => format!("{APP_DIR_NAME}-{u}"),
        None => APP_DIR_NAME.to_string(),
    };
    PathBuf::from("/tmp").join(dir_name)
}

#[cfg_attr(not(target_os = "linux"), allow(dead_code))]
fn resolve_linux_socket_path(xdg_runtime_dir: Option<&Path>, user: Option<&str>) -> PathBuf {
    let dir = match xdg_runtime_dir.filter(|p| is_usable_abs_dir(p)) {
        Some(runtime_dir) => runtime_dir.join(APP_DIR_NAME),
        None => fallback_tmp_dir(user),
    };
    dir.join(SOCKET_FILE_NAME)
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn resolve_macos_socket_path(tmpdir: Option<&Path>, user: Option<&str>) -> PathBuf {
    // macOS 会为每个用户分配固定的私有 $TMPDIR（/var/folders/.../T/），
    // 既能隔离用户，也能控制路径长度不超出 sun_path 104 字节的系统上限。
    let dir = match tmpdir.filter(|p| is_usable_abs_dir(p)) {
        Some(tmp) => tmp.join(APP_DIR_NAME),
        None => fallback_tmp_dir(user),
    };
    dir.join(SOCKET_FILE_NAME)
}

#[cfg_attr(not(windows), allow(dead_code))]
fn resolve_windows_pipe_name(user: Option<&str>) -> String {
    match user.map(str::trim).filter(|u| !u.is_empty()) {
        Some(u) => format!("{WINDOWS_PIPE_PREFIX}{APP_DIR_NAME}-{u}-{PIPE_SERVICE_SUFFIX}"),
        None => format!("{WINDOWS_PIPE_PREFIX}{APP_DIR_NAME}-{PIPE_SERVICE_SUFFIX}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(unix)]
    #[test]
    fn linux_prefers_xdg_runtime_dir() {
        let path = resolve_linux_socket_path(Some(Path::new("/run/user/1000")), Some("alice"));
        assert_eq!(
            path,
            PathBuf::from("/run/user/1000/flowloom/flowloomd.sock")
        );
    }

    #[cfg(unix)]
    #[test]
    fn linux_falls_back_to_user_tmp_when_xdg_missing_or_relative() {
        let path_missing = resolve_linux_socket_path(None, Some("alice"));
        assert_eq!(
            path_missing,
            PathBuf::from("/tmp/flowloom-alice/flowloomd.sock")
        );

        let path_relative =
            resolve_linux_socket_path(Some(Path::new("relative/dir")), Some("alice"));
        assert_eq!(
            path_relative,
            PathBuf::from("/tmp/flowloom-alice/flowloomd.sock")
        );
    }

    #[cfg(unix)]
    #[test]
    fn macos_uses_tmpdir_and_falls_back_to_tmp() {
        let path =
            resolve_macos_socket_path(Some(Path::new("/var/folders/xx/yy/T/")), Some("alice"));
        assert_eq!(
            path,
            PathBuf::from("/var/folders/xx/yy/T/flowloom/flowloomd.sock")
        );

        let fallback = resolve_macos_socket_path(None, Some("alice"));
        assert_eq!(
            fallback,
            PathBuf::from("/tmp/flowloom-alice/flowloomd.sock")
        );
    }

    #[test]
    fn windows_uses_standard_named_pipe() {
        let pipe = resolve_windows_pipe_name(Some("alice"));
        assert_eq!(pipe, r"\\.\pipe\flowloom-alice-flowloomd");

        let anon = resolve_windows_pipe_name(None);
        assert_eq!(anon, r"\\.\pipe\flowloom-flowloomd");
    }

    #[test]
    fn resolves_default_addr_on_current_platform() {
        let addr = IpcAddr::resolve_default();
        assert!(!addr.to_string().is_empty());
    }

    #[cfg(unix)]
    #[test]
    fn prepare_creates_private_parent_directory() {
        let base = env::temp_dir().join(format!("flowloom-test-{}", std::process::id()));
        let sock = base.join("nested").join("flowloomd.sock");
        let addr = IpcAddr::UnixSocket(sock.clone());

        addr.prepare().unwrap();

        let parent = sock.parent().unwrap();
        assert!(parent.is_dir());
        let mode = fs::metadata(parent).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o700);

        let _ = fs::remove_dir_all(&base);
    }
}
