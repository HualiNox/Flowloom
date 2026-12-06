mod fetch;
mod runtime;
mod shell;

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::Duration;

use serde_json::Value;
use tokio::runtime::Handle;
use tokio::sync::{Mutex, Semaphore, mpsc};

use crate::api::ws::{WsClientFrame, WsServerFrame};
use crate::server::WsOutboundMessage;
use crate::workflow::runtime::{WorkflowExecutionOutcome, WorkflowRunSpec, run_workflow_blocking};

const MAX_CONCURRENT_WORKFLOW_RUNS: usize = 16;
const DEFAULT_TIMEOUT_MS: u64 = 30_000;
const DEFAULT_MAX_INSTRUCTIONS: u64 = 500_000;

/// Agent 侧远端工作流执行管理器：
/// - 接收 Core 下发的 `workflow_execute` / `workflow_cancel` 控制帧；
/// - 使用并发信号量隔离资源占用，并在独立阻塞线程池上运行纯 Rust Boa ES6 沙箱与本地 Shell / Fetch 能力；
/// - 实时流式上报步骤轨迹并在完成后回传 `workflow_result`；
/// - 在 WebSocket 会话断开时立即置位所有运行中的取消标志以回收子进程。
pub(crate) struct WorkflowManager {
    active_runs: Arc<Mutex<HashMap<String, Arc<AtomicBool>>>>,
    concurrency: Arc<Semaphore>,
}

impl WorkflowManager {
    pub(crate) fn new() -> Self {
        Self {
            active_runs: Arc::new(Mutex::new(HashMap::new())),
            concurrency: Arc::new(Semaphore::new(MAX_CONCURRENT_WORKFLOW_RUNS)),
        }
    }

    pub(crate) async fn execute(
        &self,
        frame: WsServerFrame,
        outbound_tx: mpsc::Sender<WsOutboundMessage>,
        next_frame_id: Arc<AtomicU64>,
    ) {
        let Some(run_id) = frame.run_id.filter(|s| !s.trim().is_empty()) else {
            tracing::warn!("ignoring workflow_execute frame without runId");
            return;
        };
        let Some(script) = frame.script else {
            send_result(
                &outbound_tx,
                &run_id,
                WorkflowExecutionOutcome {
                    status: "FAILED",
                    output: None,
                    logs: Vec::new(),
                    duration_ms: 0,
                    error_code: Some("INVALID_SCRIPT"),
                    error_message: Some("workflow_execute frame is missing script".to_string()),
                },
            )
            .await;
            return;
        };

        let timeout_ms = frame.timeout_ms.unwrap_or(DEFAULT_TIMEOUT_MS).max(100);
        let max_instructions = frame
            .max_instructions
            .unwrap_or(DEFAULT_MAX_INSTRUCTIONS)
            .max(1_000);

        let spec = WorkflowRunSpec {
            run_id: run_id.clone(),
            script,
            prelude: frame.prelude.unwrap_or_default(),
            timeout_ms,
            max_instructions,
            execution: frame.execution.unwrap_or(Value::Null),
            params: frame
                .params
                .unwrap_or_else(|| Value::Object(Default::default())),
            bindings: frame
                .bindings
                .unwrap_or_else(|| Value::Object(Default::default())),
            env: frame.env.unwrap_or_default(),
            enabled_hosts: frame
                .enabled_hosts
                .unwrap_or_else(|| vec!["shell".to_string(), "fetch".to_string()]),
        };

        let cancel_flag = Arc::new(AtomicBool::new(false));
        {
            let mut guard = self.active_runs.lock().await;
            guard.insert(run_id.clone(), Arc::clone(&cancel_flag));
        }

        let active_runs = Arc::clone(&self.active_runs);
        let concurrency = Arc::clone(&self.concurrency);
        let tokio_handle = Handle::current();

        tracing::info!(
            run_id = %run_id,
            task_id = ?frame.task_id,
            source_name = ?frame.source_name,
            timeout_ms,
            "starting remote workflow execution on agent"
        );

        tokio::spawn(async move {
            let permit = match concurrency.acquire_owned().await {
                Ok(p) => p,
                Err(_) => {
                    active_runs.lock().await.remove(&run_id);
                    return;
                }
            };

            // 墙钟超时看门狗：到期后若脚本尚未退出则触发取消标志以尽快中止阻塞中的 Shell、Fetch 或 sleep。
            let watchdog_flag = Arc::clone(&cancel_flag);
            let watchdog_done = Arc::new(AtomicBool::new(false));
            let watchdog_done_clone = Arc::clone(&watchdog_done);
            let watchdog = tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(timeout_ms + 250)).await;
                if !watchdog_done_clone.load(Ordering::Relaxed) {
                    watchdog_flag.store(true, Ordering::Relaxed);
                }
            });

            let run_outbound = outbound_tx.clone();
            let run_cancel = Arc::clone(&cancel_flag);
            let join_res = tokio::task::spawn_blocking(move || {
                run_workflow_blocking(spec, tokio_handle, run_outbound, next_frame_id, run_cancel)
            })
            .await;

            watchdog_done.store(true, Ordering::Relaxed);
            watchdog.abort();
            drop(permit);
            active_runs.lock().await.remove(&run_id);

            let outcome = match join_res {
                Ok(out) => out,
                Err(err) => WorkflowExecutionOutcome {
                    status: "FAILED",
                    output: None,
                    logs: Vec::new(),
                    duration_ms: 0,
                    error_code: Some("EXECUTION_INTERNAL_ERROR"),
                    error_message: Some(format!("Workflow worker task panicked: {err}")),
                },
            };

            tracing::info!(
                run_id = %run_id,
                status = outcome.status,
                duration_ms = outcome.duration_ms,
                "finished remote workflow execution on agent"
            );
            send_result(&outbound_tx, &run_id, outcome).await;
        });
    }

    pub(crate) async fn cancel(&self, run_id: &str) {
        let guard = self.active_runs.lock().await;
        if let Some(flag) = guard.get(run_id) {
            flag.store(true, Ordering::Relaxed);
            tracing::info!(run_id = %run_id, "cancelled remote workflow execution on agent");
        }
    }

    pub(crate) async fn cancel_all(&self) {
        let guard = self.active_runs.lock().await;
        for (run_id, flag) in guard.iter() {
            flag.store(true, Ordering::Relaxed);
            tracing::debug!(run_id = %run_id, "cancelling workflow run on WS disconnect");
        }
    }
}

async fn send_result(
    outbound_tx: &mpsc::Sender<WsOutboundMessage>,
    run_id: &str,
    outcome: WorkflowExecutionOutcome,
) {
    let frame = WsClientFrame::WorkflowResult {
        run_id,
        status: outcome.status,
        output: outcome.output.as_ref(),
        logs: &outcome.logs,
        duration_ms: outcome.duration_ms,
        error_code: outcome.error_code,
        error_message: outcome.error_message.as_deref(),
    };
    if let Ok(payload) = serde_json::to_vec(&frame) {
        let _ = outbound_tx
            .send(WsOutboundMessage::Notify { payload })
            .await;
    }
}
