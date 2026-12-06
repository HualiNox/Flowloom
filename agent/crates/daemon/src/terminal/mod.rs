use std::collections::HashMap;
use std::sync::Arc;

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use tokio::sync::{Mutex, mpsc};

use crate::api::ws::WsClientFrame;
use crate::server::WsOutboundMessage;

mod login_prompt;
#[cfg(unix)]
mod unix;
#[cfg(windows)]
mod windows;

const MAX_TERMINAL_SESSIONS: usize = 8;
const TERMINAL_EVENT_BUFFER: usize = 256;
pub(crate) const PTY_READ_CHUNK_BYTES: usize = 8192;

pub(crate) enum TerminalEvent {
    Input(Vec<u8>),
    Resize { cols: u16, rows: u16 },
    Close,
}

#[derive(Clone, Default)]
pub(crate) struct TerminalManager {
    sessions: Arc<Mutex<HashMap<String, mpsc::Sender<TerminalEvent>>>>,
}

impl TerminalManager {
    pub(crate) fn new() -> Self {
        Self::default()
    }

    pub(crate) async fn open_session(
        &self,
        request_id: String,
        session_id: String,
        cols: u16,
        rows: u16,
        outbound_tx: mpsc::Sender<WsOutboundMessage>,
    ) {
        let cols = cols.clamp(10, 500);
        let rows = rows.clamp(4, 200);

        let event_rx = {
            let mut guard = self.sessions.lock().await;
            if guard.len() >= MAX_TERMINAL_SESSIONS {
                drop(guard);
                send_opened_error(
                    &outbound_tx,
                    &request_id,
                    &session_id,
                    "TERMINAL_SESSION_LIMIT",
                    "Too many active terminal sessions",
                )
                .await;
                return;
            }
            if guard.contains_key(&session_id) {
                drop(guard);
                send_opened_error(
                    &outbound_tx,
                    &request_id,
                    &session_id,
                    "BAD_REQUEST",
                    "Duplicate terminal session id",
                )
                .await;
                return;
            }
            let (tx, rx) = mpsc::channel(TERMINAL_EVENT_BUFFER);
            guard.insert(session_id.clone(), tx);
            rx
        };

        let sessions = Arc::clone(&self.sessions);
        tokio::spawn(async move {
            #[cfg(unix)]
            unix::run_terminal_session(
                request_id,
                session_id.clone(),
                cols,
                rows,
                event_rx,
                outbound_tx,
            )
            .await;

            #[cfg(windows)]
            windows::run_terminal_session(
                request_id,
                session_id.clone(),
                cols,
                rows,
                event_rx,
                outbound_tx,
            )
            .await;

            #[cfg(not(any(unix, windows)))]
            {
                send_opened_error(
                    &outbound_tx,
                    &request_id,
                    &session_id,
                    "TERMINAL_UNAVAILABLE",
                    "Remote terminal is not supported on this platform",
                )
                .await;
                let _ = event_rx;
            }

            let mut guard = sessions.lock().await;
            guard.remove(&session_id);
        });
    }

    pub(crate) async fn send_input(&self, session_id: &str, data_b64: &str) {
        let Ok(bytes) = BASE64_STANDARD.decode(data_b64) else {
            return;
        };
        if bytes.is_empty() {
            return;
        }
        let tx = {
            let guard = self.sessions.lock().await;
            guard.get(session_id).cloned()
        };
        if let Some(tx) = tx {
            let _ = tx.try_send(TerminalEvent::Input(bytes));
        }
    }

    pub(crate) async fn resize(&self, session_id: &str, cols: u16, rows: u16) {
        let tx = {
            let guard = self.sessions.lock().await;
            guard.get(session_id).cloned()
        };
        if let Some(tx) = tx {
            let _ = tx.try_send(TerminalEvent::Resize {
                cols: cols.clamp(10, 500),
                rows: rows.clamp(4, 200),
            });
        }
    }

    pub(crate) async fn close_session(&self, session_id: &str) {
        let tx = {
            let mut guard = self.sessions.lock().await;
            guard.remove(session_id)
        };
        if let Some(tx) = tx {
            let _ = tx.try_send(TerminalEvent::Close);
        }
    }

    pub(crate) async fn close_all(&self) {
        let senders: Vec<_> = {
            let mut guard = self.sessions.lock().await;
            guard.drain().map(|(_, tx)| tx).collect()
        };
        for tx in senders {
            let _ = tx.try_send(TerminalEvent::Close);
        }
    }
}

#[cfg(windows)]
pub(crate) fn run_conpty_worker_if_requested() -> Option<std::process::ExitCode> {
    windows::run_conpty_worker_if_requested()
}

#[cfg(not(windows))]
pub(crate) fn run_conpty_worker_if_requested() -> Option<std::process::ExitCode> {
    None
}

pub(crate) async fn send_opened_ok(
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    request_id: &str,
    session_id: &str,
) -> bool {
    let payload = match serde_json::to_vec(&WsClientFrame::TerminalOpened {
        id: request_id,
        session_id,
        ok: true,
        code: None,
        message: None,
    }) {
        Ok(bytes) => bytes,
        Err(_) => return false,
    };
    outbound_tx
        .send(WsOutboundMessage::Notify { payload })
        .await
        .is_ok()
}

pub(crate) async fn send_opened_error(
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    request_id: &str,
    session_id: &str,
    code: &str,
    message: &str,
) {
    if let Ok(payload) = serde_json::to_vec(&WsClientFrame::TerminalOpened {
        id: request_id,
        session_id,
        ok: false,
        code: Some(code),
        message: Some(message),
    }) {
        let _ = outbound_tx.send(WsOutboundMessage::Notify { payload }).await;
    }
}

pub(crate) async fn send_output_chunk(
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    session_id: &str,
    bytes: &[u8],
) -> bool {
    if bytes.is_empty() {
        return true;
    }
    let data_b64 = BASE64_STANDARD.encode(bytes);
    let Ok(payload) = serde_json::to_vec(&WsClientFrame::TerminalOutput {
        session_id,
        data_b64: &data_b64,
    }) else {
        return false;
    };
    outbound_tx
        .send(WsOutboundMessage::Notify { payload })
        .await
        .is_ok()
}

pub(crate) async fn send_closed(
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    session_id: &str,
    exit_code: Option<i32>,
    reason: &str,
) {
    if let Ok(payload) = serde_json::to_vec(&WsClientFrame::TerminalClosed {
        session_id,
        exit_code,
        reason: Some(reason),
    }) {
        let _ = outbound_tx.send(WsOutboundMessage::Notify { payload }).await;
    }
}
