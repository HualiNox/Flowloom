use std::ffi::OsStr;
use std::fs::File;
use std::io::{Read, Write};
use std::os::windows::ffi::OsStrExt;
use std::os::windows::io::{FromRawHandle, RawHandle};
use std::process::ExitCode;
use std::ptr;
use std::time::Duration;

use tokio::sync::mpsc;
use windows_sys::Win32::Foundation::{
    CloseHandle, ERROR_ACCESS_DENIED, ERROR_ACCOUNT_DISABLED, ERROR_ACCOUNT_EXPIRED,
    ERROR_ACCOUNT_LOCKED_OUT, ERROR_FILE_NOT_FOUND, ERROR_INVALID_LOGON_HOURS,
    ERROR_LOGON_FAILURE, ERROR_LOGON_TYPE_NOT_GRANTED, ERROR_PASSWORD_EXPIRED,
    ERROR_PRIVILEGE_NOT_HELD, FALSE, GetLastError, HANDLE, HANDLE_FLAG_INHERIT, INVALID_HANDLE_VALUE,
    STILL_ACTIVE, SetHandleInformation, TRUE,
};
use windows_sys::Win32::Security::{
    LOGON32_LOGON_INTERACTIVE, LOGON32_PROVIDER_DEFAULT, LogonUserW, SECURITY_ATTRIBUTES,
};
use windows_sys::Win32::System::Console::{
    COORD, ClosePseudoConsole, CreatePseudoConsole, GetStdHandle, HPCON, ResizePseudoConsole,
    STD_ERROR_HANDLE, STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, SetConsoleCtrlHandler, SetStdHandle,
};
use windows_sys::Win32::System::Environment::{CreateEnvironmentBlock, DestroyEnvironmentBlock};
use windows_sys::Win32::System::Pipes::CreatePipe;
use windows_sys::Win32::System::Threading::{
    CREATE_NO_WINDOW, CREATE_UNICODE_ENVIRONMENT, CreateProcessAsUserW, CreateProcessW,
    CreateProcessWithLogonW, DeleteProcThreadAttributeList, EXTENDED_STARTUPINFO_PRESENT,
    GetExitCodeProcess, INFINITE, InitializeProcThreadAttributeList, LOGON_WITH_PROFILE,
    LPPROC_THREAD_ATTRIBUTE_LIST, PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE, PROCESS_INFORMATION,
    STARTF_USESTDHANDLES, STARTUPINFOEXW, STARTUPINFOW, TerminateProcess,
    UpdateProcThreadAttribute, WaitForSingleObject,
};
use zeroize::Zeroizing;

use crate::server::WsOutboundMessage;
use crate::terminal::login_prompt::{PromptLineOutcome, read_login_line};
use crate::terminal::{
    PTY_READ_CHUNK_BYTES, TerminalEvent, send_closed, send_opened_ok, send_output_chunk,
};

const MAX_LOGIN_ATTEMPTS: usize = 5;
const WORKER_FLAG: &str = "--conpty-worker";
const WORKER_FRAME_INPUT: u8 = 0x01;
const WORKER_FRAME_RESIZE: u8 = 0x02;
const WORKER_FRAME_CLOSE: u8 = 0x03;

const SHELL_CANDIDATES: [&str; 2] = [
    "powershell.exe -NoLogo -NoExit -Command \"chcp 65001 | Out-Null; [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.Encoding]::UTF8; $OutputEncoding = [System.Text.Encoding]::UTF8\"",
    "cmd.exe /K chcp 65001>nul",
];

enum WindowsTerminalBackend {
    DirectConPty {
        hpcon: HPCON,
        process_handle: HANDLE,
        input_write: File,
        output_read: File,
    },
    WorkerBridge {
        process_handle: HANDLE,
        control_write: File,
        output_read: File,
    },
}

enum WindowsTerminalControl {
    DirectConPty {
        hpcon: HPCON,
        process_handle: HANDLE,
        input_write: Option<File>,
    },
    WorkerBridge {
        process_handle: HANDLE,
        control_write: Option<File>,
    },
}

unsafe impl Send for WindowsTerminalBackend {}
unsafe impl Send for WindowsTerminalControl {}

impl WindowsTerminalBackend {
    fn split(self) -> (File, WindowsTerminalControl) {
        match self {
            Self::DirectConPty {
                hpcon,
                process_handle,
                input_write,
                output_read,
            } => (
                output_read,
                WindowsTerminalControl::DirectConPty {
                    hpcon,
                    process_handle,
                    input_write: Some(input_write),
                },
            ),
            Self::WorkerBridge {
                process_handle,
                control_write,
                output_read,
            } => (
                output_read,
                WindowsTerminalControl::WorkerBridge {
                    process_handle,
                    control_write: Some(control_write),
                },
            ),
        }
    }
}

impl WindowsTerminalControl {
    fn write_input(&mut self, data: &[u8]) -> std::io::Result<()> {
        match self {
            Self::DirectConPty { input_write, .. } => {
                let Some(pipe) = input_write.as_mut() else {
                    return Err(std::io::Error::new(std::io::ErrorKind::BrokenPipe, "closed"));
                };
                pipe.write_all(data)?;
                pipe.flush()
            }
            Self::WorkerBridge { control_write, .. } => {
                let Some(pipe) = control_write.as_mut() else {
                    return Err(std::io::Error::new(std::io::ErrorKind::BrokenPipe, "closed"));
                };
                let len = u32::try_from(data.len()).unwrap_or(u32::MAX);
                let mut frame = Vec::with_capacity(5 + data.len());
                frame.push(WORKER_FRAME_INPUT);
                frame.extend_from_slice(&len.to_be_bytes());
                frame.extend_from_slice(&data[..len as usize]);
                pipe.write_all(&frame)?;
                pipe.flush()
            }
        }
    }

    fn resize(&mut self, cols: u16, rows: u16) {
        match self {
            Self::DirectConPty { hpcon, .. } => unsafe {
                let _ = ResizePseudoConsole(
                    *hpcon,
                    COORD {
                        X: cols.min(i16::MAX as u16) as i16,
                        Y: rows.min(i16::MAX as u16) as i16,
                    },
                );
            },
            Self::WorkerBridge { control_write, .. } => {
                let Some(pipe) = control_write.as_mut() else {
                    return;
                };
                let mut frame = [0u8; 5];
                frame[0] = WORKER_FRAME_RESIZE;
                frame[1..3].copy_from_slice(&cols.to_be_bytes());
                frame[3..5].copy_from_slice(&rows.to_be_bytes());
                let _ = pipe.write_all(&frame);
                let _ = pipe.flush();
            }
        }
    }

    fn terminate(&mut self) {
        match self {
            Self::DirectConPty { process_handle, .. } => unsafe {
                TerminateProcess(*process_handle, 1);
            },
            Self::WorkerBridge {
                process_handle,
                control_write,
            } => {
                if let Some(pipe) = control_write.as_mut() {
                    let _ = pipe.write_all(&[WORKER_FRAME_CLOSE]);
                    let _ = pipe.flush();
                }
                unsafe {
                    TerminateProcess(*process_handle, 1);
                }
            }
        }
    }

    fn finish_and_wait(&mut self) -> Option<i32> {
        match self {
            Self::DirectConPty {
                hpcon,
                process_handle,
                input_write,
            } => {
                let _ = input_write.take();
                unsafe {
                    WaitForSingleObject(*process_handle, 5_000);
                    let mut code: u32 = 0;
                    let ok = GetExitCodeProcess(*process_handle, &mut code);
                    ClosePseudoConsole(*hpcon);
                    CloseHandle(*process_handle);
                    if ok != 0 && code != STILL_ACTIVE as u32 {
                        Some(code as i32)
                    } else {
                        None
                    }
                }
            }
            Self::WorkerBridge {
                process_handle,
                control_write,
            } => {
                let _ = control_write.take();
                unsafe {
                    WaitForSingleObject(*process_handle, 5_000);
                    let mut code: u32 = 0;
                    let ok = GetExitCodeProcess(*process_handle, &mut code);
                    CloseHandle(*process_handle);
                    if ok != 0 && code != STILL_ACTIVE as u32 {
                        Some(code as i32)
                    } else {
                        None
                    }
                }
            }
        }
    }
}

enum AuthSpawnError {
    AuthFailed(u32),
    SystemError(u32, String),
}

pub(crate) async fn run_terminal_session(
    request_id: String,
    session_id: String,
    mut cols: u16,
    mut rows: u16,
    mut event_rx: mpsc::Receiver<TerminalEvent>,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
) {
    if !send_opened_ok(&outbound_tx, &request_id, &session_id).await {
        return;
    }

    let hostname = std::env::var("COMPUTERNAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "Windows".to_string());

    let banner = format!(
        "\r\nFlowloom Remote Terminal — Windows Login ({hostname})\r\nAuthentication is verified by Windows Security. Agent never bypasses OS logon.\r\n\r\n"
    );
    if !send_output_chunk(&outbound_tx, &session_id, banner.as_bytes()).await {
        return;
    }

    let mut attempts = 0usize;
    let mut final_exit: Option<i32> = None;
    let mut final_reason = "browser_closed";
    let mut skip_next_lf = false;

    while attempts < MAX_LOGIN_ATTEMPTS {
        let raw_user = match read_login_line_with_resize(
            &mut event_rx,
            &outbound_tx,
            &session_id,
            "Username (user or DOMAIN\\user): ",
            true,
            &mut skip_next_lf,
            &mut cols,
            &mut rows,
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

        if raw_user.is_empty() {
            continue;
        }

        let password = match read_login_line_with_resize(
            &mut event_rx,
            &outbound_tx,
            &session_id,
            "Password: ",
            false,
            &mut skip_next_lf,
            &mut cols,
            &mut rows,
        )
        .await
        {
            PromptLineOutcome::Line(pw) => pw,
            PromptLineOutcome::Interrupted => continue,
            PromptLineOutcome::Eof | PromptLineOutcome::Closed => {
                final_reason = "browser_closed";
                break;
            }
        };

        let spawn_result = tokio::task::spawn_blocking(move || {
            authenticate_and_spawn_session(&raw_user, password, cols, rows)
        })
        .await;

        match spawn_result {
            Ok(Ok(backend)) => {
                let (exit_code, reason) =
                    drive_windows_session(backend, &session_id, &mut event_rx, &outbound_tx).await;
                final_exit = exit_code;
                final_reason = reason;
                break;
            }
            Ok(Err(AuthSpawnError::AuthFailed(code))) => {
                attempts += 1;
                let msg = format!(
                    "\r\nLogin incorrect (Windows error {code}).\r\n\r\n"
                );
                if !send_output_chunk(&outbound_tx, &session_id, msg.as_bytes()).await {
                    final_reason = "ws_disconnected";
                    break;
                }
                tokio::time::sleep(Duration::from_secs(1)).await;
                if attempts >= MAX_LOGIN_ATTEMPTS {
                    let _ = send_output_chunk(
                        &outbound_tx,
                        &session_id,
                        b"Too many failed login attempts.\r\n",
                    )
                    .await;
                    final_reason = "auth_failed";
                    final_exit = Some(1);
                    break;
                }
            }
            Ok(Err(AuthSpawnError::SystemError(code, detail))) => {
                let msg = format!(
                    "\r\nUnable to start authenticated Windows terminal (error {code}: {detail}).\r\n"
                );
                let _ = send_output_chunk(&outbound_tx, &session_id, msg.as_bytes()).await;
                final_reason = "terminal_error";
                final_exit = Some(1);
                break;
            }
            Err(err) => {
                let msg = format!("\r\nInternal logon task failure: {err}\r\n");
                let _ = send_output_chunk(&outbound_tx, &session_id, msg.as_bytes()).await;
                final_reason = "terminal_error";
                final_exit = Some(1);
                break;
            }
        }
    }

    send_closed(&outbound_tx, &session_id, final_exit, final_reason).await;
}

async fn read_login_line_with_resize(
    event_rx: &mut mpsc::Receiver<TerminalEvent>,
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    session_id: &str,
    prompt: &str,
    echo: bool,
    skip_next_lf: &mut bool,
    cols: &mut u16,
    rows: &mut u16,
) -> PromptLineOutcome {
    let _ = (cols, rows);
    read_login_line(event_rx, outbound_tx, session_id, prompt, echo, skip_next_lf).await
}

async fn drive_windows_session(
    backend: WindowsTerminalBackend,
    session_id: &str,
    event_rx: &mut mpsc::Receiver<TerminalEvent>,
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
) -> (Option<i32>, &'static str) {
    let (mut reader_file, control) = backend.split();
    let control = std::sync::Arc::new(std::sync::Mutex::new(control));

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
                Err(_) => break,
            }
        }
    });

    // 输入与控制流独立于输出发送，避免大量 stdout 积压时阻塞 Ctrl+C 等快捷键透传。
    let (stop_tx, mut stop_rx) = tokio::sync::watch::channel(false);
    let out_control = std::sync::Arc::clone(&control);
    let out_fut = async move {
        let mut reason: Option<&'static str> = None;
        while let Some(chunk) = out_rx.recv().await {
            if !send_output_chunk(outbound_tx, session_id, &chunk).await {
                reason = Some("ws_disconnected");
                if let Ok(mut guard) = out_control.lock() {
                    guard.terminate();
                }
                break;
            }
        }
        let _ = stop_tx.send(true);
        reason
    };

    let in_control = std::sync::Arc::clone(&control);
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
                        if let Ok(mut guard) = in_control.lock() {
                            guard.terminate();
                        }
                        break;
                    };
                    match ev {
                        TerminalEvent::Input(data) => {
                            let write_err = in_control
                                .lock()
                                .map(|mut guard| guard.write_input(&data).is_err())
                                .unwrap_or(true);
                            if write_err {
                                break;
                            }
                        }
                        TerminalEvent::Resize { cols, rows } => {
                            if let Ok(mut guard) = in_control.lock() {
                                guard.resize(cols, rows);
                            }
                        }
                        TerminalEvent::Close => {
                            reason = Some("browser_closed");
                            if let Ok(mut guard) = in_control.lock() {
                                guard.terminate();
                            }
                            break;
                        }
                    }
                }
            }
        }
        reason
    };

    let (out_reason, in_reason) = tokio::join!(out_fut, in_fut);
    let close_reason = out_reason.or(in_reason).unwrap_or("process_exited");

    let exit_code = tokio::task::spawn_blocking(move || {
        control
            .lock()
            .ok()
            .and_then(|mut guard| guard.finish_and_wait())
    })
    .await
    .ok()
    .flatten();
    let _ = tokio::task::spawn_blocking(move || {
        let _ = reader_handle.join();
    })
    .await;
    (exit_code, close_reason)
}

fn split_windows_username(raw: &str) -> (Option<&str>, &str) {
    if let Some((domain, user)) = raw.split_once('\\') {
        let domain_trimmed = domain.trim();
        let user_trimmed = user.trim();
        let effective_domain = if domain_trimmed.is_empty() {
            "."
        } else {
            domain_trimmed
        };
        (Some(effective_domain), user_trimmed)
    } else if raw.contains('@') {
        (None, raw.trim())
    } else {
        (Some("."), raw.trim())
    }
}

fn authenticate_and_spawn_session(
    raw_user: &str,
    password: Zeroizing<String>,
    cols: u16,
    rows: u16,
) -> Result<WindowsTerminalBackend, AuthSpawnError> {
    let (domain_opt, user) = split_windows_username(raw_user);
    if user.is_empty() {
        return Err(AuthSpawnError::AuthFailed(ERROR_LOGON_FAILURE));
    }

    let user_w = to_wide_null(user);
    let domain_w = domain_opt.map(to_wide_null);
    let pass_w = Zeroizing::new(to_wide_null(&password));
    drop(password);

    let mut token: HANDLE = INVALID_HANDLE_VALUE;
    let logon_ok = unsafe {
        LogonUserW(
            user_w.as_ptr(),
            domain_w.as_ref().map_or(ptr::null(), |d| d.as_ptr()),
            pass_w.as_ptr(),
            LOGON32_LOGON_INTERACTIVE,
            LOGON32_PROVIDER_DEFAULT,
            &mut token,
        )
    };

    if logon_ok == 0 {
        let err = unsafe { GetLastError() };
        return Err(classify_win32_error(err));
    }

    match spawn_conpty_as_user(token, cols, rows) {
        Ok(backend) => {
            unsafe { CloseHandle(token) };
            Ok(backend)
        }
        Err(ERROR_PRIVILEGE_NOT_HELD) => {
            unsafe { CloseHandle(token) };
            spawn_worker_with_logon(&user_w, domain_w.as_deref(), &pass_w, cols, rows)
        }
        Err(code) => {
            unsafe { CloseHandle(token) };
            Err(classify_win32_error(code))
        }
    }
}

fn spawn_conpty_as_user(
    token: HANDLE,
    cols: u16,
    rows: u16,
) -> Result<WindowsTerminalBackend, u32> {
    let (pty_in_read, pty_in_write) = create_pipe_pair(false, false)?;
    let (pty_out_read, pty_out_write) = create_pipe_pair(false, false).map_err(|err| {
        unsafe {
            CloseHandle(pty_in_read);
            CloseHandle(pty_in_write);
        }
        err
    })?;

    let mut hpcon: HPCON = 0;
    let hr = unsafe {
        CreatePseudoConsole(
            COORD {
                X: cols.min(i16::MAX as u16) as i16,
                Y: rows.min(i16::MAX as u16) as i16,
            },
            pty_in_read,
            pty_out_write,
            0,
            &mut hpcon,
        )
    };
    unsafe {
        CloseHandle(pty_in_read);
        CloseHandle(pty_out_write);
    }
    if hr != 0 {
        unsafe {
            CloseHandle(pty_in_write);
            CloseHandle(pty_out_read);
        }
        return Err(hr as u32);
    }

    let mut attr_buf = match build_conpty_attr_list(hpcon) {
        Ok(buf) => buf,
        Err(err) => {
            unsafe {
                ClosePseudoConsole(hpcon);
                CloseHandle(pty_in_write);
                CloseHandle(pty_out_read);
            }
            return Err(err);
        }
    };

    let mut startup_info: STARTUPINFOEXW = unsafe { std::mem::zeroed() };
    startup_info.StartupInfo.cb = std::mem::size_of::<STARTUPINFOEXW>() as u32;
    startup_info.lpAttributeList = attr_buf.as_mut_ptr() as LPPROC_THREAD_ATTRIBUTE_LIST;

    let mut env_block: *mut core::ffi::c_void = ptr::null_mut();
    let env_ok = unsafe { CreateEnvironmentBlock(&mut env_block, token, FALSE) };
    if env_ok == 0 {
        env_block = ptr::null_mut();
    }
    let cwd_w = extract_env_value_wide(env_block, "USERPROFILE");

    let mut proc_info: PROCESS_INFORMATION = unsafe { std::mem::zeroed() };
    let mut launched = false;
    let mut last_err = 0u32;

    for cmd in SHELL_CANDIDATES {
        let mut cmd_w = to_wide_null(cmd);
        let ok = unsafe {
            CreateProcessAsUserW(
                token,
                ptr::null(),
                cmd_w.as_mut_ptr(),
                ptr::null(),
                ptr::null(),
                FALSE,
                EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT,
                env_block,
                cwd_w.as_ref().map_or(ptr::null(), |p| p.as_ptr()),
                &startup_info.StartupInfo,
                &mut proc_info,
            )
        };
        if ok != 0 {
            launched = true;
            break;
        }
        last_err = unsafe { GetLastError() };
        if last_err != ERROR_FILE_NOT_FOUND {
            break;
        }
    }

    if !env_block.is_null() {
        unsafe { DestroyEnvironmentBlock(env_block) };
    }
    unsafe { DeleteProcThreadAttributeList(startup_info.lpAttributeList) };

    if !launched {
        unsafe {
            ClosePseudoConsole(hpcon);
            CloseHandle(pty_in_write);
            CloseHandle(pty_out_read);
        }
        return Err(last_err);
    }

    unsafe { CloseHandle(proc_info.hThread) };
    let input_write = unsafe { File::from_raw_handle(pty_in_write as RawHandle) };
    let output_read = unsafe { File::from_raw_handle(pty_out_read as RawHandle) };

    Ok(WindowsTerminalBackend::DirectConPty {
        hpcon,
        process_handle: proc_info.hProcess,
        input_write,
        output_read,
    })
}

fn spawn_worker_with_logon(
    user_w: &[u16],
    domain_w: Option<&[u16]>,
    pass_w: &[u16],
    cols: u16,
    rows: u16,
) -> Result<WindowsTerminalBackend, AuthSpawnError> {
    let exe_path = std::env::current_exe()
        .map_err(|err| AuthSpawnError::SystemError(0, format!("current_exe failed: {err}")))?;
    let exe_str = exe_path.to_string_lossy();
    let exe_w = to_wide_null(&exe_str);
    let cmd_str = format!("\"{exe_str}\" {WORKER_FLAG} --cols {cols} --rows {rows}");
    let mut cmd_w = to_wide_null(&cmd_str);

    let (child_in_read, child_in_write) = create_pipe_pair(true, false)
        .map_err(|err| AuthSpawnError::SystemError(err, format!("create pipe failed: {err}")))?;
    let (child_out_read, child_out_write) = match create_pipe_pair(false, true) {
        Ok(pair) => pair,
        Err(err) => {
            unsafe {
                CloseHandle(child_in_read);
                CloseHandle(child_in_write);
            }
            return Err(AuthSpawnError::SystemError(err, format!("create pipe failed: {err}")));
        }
    };

    let mut startup_info: STARTUPINFOW = unsafe { std::mem::zeroed() };
    startup_info.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
    startup_info.dwFlags = STARTF_USESTDHANDLES;
    startup_info.hStdInput = child_in_read;
    startup_info.hStdOutput = child_out_write;
    startup_info.hStdError = child_out_write;

    let mut proc_info: PROCESS_INFORMATION = unsafe { std::mem::zeroed() };
    let ok = unsafe {
        CreateProcessWithLogonW(
            user_w.as_ptr(),
            domain_w.map_or(ptr::null(), |d| d.as_ptr()),
            pass_w.as_ptr(),
            LOGON_WITH_PROFILE,
            exe_w.as_ptr(),
            cmd_w.as_mut_ptr(),
            CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT,
            ptr::null(),
            ptr::null(),
            &startup_info,
            &mut proc_info,
        )
    };

    unsafe {
        CloseHandle(child_in_read);
        CloseHandle(child_out_write);
    }

    if ok == 0 {
        let err = unsafe { GetLastError() };
        unsafe {
            CloseHandle(child_in_write);
            CloseHandle(child_out_read);
        }
        return Err(classify_win32_error(err));
    }

    unsafe { CloseHandle(proc_info.hThread) };
    let control_write = unsafe { File::from_raw_handle(child_in_write as RawHandle) };
    let output_read = unsafe { File::from_raw_handle(child_out_read as RawHandle) };

    Ok(WindowsTerminalBackend::WorkerBridge {
        process_handle: proc_info.hProcess,
        control_write,
        output_read,
    })
}

/// 仅在已通过 Windows `CreateProcessWithLogonW` 凭据验证后由子进程调用：
/// 在当前已鉴权用户的令牌上下文下创建 ConPTY 并启动交互式 Shell。
pub(crate) fn run_conpty_worker_if_requested() -> Option<ExitCode> {
    let mut args = std::env::args();
    let _exe = args.next();
    if args.next().as_deref() != Some(WORKER_FLAG) {
        return None;
    }

    let mut cols = 100u16;
    let mut rows = 30u16;
    while let Some(flag) = args.next() {
        match flag.as_str() {
            "--cols" => {
                if let Some(val) = args.next().and_then(|v| v.parse::<u16>().ok()) {
                    cols = val.clamp(10, 500);
                }
            }
            "--rows" => {
                if let Some(val) = args.next().and_then(|v| v.parse::<u16>().ok()) {
                    rows = val.clamp(4, 200);
                }
            }
            _ => {}
        }
    }

    Some(ExitCode::from(run_conpty_worker(cols, rows)))
}

fn run_conpty_worker(cols: u16, rows: u16) -> u8 {
    // 尽早提取并剥离继承的标准句柄：防止 conhost / PowerShell 复用父进程控制管道导致二进制帧错乱或绕过 ConPTY 编码。
    let stdout_handle = unsafe { GetStdHandle(STD_OUTPUT_HANDLE) };
    let stdin_handle = unsafe { GetStdHandle(STD_INPUT_HANDLE) };
    let stderr_handle = unsafe { GetStdHandle(STD_ERROR_HANDLE) };
    if stdout_handle.is_null()
        || stdout_handle == INVALID_HANDLE_VALUE
        || stdin_handle.is_null()
        || stdin_handle == INVALID_HANDLE_VALUE
    {
        return 1;
    }
    unsafe {
        SetHandleInformation(stdin_handle, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(stdout_handle, HANDLE_FLAG_INHERIT, 0);
        if !stderr_handle.is_null() && stderr_handle != INVALID_HANDLE_VALUE {
            SetHandleInformation(stderr_handle, HANDLE_FLAG_INHERIT, 0);
        }
        SetStdHandle(STD_INPUT_HANDLE, ptr::null_mut());
        SetStdHandle(STD_OUTPUT_HANDLE, ptr::null_mut());
        SetStdHandle(STD_ERROR_HANDLE, ptr::null_mut());
        // 重置可能从父进程或 CreateProcessWithLogonW 继承的 Ctrl+C 忽略标志，确保 ConPTY 内子进程能及时响应 Ctrl+C。
        SetConsoleCtrlHandler(None, FALSE);
    }

    let Ok((pty_in_read, pty_in_write)) = create_pipe_pair(false, false) else {
        return 1;
    };
    let Ok((pty_out_read, pty_out_write)) = create_pipe_pair(false, false) else {
        unsafe {
            CloseHandle(pty_in_read);
            CloseHandle(pty_in_write);
        }
        return 1;
    };

    let mut hpcon: HPCON = 0;
    let hr = unsafe {
        CreatePseudoConsole(
            COORD {
                X: cols.min(i16::MAX as u16) as i16,
                Y: rows.min(i16::MAX as u16) as i16,
            },
            pty_in_read,
            pty_out_write,
            0,
            &mut hpcon,
        )
    };
    unsafe {
        CloseHandle(pty_in_read);
        CloseHandle(pty_out_write);
    }
    if hr != 0 {
        unsafe {
            CloseHandle(pty_in_write);
            CloseHandle(pty_out_read);
        }
        return 1;
    }

    let Ok(mut attr_buf) = build_conpty_attr_list(hpcon) else {
        unsafe {
            ClosePseudoConsole(hpcon);
            CloseHandle(pty_in_write);
            CloseHandle(pty_out_read);
        }
        return 1;
    };

    let mut startup_info: STARTUPINFOEXW = unsafe { std::mem::zeroed() };
    startup_info.StartupInfo.cb = std::mem::size_of::<STARTUPINFOEXW>() as u32;
    startup_info.lpAttributeList = attr_buf.as_mut_ptr() as LPPROC_THREAD_ATTRIBUTE_LIST;

    let cwd_w = std::env::var("USERPROFILE")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .map(|s| to_wide_null(&s));

    let mut proc_info: PROCESS_INFORMATION = unsafe { std::mem::zeroed() };
    let mut launched = false;
    for cmd in SHELL_CANDIDATES {
        let mut cmd_w = to_wide_null(cmd);
        let ok = unsafe {
            CreateProcessW(
                ptr::null(),
                cmd_w.as_mut_ptr(),
                ptr::null(),
                ptr::null(),
                FALSE,
                EXTENDED_STARTUPINFO_PRESENT,
                ptr::null(),
                cwd_w.as_ref().map_or(ptr::null(), |p| p.as_ptr()),
                &startup_info.StartupInfo,
                &mut proc_info,
            )
        };
        if ok != 0 {
            launched = true;
            break;
        }
    }

    unsafe { DeleteProcThreadAttributeList(startup_info.lpAttributeList) };
    if !launched {
        unsafe {
            ClosePseudoConsole(hpcon);
            CloseHandle(pty_in_write);
            CloseHandle(pty_out_read);
        }
        return 1;
    }

    unsafe { CloseHandle(proc_info.hThread) };
    let process_handle = proc_info.hProcess;
    let process_handle_raw = process_handle as usize;
    let hpcon_raw = hpcon as usize;

    let mut pty_out = unsafe { File::from_raw_handle(pty_out_read as RawHandle) };
    let mut pty_in = unsafe { File::from_raw_handle(pty_in_write as RawHandle) };

    let mut host_stdout = unsafe { File::from_raw_handle(stdout_handle as RawHandle) };
    let mut host_stdin = unsafe { File::from_raw_handle(stdin_handle as RawHandle) };

    let out_thread = std::thread::spawn(move || {
        let mut buf = [0u8; PTY_READ_CHUNK_BYTES];
        loop {
            match pty_out.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if host_stdout.write_all(&buf[..n]).is_err() || host_stdout.flush().is_err() {
                        break;
                    }
                }
                Err(_) => break,
            }
        }
        std::mem::forget(host_stdout);
    });

    let in_thread = std::thread::spawn(move || {
        let mut tag = [0u8; 1];
        loop {
            if host_stdin.read_exact(&mut tag).is_err() {
                unsafe { TerminateProcess(process_handle_raw as HANDLE, 1) };
                break;
            }
            match tag[0] {
                WORKER_FRAME_INPUT => {
                    let mut len_buf = [0u8; 4];
                    if host_stdin.read_exact(&mut len_buf).is_err() {
                        break;
                    }
                    let len = u32::from_be_bytes(len_buf) as usize;
                    if len > 1024 * 1024 {
                        break;
                    }
                    let mut payload = vec![0u8; len];
                    if host_stdin.read_exact(&mut payload).is_err() {
                        break;
                    }
                    if pty_in.write_all(&payload).is_err() {
                        break;
                    }
                    let _ = pty_in.flush();
                }
                WORKER_FRAME_RESIZE => {
                    let mut size_buf = [0u8; 4];
                    if host_stdin.read_exact(&mut size_buf).is_err() {
                        break;
                    }
                    let new_cols = u16::from_be_bytes([size_buf[0], size_buf[1]]);
                    let new_rows = u16::from_be_bytes([size_buf[2], size_buf[3]]);
                    unsafe {
                        let _ = ResizePseudoConsole(
                            hpcon_raw as HPCON,
                            COORD {
                                X: new_cols.min(i16::MAX as u16) as i16,
                                Y: new_rows.min(i16::MAX as u16) as i16,
                            },
                        );
                    }
                }
                WORKER_FRAME_CLOSE => {
                    unsafe { TerminateProcess(process_handle_raw as HANDLE, 0) };
                    break;
                }
                _ => break,
            }
        }
        std::mem::forget(host_stdin);
    });

    let exit_code = unsafe {
        WaitForSingleObject(process_handle, INFINITE);
        let mut code: u32 = 0;
        let ok = GetExitCodeProcess(process_handle, &mut code);
        ClosePseudoConsole(hpcon);
        CloseHandle(process_handle);
        if ok != 0 { (code & 0xff) as u8 } else { 1 }
    };

    let _ = out_thread.join();
    drop(in_thread);
    exit_code
}

fn create_pipe_pair(inherit_read: bool, inherit_write: bool) -> Result<(HANDLE, HANDLE), u32> {
    let mut sa = SECURITY_ATTRIBUTES {
        nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
        lpSecurityDescriptor: ptr::null_mut(),
        bInheritHandle: if inherit_read || inherit_write { TRUE } else { FALSE },
    };
    let mut read_handle: HANDLE = INVALID_HANDLE_VALUE;
    let mut write_handle: HANDLE = INVALID_HANDLE_VALUE;
    let ok = unsafe { CreatePipe(&mut read_handle, &mut write_handle, &mut sa, 0) };
    if ok == 0 {
        return Err(unsafe { GetLastError() });
    }
    if (inherit_read || inherit_write) && !inherit_read {
        unsafe { SetHandleInformation(read_handle, HANDLE_FLAG_INHERIT, 0) };
    }
    if (inherit_read || inherit_write) && !inherit_write {
        unsafe { SetHandleInformation(write_handle, HANDLE_FLAG_INHERIT, 0) };
    }
    Ok((read_handle, write_handle))
}

fn build_conpty_attr_list(hpcon: HPCON) -> Result<Vec<u8>, u32> {
    let mut size: usize = 0;
    unsafe {
        InitializeProcThreadAttributeList(ptr::null_mut(), 1, 0, &mut size);
    }
    if size == 0 {
        return Err(unsafe { GetLastError() });
    }
    let mut buf = vec![0u8; size];
    let list_ptr = buf.as_mut_ptr() as LPPROC_THREAD_ATTRIBUTE_LIST;
    if unsafe { InitializeProcThreadAttributeList(list_ptr, 1, 0, &mut size) } == 0 {
        return Err(unsafe { GetLastError() });
    }
    if unsafe {
        UpdateProcThreadAttribute(
            list_ptr,
            0,
            PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE as usize,
            hpcon as *const core::ffi::c_void,
            std::mem::size_of::<HPCON>(),
            ptr::null_mut(),
            ptr::null_mut(),
        )
    } == 0
    {
        let err = unsafe { GetLastError() };
        unsafe { DeleteProcThreadAttributeList(list_ptr) };
        return Err(err);
    }
    Ok(buf)
}

fn classify_win32_error(code: u32) -> AuthSpawnError {
    match code {
        ERROR_LOGON_FAILURE
        | ERROR_ACCOUNT_DISABLED
        | ERROR_ACCOUNT_EXPIRED
        | ERROR_ACCOUNT_LOCKED_OUT
        | ERROR_PASSWORD_EXPIRED
        | ERROR_INVALID_LOGON_HOURS
        | ERROR_LOGON_TYPE_NOT_GRANTED => AuthSpawnError::AuthFailed(code),
        ERROR_ACCESS_DENIED => AuthSpawnError::SystemError(
            code,
            "Access denied (ensure Secondary Logon service is running or user can access agent binary)".to_string(),
        ),
        other => AuthSpawnError::SystemError(other, format!("Win32 error {other}")),
    }
}

fn extract_env_value_wide(env_block: *const core::ffi::c_void, key: &str) -> Option<Vec<u16>> {
    if env_block.is_null() {
        return None;
    }
    let key_upper = key.to_ascii_uppercase();
    let mut ptr = env_block as *const u16;
    loop {
        let mut len = 0usize;
        unsafe {
            while *ptr.add(len) != 0 {
                len += 1;
            }
        }
        if len == 0 {
            break;
        }
        let slice = unsafe { std::slice::from_raw_parts(ptr, len) };
        if let Ok(entry) = String::from_utf16(slice)
            && let Some((k, v)) = entry.split_once('=')
            && k.eq_ignore_ascii_case(&key_upper)
            && !v.trim().is_empty()
        {
            return Some(to_wide_null(v));
        }
        ptr = unsafe { ptr.add(len + 1) };
    }
    None
}

fn to_wide_null(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(Some(0)).collect()
}
