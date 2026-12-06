use std::collections::HashMap;
use std::process::Stdio;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use tokio::io::{AsyncRead, AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;

const DEFAULT_SHELL_TIMEOUT_MS: u64 = 30_000;
const MAX_SHELL_OUTPUT_BYTES: usize = 512 * 1024;
const CANCEL_POLL_INTERVAL: Duration = Duration::from_millis(25);
const TRUNCATED_SUFFIX: &str = "\n...(truncated)";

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

/// 在目标 Agent 设备本地执行 Shell 命令，支持超时控制、任务取消时强杀子进程与输出体积上限保护。
pub(crate) async fn execute_shell(
    invocation: ShellInvocation,
    options: ShellOptions,
    cancel_flag: Arc<AtomicBool>,
    run_deadline: Instant,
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
    let stdout_task = tokio::spawn(async move {
        match stdout_pipe {
            Some(pipe) => read_capped(pipe, MAX_SHELL_OUTPUT_BYTES).await,
            None => Vec::new(),
        }
    });
    let stderr_task = tokio::spawn(async move {
        match stderr_pipe {
            Some(pipe) => read_capped(pipe, MAX_SHELL_OUTPUT_BYTES).await,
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
    let stdout = String::from_utf8_lossy(&stdout_bytes).into_owned();
    let stderr = String::from_utf8_lossy(&stderr_bytes).into_owned();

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
                    cmd.args(["/C", command]);
                } else if lower.contains("powershell") || lower.ends_with("pwsh") || lower.ends_with("pwsh.exe") {
                    cmd.args(["-NoProfile", "-NonInteractive", "-Command", command]);
                } else {
                    cmd.args(["-c", command]);
                }
                cmd
            } else {
                #[cfg(windows)]
                {
                    let mut cmd = Command::new("cmd");
                    cmd.args(["/C", command]);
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

async fn read_capped<R: AsyncRead + Unpin>(mut reader: R, max_bytes: usize) -> Vec<u8> {
    let mut output = Vec::new();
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
                    } else {
                        output.extend_from_slice(&buf[..remaining]);
                        truncated = true;
                    }
                }
            }
            Err(_) => break,
        }
    }

    if truncated {
        output.extend_from_slice(TRUNCATED_SUFFIX.as_bytes());
    }
    output
}
