use std::env;
use std::process::ExitCode;

use anyhow::Context;
use flowloom_agent_core::{IpcAddr, IpcListener, IpcStream};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::signal;

use crate::cli::Args;
use crate::error::CliError;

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
    let _args = Args::parse(env::args_os()).context("failed to parse CLI arguments")?;
    let addr = IpcAddr::resolve_default();
    let mut listener = IpcListener::bind(&addr)
        .await
        .with_context(|| format!("failed to bind IPC address {addr}"))?;

    tracing::info!("flowloomd started");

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
                        tokio::spawn(async move {
                            if let Err(err) = handle_connection(stream).await {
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

async fn handle_connection(stream: IpcStream) -> anyhow::Result<()> {
    let (reader, mut writer) = tokio::io::split(stream);
    let mut lines = BufReader::new(reader).lines();

    while let Some(line) = lines.next_line().await? {
        if line == "ping" {
            writer.write_all(b"pong\n").await?;
            writer.flush().await?;
        }
    }

    Ok(())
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
