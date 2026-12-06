use std::ffi::CString;
use std::fs::File;
use std::io::Read;
use std::os::fd::{AsRawFd, FromRawFd, RawFd};
use std::path::Path;
use std::ptr;

use tokio::sync::mpsc;

use crate::server::WsOutboundMessage;
use crate::terminal::login_prompt::{PromptLineOutcome, read_login_line};
use crate::terminal::{
    PTY_READ_CHUNK_BYTES, TerminalEvent, send_closed, send_opened_error, send_opened_ok,
    send_output_chunk,
};

const MAX_LOGIN_ATTEMPTS: usize = 5;

struct UnixPtyChild {
    master: File,
    pid: libc::pid_t,
}

impl UnixPtyChild {
    fn spawn_login(cols: u16, rows: u16, su_username: Option<&str>) -> std::io::Result<Self> {
        let ws = libc::winsize {
            ws_row: rows,
            ws_col: cols,
            ws_xpixel: 0,
            ws_ypixel: 0,
        };

        let mut master_fd: libc::c_int = -1;
        let mut slave_fd: libc::c_int = -1;
        let rc = unsafe {
            libc::openpty(
                &mut master_fd,
                &mut slave_fd,
                ptr::null_mut(),
                ptr::null_mut(),
                &ws as *const libc::winsize as *mut libc::winsize,
            )
        };
        if rc != 0 {
            return Err(std::io::Error::last_os_error());
        }

        let (exec_path, argv) = if let Some(user) = su_username {
            let su_bin = find_binary(&["/bin/su", "/usr/bin/su"])
                .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::NotFound, "su binary not found"))?;
            (
                CString::new(su_bin).expect("valid C string"),
                vec![
                    CString::new("su").unwrap(),
                    CString::new("-").unwrap(),
                    CString::new("--").unwrap(),
                    CString::new(user).map_err(|_| {
                        std::io::Error::new(std::io::ErrorKind::InvalidInput, "invalid username")
                    })?,
                ],
            )
        } else {
            let login_bin = find_binary(&["/bin/login", "/usr/bin/login"]).ok_or_else(|| {
                std::io::Error::new(std::io::ErrorKind::NotFound, "login binary not found")
            })?;
            // 严禁传递 `-f` 参数，强制走系统登录认证提示（login: / Password:）。
            (
                CString::new(login_bin).expect("valid C string"),
                vec![CString::new("login").unwrap()],
            )
        };

        let term_env = CString::new("TERM=xterm-256color").unwrap();
        let path_env = CString::new("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin").unwrap();

        let pid = unsafe { libc::fork() };
        if pid < 0 {
            let err = std::io::Error::last_os_error();
            unsafe {
                libc::close(master_fd);
                libc::close(slave_fd);
            }
            return Err(err);
        }

        if pid == 0 {
            unsafe {
                libc::close(master_fd);
                if libc::setsid() < 0 {
                    libc::_exit(126);
                }
                #[allow(clippy::cast_lossless)]
                if libc::ioctl(slave_fd, libc::TIOCSCTTY as _, 0) < 0 {
                    libc::_exit(126);
                }
                libc::dup2(slave_fd, libc::STDIN_FILENO);
                libc::dup2(slave_fd, libc::STDOUT_FILENO);
                libc::dup2(slave_fd, libc::STDERR_FILENO);
                if slave_fd > libc::STDERR_FILENO {
                    libc::close(slave_fd);
                }

                for sig in [
                    libc::SIGINT,
                    libc::SIGQUIT,
                    libc::SIGTERM,
                    libc::SIGPIPE,
                    libc::SIGTSTP,
                    libc::SIGCHLD,
                ] {
                    libc::signal(sig, libc::SIG_DFL);
                }

                let mut arg_ptrs: Vec<*const libc::c_char> =
                    argv.iter().map(|s| s.as_ptr()).collect();
                arg_ptrs.push(ptr::null());

                let env_ptrs: [*const libc::c_char; 3] =
                    [term_env.as_ptr(), path_env.as_ptr(), ptr::null()];

                libc::execve(exec_path.as_ptr(), arg_ptrs.as_ptr(), env_ptrs.as_ptr());
                libc::_exit(127);
            }
        }

        unsafe {
            libc::close(slave_fd);
            let flags = libc::fcntl(master_fd, libc::F_GETFD);
            if flags >= 0 {
                libc::fcntl(master_fd, libc::F_SETFD, flags | libc::FD_CLOEXEC);
            }
        }

        let master = unsafe { File::from_raw_fd(master_fd) };
        Ok(Self { master, pid })
    }

    fn raw_master_fd(&self) -> RawFd {
        self.master.as_raw_fd()
    }

    fn resize(&self, cols: u16, rows: u16) {
        let ws = libc::winsize {
            ws_row: rows,
            ws_col: cols,
            ws_xpixel: 0,
            ws_ypixel: 0,
        };
        unsafe {
            libc::ioctl(
                self.raw_master_fd(),
                libc::TIOCSWINSZ as _,
                &ws as *const libc::winsize,
            );
        }
    }

    fn terminate(&self) {
        unsafe {
            libc::kill(-self.pid, libc::SIGHUP);
            libc::kill(self.pid, libc::SIGTERM);
        }
    }

    fn wait_exit_code(&self) -> Option<i32> {
        let mut status: libc::c_int = 0;
        loop {
            let waited = unsafe { libc::waitpid(self.pid, &mut status, 0) };
            if waited < 0 {
                let err = std::io::Error::last_os_error();
                if err.kind() == std::io::ErrorKind::Interrupted {
                    continue;
                }
                return None;
            }
            if libc::WIFEXITED(status) {
                return Some(libc::WEXITSTATUS(status));
            }
            if libc::WIFSIGNALED(status) {
                return Some(128 + libc::WTERMSIG(status));
            }
            return None;
        }
    }
}

pub(crate) async fn run_terminal_session(
    request_id: String,
    session_id: String,
    mut cols: u16,
    mut rows: u16,
    mut event_rx: mpsc::Receiver<TerminalEvent>,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
) {
    let can_run_login_directly =
        unsafe { libc::geteuid() == 0 } || cfg!(any(target_os = "macos", target_os = "freebsd"));

    if can_run_login_directly {
        let pty = match UnixPtyChild::spawn_login(cols, rows, None) {
            Ok(pty) => pty,
            Err(err) => {
                send_opened_error(
                    &outbound_tx,
                    &request_id,
                    &session_id,
                    "TERMINAL_UNAVAILABLE",
                    &format!("Failed to launch system login: {err}"),
                )
                .await;
                return;
            }
        };

        if !send_opened_ok(&outbound_tx, &request_id, &session_id).await {
            pty.terminate();
            return;
        }

        let (exit_code, reason) = drive_pty_session(
            pty,
            &session_id,
            &mut event_rx,
            &outbound_tx,
        )
        .await;
        send_closed(&outbound_tx, &session_id, exit_code, reason).await;
        return;
    }

    // 非 root Linux 环境下 `/bin/login` 会拒绝执行；改为提示用户名并调用 setuid 的 `/bin/su` 完成 PAM 鉴权。
    if !send_opened_ok(&outbound_tx, &request_id, &session_id).await {
        return;
    }

    let hostname = std::env::var("HOSTNAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "flowloom-agent".to_string());
    let banner = format!(
        "\r\nFlowloom Remote Terminal — System Login ({hostname})\r\nAuthentication is verified by OS PAM.\r\n\r\n"
    );
    if !send_output_chunk(&outbound_tx, &session_id, banner.as_bytes()).await {
        return;
    }

    let mut attempts = 0usize;
    let mut final_exit: Option<i32> = None;
    let mut final_reason = "process_exited";
    let mut skip_next_lf = false;

    while attempts < MAX_LOGIN_ATTEMPTS {
        let username = match read_login_line(
            &mut event_rx,
            &outbound_tx,
            &session_id,
            "login: ",
            true,
            &mut skip_next_lf,
        )
        .await
        {
            PromptLineOutcome::Line(raw) => raw.trim().to_string(),
            PromptLineOutcome::Interrupted => continue,
            PromptLineOutcome::Eof | PromptLineOutcome::Closed => {
                final_reason = "browser_closed";
                break;
            }
        };

        if !is_valid_unix_username(&username) {
            attempts += 1;
            let _ = send_output_chunk(&outbound_tx, &session_id, b"\r\nLogin incorrect\r\n\r\n").await;
            continue;
        }

        let pty = match UnixPtyChild::spawn_login(cols, rows, Some(&username)) {
            Ok(pty) => pty,
            Err(err) => {
                let msg = format!("\r\nFailed to launch su login: {err}\r\n");
                let _ = send_output_chunk(&outbound_tx, &session_id, msg.as_bytes()).await;
                final_reason = "process_exited";
                break;
            }
        };

        let (exit_code, reason) = drive_pty_session(
            pty,
            &session_id,
            &mut event_rx,
            &outbound_tx,
        )
        .await;
        final_exit = exit_code;
        final_reason = reason;

        if reason == "browser_closed" || exit_code == Some(0) {
            break;
        }

        attempts += 1;
        if attempts < MAX_LOGIN_ATTEMPTS {
            let _ = send_output_chunk(&outbound_tx, &session_id, b"\r\nLogin incorrect\r\n\r\n").await;
        }
    }

    let _ = (&mut cols, &mut rows);
    send_closed(&outbound_tx, &session_id, final_exit, final_reason).await;
}

async fn drive_pty_session(
    pty: UnixPtyChild,
    session_id: &str,
    event_rx: &mut mpsc::Receiver<TerminalEvent>,
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
) -> (Option<i32>, &'static str) {
    let mut reader_file = match pty.master.try_clone() {
        Ok(f) => f,
        Err(_) => {
            pty.terminate();
            return (pty.wait_exit_code(), "io_error");
        }
    };
    let mut writer_file = match pty.master.try_clone() {
        Ok(f) => f,
        Err(_) => {
            pty.terminate();
            return (pty.wait_exit_code(), "io_error");
        }
    };

    let (out_tx, mut out_rx) = mpsc::channel::<Vec<u8>>(128);
    let reader_handle = std::thread::spawn(move || {
        let mut buf = [0u8; PTY_READ_CHUNK_BYTES];
        loop {
            match reader_file.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if out_tx.blocking_send(buf[..n].to_vec()).is_err() {
                        break;
                    }
                }
                Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => break,
            }
        }
    });

    // 输入与控制流独立于输出发送，避免大量 stdout 积压时阻塞 Ctrl+C 等快捷键透传。
    let (stop_tx, mut stop_rx) = tokio::sync::watch::channel(false);
    let pty_ref = &pty;
    let out_fut = async move {
        let mut reason: Option<&'static str> = None;
        while let Some(chunk) = out_rx.recv().await {
            if !send_output_chunk(outbound_tx, session_id, &chunk).await {
                reason = Some("ws_disconnected");
                pty_ref.terminate();
                break;
            }
        }
        let _ = stop_tx.send(true);
        reason
    };

    let in_fut = async move {
        let mut reason: Option<&'static str> = None;
        loop {
            tokio::select! {
                biased;
                changed = stop_rx.changed() => {
                    if changed.is_err() || *stop_rx.borrow() {
                        break;
                    }
                }
                maybe_ev = event_rx.recv() => {
                    let Some(ev) = maybe_ev else {
                        reason = Some("browser_closed");
                        pty_ref.terminate();
                        break;
                    };
                    match ev {
                        TerminalEvent::Input(data) => {
                            use std::io::Write;
                            if writer_file.write_all(&data).is_err() {
                                break;
                            }
                            let _ = writer_file.flush();
                        }
                        TerminalEvent::Resize { cols, rows } => {
                            pty_ref.resize(cols, rows);
                        }
                        TerminalEvent::Close => {
                            reason = Some("browser_closed");
                            pty_ref.terminate();
                            break;
                        }
                    }
                }
            }
        }
        drop(writer_file);
        reason
    };

    let (out_reason, in_reason) = tokio::join!(out_fut, in_fut);
    let close_reason = out_reason.or(in_reason).unwrap_or("process_exited");
    let _ = tokio::task::spawn_blocking(move || {
        let _ = reader_handle.join();
    })
    .await;
    let exit_code = tokio::task::spawn_blocking(move || pty.wait_exit_code())
        .await
        .ok()
        .flatten();
    (exit_code, close_reason)
}

fn find_binary(candidates: &[&str]) -> Option<&'static str> {
    for &path in candidates {
        if Path::new(path).exists() {
            return Some(match path {
                "/bin/login" => "/bin/login",
                "/usr/bin/login" => "/usr/bin/login",
                "/bin/su" => "/bin/su",
                "/usr/bin/su" => "/usr/bin/su",
                _ => continue,
            });
        }
    }
    None
}

fn is_valid_unix_username(username: &str) -> bool {
    let bytes = username.as_bytes();
    if bytes.is_empty() || bytes.len() > 32 {
        return false;
    }
    let first = bytes[0];
    if !(first.is_ascii_lowercase() || first == b'_') {
        return false;
    }
    for (idx, &b) in bytes[1..].iter().enumerate() {
        let is_last = idx + 2 == bytes.len();
        if b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-' {
            continue;
        }
        if is_last && b == b'$' {
            continue;
        }
        return false;
    }
    true
}
