use std::process::ExitCode;

#[tokio::main]
async fn main() -> ExitCode {
    flowloom_agent_cli::run().await
}
