use std::env;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::Arc;
use std::time::Duration;

use anyhow::Context;
use flowloom_agent_core::{IpcAddr, IpcListener, IpcRequest, IpcResponse, IpcStream};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::signal;
use tokio::sync::Mutex;

use crate::cli::Args;
use crate::config::{AgentConfig, normalize_core_url};
use crate::error::{CliError, RegistrationError};
use crate::identity::DeviceIdentity;
use crate::register::{register_with_core, validate_token};

const HTTP_REQUEST_TIMEOUT: Duration = Duration::from_secs(30);

struct DaemonState {
    home: PathBuf,
    /// 串行化配置写入与首次密钥初始化，防止并发 `register` 请求发生写冲突。
    identity_lock: Mutex<()>,
    http: reqwest::Client,
}

impl DaemonState {
    fn new(home: PathBuf) -> anyhow::Result<Self> {
        let http = reqwest::Client::builder()
            .timeout(HTTP_REQUEST_TIMEOUT)
            .build()
            .context("failed to initialize HTTP client")?;
        Ok(Self {
            home,
            identity_lock: Mutex::new(()),
            http,
        })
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

/// 运行守护进程监听循环，直到收到退出信号。
pub async fn serve(mut listener: IpcListener, home: PathBuf) -> anyhow::Result<()> {
    let state = Arc::new(DaemonState::new(home)?);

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

async fn execute_register(
    state: &DaemonState,
    raw_url: &str,
    token: &str,
) -> Result<IpcResponse, RegistrationError> {
    validate_token(token)?;
    let core_url = normalize_core_url(raw_url)?;

    // 在持有锁期间先持久化 Core URL 到 {home}/config.toml 并初始化/加载本地密钥对，随后释放锁再执行网络请求。
    let (outcome, configured_tags) = {
        let _guard = state.identity_lock.lock().await;
        let home = state.home.clone();
        let url_to_save = core_url.clone();

        tokio::task::spawn_blocking(move || -> Result<_, RegistrationError> {
            let (config, config_path) = AgentConfig::save_core_url(&home, &url_to_save)?;
            tracing::info!(path = %config_path.display(), core_url = %url_to_save, "saved Core URL to config.toml");

            let outcome = DeviceIdentity::init_or_load(&home)?;
            Ok((outcome, config.agent.tag))
        })
        .await
        .map_err(|err| RegistrationError::TaskJoin(err.to_string()))??
    };

    let agent_id = register_with_core(
        &state.http,
        &core_url,
        token,
        &outcome.identity,
        &configured_tags,
    )
    .await?;
    tracing::info!(
        agent_id = %agent_id,
        core_url = %core_url,
        created_keys = outcome.created,
        "device registered with Core"
    );

    Ok(IpcResponse::Registered {
        agent_id,
        core_url,
        created_keys: outcome.created,
    })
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
    use std::env;
    use std::fs;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use crate::register::tests::spawn_mock_core_server;

    use super::*;

    fn temp_dir(label: &str) -> PathBuf {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        env::temp_dir().join(format!(
            "flowloom-daemon-{label}-{}-{id}",
            std::process::id()
        ))
    }

    async fn send_register(addr: &IpcAddr, url: &str, token: &str) -> IpcResponse {
        let stream = IpcStream::connect(addr).await.unwrap();
        let (reader, mut writer) = tokio::io::split(stream);
        let payload = serde_json::to_string(&IpcRequest::Register {
            url: url.to_string(),
            token: token.to_string(),
        })
        .unwrap();
        writer.write_all(payload.as_bytes()).await.unwrap();
        writer.write_all(b"\n").await.unwrap();
        writer.flush().await.unwrap();

        let mut line = String::new();
        BufReader::new(reader).read_line(&mut line).await.unwrap();
        serde_json::from_str(&line).unwrap()
    }

    #[tokio::test]
    async fn register_command_saves_config_creates_keys_and_registers_with_core() {
        let base = temp_dir("ipc-reg");
        let home = base.join("home");

        #[cfg(unix)]
        let addr = IpcAddr::UnixSocket(base.join("flowloomd.sock"));
        #[cfg(windows)]
        let addr = IpcAddr::NamedPipe(format!(
            r"\\.\pipe\flowloom-daemon-test-{}",
            std::process::id()
        ));

        let mut listener = IpcListener::bind(&addr).await.unwrap();
        let state = Arc::new(DaemonState::new(home.clone()).unwrap());

        let server = tokio::spawn(async move {
            for _ in 0..2 {
                let stream = listener.accept().await.unwrap();
                let st = Arc::clone(&state);
                handle_connection(stream, st).await.unwrap();
            }
        });

        assert!(!home.join("config.toml").exists());
        assert!(!home.join("keys").exists());

        // 第一次注册：保存 config.toml，生成密钥对并向模拟 Core 完成注册。
        let mock1 = spawn_mock_core_server("one-time-token-1").await;
        let resp1 = send_register(&addr, &format!("{}/", mock1.base_url), "one-time-token-1").await;
        mock1.handle.await.unwrap();

        let (agent_id_1, core_url_1) = match resp1 {
            IpcResponse::Registered {
                agent_id,
                core_url,
                created_keys,
            } => {
                assert!(created_keys);
                assert_eq!(agent_id.len(), 43);
                assert_eq!(core_url, mock1.base_url);
                (agent_id, core_url)
            }
            other => panic!("unexpected IPC response: {other:?}"),
        };

        let config_text = fs::read_to_string(home.join("config.toml")).unwrap();
        assert!(config_text.contains(&format!("url = \"{core_url_1}\"")));
        assert!(config_text.contains("tag = []"));
        assert!(!config_text.contains("one-time-token-1"));
        assert!(home.join("keys/ed25519.key").is_file());
        assert!(home.join("keys/x25519.key").is_file());

        // 第二次注册：复用已有密钥对并更新 config.toml 中的 Core URL。
        let mock2 = spawn_mock_core_server("one-time-token-2").await;
        let resp2 = send_register(&addr, &mock2.base_url, "one-time-token-2").await;
        mock2.handle.await.unwrap();

        match resp2 {
            IpcResponse::Registered {
                agent_id,
                core_url,
                created_keys,
            } => {
                assert!(!created_keys);
                assert_eq!(agent_id, agent_id_1);
                assert_eq!(core_url, mock2.base_url);
            }
            other => panic!("unexpected IPC response: {other:?}"),
        }

        let updated_config = fs::read_to_string(home.join("config.toml")).unwrap();
        assert!(updated_config.contains(&format!("url = \"{}\"", mock2.base_url)));
        assert!(updated_config.contains("tag = []"));
        assert!(!updated_config.contains("one-time-token-2"));

        server.await.unwrap();
        let _ = fs::remove_dir_all(&base);
    }
}
