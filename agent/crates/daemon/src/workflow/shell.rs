use std::collections::HashMap;
use std::process::Stdio;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use tokio::io::{AsyncRead, AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;

const DEFAULT_SHELL_TIMEOUT_MS: u64 = 30_000;
const MAX_SHELL_OUTPUT_BYTES: usize = 512 * 1024;
const MAX_PENDING_DECODE_BYTES: usize = 4096;
const CANCEL_POLL_INTERVAL: Duration = Duration::from_millis(25);
const TRUNCATED_SUFFIX: &str = "\n...(truncated)";

/// 实时流式 Shell 日志回调：参数为 `(stream, text)`，其中 `stream` 为 `"stdout" | "stderr" | "system"`。
pub(crate) type ShellLogSink = Arc<dyn Fn(&str, &str) + Send + Sync>;

#[derive(Debug)]
pub(crate) enum ShellInvocation {
    Exec {
        command: String,
        shell: Option<String>,
    },
    Run {
        program: String,
        args: Vec<String>,
    },
}

impl ShellInvocation {
    fn display_command(&self) -> String {
        match self {
            ShellInvocation::Exec { command, .. } => command.trim().to_string(),
            ShellInvocation::Run { program, args } => {
                if args.is_empty() {
                    program.clone()
                } else {
                    let rendered_args = args
                        .iter()
                        .map(|arg| {
                            if arg.contains(char::is_whitespace) || arg.is_empty() {
                                format!("{arg:?}")
                            } else {
                                arg.clone()
                            }
                        })
                        .collect::<Vec<_>>()
                        .join(" ");
                    format!("{program} {rendered_args}")
                }
            }
        }
    }
}

#[derive(Debug, Default)]
pub(crate) struct ShellOptions {
    pub(crate) cwd: Option<String>,
    pub(crate) env: HashMap<String, String>,
    pub(crate) stdin: Option<String>,
    pub(crate) timeout_ms: Option<u64>,
    pub(crate) throw_on_error: bool,
}

#[derive(Debug)]
pub(crate) struct ShellResult {
    pub(crate) ok: bool,
    pub(crate) exit_code: i32,
    pub(crate) stdout: String,
    pub(crate) stderr: String,
    pub(crate) duration_ms: u64,
}

#[derive(Debug)]
pub(crate) enum ShellError {
    Cancelled,
    TimedOut(String),
    Failed(String),
}

/// 在目标 Agent 设备本地执行 Shell 命令，支持实时流式回传 stdout/stderr、超时控制、任务取消强杀与输出体积上限保护。
pub(crate) async fn execute_shell(
    invocation: ShellInvocation,
    options: ShellOptions,
    cancel_flag: Arc<AtomicBool>,
    run_deadline: Instant,
    log_sink: Option<ShellLogSink>,
) -> Result<ShellResult, ShellError> {
    if cancel_flag.load(Ordering::Relaxed) {
        return Err(ShellError::Cancelled);
    }

    let now = Instant::now();
    if now >= run_deadline {
        return Err(ShellError::TimedOut(
            "Workflow execution deadline exceeded before shell command started".to_string(),
        ));
    }

    let requested_timeout = Duration::from_millis(
        options
            .timeout_ms
            .unwrap_or(DEFAULT_SHELL_TIMEOUT_MS)
            .max(1),
    );
    let remaining_run = run_deadline.saturating_duration_since(now);
    let effective_timeout = requested_timeout.min(remaining_run);
    let cmd_deadline = now + effective_timeout;

    if let Some(sink) = log_sink.as_ref() {
        let preview = invocation.display_command();
        if !preview.is_empty() {
            sink("system", &format!("$ {preview}\n"));
        }
    }

    let mut cmd = build_command(&invocation);
    if let Some(cwd) = options.cwd.as_deref() {
        let trimmed = cwd.trim();
        if !trimmed.is_empty() {
            cmd.current_dir(trimmed);
        }
    }
    if !options.env.is_empty() {
        cmd.envs(&options.env);
    }

    if options.stdin.is_some() {
        cmd.stdin(Stdio::piped());
    } else {
        cmd.stdin(Stdio::null());
    }
    cmd.stdout(Stdio::piped());
    cmd.stderr(Stdio::piped());
    cmd.kill_on_drop(true);

    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let started_at = Instant::now();
    let mut child = cmd
        .spawn()
        .map_err(|err| ShellError::Failed(format!("Failed to spawn shell command: {err}")))?;

    if let Some(stdin_text) = options.stdin
        && let Some(mut stdin_pipe) = child.stdin.take()
    {
        tokio::spawn(async move {
            let _ = stdin_pipe.write_all(stdin_text.as_bytes()).await;
            let _ = stdin_pipe.shutdown().await;
        });
    }

    let stdout_pipe = child.stdout.take();
    let stderr_pipe = child.stderr.take();
    let stdout_sink = log_sink.clone();
    let stderr_sink = log_sink;

    let stdout_task = tokio::spawn(async move {
        match stdout_pipe {
            Some(pipe) => {
                read_capped_streaming(pipe, MAX_SHELL_OUTPUT_BYTES, "stdout", stdout_sink).await
            }
            None => Vec::new(),
        }
    });
    let stderr_task = tokio::spawn(async move {
        match stderr_pipe {
            Some(pipe) => {
                read_capped_streaming(pipe, MAX_SHELL_OUTPUT_BYTES, "stderr", stderr_sink).await
            }
            None => Vec::new(),
        }
    });

    let exit_status = loop {
        if cancel_flag.load(Ordering::Relaxed) {
            let _ = child.kill().await;
            let _ = child.wait().await;
            stdout_task.abort();
            stderr_task.abort();
            return Err(ShellError::Cancelled);
        }

        let now = Instant::now();
        if now >= cmd_deadline {
            let _ = child.kill().await;
            let _ = child.wait().await;
            stdout_task.abort();
            stderr_task.abort();
            return Err(ShellError::TimedOut(format!(
                "Shell command timed out after {} ms",
                effective_timeout.as_millis()
            )));
        }

        let slice = CANCEL_POLL_INTERVAL.min(cmd_deadline.saturating_duration_since(now));
        tokio::select! {
            waited = child.wait() => {
                break waited.map_err(|err| ShellError::Failed(format!("Failed while waiting for shell command: {err}")))?;
            }
            _ = tokio::time::sleep(slice) => {}
        }
    };

    let stdout_bytes = stdout_task.await.unwrap_or_default();
    let stderr_bytes = stderr_task.await.unwrap_or_default();
    let duration_ms = started_at.elapsed().as_millis().min(u64::MAX as u128) as u64;
    let exit_code = exit_status.code().unwrap_or(-1);
    let ok = exit_status.success();
    let stdout = decode_bytes_line_aware(&stdout_bytes);
    let stderr = decode_bytes_line_aware(&stderr_bytes);

    if options.throw_on_error && !ok {
        let preview = if !stderr.trim().is_empty() {
            stderr.trim()
        } else {
            stdout.trim()
        };
        let detail = if preview.is_empty() {
            format!("Shell command exited with status {exit_code}")
        } else {
            let clipped: String = preview.chars().take(512).collect();
            format!("Shell command exited with status {exit_code}: {clipped}")
        };
        return Err(ShellError::Failed(detail));
    }

    Ok(ShellResult {
        ok,
        exit_code,
        stdout,
        stderr,
        duration_ms,
    })
}

fn build_command(invocation: &ShellInvocation) -> Command {
    match invocation {
        ShellInvocation::Run { program, args } => {
            let mut cmd = Command::new(program);
            cmd.args(args);
            cmd
        }
        ShellInvocation::Exec { command, shell } => {
            if let Some(custom_shell) = shell
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
            {
                let lower = custom_shell.to_ascii_lowercase();
                let mut cmd = Command::new(custom_shell);
                if lower.ends_with("cmd") || lower.ends_with("cmd.exe") {
                    apply_cmd_command(&mut cmd, command);
                } else if lower.contains("powershell")
                    || lower.ends_with("pwsh")
                    || lower.ends_with("pwsh.exe")
                {
                    cmd.args(["-NoProfile", "-NonInteractive", "-Command", command]);
                } else {
                    cmd.args(["-c", command]);
                }
                cmd
            } else {
                #[cfg(windows)]
                {
                    let mut cmd = Command::new("cmd");
                    apply_cmd_command(&mut cmd, command);
                    cmd
                }
                #[cfg(not(windows))]
                {
                    let mut cmd = Command::new("sh");
                    cmd.args(["-c", command]);
                    cmd
                }
            }
        }
    }
}

/// 在 Windows 上通过 `cmd /S /C "<command>"` 配合 `raw_arg` 透传命令，避免 Rust CRT 转义将引号变成 `\"`。
fn apply_cmd_command(cmd: &mut Command, command: &str) {
    #[cfg(windows)]
    {
        cmd.arg("/S").arg("/C").raw_arg(format!("\"{command}\""));
    }
    #[cfg(not(windows))]
    {
        cmd.args(["/C", command]);
    }
}

async fn read_capped_streaming<R: AsyncRead + Unpin>(
    mut reader: R,
    max_bytes: usize,
    stream_name: &'static str,
    log_sink: Option<ShellLogSink>,
) -> Vec<u8> {
    let mut output = Vec::new();
    let mut decoder = StreamDecoder::default();
    let mut buf = [0u8; 4096];
    let mut truncated = false;

    loop {
        match reader.read(&mut buf).await {
            Ok(0) => break,
            Ok(n) => {
                if !truncated {
                    let remaining = max_bytes.saturating_sub(output.len());
                    if n <= remaining {
                        output.extend_from_slice(&buf[..n]);
                        if let Some(sink) = log_sink.as_ref() {
                            decoder.push(&buf[..n], stream_name, sink);
                        }
                    } else {
                        if remaining > 0 {
                            output.extend_from_slice(&buf[..remaining]);
                            if let Some(sink) = log_sink.as_ref() {
                                decoder.push(&buf[..remaining], stream_name, sink);
                            }
                        }
                        output.extend_from_slice(TRUNCATED_SUFFIX.as_bytes());
                        if let Some(sink) = log_sink.as_ref() {
                            decoder.finish(stream_name, sink);
                            sink(stream_name, TRUNCATED_SUFFIX);
                        }
                        truncated = true;
                    }
                }
            }
            Err(_) => break,
        }
    }

    if let Some(sink) = log_sink.as_ref() {
        decoder.finish(stream_name, sink);
    }

    output
}

/// 增量终端输出解码器：
/// - 优先按 UTF-8 无损解码，保留原始 ANSI 转义序列；
/// - 在 Windows 上对非 UTF-8 字节（如 GBK/CP936、Shift-JIS 等系统 OEM/ANSI 代码页）按行自动回退解码，
///   同时避免多字节字符在 4 KiB 读取边界被截断成乱码。
#[derive(Default)]
struct StreamDecoder {
    pending: Vec<u8>,
}

impl StreamDecoder {
    fn push(&mut self, incoming: &[u8], stream_name: &str, sink: &ShellLogSink) {
        self.pending.extend_from_slice(incoming);
        let mut out = String::new();

        if let Some(last_nl) = self.pending.iter().rposition(|&b| b == b'\n') {
            out.push_str(&decode_bytes_line_aware(&self.pending[..=last_nl]));
            self.pending.drain(..=last_nl);
        }

        if !self.pending.is_empty() {
            self.drain_tail(&mut out);
        }

        if !out.is_empty() {
            sink(stream_name, &out);
        }
    }

    fn finish(&mut self, stream_name: &str, sink: &ShellLogSink) {
        if self.pending.is_empty() {
            return;
        }
        let tail = decode_bytes_line_aware(&self.pending);
        self.pending.clear();
        if !tail.is_empty() {
            sink(stream_name, &tail);
        }
    }

    fn drain_tail(&mut self, out: &mut String) {
        match std::str::from_utf8(&self.pending) {
            Ok(valid) => {
                out.push_str(valid);
                self.pending.clear();
            }
            Err(err) => {
                if err.error_len().is_none() {
                    let valid_up_to = err.valid_up_to();
                    if valid_up_to > 0 {
                        if let Ok(valid) = std::str::from_utf8(&self.pending[..valid_up_to]) {
                            out.push_str(valid);
                        }
                        self.pending.drain(..valid_up_to);
                    }
                    return;
                }

                #[cfg(windows)]
                {
                    if let Some(decoded) = try_decode_windows_strict(&self.pending) {
                        out.push_str(&decoded);
                        self.pending.clear();
                    } else if self.pending.len() > 1
                        && let Some(decoded) =
                            try_decode_windows_strict(&self.pending[..self.pending.len() - 1])
                    {
                        out.push_str(&decoded);
                        let keep_from = self.pending.len() - 1;
                        self.pending.drain(..keep_from);
                    } else if self.pending.len() >= MAX_PENDING_DECODE_BYTES {
                        out.push_str(&decode_segment(&self.pending));
                        self.pending.clear();
                    }
                }

                #[cfg(not(windows))]
                {
                    let mut offset = 0usize;
                    while offset < self.pending.len() {
                        match std::str::from_utf8(&self.pending[offset..]) {
                            Ok(valid) => {
                                out.push_str(valid);
                                offset = self.pending.len();
                            }
                            Err(inner) => {
                                let valid_up_to = inner.valid_up_to();
                                if valid_up_to > 0 {
                                    if let Ok(valid) = std::str::from_utf8(
                                        &self.pending[offset..offset + valid_up_to],
                                    ) {
                                        out.push_str(valid);
                                    }
                                    offset += valid_up_to;
                                }
                                match inner.error_len() {
                                    Some(bad_len) => {
                                        out.push('\u{FFFD}');
                                        offset += bad_len;
                                    }
                                    None => break,
                                }
                            }
                        }
                    }
                    self.pending.drain(..offset);
                }
            }
        }
    }
}

/// 按行解码完整字节缓冲区，兼容同一命令中混排 UTF-8（如 git/node）与 Windows OEM 代码页（如 cmd/ipconfig）输出。
fn decode_bytes_line_aware(bytes: &[u8]) -> String {
    if bytes.is_empty() {
        return String::new();
    }
    if let Ok(valid) = std::str::from_utf8(bytes) {
        return valid.to_owned();
    }

    let mut result = String::with_capacity(bytes.len());
    for line in bytes.split_inclusive(|&b| b == b'\n') {
        result.push_str(&decode_segment(line));
    }
    result
}

fn decode_segment(segment: &[u8]) -> String {
    if let Ok(valid) = std::str::from_utf8(segment) {
        return valid.to_owned();
    }

    #[cfg(windows)]
    {
        if let Some(decoded) = try_decode_windows_strict(segment) {
            return decoded;
        }
        if let Some(decoded) =
            decode_windows_codepage(segment, windows_sys::Win32::Globalization::CP_OEMCP, false)
        {
            return decoded;
        }
    }

    String::from_utf8_lossy(segment).into_owned()
}

#[cfg(windows)]
fn try_decode_windows_strict(bytes: &[u8]) -> Option<String> {
    use windows_sys::Win32::Globalization::{CP_ACP, CP_OEMCP};
    decode_windows_codepage(bytes, CP_OEMCP, true)
        .or_else(|| decode_windows_codepage(bytes, CP_ACP, true))
}

#[cfg(windows)]
fn decode_windows_codepage(bytes: &[u8], code_page: u32, strict: bool) -> Option<String> {
    use windows_sys::Win32::Globalization::{MB_ERR_INVALID_CHARS, MultiByteToWideChar};

    if bytes.is_empty() {
        return Some(String::new());
    }
    let src_len = i32::try_from(bytes.len()).ok()?;
    let flags = if strict { MB_ERR_INVALID_CHARS } else { 0 };

    // SAFETY: 传入有效只读切片指针与长度，首次调用查询所需 UTF-16 缓冲区长度，二次调用写入已分配缓冲区。
    let wide_len = unsafe {
        MultiByteToWideChar(
            code_page,
            flags,
            bytes.as_ptr(),
            src_len,
            std::ptr::null_mut(),
            0,
        )
    };
    if wide_len <= 0 {
        return None;
    }

    let mut wide = vec![0u16; wide_len as usize];
    let written = unsafe {
        MultiByteToWideChar(
            code_page,
            flags,
            bytes.as_ptr(),
            src_len,
            wide.as_mut_ptr(),
            wide_len,
        )
    };
    if written <= 0 {
        return None;
    }
    wide.truncate(written as usize);

    if strict {
        String::from_utf16(&wide).ok()
    } else {
        Some(String::from_utf16_lossy(&wide))
    }
}
