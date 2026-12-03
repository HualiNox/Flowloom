use std::process::ExitCode;

#[tokio::main]
async fn main() -> ExitCode {
    daemon::run().await
}
