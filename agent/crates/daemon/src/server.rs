use std::env;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::Arc;
use std::time::Duration;

use agent_core::{IpcAddr, IpcListener, IpcRequest, IpcResponse, IpcStream, TagOperation};
use anyhow::Context;
use thiserror::Error;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::signal;
use tokio::sync::{Mutex, Notify, watch};

use crate::api::{
    ApiError, HeartbeatOutcome, build_http_client, register_with_core, send_heartbeat_or_update,
    validate_token,
};
use crate::cli::{Args, CliError};
use crate::config::{AgentConfig, ConfigError, normalize_core_url};
use crate::device::SystemMonitor;
use crate::identity::{DeviceIdentity, IdentityError};

const HEARTBEAT_INTERVAL: Duration = Duration::from_secs(10);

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

struct DaemonState {
    home: PathBuf,
    /// 串行化配置与密钥文件的读写，保证注册与心跳读取到一致的磁盘快照。
    identity_lock: Mutex<()>,
    /// 复用的系统资源监控器，按心跳周期采集 CPU、内存、存储、进程数与网络流量快照。
    system_monitor: std::sync::Arc<std::sync::Mutex<SystemMonitor>>,
    /// 注册完成后触发一次即时心跳。
    heartbeat_notify: Notify,
}

impl DaemonState {
    fn new(home: PathBuf) -> Self {
        Self {
            home,
            identity_lock: Mutex::new(()),
            system_monitor: std::sync::Arc::new(std::sync::Mutex::new(SystemMonitor::new())),
            heartbeat_notify: Notify::new(),
        }
    }
}

/// `flowloomd` 主启动入口：初始化日志、运行守护进程并映射退出码。
pub async fn run() -> ExitCode {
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
    let addr = IpcAddr::resolve_default();
    let listener = IpcListener::bind(&addr)
        .await
        .with_context(|| format!("failed to bind IPC address {addr}"))?;

    tracing::info!("flowloomd started");
    serve(listener, args.home).await
}

/// 运行守护进程监听循环与后台心跳任务，直到收到退出信号。
pub async fn serve(mut listener: IpcListener, home: PathBuf) -> anyhow::Result<()> {
    let state = Arc::new(DaemonState::new(home));
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let heartbeat_handle = tokio::spawn(run_heartbeat_loop(Arc::clone(&state), shutdown_rx));

    let shutdown = wait_for_shutdown();
    tokio::pin!(shutdown);

    loop {
        tokio::select! {
            _ = &mut shutdown => {
                tracing::info!("shutting down flowloomd");
                break;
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
    }

    let _ = shutdown_tx.send(true);
    let _ = heartbeat_handle.await;
    Ok(())
}

async fn handle_connection(stream: IpcStream, state: Arc<DaemonState>) -> anyhow::Result<()> {
    let (reader, mut writer) = tokio::io::split(stream);
    let mut lines = BufReader::new(reader).lines();

    while let Some(line) = lines.next_line().await? {
        let trimmed = line.trim();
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
                Err(err) => IpcResponse::Error {
                    error: format!("invalid IPC command: {err}"),
                },
            };
            serialize_response(&response)
        };

        writer.write_all(reply.as_bytes()).await?;
        writer.write_all(b"\n").await?;
        writer.flush().await?;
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
    state.heartbeat_notify.notify_one();

    Ok(IpcResponse::Registered {
        agent_id,
        core_url,
        created_keys: outcome.created,
    })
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

    let http = match build_http_client() {
        Ok(client) => client,
        Err(err) => {
            tracing::warn!(error = %err, core_url = %core_url, "failed to initialize HTTP client for heartbeat");
            return;
        }
    };

    match send_heartbeat_or_update(&http, core_url, &identity, &config.agent.tag, &snapshot).await {
        Ok(HeartbeatOutcome::Alive) => {
            tracing::debug!(core_url = %core_url, "heartbeat acknowledged by Core");
        }
        Ok(HeartbeatOutcome::MetadataUpdated) => {
            tracing::info!(
                core_url = %core_url,
                "device metadata updated with Core after fingerprint mismatch"
            );
        }
        Err(err) => {
            tracing::warn!(error = %err, core_url = %core_url, "heartbeat request failed");
        }
    }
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
