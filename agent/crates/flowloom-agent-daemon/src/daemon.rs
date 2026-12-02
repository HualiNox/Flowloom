use std::env;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::Arc;

use anyhow::Context;
use flowloom_agent_core::{IpcAddr, IpcListener, IpcStream};
use serde::Serialize;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::signal;
use tokio::sync::Mutex;

use crate::cli::Args;
use crate::error::CliError;
use crate::identity::DeviceIdentity;

struct DaemonState {
    home: PathBuf,
    /// 串行化首次密钥初始化，防止并发 `register` 请求同时创建密钥文件。
    identity_lock: Mutex<()>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RegisterResponse {
    status: &'static str,
    agent_id: String,
    ed25519_public_key: String,
    x25519_public_key: String,
    created: bool,
}

#[derive(Serialize)]
struct ErrorResponse {
    status: &'static str,
    error: String,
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
    let state = Arc::new(DaemonState {
        home,
        identity_lock: Mutex::new(()),
    });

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
        let cmd = line.trim();
        let reply = match cmd {
            "ping" => "pong".to_string(),
            "register" => handle_register(&state).await,
            _ => serde_json::to_string(&ErrorResponse {
                status: "error",
                error: format!("unknown command: {cmd}"),
            })?,
        };

        writer.write_all(reply.as_bytes()).await?;
        writer.write_all(b"\n").await?;
        writer.flush().await?;
    }

    Ok(())
}

async fn handle_register(state: &DaemonState) -> String {
    let _guard = state.identity_lock.lock().await;
    let home = state.home.clone();

    let result = tokio::task::spawn_blocking(move || DeviceIdentity::init_or_load(&home)).await;
    match result {
        Ok(Ok(outcome)) => {
            let ed_pub = outcome.identity.ed25519_public_key_b64();
            let x_pub = outcome.identity.x25519_public_key_b64();
            tracing::info!(
                agent_id = %ed_pub,
                created = outcome.created,
                "device keypairs ready"
            );
            serde_json::to_string(&RegisterResponse {
                status: "ok",
                agent_id: ed_pub.clone(),
                ed25519_public_key: ed_pub,
                x25519_public_key: x_pub,
                created: outcome.created,
            })
            .unwrap_or_else(|err| error_json(err.to_string()))
        }
        Ok(Err(err)) => {
            tracing::error!(error = %err, "failed to initialize device keypairs");
            error_json(err.to_string())
        }
        Err(err) => {
            tracing::error!(error = %err, "keypair initialization task failed");
            error_json(err.to_string())
        }
    }
}

fn error_json(error: String) -> String {
    serde_json::to_string(&ErrorResponse {
        status: "error",
        error,
    })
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

    use super::*;

    fn temp_dir(label: &str) -> PathBuf {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        env::temp_dir().join(format!(
            "flowloom-daemon-{label}-{}-{id}",
            std::process::id()
        ))
    }

    async fn send_register(addr: &IpcAddr) -> serde_json::Value {
        let stream = IpcStream::connect(addr).await.unwrap();
        let (reader, mut writer) = tokio::io::split(stream);
        writer.write_all(b"register\n").await.unwrap();
        writer.flush().await.unwrap();
        let mut line = String::new();
        BufReader::new(reader).read_line(&mut line).await.unwrap();
        serde_json::from_str(&line).unwrap()
    }

    #[tokio::test]
    async fn register_command_creates_keys_in_home_over_ipc() {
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
        let state = Arc::new(DaemonState {
            home: home.clone(),
            identity_lock: Mutex::new(()),
        });

        let server = tokio::spawn(async move {
            for _ in 0..2 {
                let stream = listener.accept().await.unwrap();
                let st = Arc::clone(&state);
                handle_connection(stream, st).await.unwrap();
            }
        });

        assert!(!home.join("keys").exists());

        // 第一次通过 socket 发送 register：生成密钥对。
        let resp1 = send_register(&addr).await;
        assert_eq!(resp1["status"], "ok");
        assert_eq!(resp1["created"], true);
        assert_eq!(resp1["agentId"].as_str().unwrap().len(), 43);
        assert_eq!(resp1["x25519PublicKey"].as_str().unwrap().len(), 43);
        assert!(home.join("keys/ed25519.key").is_file());
        assert!(home.join("keys/x25519.key").is_file());

        // 第二次通过 socket 发送 register：复用已有密钥对。
        let resp2 = send_register(&addr).await;
        assert_eq!(resp2["status"], "ok");
        assert_eq!(resp2["created"], false);
        assert_eq!(resp2["agentId"], resp1["agentId"]);
        assert_eq!(resp2["x25519PublicKey"], resp1["x25519PublicKey"]);

        server.await.unwrap();
        let _ = fs::remove_dir_all(&base);
    }
}
