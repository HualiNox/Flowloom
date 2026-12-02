//! Flowloom 命令行工具（`flowloom`）内部库。

mod cli;
mod error;

use std::env;
use std::process::ExitCode;

use flowloom_agent_core::{IpcAddr, IpcRequest, IpcResponse, IpcStream};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

pub use cli::{Args, Command};
pub use error::CliError;

/// `flowloom` CLI 主入口：解析命令并通过本地 IPC 与 `flowloomd` 交互。
pub async fn run() -> ExitCode {
    match execute().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(CliError::HelpOrVersion(clap_err)) => {
            let _ = clap_err.print();
            ExitCode::SUCCESS
        }
        Err(err) => {
            eprintln!("error: {err}");
            ExitCode::FAILURE
        }
    }
}

async fn execute() -> Result<(), CliError> {
    let args = Args::parse(env::args_os())?;
    let addr = IpcAddr::resolve_default();
    execute_with_addr(args, &addr).await
}

/// 指定 IPC 地址执行命令，便于单元测试隔离环境。
pub async fn execute_with_addr(args: Args, addr: &IpcAddr) -> Result<(), CliError> {
    match args.command {
        Command::Register { url, token } => {
            let req = IpcRequest::Register { url, token };
            match send_request(addr, &req).await? {
                IpcResponse::Registered {
                    agent_id,
                    core_url,
                    created_keys,
                } => {
                    println!(
                        "registered agent {agent_id} at {core_url} (created_keys={created_keys})"
                    );
                    Ok(())
                }
                IpcResponse::Error { error } => Err(CliError::RegisterFailed(error)),
                other => Err(CliError::Protocol(format!(
                    "unexpected IPC response: {other:?}"
                ))),
            }
        }
    }
}

async fn send_request(addr: &IpcAddr, req: &IpcRequest) -> Result<IpcResponse, CliError> {
    let stream = IpcStream::connect(addr)
        .await
        .map_err(|source| CliError::ConnectDaemon {
            addr: addr.to_string(),
            source,
        })?;

    let (reader, mut writer) = tokio::io::split(stream);
    let payload = serde_json::to_string(req).map_err(|err| CliError::Protocol(err.to_string()))?;
    writer.write_all(payload.as_bytes()).await?;
    writer.write_all(b"\n").await?;
    writer.flush().await?;

    let mut line = String::new();
    let n = BufReader::new(reader).read_line(&mut line).await?;
    if n == 0 {
        return Err(CliError::Protocol(
            "flowloomd closed IPC connection without a response".to_string(),
        ));
    }

    serde_json::from_str(&line).map_err(|err| CliError::Protocol(err.to_string()))
}
