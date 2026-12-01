use std::env;
use std::process;

use anyhow::Context;
use flowloom_agent_daemon::{Args, CliError};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    init_tracing();

    if let Err(err) = run().await {
        if let Some(CliError::HelpOrVersion(clap_err)) = err.downcast_ref::<CliError>() {
            let _ = clap_err.print();
            process::exit(0);
        }

        tracing::error!("{err:#}");
        process::exit(1);
    }
}

fn init_tracing() {
    let filter = EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info"));
    tracing_subscriber::fmt().with_env_filter(filter).init();
}

async fn run() -> anyhow::Result<()> {
    let args = Args::parse(env::args_os()).context("failed to parse CLI arguments")?;
    tracing::info!(home = %args.home.display(), "starting flowloomd");
    Ok(())
}
