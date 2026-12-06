use tokio::sync::mpsc;
use zeroize::Zeroizing;

use crate::server::WsOutboundMessage;
use crate::terminal::{TerminalEvent, send_output_chunk};

const MAX_PROMPT_INPUT_BYTES: usize = 256;

pub(crate) enum PromptLineOutcome {
    Line(Zeroizing<String>),
    Interrupted,
    Eof,
    Closed,
}

/// 在 PTY 认证前置阶段读取一行用户登录输入（支持 UTF-8 字符、退格、CRLF 跨次去重、Ctrl+C 与 Ctrl+D）。
pub(crate) async fn read_login_line(
    event_rx: &mut mpsc::Receiver<TerminalEvent>,
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    session_id: &str,
    prompt: &str,
    echo: bool,
    skip_next_lf: &mut bool,
) -> PromptLineOutcome {
    if !send_output_chunk(outbound_tx, session_id, prompt.as_bytes()).await {
        return PromptLineOutcome::Closed;
    }

    let mut buffer = Zeroizing::new(String::new());
    let mut utf8_pending = Vec::<u8>::with_capacity(4);

    while let Some(ev) = event_rx.recv().await {
        match ev {
            TerminalEvent::Close => return PromptLineOutcome::Closed,
            TerminalEvent::Resize { .. } => {}
            TerminalEvent::Input(bytes) => {
                for byte in bytes {
                    if *skip_next_lf {
                        *skip_next_lf = false;
                        if byte == b'\n' {
                            continue;
                        }
                    }

                    match byte {
                        b'\r' => {
                            *skip_next_lf = true;
                            if !send_output_chunk(outbound_tx, session_id, b"\r\n").await {
                                return PromptLineOutcome::Closed;
                            }
                            return PromptLineOutcome::Line(buffer);
                        }
                        b'\n' => {
                            if !send_output_chunk(outbound_tx, session_id, b"\r\n").await {
                                return PromptLineOutcome::Closed;
                            }
                            return PromptLineOutcome::Line(buffer);
                        }
                        0x03 => {
                            if !send_output_chunk(outbound_tx, session_id, b"^C\r\n").await {
                                return PromptLineOutcome::Closed;
                            }
                            return PromptLineOutcome::Interrupted;
                        }
                        0x04 => {
                            if buffer.is_empty() {
                                return PromptLineOutcome::Eof;
                            }
                        }
                        0x7f | 0x08 => {
                            utf8_pending.clear();
                            if buffer.pop().is_some()
                                && echo
                                && !send_output_chunk(outbound_tx, session_id, b"\x08 \x08").await
                            {
                                return PromptLineOutcome::Closed;
                            }
                        }
                        0x00..=0x1f => {
                            // 忽略其余控制字符（如 ESC 序列前缀）
                        }
                        b => {
                            if buffer.len() >= MAX_PROMPT_INPUT_BYTES {
                                continue;
                            }
                            if b < 0x80 {
                                utf8_pending.clear();
                                let ch = b as char;
                                buffer.push(ch);
                                if echo && !send_output_chunk(outbound_tx, session_id, &[b]).await {
                                    return PromptLineOutcome::Closed;
                                }
                            } else {
                                utf8_pending.push(b);
                                match std::str::from_utf8(&utf8_pending) {
                                    Ok(s) => {
                                        for ch in s.chars() {
                                            if !ch.is_control()
                                                && buffer.len() < MAX_PROMPT_INPUT_BYTES
                                            {
                                                buffer.push(ch);
                                            }
                                        }
                                        if echo
                                            && !send_output_chunk(
                                                outbound_tx,
                                                session_id,
                                                s.as_bytes(),
                                            )
                                            .await
                                        {
                                            return PromptLineOutcome::Closed;
                                        }
                                        utf8_pending.clear();
                                    }
                                    Err(err) if err.error_len().is_none() => {
                                        // 多字节 UTF-8 尚未接收完整，等待后续字节
                                    }
                                    Err(_) => {
                                        utf8_pending.clear();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    PromptLineOutcome::Closed
}
