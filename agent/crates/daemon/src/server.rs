use std::collections::HashMap;
use std::env;
use std::ffi::OsString;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use agent_core::{
    IpcAddr, IpcError, IpcListener, IpcRequest, IpcResponse, IpcStream, TagOperation,
};
use anyhow::Context;
use futures_util::{SinkExt, StreamExt};
use thiserror::Error;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::signal;
use tokio::sync::{Mutex, Notify, RwLock, mpsc, oneshot, watch};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::protocol::CloseFrame;
use tokio_tungstenite::tungstenite::protocol::frame::coding::CloseCode;

use crate::api::error::code;
use crate::api::ws::{
    AgentWsStream, WsClientFrame, WsCryptoSession, WsServerFrame, build_ws_http_client, connect_ws,
};
use crate::api::{
    ApiError, HeartbeatOutcome, build_http_client, register_with_core, send_heartbeat_or_update,
    validate_token,
};
use crate::cli::{Args, CliError};
use crate::config::{AgentConfig, ConfigError, normalize_core_url};
use crate::device::{DeviceMetadata, SystemMonitor};
use crate::identity::{DeviceIdentity, IdentityError};
use crate::terminal::TerminalManager;
use crate::workflow::WorkflowManager;

const HEARTBEAT_INTERVAL: Duration = Duration::from_secs(10);
const WS_PING_INTERVAL: Duration = Duration::from_secs(20);
const WS_IDLE_TIMEOUT: Duration = Duration::from_secs(60);
const WS_RPC_TIMEOUT: Duration = Duration::from_secs(10);
const WS_MAX_BACKOFF_SECS: u64 = 30;
const RESTART_SHUTDOWN_TIMEOUT: Duration = Duration::from_secs(5);
const RESTART_WAIT_IPC_ENV: &str = "FLOWLOOM_RESTART_WAIT_IPC";

#[derive(Debug, Error)]
enum DaemonError {
    #[error(transparent)]
    Config(#[from] ConfigError),

    #[error(transparent)]
    Identity(#[from] IdentityError),

    #[error(transparent)]
    Api(#[from] ApiError),

    #[error("background task failed: {0}")]
    TaskJoin(String),
}

pub(crate) enum WsOutboundMessage {
    Rpc {
        id: String,
        payload: Vec<u8>,
        reply: oneshot::Sender<Result<WsServerFrame, ApiError>>,
    },
    Notify {
        payload: Vec<u8>,
    },
}

#[derive(Clone)]
struct ActiveWsHandle {
    core_url: String,
    tx: mpsc::Sender<WsOutboundMessage>,
}

enum WsSessionExit {
    Shutdown,
    Reconfigure,
    Disconnected,
}

enum ReconnectWait {
    Elapsed,
    Shutdown,
    Reconfigure,
}

#[derive(Debug, PartialEq, Eq)]
enum DaemonExit {
    Shutdown,
    Restart,
}

struct DaemonState {
    home: PathBuf,
    /// 串行化配置与密钥文件的读写，保证注册、WS 隧道与心跳读取到一致的磁盘快照。
    identity_lock: Mutex<()>,
    /// 复用的系统资源监控器，按心跳周期采集 CPU、内存、存储、进程数与网络流量快照。
    system_monitor: std::sync::Arc<std::sync::Mutex<SystemMonitor>>,
    /// 注册完成、标签变更或 WS 建连成功后触发一次即时心跳。
    heartbeat_notify: Notify,
    /// 注册或配置发生变更时通知 WS 隧道任务立即重新加载配置并重连。
    ws_generation_tx: watch::Sender<u64>,
    /// 当前活跃的加密 WS 隧道发送句柄；未建连或已断开时为 `None`，此时心跳自动降级至 HTTP。
    active_ws: RwLock<Option<ActiveWsHandle>>,
    /// 递增生成 WS 帧关联 ID。
    next_frame_id: Arc<AtomicU64>,
    /// 收到 `IpcRequest::Restart` 后触发守护进程优雅停机并用新二进制重启。
    restart_tx: watch::Sender<bool>,
}

impl DaemonState {
    fn new(home: PathBuf, restart_tx: watch::Sender<bool>) -> Self {
        let (ws_generation_tx, _) = watch::channel(0u64);
        Self {
            home,
            identity_lock: Mutex::new(()),
            system_monitor: std::sync::Arc::new(std::sync::Mutex::new(SystemMonitor::new())),
            heartbeat_notify: Notify::new(),
            ws_generation_tx,
            active_ws: RwLock::new(None),
            next_frame_id: Arc::new(AtomicU64::new(1)),
            restart_tx,
        }
    }

    fn next_ws_frame_id(&self) -> String {
        self.next_frame_id
            .fetch_add(1, Ordering::Relaxed)
            .to_string()
    }

    fn bump_ws_generation(&self) {
        let next = self.ws_generation_tx.borrow().wrapping_add(1);
        let _ = self.ws_generation_tx.send(next);
    }
}

/// `flowloomd` 主启动入口：若以受控 ConPTY 工作进程模式拉起则直接运行终端桥接，否则启动守护进程。
pub async fn run() -> ExitCode {
    if let Some(code) = crate::terminal::run_conpty_worker_if_requested() {
        return code;
    }

    tracing_subscriber::fmt::init();

    match start().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            // --help / --version 不视为异常失败，直接打印后正常退出。
            if let Some(CliError::HelpOrVersion(clap_err)) = err.downcast_ref::<CliError>() {
                let _ = clap_err.print();
                return ExitCode::SUCCESS;
            }

            tracing::error!("{err:#}");
            ExitCode::FAILURE
        }
    }
}

async fn start() -> anyhow::Result<()> {
    let args = Args::parse(env::args_os()).context("failed to parse CLI arguments")?;
    let startup_exe = resolve_startup_exe()?;
    let startup_args: Vec<OsString> = env::args_os().skip(1).collect();
    if let Some(install_dir) = startup_exe.parent() {
        cleanup_stale_update_files(install_dir);
    }

    let addr = IpcAddr::resolve_default();
    let wait_for_restart = env::var_os(RESTART_WAIT_IPC_ENV).is_some();
    let listener = bind_listener(&addr, wait_for_restart)
        .await
        .with_context(|| format!("failed to bind IPC address {addr}"))?;

    tracing::info!("flowloomd started");
    match serve(listener, args.home).await? {
        DaemonExit::Shutdown => Ok(()),
        DaemonExit::Restart => exec_or_respawn_daemon(&startup_exe, &startup_args),
    }
}

fn resolve_startup_exe() -> anyhow::Result<PathBuf> {
    let exe = env::current_exe().context("failed to resolve current executable path")?;
    Ok(normalize_exe_path(exe))
}

fn normalize_exe_path(exe: PathBuf) -> PathBuf {
    let raw = exe.to_string_lossy();
    if let Some(stripped) = raw.strip_suffix(" (deleted)") {
        PathBuf::from(stripped)
    } else {
        exe
    }
}

fn cleanup_stale_update_files(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        let is_stale_backup = (name_str.starts_with(".flowloom.")
            || name_str.starts_with(".flowloomd."))
            && (name_str.contains(".old.") || name_str.ends_with(".tmp"));
        if is_stale_backup {
            let _ = fs::remove_file(entry.path());
        }
    }
}

async fn bind_listener(addr: &IpcAddr, wait_for_restart: bool) -> Result<IpcListener, IpcError> {
    if !wait_for_restart {
        return IpcListener::bind(addr).await;
    }

    for attempt in 0..30 {
        match IpcListener::bind(addr).await {
            Ok(listener) => return Ok(listener),
            Err(IpcError::AlreadyInUse(_)) if attempt < 29 => {
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
            Err(err) => return Err(err),
        }
    }
    IpcListener::bind(addr).await
}

fn exec_or_respawn_daemon(exe: &Path, args: &[OsString]) -> anyhow::Result<()> {
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;

        let err = std::process::Command::new(exe).args(args).exec();
        Err(anyhow::Error::new(err)).with_context(|| {
            format!(
                "failed to re-exec updated flowloomd binary at {}",
                exe.display()
            )
        })
    }

    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Stdio;

        const DETACHED_PROCESS: u32 = 0x0000_0008;
        const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;

        let mut cmd = std::process::Command::new(exe);
        cmd.args(args)
            .env(RESTART_WAIT_IPC_ENV, "1")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP | CREATE_NO_WINDOW);
        cmd.spawn().with_context(|| {
            format!(
                "failed to spawn updated flowloomd binary at {}",
                exe.display()
            )
        })?;
        Ok(())
    }
}

/// 运行守护进程监听循环、WS 主连接隧道与后台心跳任务，直到收到退出或重启信号。
async fn serve(mut listener: IpcListener, home: PathBuf) -> anyhow::Result<DaemonExit> {
    let (restart_tx, mut restart_rx) = watch::channel(false);
    let state = Arc::new(DaemonState::new(home, restart_tx));
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let ws_handle = tokio::spawn(run_ws_loop(Arc::clone(&state), shutdown_rx.clone()));
    let heartbeat_handle = tokio::spawn(run_heartbeat_loop(Arc::clone(&state), shutdown_rx));

    let shutdown = wait_for_shutdown();
    tokio::pin!(shutdown);

    let exit_action = loop {
        tokio::select! {
            _ = &mut shutdown => {
                tracing::info!("shutting down flowloomd");
                break DaemonExit::Shutdown;
            }
            changed = restart_rx.changed() => {
                if changed.is_ok() && *restart_rx.borrow() {
                    tracing::info!("restarting flowloomd with updated binary");
                    break DaemonExit::Restart;
                }
            }
            accepted = listener.accept() => {
                match accepted {
                    Ok(stream) => {
                        let state = Arc::clone(&state);
                        tokio::spawn(async move {
                            if let Err(err) = handle_connection(stream, state).await {
                                tracing::warn!(error = %err, "IPC connection error");
                            }
                        });
                    }
                    Err(err) => {
                        tracing::error!(error = %err, "failed to accept IPC connection");
                    }
                }
            }
        }
    };

    // 先关闭并释放 IPC 监听器，避免在 WS/心跳收尾期间旧实例继续截留客户端探测请求或占住管道。
    drop(listener);
    let _ = shutdown_tx.send(true);
    let _ = tokio::time::timeout(RESTART_SHUTDOWN_TIMEOUT, ws_handle).await;
    let _ = tokio::time::timeout(RESTART_SHUTDOWN_TIMEOUT, heartbeat_handle).await;
    Ok(exit_action)
}

async fn handle_connection(stream: IpcStream, state: Arc<DaemonState>) -> anyhow::Result<()> {
    let (reader, mut writer) = tokio::io::split(stream);
    let mut lines = BufReader::new(reader).lines();

    while let Some(line) = lines.next_line().await? {
        let trimmed = line.trim();
        let mut trigger_restart = false;
        let reply = if trimmed == "ping" {
            "pong".to_string()
        } else {
            let response = match serde_json::from_str::<IpcRequest>(trimmed) {
                Ok(IpcRequest::Ping) => IpcResponse::Pong,
                Ok(IpcRequest::Register { url, token }) => {
                    handle_register(&state, &url, &token).await
                }
                Ok(IpcRequest::UpdateTags { op, tags }) => {
                    handle_update_tags(&state, op, tags).await
                }
                Ok(IpcRequest::Restart) => {
                    trigger_restart = true;
                    IpcResponse::Restarting {
                        pid: std::process::id(),
                    }
                }
                Err(err) => IpcResponse::Error {
                    error: format!("invalid IPC command: {err}"),
                },
            };
            serialize_response(&response)
        };

        writer.write_all(reply.as_bytes()).await?;
        writer.write_all(b"\n").await?;
        writer.flush().await?;

        if trigger_restart {
            drop(writer);
            drop(lines);
            let _ = state.restart_tx.send(true);
            break;
        }
    }

    Ok(())
}

async fn handle_register(state: &DaemonState, raw_url: &str, token: &str) -> IpcResponse {
    match execute_register(state, raw_url, token).await {
        Ok(resp) => resp,
        Err(err) => {
            tracing::error!(error = %err, "device registration failed");
            IpcResponse::Error {
                error: err.to_string(),
            }
        }
    }
}

async fn handle_update_tags(
    state: &DaemonState,
    op: TagOperation,
    tags: Vec<String>,
) -> IpcResponse {
    match execute_update_tags(state, op, tags).await {
        Ok(resp) => resp,
        Err(err) => {
            tracing::error!(error = %err, "failed to update agent tags");
            IpcResponse::Error {
                error: err.to_string(),
            }
        }
    }
}

async fn execute_update_tags(
    state: &DaemonState,
    op: TagOperation,
    tags: Vec<String>,
) -> Result<IpcResponse, DaemonError> {
    let outcome = {
        let _guard = state.identity_lock.lock().await;
        let home = state.home.clone();
        tokio::task::spawn_blocking(move || -> Result<_, DaemonError> {
            let outcome = AgentConfig::update_tags(&home, op, &tags)?;
            tracing::info!(
                path = %outcome.path.display(),
                tags = ?outcome.config.agent.tag,
                changed = ?outcome.changed,
                "updated agent tags in config.toml"
            );
            Ok(outcome)
        })
        .await
        .map_err(|err| DaemonError::TaskJoin(err.to_string()))??
    };

    // 标签实际发生变更后立即触发一次心跳，使已注册设备尽快将新标签同步给 Core。
    if op == TagOperation::Replace || !outcome.changed.is_empty() {
        state.heartbeat_notify.notify_one();
    }
    Ok(IpcResponse::TagsUpdated {
        tags: outcome.config.agent.tag,
        changed: outcome.changed,
    })
}

async fn execute_register(
    state: &DaemonState,
    raw_url: &str,
    token: &str,
) -> Result<IpcResponse, DaemonError> {
    validate_token(token)?;
    let core_url = normalize_core_url(raw_url)?;

    // 在持有锁期间先持久化 Core URL 到 {home}/config.toml 并初始化/加载本地密钥对，随后释放锁再执行网络请求。
    let (outcome, configured_tags) = {
        let _guard = state.identity_lock.lock().await;
        let home = state.home.clone();
        let url_to_save = core_url.clone();

        tokio::task::spawn_blocking(move || -> Result<_, DaemonError> {
            let (config, config_path) = AgentConfig::save_core_url(&home, &url_to_save)?;
            tracing::info!(path = %config_path.display(), core_url = %url_to_save, "saved Core URL to config.toml");

            let outcome = DeviceIdentity::init_or_load(&home)?;
            Ok((outcome, config.agent.tag))
        })
        .await
        .map_err(|err| DaemonError::TaskJoin(err.to_string()))??
    };

    let http = build_http_client()?;
    let agent_id =
        register_with_core(&http, &core_url, token, &outcome.identity, &configured_tags).await?;
    tracing::info!(
        agent_id = %agent_id,
        core_url = %core_url,
        created_keys = outcome.created,
        "device registered with Core"
    );
    state.bump_ws_generation();
    state.heartbeat_notify.notify_one();

    Ok(IpcResponse::Registered {
        agent_id,
        core_url,
        created_keys: outcome.created,
    })
}

async fn run_ws_loop(state: Arc<DaemonState>, mut shutdown_rx: watch::Receiver<bool>) {
    let mut ws_gen_rx = state.ws_generation_tx.subscribe();
    let mut backoff_secs = 1u64;

    loop {
        if *shutdown_rx.borrow() {
            break;
        }

        let _ = ws_gen_rx.borrow_and_update();
        let loaded = load_registration_credentials(&state).await;
        let (core_url, identity) = match loaded {
            Ok((Some(url), Some(identity))) => (url, identity),
            Ok(_) => {
                // 尚未完成设备注册，静默等待注册事件或退出信号。
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    _ = ws_gen_rx.changed() => {
                        backoff_secs = 1;
                    }
                }
                continue;
            }
            Err(err) => {
                tracing::warn!(error = %err, "failed to load registration state for WebSocket");
                match wait_for_reconnect(
                    Duration::from_secs(backoff_secs),
                    &mut shutdown_rx,
                    &mut ws_gen_rx,
                )
                .await
                {
                    ReconnectWait::Shutdown => break,
                    ReconnectWait::Reconfigure => backoff_secs = 1,
                    ReconnectWait::Elapsed => {
                        backoff_secs = (backoff_secs * 2).min(WS_MAX_BACKOFF_SECS);
                    }
                }
                continue;
            }
        };

        let ws_http = match build_ws_http_client() {
            Ok(client) => client,
            Err(err) => {
                tracing::warn!(error = %err, "failed to initialize HTTP client for WebSocket");
                match wait_for_reconnect(
                    Duration::from_secs(backoff_secs),
                    &mut shutdown_rx,
                    &mut ws_gen_rx,
                )
                .await
                {
                    ReconnectWait::Shutdown => break,
                    ReconnectWait::Reconfigure => backoff_secs = 1,
                    ReconnectWait::Elapsed => {
                        backoff_secs = (backoff_secs * 2).min(WS_MAX_BACKOFF_SECS);
                    }
                }
                continue;
            }
        };

        let connect_result = tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
                continue;
            }
            res = ws_gen_rx.changed() => {
                if res.is_ok() {
                    backoff_secs = 1;
                }
                continue;
            }
            res = connect_ws(&ws_http, &core_url, &identity) => res,
        };

        let exit = match connect_result {
            Ok((stream, crypto)) => {
                tracing::info!(core_url = %core_url, "WebSocket primary channel connected to Core");
                let connected_at = tokio::time::Instant::now();
                let (tx, rx) = mpsc::channel::<WsOutboundMessage>(256);
                let outbound_tx = tx.clone();
                {
                    let mut guard = state.active_ws.write().await;
                    *guard = Some(ActiveWsHandle {
                        core_url: core_url.clone(),
                        tx,
                    });
                }

                // 建连后立即触发一次心跳，第一时间刷新状态与快照。
                state.heartbeat_notify.notify_one();

                let exit = run_ws_session(
                    stream,
                    crypto,
                    outbound_tx,
                    rx,
                    &state,
                    &mut shutdown_rx,
                    &mut ws_gen_rx,
                )
                .await;

                {
                    let mut guard = state.active_ws.write().await;
                    *guard = None;
                }

                if connected_at.elapsed() >= Duration::from_secs(30) {
                    backoff_secs = 1;
                }
                exit
            }
            Err(err) => {
                tracing::warn!(
                    error = %err,
                    core_url = %core_url,
                    backoff_secs,
                    "WebSocket connection failed; heartbeat will fall back to HTTP"
                );
                let sleep_secs = if err.is_core_code(code::AGENT_NOT_FOUND) {
                    WS_MAX_BACKOFF_SECS
                } else {
                    backoff_secs
                };
                match wait_for_reconnect(
                    Duration::from_secs(sleep_secs),
                    &mut shutdown_rx,
                    &mut ws_gen_rx,
                )
                .await
                {
                    ReconnectWait::Shutdown => break,
                    ReconnectWait::Reconfigure => backoff_secs = 1,
                    ReconnectWait::Elapsed => {
                        backoff_secs = (backoff_secs * 2).min(WS_MAX_BACKOFF_SECS);
                    }
                }
                continue;
            }
        };

        match exit {
            WsSessionExit::Shutdown => break,
            WsSessionExit::Reconfigure => {
                backoff_secs = 1;
            }
            WsSessionExit::Disconnected => {
                match wait_for_reconnect(
                    Duration::from_secs(backoff_secs),
                    &mut shutdown_rx,
                    &mut ws_gen_rx,
                )
                .await
                {
                    ReconnectWait::Shutdown => break,
                    ReconnectWait::Reconfigure => backoff_secs = 1,
                    ReconnectWait::Elapsed => {
                        backoff_secs = (backoff_secs * 2).min(WS_MAX_BACKOFF_SECS);
                    }
                }
            }
        }
    }
}

async fn run_ws_session(
    mut stream: AgentWsStream,
    mut crypto: WsCryptoSession,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
    mut outbound_rx: mpsc::Receiver<WsOutboundMessage>,
    state: &DaemonState,
    shutdown_rx: &mut watch::Receiver<bool>,
    ws_gen_rx: &mut watch::Receiver<u64>,
) -> WsSessionExit {
    let mut ping_ticker = tokio::time::interval(WS_PING_INTERVAL);
    ping_ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    // 跳过第 0 次立即触发的 tick，等待一个完整的保活周期再发送 Ping。
    ping_ticker.tick().await;

    let mut idle_ticker = tokio::time::interval(Duration::from_secs(10));
    idle_ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    let mut last_activity = tokio::time::Instant::now();
    let mut pending_acks: HashMap<String, oneshot::Sender<Result<WsServerFrame, ApiError>>> =
        HashMap::new();
    let terminal_manager = TerminalManager::new();
    let workflow_manager = WorkflowManager::new();
    let mut exit_reason = WsSessionExit::Disconnected;

    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    let _ = stream.send(Message::Close(Some(CloseFrame {
                        code: CloseCode::Normal,
                        reason: "shutdown".into(),
                    }))).await;
                    let _ = stream.flush().await;
                    exit_reason = WsSessionExit::Shutdown;
                    break;
                }
            }
            res = ws_gen_rx.changed() => {
                if res.is_ok() {
                    let _ = stream.send(Message::Close(Some(CloseFrame {
                        code: CloseCode::Normal,
                        reason: "reconfigure".into(),
                    }))).await;
                    let _ = stream.flush().await;
                    exit_reason = WsSessionExit::Reconfigure;
                    break;
                }
            }
            maybe_msg = outbound_rx.recv() => {
                let Some(msg) = maybe_msg else {
                    break;
                };
                match msg {
                    WsOutboundMessage::Rpc { id, payload, reply } => {
                        match crypto.encrypt_client_frame(&payload) {
                            Ok(encrypted) => {
                                if let Err(err) = stream.send(Message::Binary(encrypted.into())).await {
                                    tracing::warn!(error = %err, "failed to send encrypted WS frame");
                                    let _ = reply.send(Err(ApiError::WebSocket(err)));
                                    break;
                                }
                                pending_acks.insert(id, reply);
                            }
                            Err(err) => {
                                let _ = reply.send(Err(err));
                            }
                        }
                    }
                    WsOutboundMessage::Notify { payload } => {
                        match crypto.encrypt_client_frame(&payload) {
                            Ok(encrypted) => {
                                if let Err(err) = stream.send(Message::Binary(encrypted.into())).await {
                                    tracing::warn!(error = %err, "failed to send encrypted WS notify frame");
                                    break;
                                }
                            }
                            Err(err) => {
                                tracing::warn!(error = %err, "failed to encrypt WS notify frame");
                            }
                        }
                    }
                }
            }
            _ = ping_ticker.tick() => {
                if let Err(err) = stream.send(Message::Ping(Vec::new().into())).await {
                    tracing::warn!(error = %err, "failed to send WS keepalive ping");
                    break;
                }
            }
            _ = idle_ticker.tick() => {
                if last_activity.elapsed() > WS_IDLE_TIMEOUT {
                    tracing::warn!("closing stale WebSocket connection after keepalive timeout");
                    let _ = stream.close(None).await;
                    break;
                }
            }
            inbound = stream.next() => {
                match inbound {
                    Some(Ok(Message::Binary(bytes))) => {
                        last_activity = tokio::time::Instant::now();
                        match crypto.decrypt_server_frame(&bytes) {
                            Ok(plaintext) => {
                                match serde_json::from_slice::<WsServerFrame>(&plaintext) {
                                    Ok(frame) => {
                                        match frame.frame_type.as_str() {
                                            "terminal_open" => {
                                                if let Some(session_id) = frame.session_id {
                                                    let request_id = frame.id.unwrap_or_else(|| session_id.clone());
                                                    let cols = frame.cols.unwrap_or(100);
                                                    let rows = frame.rows.unwrap_or(30);
                                                    terminal_manager
                                                        .open_session(
                                                            request_id,
                                                            session_id,
                                                            cols,
                                                            rows,
                                                            outbound_tx.clone(),
                                                        )
                                                        .await;
                                                }
                                            }
                                            "terminal_input" => {
                                                if let (Some(session_id), Some(data_b64)) = (
                                                    frame.session_id.as_deref(),
                                                    frame.data_b64.as_deref(),
                                                ) {
                                                    terminal_manager.send_input(session_id, data_b64).await;
                                                }
                                            }
                                            "terminal_resize" => {
                                                if let (Some(session_id), Some(cols), Some(rows)) = (
                                                    frame.session_id.as_deref(),
                                                    frame.cols,
                                                    frame.rows,
                                                ) {
                                                    terminal_manager.resize(session_id, cols, rows).await;
                                                }
                                            }
                                            "terminal_close" => {
                                                if let Some(session_id) = frame.session_id.as_deref() {
                                                    tracing::debug!(session_id = %session_id, reason = ?frame.reason, "received terminal_close frame");
                                                    terminal_manager.close_session(session_id).await;
                                                }
                                            }
                                            "workflow_execute" => {
                                                workflow_manager
                                                    .execute(
                                                        frame,
                                                        outbound_tx.clone(),
                                                        Arc::clone(&state.next_frame_id),
                                                    )
                                                    .await;
                                            }
                                            "workflow_cancel" => {
                                                if let Some(run_id) = frame.run_id.as_deref() {
                                                    tracing::info!(run_id = %run_id, reason = ?frame.reason, "received workflow_cancel frame");
                                                    workflow_manager.cancel(run_id).await;
                                                }
                                            }
                                            _ => {
                                                if let Some(id) = frame.id.as_deref()
                                                    && let Some(tx) = pending_acks.remove(id)
                                                {
                                                    let _ = tx.send(Ok(frame));
                                                    continue;
                                                }
                                                tracing::debug!(
                                                    frame_type = %frame.frame_type,
                                                    "received unsolicited WS frame"
                                                );
                                            }
                                        }
                                    }
                                    Err(err) => {
                                        tracing::warn!(error = %err, "invalid JSON in decrypted WS frame");
                                    }
                                }
                            }
                            Err(err) => {
                                tracing::warn!(error = %err, "failed to decrypt Core WS frame, reconnecting");
                                let _ = stream.close(None).await;
                                break;
                            }
                        }
                    }
                    Some(Ok(Message::Pong(_))) => {
                        last_activity = tokio::time::Instant::now();
                    }
                    Some(Ok(Message::Ping(data))) => {
                        last_activity = tokio::time::Instant::now();
                        if let Err(err) = stream.send(Message::Pong(data)).await {
                            tracing::debug!(error = %err, "failed to reply WS pong");
                            break;
                        }
                    }
                    Some(Ok(Message::Close(frame))) => {
                        tracing::info!(?frame, "Core closed WebSocket connection");
                        break;
                    }
                    Some(Ok(Message::Text(_))) => {
                        tracing::warn!("received unexpected plaintext WS frame from Core, closing");
                        let _ = stream.close(None).await;
                        break;
                    }
                    Some(Ok(Message::Frame(_))) => {}
                    Some(Err(err)) => {
                        tracing::warn!(error = %err, "WebSocket receive error");
                        break;
                    }
                    None => {
                        tracing::info!("WebSocket stream ended");
                        break;
                    }
                }
            }
        }
    }

    terminal_manager.close_all().await;
    workflow_manager.cancel_all().await;
    drop(pending_acks);
    exit_reason
}

async fn wait_for_reconnect(
    delay: Duration,
    shutdown_rx: &mut watch::Receiver<bool>,
    ws_gen_rx: &mut watch::Receiver<u64>,
) -> ReconnectWait {
    tokio::select! {
        _ = tokio::time::sleep(delay) => ReconnectWait::Elapsed,
        _ = shutdown_rx.changed() => {
            if *shutdown_rx.borrow() {
                ReconnectWait::Shutdown
            } else {
                ReconnectWait::Elapsed
            }
        }
        res = ws_gen_rx.changed() => {
            if res.is_ok() {
                ReconnectWait::Reconfigure
            } else {
                ReconnectWait::Shutdown
            }
        }
    }
}

async fn load_registration_credentials(
    state: &DaemonState,
) -> Result<(Option<String>, Option<DeviceIdentity>), DaemonError> {
    let _guard = state.identity_lock.lock().await;
    let home = state.home.clone();
    tokio::task::spawn_blocking(move || -> Result<_, DaemonError> {
        let config = AgentConfig::load_or_default(&home)?;
        let identity = DeviceIdentity::load_existing(&home)?;
        Ok((config.core.url, identity))
    })
    .await
    .map_err(|err| DaemonError::TaskJoin(err.to_string()))?
}

async fn run_heartbeat_loop(state: Arc<DaemonState>, mut shutdown_rx: watch::Receiver<bool>) {
    let mut ticker = tokio::time::interval(HEARTBEAT_INTERVAL);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
            }
            _ = state.heartbeat_notify.notified() => {
                run_heartbeat_once(&state).await;
                ticker.reset();
            }
            _ = ticker.tick() => {
                run_heartbeat_once(&state).await;
            }
        }
    }
}

async fn run_heartbeat_once(state: &DaemonState) {
    // 每次心跳都从磁盘与当前系统环境重新读取权威状态，避免读取内存缓存导致信息不一致。
    let loaded = {
        let _guard = state.identity_lock.lock().await;
        let home = state.home.clone();
        let monitor = std::sync::Arc::clone(&state.system_monitor);
        tokio::task::spawn_blocking(move || -> Result<_, DaemonError> {
            let config = AgentConfig::load_or_default(&home)?;
            let identity = DeviceIdentity::load_existing(&home)?;
            let snapshot = if identity.is_some() && config.core.url.is_some() {
                let mut guard = monitor
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                Some(guard.collect())
            } else {
                None
            };
            Ok((config, identity, snapshot))
        })
        .await
    };

    let (config, identity, snapshot) = match loaded {
        Ok(Ok((config, Some(identity), Some(snapshot)))) => (config, identity, snapshot),
        Ok(Ok((_, None, _)) | Ok((_, _, None))) => return,
        Ok(Err(err)) => {
            tracing::warn!(error = %err, "failed to load registration state for heartbeat");
            return;
        }
        Err(err) => {
            tracing::warn!(error = %err, "heartbeat state loader task failed");
            return;
        }
    };

    let Some(core_url) = config.core.url.as_deref() else {
        return;
    };

    let metadata = match DeviceMetadata::collect(&config.agent.tag) {
        Ok(meta) => meta,
        Err(err) => {
            tracing::warn!(error = %err, "failed to collect device metadata for heartbeat");
            return;
        }
    };
    let fingerprint = metadata.fingerprint();

    // 优先尝试通过已建立的 WS 主通道发送心跳与元数据同步。
    let active_ws = { state.active_ws.read().await.clone() };
    if let Some(handle) = active_ws
        && handle.core_url == core_url
    {
        match send_heartbeat_over_ws(state, &handle, &metadata, &fingerprint, &snapshot).await {
            Ok(WsHeartbeatResult::Completed(HeartbeatOutcome::Alive)) => {
                tracing::debug!(core_url = %core_url, "heartbeat acknowledged over WebSocket");
                return;
            }
            Ok(WsHeartbeatResult::Completed(HeartbeatOutcome::MetadataUpdated)) => {
                tracing::info!(
                    core_url = %core_url,
                    "device metadata updated over WebSocket after fingerprint mismatch"
                );
                return;
            }
            Ok(WsHeartbeatResult::AgentNotFound) => {
                tracing::warn!(core_url = %core_url, "Core reported AGENT_NOT_FOUND over WebSocket");
                return;
            }
            Err(reason) => {
                tracing::warn!(
                    error = %reason,
                    core_url = %core_url,
                    "WebSocket heartbeat failed, falling back to HTTP"
                );
            }
        }
    }

    let http = match build_http_client() {
        Ok(client) => client,
        Err(err) => {
            tracing::warn!(error = %err, core_url = %core_url, "failed to initialize HTTP client for heartbeat");
            return;
        }
    };

    match send_heartbeat_or_update(&http, core_url, &identity, &config.agent.tag, &snapshot).await {
        Ok(HeartbeatOutcome::Alive) => {
            tracing::debug!(core_url = %core_url, "heartbeat acknowledged by Core over HTTP fallback");
        }
        Ok(HeartbeatOutcome::MetadataUpdated) => {
            tracing::info!(
                core_url = %core_url,
                "device metadata updated with Core over HTTP fallback after fingerprint mismatch"
            );
        }
        Err(err) => {
            tracing::warn!(error = %err, core_url = %core_url, "HTTP fallback heartbeat request failed");
        }
    }
}

enum WsHeartbeatResult {
    Completed(HeartbeatOutcome),
    AgentNotFound,
}

async fn send_heartbeat_over_ws(
    state: &DaemonState,
    handle: &ActiveWsHandle,
    metadata: &DeviceMetadata,
    fingerprint: &str,
    snapshot: &crate::device::SystemSnapshot,
) -> Result<WsHeartbeatResult, String> {
    let hb_id = state.next_ws_frame_id();
    let hb_payload = serde_json::to_vec(&WsClientFrame::Heartbeat {
        id: &hb_id,
        fingerprint,
        snapshot,
    })
    .map_err(|err| err.to_string())?;

    let hb_ack = send_ws_rpc(handle, hb_id, hb_payload).await?;
    if hb_ack.ok == Some(true) {
        return Ok(WsHeartbeatResult::Completed(HeartbeatOutcome::Alive));
    }

    match hb_ack.code.as_deref() {
        Some(code::FINGERPRINT_MISMATCH) => {
            tracing::info!(
                fingerprint = %fingerprint,
                "device fingerprint mismatch reported over WebSocket, syncing device metadata"
            );
            let meta_id = state.next_ws_frame_id();
            let meta_payload = serde_json::to_vec(&WsClientFrame::metadata(&meta_id, metadata))
                .map_err(|err| err.to_string())?;
            let meta_ack = send_ws_rpc(handle, meta_id, meta_payload).await?;
            if meta_ack.ok == Some(true) {
                return Ok(WsHeartbeatResult::Completed(
                    HeartbeatOutcome::MetadataUpdated,
                ));
            }
            if meta_ack.code.as_deref() == Some(code::AGENT_NOT_FOUND) {
                return Ok(WsHeartbeatResult::AgentNotFound);
            }
            Err(format!("metadata update rejected: {:?}", meta_ack.code))
        }
        Some(code::AGENT_NOT_FOUND) => Ok(WsHeartbeatResult::AgentNotFound),
        other => Err(format!("heartbeat rejected over WS: {other:?}")),
    }
}

async fn send_ws_rpc(
    handle: &ActiveWsHandle,
    id: String,
    payload: Vec<u8>,
) -> Result<WsServerFrame, String> {
    let (reply_tx, reply_rx) = oneshot::channel();
    handle
        .tx
        .send(WsOutboundMessage::Rpc {
            id,
            payload,
            reply: reply_tx,
        })
        .await
        .map_err(|_| "WebSocket outbound channel closed".to_string())?;

    let reply = tokio::time::timeout(WS_RPC_TIMEOUT, reply_rx)
        .await
        .map_err(|_| "timed out waiting for WebSocket ack".to_string())?
        .map_err(|_| "WebSocket session dropped before ack".to_string())?;

    reply.map_err(|err| err.to_string())
}

fn serialize_response(resp: &IpcResponse) -> String {
    serde_json::to_string(resp)
        .unwrap_or_else(|_| r#"{"status":"error","error":"serialization failed"}"#.to_string())
}

async fn wait_for_shutdown() {
    let ctrl_c = async {
        let _ = signal::ctrl_c().await;
    };

    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut sigterm) = signal::unix::signal(signal::unix::SignalKind::terminate()) {
            sigterm.recv().await;
        } else {
            std::future::pending::<()>().await;
        }
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {}
        _ = terminate => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_deleted_linux_exe_suffix_and_cleans_stale_backups() {
        assert_eq!(
            normalize_exe_path(PathBuf::from("/usr/local/bin/flowloomd (deleted)")),
            PathBuf::from("/usr/local/bin/flowloomd")
        );
        assert_eq!(
            normalize_exe_path(PathBuf::from("/usr/local/bin/flowloomd")),
            PathBuf::from("/usr/local/bin/flowloomd")
        );

        let dir = env::temp_dir().join(format!("flowloom-daemon-cleanup-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let keep_cli = dir.join("flowloom");
        let keep_daemon = dir.join("flowloomd");
        let keep_other = dir.join("other.old.1");
        let stale_old = dir.join(".flowloomd.old.1234");
        let stale_tmp = dir.join(".flowloom.update.1234.tmp");

        for p in [&keep_cli, &keep_daemon, &keep_other, &stale_old, &stale_tmp] {
            fs::write(p, b"data").unwrap();
        }

        cleanup_stale_update_files(&dir);

        assert!(keep_cli.exists());
        assert!(keep_daemon.exists());
        assert!(keep_other.exists());
        assert!(!stale_old.exists());
        assert!(!stale_tmp.exists());

        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn ipc_restart_acknowledges_pid_and_exits_serve_with_restart() {
        let dir = env::temp_dir().join(format!("flowloom-daemon-restart-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        #[cfg(unix)]
        let addr = IpcAddr::UnixSocket(dir.join("daemon.sock"));
        #[cfg(windows)]
        let addr = IpcAddr::NamedPipe(format!(
            r"\\.\pipe\flowloom-daemon-test-{}",
            std::process::id()
        ));

        let listener = IpcListener::bind(&addr).await.unwrap();
        let home = dir.join("home");
        fs::create_dir_all(&home).unwrap();
        let server_task = tokio::spawn(serve(listener, home));

        let mut client = IpcStream::connect(&addr).await.unwrap();
        let req = serde_json::to_string(&IpcRequest::Restart).unwrap();
        client.write_all(req.as_bytes()).await.unwrap();
        client.write_all(b"\n").await.unwrap();
        client.flush().await.unwrap();

        let mut line = String::new();
        BufReader::new(&mut client)
            .read_line(&mut line)
            .await
            .unwrap();
        let resp: IpcResponse = serde_json::from_str(&line).unwrap();
        assert_eq!(
            resp,
            IpcResponse::Restarting {
                pid: std::process::id()
            }
        );

        let exit = server_task.await.unwrap().unwrap();
        assert_eq!(exit, DaemonExit::Restart);

        #[cfg(unix)]
        if let IpcAddr::UnixSocket(sock) = &addr {
            assert!(!sock.exists());
        }

        let _ = fs::remove_dir_all(&dir);
    }
}
