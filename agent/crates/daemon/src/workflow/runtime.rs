use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use boa_engine::object::ObjectInitializer;
use boa_engine::object::builtins::{JsArray, JsArrayBuffer, JsPromise, JsTypedArray};
use boa_engine::property::Attribute;
use boa_engine::{
    Context, JsArgs, JsError, JsNativeError, JsResult, JsString, JsValue, NativeFunction, Source,
    js_string,
};
use serde_json::{Map, Value, json};
use tokio::runtime::Handle;
use tokio::sync::{mpsc, oneshot};

use crate::api::ws::WsClientFrame;
use crate::server::WsOutboundMessage;
use crate::workflow::fetch::{
    FetchError, FetchRedirectMode, FetchRequestSpec, PendingFetchRegistry, PollTermination,
    build_default_fetch_client,
};
use crate::workflow::shell::{
    ShellError, ShellInvocation, ShellLogSink, ShellOptions, execute_shell,
};

const MAX_LOG_ENTRIES: usize = 200;
const MAX_LOG_LINE_CHARS: usize = 1024;
const MAX_STREAMED_LOG_BYTES: usize = 1024 * 1024;
const MAX_SINGLE_SLEEP_MS: u64 = 30_000;
const MAX_PARALLEL_DAG_STEPS: usize = 8;
const HOST_RPC_TIMEOUT: Duration = Duration::from_secs(30);
const CANCEL_SENTINEL: &str = "__FLOWLOOM_CANCELLED__";
const TIMEOUT_SENTINEL: &str = "__FLOWLOOM_TIMEOUT__";

pub(crate) struct WorkflowRunSpec {
    pub(crate) run_id: String,
    pub(crate) script: String,
    pub(crate) prelude: String,
    pub(crate) timeout_ms: u64,
    pub(crate) max_instructions: u64,
    pub(crate) execution: Value,
    pub(crate) params: Value,
    pub(crate) bindings: Value,
    pub(crate) env: HashMap<String, String>,
    pub(crate) enabled_hosts: Vec<String>,
}

pub(crate) struct WorkflowExecutionOutcome {
    pub(crate) status: &'static str,
    pub(crate) output: Option<Value>,
    pub(crate) logs: Vec<Value>,
    pub(crate) duration_ms: u64,
    pub(crate) error_code: Option<&'static str>,
    pub(crate) error_message: Option<String>,
}

struct RunShared {
    run_id: String,
    tokio_handle: Handle,
    http_client: reqwest::Client,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
    next_frame_id: Arc<AtomicU64>,
    cancel_flag: Arc<AtomicBool>,
    deadline: Instant,
    run_env: HashMap<String, String>,
    runtime_env: HashMap<String, String>,
    logs: Mutex<Vec<Value>>,
    streamed_log_bytes: AtomicUsize,
}

/// 绑定到单个 Boa `Context`（主执行上下文或单个 DAG 并行 Worker 上下文）的隔离作用域，
/// 确保并行步骤的 `step_index` 日志归属与 fail-fast 取消信号互不串扰。
#[derive(Clone)]
struct ContextEnv {
    shared: Arc<RunShared>,
    step_scope: Arc<AtomicI32>,
    effective_cancel: Arc<AtomicBool>,
    pending_fetches: Arc<PendingFetchRegistry>,
}

enum RuntimeMode {
    Main {
        spec: Arc<WorkflowRunSpec>,
    },
    DagWorker {
        target_step_index: i32,
        step_outputs: Value,
        result_slot: Arc<Mutex<Option<Value>>>,
    },
}

struct DagStepNode {
    index: i32,
    name: String,
    depends_on: Vec<String>,
    continue_on_error: bool,
}

enum DagWorkerOutcome {
    Succeeded {
        output: Value,
    },
    Skipped,
    Failed {
        attempts: i32,
        error_message: String,
        output: Option<Value>,
        continue_on_error: bool,
    },
    Cancelled,
    TimedOut,
}

struct DagWorkerReport {
    pos: usize,
    outcome: DagWorkerOutcome,
}

impl RunShared {
    fn emit_log_chunk(&self, step_index: Option<i32>, stream: &str, text: &str) {
        if text.is_empty() {
            return;
        }
        let prev = self
            .streamed_log_bytes
            .fetch_add(text.len(), Ordering::Relaxed);
        if prev >= MAX_STREAMED_LOG_BYTES {
            return;
        }
        let clipped_text = if prev + text.len() > MAX_STREAMED_LOG_BYTES {
            let remain = MAX_STREAMED_LOG_BYTES - prev;
            let mut end = remain.min(text.len());
            while end > 0 && !text.is_char_boundary(end) {
                end -= 1;
            }
            &text[..end]
        } else {
            text
        };
        if clipped_text.is_empty() {
            return;
        }
        let timestamp = format_utc_now();
        let frame = WsClientFrame::WorkflowLog {
            run_id: &self.run_id,
            step_index,
            stream,
            text: clipped_text,
            timestamp: &timestamp,
        };
        if let Ok(payload) = serde_json::to_vec(&frame) {
            self.send_notify(payload);
        }
    }

    fn push_log(&self, step_index: Option<i32>, level: &str, message: String) {
        let clipped: String = message.chars().take(MAX_LOG_LINE_CHARS).collect();
        self.emit_log_chunk(step_index, "console", &format!("[{level}] {clipped}\n"));

        let mut guard = self.logs.lock().unwrap_or_else(|e| e.into_inner());
        if guard.len() >= MAX_LOG_ENTRIES {
            return;
        }
        guard.push(json!({
            "level": level,
            "message": clipped,
            "timestamp": format_utc_now(),
        }));
    }

    fn snapshot_logs(&self) -> Vec<Value> {
        self.logs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    fn send_notify(&self, payload: Vec<u8>) {
        let _ = self.outbound_tx.try_send(WsOutboundMessage::Notify { payload });
    }

    fn call_core_host(
        &self,
        target: &str,
        method: &str,
        args: Vec<Value>,
        effective_cancel: &Arc<AtomicBool>,
    ) -> JsResult<Value> {
        if effective_cancel.load(Ordering::Relaxed) || self.cancel_flag.load(Ordering::Relaxed) {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                CANCEL_SENTINEL
            ))));
        }
        if Instant::now() >= self.deadline {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                TIMEOUT_SENTINEL
            ))));
        }

        let call_id = format!(
            "wf-rpc-{}",
            self.next_frame_id.fetch_add(1, Ordering::Relaxed)
        );
        let frame = WsClientFrame::WorkflowHostCall {
            id: &call_id,
            run_id: &self.run_id,
            target,
            method,
            args: &args,
        };
        let payload = serde_json::to_vec(&frame).map_err(|err| {
            JsNativeError::error().with_message(format!("Failed to serialize host call: {err}"))
        })?;

        let (reply_tx, mut reply_rx) = oneshot::channel();
        let outbound_tx = self.outbound_tx.clone();
        let cancel_flag = Arc::clone(&self.cancel_flag);
        let local_cancel = Arc::clone(effective_cancel);
        let deadline = self.deadline;

        let rpc_result = self.tokio_handle.block_on(async move {
            outbound_tx
                .send(WsOutboundMessage::Rpc {
                    id: call_id,
                    payload,
                    reply: reply_tx,
                })
                .await
                .map_err(|_| "WebSocket channel to Core is closed".to_string())?;

            let rpc_deadline = Instant::now() + HOST_RPC_TIMEOUT;
            let effective_deadline = rpc_deadline.min(deadline);

            loop {
                if local_cancel.load(Ordering::Relaxed) || cancel_flag.load(Ordering::Relaxed) {
                    return Err(CANCEL_SENTINEL.to_string());
                }
                let now = Instant::now();
                if now >= effective_deadline {
                    if now >= deadline {
                        return Err(TIMEOUT_SENTINEL.to_string());
                    }
                    return Err("Timed out waiting for Core host RPC response".to_string());
                }
                let slice = Duration::from_millis(25)
                    .min(effective_deadline.saturating_duration_since(now));
                tokio::select! {
                    res = &mut reply_rx => {
                        return match res {
                            Ok(Ok(frame)) => {
                                if frame.ok == Some(true) {
                                    Ok(frame.data.unwrap_or(Value::Null))
                                } else {
                                    Err(frame.message.or(frame.code).unwrap_or_else(|| "Core host call failed".to_string()))
                                }
                            }
                            Ok(Err(err)) => Err(format!("Core host call transport error: {err}")),
                            Err(_) => Err("Core host RPC channel closed".to_string()),
                        };
                    }
                    _ = tokio::time::sleep(slice) => {}
                }
            }
        });

        match rpc_result {
            Ok(val) => Ok(val),
            Err(msg) if msg == CANCEL_SENTINEL => Err(JsError::from_opaque(JsValue::from(
                js_string!(CANCEL_SENTINEL),
            ))),
            Err(msg) if msg == TIMEOUT_SENTINEL => Err(JsError::from_opaque(JsValue::from(
                js_string!(TIMEOUT_SENTINEL),
            ))),
            Err(msg) => Err(JsNativeError::error().with_message(msg).into()),
        }
    }
}

impl ContextEnv {
    fn check_active(&self) -> JsResult<()> {
        if self.effective_cancel.load(Ordering::Relaxed)
            || self.shared.cancel_flag.load(Ordering::Relaxed)
        {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                CANCEL_SENTINEL
            ))));
        }
        if Instant::now() >= self.shared.deadline {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                TIMEOUT_SENTINEL
            ))));
        }
        Ok(())
    }

    fn current_step_index(&self) -> Option<i32> {
        let idx = self.step_scope.load(Ordering::Relaxed);
        (idx >= 0).then_some(idx)
    }

    fn set_current_step(&self, step_index: i32) {
        self.step_scope.store(step_index, Ordering::Relaxed);
    }

    fn clear_current_step(&self) {
        self.step_scope.store(-1, Ordering::Relaxed);
    }

    fn emit_log_chunk(&self, stream: &str, text: &str) {
        self.shared
            .emit_log_chunk(self.current_step_index(), stream, text);
    }

    fn push_log(&self, level: &str, message: String) {
        self.shared
            .push_log(self.current_step_index(), level, message);
    }

    fn call_core_host(&self, target: &str, method: &str, args: Vec<Value>) -> JsResult<Value> {
        self.shared
            .call_core_host(target, method, args, &self.effective_cancel)
    }
}

/// 在独立阻塞线程上使用内嵌纯 Rust Boa ES6 引擎执行工作流脚本（支持多步骤 DAG 真并行调度）。
pub(crate) fn run_workflow_blocking(
    spec: WorkflowRunSpec,
    tokio_handle: Handle,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
    next_frame_id: Arc<AtomicU64>,
    cancel_flag: Arc<AtomicBool>,
) -> WorkflowExecutionOutcome {
    let started_at = Instant::now();
    let deadline = started_at + Duration::from_millis(spec.timeout_ms.max(100));
    let spec = Arc::new(spec);

    let runtime_env = build_builtin_env(&spec.run_id, &spec.execution);

    let http_client = build_default_fetch_client();

    let shared = Arc::new(RunShared {
        run_id: spec.run_id.clone(),
        tokio_handle: tokio_handle.clone(),
        http_client: http_client.clone(),
        outbound_tx,
        next_frame_id,
        cancel_flag: Arc::clone(&cancel_flag),
        deadline,
        run_env: spec.env.clone(),
        runtime_env,
        logs: Mutex::new(Vec::new()),
        streamed_log_bytes: AtomicUsize::new(0),
    });

    let main_fetches = Arc::new(PendingFetchRegistry::new(
        tokio_handle,
        http_client,
        Arc::clone(&cancel_flag),
        Arc::clone(&cancel_flag),
        deadline,
    ));

    let main_env = ContextEnv {
        shared: Arc::clone(&shared),
        step_scope: Arc::new(AtomicI32::new(-1)),
        effective_cancel: Arc::clone(&cancel_flag),
        pending_fetches: main_fetches,
    };

    let mut context = build_boa_context(&spec);

    if let Err(err) = install_runtime_globals(
        &mut context,
        &spec,
        &main_env,
        RuntimeMode::Main {
            spec: Arc::clone(&spec),
        },
    ) {
        return classify_error(err, &shared, started_at);
    }

    if !spec.prelude.trim().is_empty()
        && let Err(err) = context.eval(Source::from_bytes(spec.prelude.as_bytes()))
    {
        return classify_error(err, &shared, started_at);
    }

    match context.eval(Source::from_bytes(spec.script.as_bytes())) {
        Ok(js_val) => {
            if let Err(err) = context.run_jobs() {
                return classify_error(err, &shared, started_at);
            }
            let settled_val = match resolve_top_level_value(&mut context, js_val) {
                Ok(v) => v,
                Err(err) => return classify_error(err, &shared, started_at),
            };
            if shared.cancel_flag.load(Ordering::Relaxed) {
                return WorkflowExecutionOutcome {
                    status: "CANCELLED",
                    output: None,
                    logs: shared.snapshot_logs(),
                    duration_ms: elapsed_ms(started_at),
                    error_code: Some("EXECUTION_CANCELLED"),
                    error_message: Some("Execution was cancelled".to_string()),
                };
            }
            if Instant::now() >= shared.deadline {
                return WorkflowExecutionOutcome {
                    status: "TIMEOUT",
                    output: None,
                    logs: shared.snapshot_logs(),
                    duration_ms: elapsed_ms(started_at),
                    error_code: Some("SCRIPT_EXECUTION_TIMEOUT"),
                    error_message: Some("Workflow script execution timed out on agent".to_string()),
                };
            }
            let output = js_value_to_json(&settled_val, &mut context);
            WorkflowExecutionOutcome {
                status: "SUCCEEDED",
                output,
                logs: shared.snapshot_logs(),
                duration_ms: elapsed_ms(started_at),
                error_code: None,
                error_message: None,
            }
        }
        Err(err) => classify_error(err, &shared, started_at),
    }
}

fn build_builtin_env(run_id: &str, execution: &Value) -> HashMap<String, String> {
    let mut env = HashMap::new();
    env.insert("FLOWLOOM_RUN_ID".to_string(), run_id.to_string());
    if let Value::Object(exec_map) = execution {
        if let Some(task_id) = exec_map.get("taskId").and_then(Value::as_str)
            && !task_id.is_empty()
        {
            env.insert("FLOWLOOM_TASK_ID".to_string(), task_id.to_string());
        }
        if let Some(wf_name) = exec_map.get("workflowName").and_then(Value::as_str)
            && !wf_name.is_empty()
        {
            env.insert("FLOWLOOM_WORKFLOW_NAME".to_string(), wf_name.to_string());
        }
        if let Some(run_num) = exec_map.get("runNumber").and_then(Value::as_u64) {
            env.insert("FLOWLOOM_RUN_NUMBER".to_string(), run_num.to_string());
        }
        if let Some(agent_id) = exec_map.get("agentId").and_then(Value::as_str) {
            env.insert("FLOWLOOM_AGENT_ID".to_string(), agent_id.to_string());
        }
        if let Some(hostname) = exec_map.get("agentHostname").and_then(Value::as_str)
            && !hostname.trim().is_empty()
        {
            env.insert("FLOWLOOM_AGENT_HOSTNAME".to_string(), hostname.to_string());
        }
        if let Some(tags) = exec_map.get("agentTags").and_then(Value::as_array) {
            let joined: Vec<&str> = tags.iter().filter_map(Value::as_str).collect();
            env.insert("FLOWLOOM_AGENT_TAGS".to_string(), joined.join(","));
        }
        if let Some(source) = exec_map.get("triggerSource").and_then(Value::as_str)
            && !source.is_empty()
        {
            env.insert("FLOWLOOM_TRIGGER_SOURCE".to_string(), source.to_string());
        }
        if let Some(depth) = exec_map.get("chainDepth").and_then(Value::as_u64) {
            env.insert("FLOWLOOM_CHAIN_DEPTH".to_string(), depth.to_string());
        }
        if let Some(message) = exec_map.get("message").and_then(Value::as_str)
            && !message.trim().is_empty()
        {
            env.insert("FLOWLOOM_BUILD_MESSAGE".to_string(), message.to_string());
        }
        if let Some(event_type) = exec_map
            .get("event")
            .and_then(|ev| ev.get("eventType"))
            .and_then(Value::as_str)
            && !event_type.trim().is_empty()
        {
            env.insert("FLOWLOOM_EVENT_TYPE".to_string(), event_type.to_string());
        }
    }
    env
}

fn build_boa_context(spec: &WorkflowRunSpec) -> Context {
    let mut context = Context::default();
    context
        .runtime_limits_mut()
        .set_loop_iteration_limit(spec.max_instructions.max(1_000));
    context.runtime_limits_mut().set_recursion_limit(64);
    context
}

fn install_runtime_globals(
    context: &mut Context,
    spec: &WorkflowRunSpec,
    env: &ContextEnv,
    mode: RuntimeMode,
) -> JsResult<()> {
    // 1. 注入用户默认/临时 plain bindings（不覆盖内置保留全局对象）
    if let Value::Object(map) = &spec.bindings {
        for (key, val) in map {
            if is_reserved_global(key) {
                continue;
            }
            let js_val = JsValue::from_json(val, context)?;
            context.register_global_property(JsString::from(key.as_str()), js_val, Attribute::all())?;
        }
    }

    // 2. 注入 DSL 运行时元数据与参数
    let execution_val = JsValue::from_json(&spec.execution, context)?;
    context.register_global_property(js_string!("execution"), execution_val, Attribute::READONLY)?;
    let params_val = JsValue::from_json(&spec.params, context)?;
    context.register_global_property(js_string!("__flowloomParams"), params_val, Attribute::all())?;
    let env_map: Map<String, Value> = env
        .shared
        .run_env
        .iter()
        .map(|(k, v)| (k.clone(), Value::String(v.clone())))
        .collect();
    let env_val = JsValue::from_json(&Value::Object(env_map), context)?;
    context.register_global_property(js_string!("__flowloomEnv"), env_val, Attribute::all())?;
    let runtime_env_map: Map<String, Value> = env
        .shared
        .runtime_env
        .iter()
        .map(|(k, v)| (k.clone(), Value::String(v.clone())))
        .collect();
    let runtime_env_val = JsValue::from_json(&Value::Object(runtime_env_map), context)?;
    context.register_global_property(js_string!("__flowloomRuntimeEnv"), runtime_env_val, Attribute::all())?;

    match mode {
        RuntimeMode::Main { spec: spec_arc } => {
            context.register_global_property(
                js_string!("__flowloomDslMode"),
                JsValue::from(js_string!("execute")),
                Attribute::all(),
            )?;
            install_dag_runner_hook(context, spec_arc, Arc::clone(&env.shared))?;
        }
        RuntimeMode::DagWorker {
            target_step_index,
            step_outputs,
            result_slot,
        } => {
            context.register_global_property(
                js_string!("__flowloomDslMode"),
                JsValue::from(js_string!("dag-worker")),
                Attribute::all(),
            )?;
            context.register_global_property(
                js_string!("__flowloomTargetStepIndex"),
                JsValue::from(target_step_index),
                Attribute::all(),
            )?;
            let outputs_js = JsValue::from_json(&step_outputs, context)?;
            context.register_global_property(
                js_string!("__flowloomStepOutputs"),
                outputs_js,
                Attribute::all(),
            )?;
            install_dag_worker_result_hook(context, result_slot)?;
        }
    }

    // 3. 注入 console
    install_console(context, env)?;

    // 4. 注入微任务驱动、步骤上报、可取消 sleep、以及 Core 编排级联 RPC（emitEvent / triggerTask）
    install_run_jobs_hook(context)?;
    install_step_hooks(context, env)?;
    install_sleep_hook(context, env)?;
    install_core_orchestration_hooks(context, env)?;

    // 5. 注入 Agent 本地 Shell 能力（默认启用，除非明确禁用）
    let shell_enabled = spec.enabled_hosts.is_empty()
        || spec.enabled_hosts.iter().any(|h| h == "shell");
    if shell_enabled {
        install_shell_api(context, env)?;
    }

    // 6. 注入 Agent 本地异步 HTTP Fetch 宿主能力（默认启用，除非明确禁用）
    let fetch_enabled = spec.enabled_hosts.is_empty()
        || spec.enabled_hosts.iter().any(|h| h == "fetch" || h == "http");
    if fetch_enabled {
        install_fetch_hooks(context, env)?;
    }

    Ok(())
}

fn install_dag_worker_result_hook(
    context: &mut Context,
    result_slot: Arc<Mutex<Option<Value>>>,
) -> JsResult<()> {
    // SAFETY: 闭包仅捕获纯 Rust Arc<Mutex<Option<Value>>>，不持有任何 Boa GC 对象。
    let capture_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let val = js_value_to_json(args.get_or_undefined(0), ctx).unwrap_or(Value::Null);
            let mut guard = result_slot.lock().unwrap_or_else(|e| e.into_inner());
            *guard = Some(val);
            Ok(JsValue::undefined())
        })
    };
    context.register_global_builtin_callable(
        js_string!("__flowloomDagWorkerResult"),
        1,
        capture_fn,
    )?;
    Ok(())
}

fn install_dag_runner_hook(
    context: &mut Context,
    spec: Arc<WorkflowRunSpec>,
    shared: Arc<RunShared>,
) -> JsResult<()> {
    // SAFETY: 闭包仅捕获纯 Rust Arc，不持有任何 Boa GC 对象。
    let run_dag_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let plan_json = js_value_to_json(args.get_or_undefined(0), ctx).ok_or_else(|| {
                JsNativeError::typ().with_message("__flowloomRunDag requires a DAG step plan array")
            })?;
            let nodes = parse_dag_plan(&plan_json)?;
            let result_val = execute_dag_steps(&spec, &shared, nodes)?;
            JsValue::from_json(&result_val, ctx)
        })
    };
    context.register_global_builtin_callable(js_string!("__flowloomRunDag"), 1, run_dag_fn)?;
    Ok(())
}

fn parse_dag_plan(plan_json: &Value) -> JsResult<Vec<DagStepNode>> {
    let arr = plan_json.as_array().ok_or_else(|| {
        JsNativeError::typ().with_message("DAG step plan must be an array")
    })?;
    let mut nodes = Vec::with_capacity(arr.len());
    for (fallback_idx, item) in arr.iter().enumerate() {
        let obj = item.as_object().ok_or_else(|| {
            JsNativeError::typ().with_message("Each DAG step plan entry must be an object")
        })?;
        let index = obj
            .get("index")
            .and_then(Value::as_i64)
            .map(|n| n as i32)
            .unwrap_or(fallback_idx as i32);
        let name = obj
            .get("name")
            .and_then(Value::as_str)
            .map(ToString::to_string)
            .ok_or_else(|| {
                JsNativeError::typ().with_message("DAG step entry missing valid name")
            })?;
        let depends_on = obj
            .get("dependsOn")
            .and_then(Value::as_array)
            .map(|deps| {
                deps.iter()
                    .filter_map(Value::as_str)
                    .map(ToString::to_string)
                    .collect()
            })
            .unwrap_or_default();
        let continue_on_error = obj
            .get("continueOnError")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        nodes.push(DagStepNode {
            index,
            name,
            depends_on,
            continue_on_error,
        });
    }
    Ok(nodes)
}

/// 基于多线程动态拓扑调度在 Agent 上真正并行执行无依赖冲突的 DAG 步骤。
/// 每个并行步骤在独立的 Boa `Context` + 独立 `step_scope` 下运行，保证终端流式日志归属零串扰。
fn execute_dag_steps(
    spec: &Arc<WorkflowRunSpec>,
    shared: &Arc<RunShared>,
    nodes: Vec<DagStepNode>,
) -> JsResult<Value> {
    let n = nodes.len();
    if n == 0 {
        return Ok(json!({ "failed": false, "outputs": {} }));
    }

    let mut name_to_pos: HashMap<String, usize> = HashMap::with_capacity(n);
    for (pos, node) in nodes.iter().enumerate() {
        name_to_pos.insert(node.name.clone(), pos);
    }

    let mut dependents: Vec<Vec<usize>> = vec![Vec::new(); n];
    let mut remaining_deps: Vec<usize> = vec![0; n];
    for (pos, node) in nodes.iter().enumerate() {
        for dep_name in &node.depends_on {
            if let Some(&dep_pos) = name_to_pos.get(dep_name) {
                dependents[dep_pos].push(pos);
                remaining_deps[pos] += 1;
            }
        }
    }

    let mut ready_queue: VecDeque<usize> = VecDeque::new();
    for (pos, &deg) in remaining_deps.iter().enumerate() {
        if deg == 0 {
            ready_queue.push_back(pos);
        }
    }

    let dag_cancel = Arc::new(AtomicBool::new(false));
    let (tx, rx) = std::sync::mpsc::channel::<DagWorkerReport>();
    let mut handles: Vec<std::thread::JoinHandle<()>> = Vec::with_capacity(n);
    let mut outputs: Map<String, Value> = Map::new();
    let mut in_flight: usize = 0;
    let mut first_failure: Option<(String, i32, String)> = None;

    loop {
        let externally_stopped =
            shared.cancel_flag.load(Ordering::Relaxed) || Instant::now() >= shared.deadline;
        if externally_stopped {
            dag_cancel.store(true, Ordering::Relaxed);
        }

        let aborting = externally_stopped || first_failure.is_some();

        while !aborting && in_flight < MAX_PARALLEL_DAG_STEPS {
            let Some(pos) = ready_queue.pop_front() else {
                break;
            };
            let step_index = nodes[pos].index;
            let step_name = nodes[pos].name.clone();
            let continue_on_error = nodes[pos].continue_on_error;
            let outputs_snapshot = Value::Object(outputs.clone());
            let worker_spec = Arc::clone(spec);
            let worker_shared = Arc::clone(shared);
            let worker_cancel = Arc::clone(&dag_cancel);
            let worker_tx = tx.clone();

            let spawn_res = std::thread::Builder::new()
                .name(format!("wf-dag-step-{step_index}"))
                .spawn(move || {
                    let outcome = run_dag_worker_step(
                        &worker_spec,
                        &worker_shared,
                        &worker_cancel,
                        step_index,
                        &step_name,
                        continue_on_error,
                        outputs_snapshot,
                    );
                    let _ = worker_tx.send(DagWorkerReport { pos, outcome });
                });

            match spawn_res {
                Ok(handle) => {
                    handles.push(handle);
                    in_flight += 1;
                }
                Err(err) => {
                    first_failure = Some((
                        nodes[pos].name.clone(),
                        1,
                        format!("Failed to spawn DAG worker thread: {err}"),
                    ));
                    dag_cancel.store(true, Ordering::Relaxed);
                    break;
                }
            }
        }

        if in_flight == 0 {
            break;
        }

        match rx.recv_timeout(Duration::from_millis(25)) {
            Ok(report) => {
                in_flight -= 1;
                let node_name = nodes[report.pos].name.clone();
                match report.outcome {
                    DagWorkerOutcome::Succeeded { output } => {
                        outputs.insert(node_name, output);
                        for &dep_pos in &dependents[report.pos] {
                            remaining_deps[dep_pos] = remaining_deps[dep_pos].saturating_sub(1);
                            if remaining_deps[dep_pos] == 0
                                && first_failure.is_none()
                                && !dag_cancel.load(Ordering::Relaxed)
                            {
                                ready_queue.push_back(dep_pos);
                            }
                        }
                    }
                    DagWorkerOutcome::Skipped => {
                        for &dep_pos in &dependents[report.pos] {
                            remaining_deps[dep_pos] = remaining_deps[dep_pos].saturating_sub(1);
                            if remaining_deps[dep_pos] == 0
                                && first_failure.is_none()
                                && !dag_cancel.load(Ordering::Relaxed)
                            {
                                ready_queue.push_back(dep_pos);
                            }
                        }
                    }
                    DagWorkerOutcome::Failed {
                        attempts,
                        error_message,
                        output,
                        continue_on_error,
                    } => {
                        if continue_on_error {
                            outputs.insert(
                                node_name,
                                output.unwrap_or_else(|| json!({ "skippedError": error_message })),
                            );
                            for &dep_pos in &dependents[report.pos] {
                                remaining_deps[dep_pos] =
                                    remaining_deps[dep_pos].saturating_sub(1);
                                if remaining_deps[dep_pos] == 0
                                    && first_failure.is_none()
                                    && !dag_cancel.load(Ordering::Relaxed)
                                {
                                    ready_queue.push_back(dep_pos);
                                }
                            }
                        } else {
                            if first_failure.is_none() {
                                first_failure = Some((node_name, attempts, error_message));
                            }
                            dag_cancel.store(true, Ordering::Relaxed);
                        }
                    }
                    DagWorkerOutcome::Cancelled | DagWorkerOutcome::TimedOut => {
                        dag_cancel.store(true, Ordering::Relaxed);
                    }
                }
            }
            Err(std::sync::mpsc::RecvTimeoutError::Timeout) => {
                if shared.cancel_flag.load(Ordering::Relaxed) || Instant::now() >= shared.deadline {
                    dag_cancel.store(true, Ordering::Relaxed);
                }
            }
            Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => {
                break;
            }
        }
    }

    for handle in handles {
        let _ = handle.join();
    }

    if shared.cancel_flag.load(Ordering::Relaxed) {
        return Err(JsError::from_opaque(JsValue::from(js_string!(
            CANCEL_SENTINEL
        ))));
    }
    if Instant::now() >= shared.deadline {
        return Err(JsError::from_opaque(JsValue::from(js_string!(
            TIMEOUT_SENTINEL
        ))));
    }

    if let Some((failed_step, failed_attempts, error_message)) = first_failure {
        Ok(json!({
            "failed": true,
            "failedStep": failed_step,
            "failedAttempts": failed_attempts,
            "errorMessage": error_message,
            "outputs": Value::Object(outputs),
        }))
    } else {
        Ok(json!({
            "failed": false,
            "outputs": Value::Object(outputs),
        }))
    }
}

fn run_dag_worker_step(
    spec: &Arc<WorkflowRunSpec>,
    shared: &Arc<RunShared>,
    dag_cancel: &Arc<AtomicBool>,
    step_index: i32,
    step_name: &str,
    continue_on_error: bool,
    step_outputs: Value,
) -> DagWorkerOutcome {
    let worker_fetches = Arc::new(PendingFetchRegistry::new(
        shared.tokio_handle.clone(),
        shared.http_client.clone(),
        Arc::clone(&shared.cancel_flag),
        Arc::clone(dag_cancel),
        shared.deadline,
    ));
    let worker_env = ContextEnv {
        shared: Arc::clone(shared),
        step_scope: Arc::new(AtomicI32::new(step_index)),
        effective_cancel: Arc::clone(dag_cancel),
        pending_fetches: worker_fetches,
    };
    let result_slot = Arc::new(Mutex::new(None));
    let mut worker_ctx = build_boa_context(spec);

    if let Err(err) = install_runtime_globals(
        &mut worker_ctx,
        spec,
        &worker_env,
        RuntimeMode::DagWorker {
            target_step_index: step_index,
            step_outputs,
            result_slot: Arc::clone(&result_slot),
        },
    ) {
        return classify_worker_error(err, shared, dag_cancel, continue_on_error);
    }

    if !spec.prelude.trim().is_empty()
        && let Err(err) = worker_ctx.eval(Source::from_bytes(spec.prelude.as_bytes()))
    {
        return classify_worker_error(err, shared, dag_cancel, continue_on_error);
    }

    let eval_res = worker_ctx.eval(Source::from_bytes(spec.script.as_bytes()));
    let captured = result_slot
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .take();

    match eval_res {
        Ok(js_val) => {
            let outcome_val = captured.or_else(|| js_value_to_json(&js_val, &mut worker_ctx));
            parse_worker_outcome_json(outcome_val, step_name, continue_on_error)
        }
        Err(err) => classify_worker_error(err, shared, dag_cancel, continue_on_error),
    }
}

fn classify_worker_error(
    err: JsError,
    shared: &RunShared,
    dag_cancel: &AtomicBool,
    continue_on_error: bool,
) -> DagWorkerOutcome {
    let raw = err.to_string();
    if shared.cancel_flag.load(Ordering::Relaxed)
        || dag_cancel.load(Ordering::Relaxed)
        || raw.contains(CANCEL_SENTINEL)
    {
        return DagWorkerOutcome::Cancelled;
    }
    if Instant::now() >= shared.deadline || raw.contains(TIMEOUT_SENTINEL) {
        return DagWorkerOutcome::TimedOut;
    }
    DagWorkerOutcome::Failed {
        attempts: 1,
        error_message: raw,
        output: None,
        continue_on_error,
    }
}

fn parse_worker_outcome_json(
    raw: Option<Value>,
    step_name: &str,
    default_continue: bool,
) -> DagWorkerOutcome {
    let Some(Value::Object(obj)) = raw else {
        return DagWorkerOutcome::Failed {
            attempts: 1,
            error_message: format!("DAG worker for step [{step_name}] returned empty result"),
            output: None,
            continue_on_error: default_continue,
        };
    };
    let status = obj
        .get("status")
        .and_then(Value::as_str)
        .unwrap_or("FAILED");
    match status {
        "SUCCEEDED" => DagWorkerOutcome::Succeeded {
            output: obj.get("output").cloned().unwrap_or(Value::Null),
        },
        "SKIPPED" => DagWorkerOutcome::Skipped,
        _ => DagWorkerOutcome::Failed {
            attempts: obj
                .get("attempts")
                .and_then(Value::as_i64)
                .map(|v| v as i32)
                .unwrap_or(1),
            error_message: obj
                .get("errorMessage")
                .and_then(Value::as_str)
                .map(ToString::to_string)
                .unwrap_or_else(|| format!("Step [{step_name}] failed")),
            output: obj.get("output").cloned(),
            continue_on_error: obj
                .get("continueOnError")
                .and_then(Value::as_bool)
                .unwrap_or(default_continue),
        },
    }
}

fn install_console(context: &mut Context, env: &ContextEnv) -> JsResult<()> {
    let make_log_fn = |level: &'static str, env: ContextEnv| -> NativeFunction {
        // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
        unsafe {
            NativeFunction::from_closure(move |_this, args, ctx| {
                let mut parts = Vec::with_capacity(args.len());
                for arg in args {
                    parts.push(format_js_arg(arg, ctx));
                }
                env.push_log(level, parts.join(" "));
                Ok(JsValue::undefined())
            })
        }
    };

    let console_obj = ObjectInitializer::new(context)
        .function(make_log_fn("DEBUG", env.clone()), js_string!("debug"), 0)
        .function(make_log_fn("INFO", env.clone()), js_string!("log"), 0)
        .function(make_log_fn("INFO", env.clone()), js_string!("info"), 0)
        .function(make_log_fn("WARN", env.clone()), js_string!("warn"), 0)
        .function(make_log_fn("ERROR", env.clone()), js_string!("error"), 0)
        .build();

    context.register_global_property(js_string!("console"), console_obj, Attribute::READONLY)?;
    Ok(())
}

fn install_step_hooks(context: &mut Context, env: &ContextEnv) -> JsResult<()> {
    let env_begin = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let step_begin = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let index = args
                .get_or_undefined(0)
                .to_i32(ctx)
                .unwrap_or(0);
            let name = args
                .get_or_undefined(1)
                .to_string(ctx)
                .map(|s| s.to_std_string_escaped())
                .unwrap_or_else(|_| format!("step-{index}"));
            let attempt = args
                .get_or_undefined(2)
                .to_i32(ctx)
                .unwrap_or(1)
                .max(1);

            env_begin.set_current_step(index);

            let frame = WsClientFrame::WorkflowStep {
                run_id: &env_begin.shared.run_id,
                step_phase: "begin",
                step_index: index,
                step_name: &name,
                step_status: None,
                attempts: attempt,
                output: None,
                error_message: None,
            };
            if let Ok(payload) = serde_json::to_vec(&frame) {
                env_begin.shared.send_notify(payload);
            }
            Ok(JsValue::undefined())
        })
    };

    let env_end = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let step_end = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let index = args
                .get_or_undefined(0)
                .to_i32(ctx)
                .unwrap_or(0);
            let name = args
                .get_or_undefined(1)
                .to_string(ctx)
                .map(|s| s.to_std_string_escaped())
                .unwrap_or_else(|_| format!("step-{index}"));
            let status = args
                .get_or_undefined(2)
                .to_string(ctx)
                .map(|s| s.to_std_string_escaped())
                .unwrap_or_else(|_| "SUCCEEDED".to_string());
            let attempts = args
                .get_or_undefined(3)
                .to_i32(ctx)
                .unwrap_or(1)
                .max(0);
            let output = js_value_to_json(args.get_or_undefined(4), ctx);
            let error_arg = args.get_or_undefined(5);
            let error_message = if error_arg.is_null_or_undefined() {
                None
            } else {
                error_arg
                    .to_string(ctx)
                    .ok()
                    .map(|s| s.to_std_string_escaped())
            };

            env_end.clear_current_step();

            let frame = WsClientFrame::WorkflowStep {
                run_id: &env_end.shared.run_id,
                step_phase: "end",
                step_index: index,
                step_name: &name,
                step_status: Some(&status),
                attempts,
                output: output.as_ref(),
                error_message: error_message.as_deref(),
            };
            if let Ok(payload) = serde_json::to_vec(&frame) {
                env_end.shared.send_notify(payload);
            }
            Ok(JsValue::undefined())
        })
    };

    context.register_global_builtin_callable(js_string!("__flowloomStepBegin"), 3, step_begin)?;
    context.register_global_builtin_callable(js_string!("__flowloomStepEnd"), 6, step_end)?;
    Ok(())
}

fn install_sleep_hook(context: &mut Context, env: &ContextEnv) -> JsResult<()> {
    let env_sleep = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let sleep_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            env_sleep.check_active()?;
            let ms = args
                .get_or_undefined(0)
                .to_number(ctx)?
                .max(0.0)
                .min(MAX_SINGLE_SLEEP_MS as f64) as u64;
            if ms == 0 {
                return Ok(JsValue::undefined());
            }

            let target = (Instant::now() + Duration::from_millis(ms)).min(env_sleep.shared.deadline);
            while Instant::now() < target {
                env_sleep.check_active()?;
                let remaining = target.saturating_duration_since(Instant::now());
                std::thread::sleep(remaining.min(Duration::from_millis(25)));
            }
            env_sleep.check_active()?;
            Ok(JsValue::undefined())
        })
    };

    context.register_global_builtin_callable(js_string!("__flowloomSleep"), 1, sleep_fn)?;
    Ok(())
}

fn resolve_top_level_value(context: &mut Context, val: JsValue) -> JsResult<JsValue> {
    let Some(obj) = val.as_object() else {
        return Ok(val);
    };
    let then_prop = obj.get(js_string!("then"), context)?;
    if !then_prop.is_callable() {
        return Ok(val);
    }

    let settle_prop = context
        .global_object()
        .get(js_string!("__flowloomSettlePromise"), context)?;
    if let Some(settle_fn) = settle_prop.as_callable() {
        return settle_fn.call(&JsValue::undefined(), &[val], context);
    }

    if let Ok(promise) = JsPromise::from_object(obj) {
        return promise.await_blocking(context);
    }
    Ok(val)
}

fn install_run_jobs_hook(context: &mut Context) -> JsResult<()> {
    let run_jobs_fn = NativeFunction::from_fn_ptr(|_this, _args, ctx| {
        ctx.run_jobs()?;
        Ok(JsValue::undefined())
    });
    context.register_global_builtin_callable(js_string!("__flowloomRunJobs"), 0, run_jobs_fn)?;
    Ok(())
}

fn install_fetch_hooks(context: &mut Context, env: &ContextEnv) -> JsResult<()> {
    let env_start = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let fetch_start_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            env_start.check_active()?;
            let req_val = args.get_or_undefined(0);
            let spec = parse_fetch_request_spec(req_val, ctx)?;
            match env_start.pending_fetches.start_fetch(spec) {
                Ok(id) => Ok(JsValue::from(id as f64)),
                Err(msg) => Err(JsNativeError::error().with_message(msg).into()),
            }
        })
    };

    let env_poll = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let fetch_poll_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            env_poll.check_active()?;
            let wait_arg = args.get_or_undefined(0);
            let max_wait = if wait_arg.is_null_or_undefined() {
                None
            } else {
                let ms = wait_arg.to_number(ctx)?;
                if ms.is_finite() && ms >= 0.0 {
                    Some(Duration::from_millis((ms.floor() as u64).min(30_000)))
                } else {
                    Some(Duration::ZERO)
                }
            };

            let batch = match env_poll.pending_fetches.poll_ready(max_wait) {
                Ok(items) => items,
                Err(PollTermination::Cancelled) => {
                    return Err(JsError::from_opaque(JsValue::from(js_string!(
                        CANCEL_SENTINEL
                    ))));
                }
                Err(PollTermination::RunTimedOut) => {
                    return Err(JsError::from_opaque(JsValue::from(js_string!(
                        TIMEOUT_SENTINEL
                    ))));
                }
            };

            let arr = JsArray::new(ctx)?;
            for (id, outcome) in batch {
                let entry = match outcome {
                    Ok(resp) => {
                        let headers_arr = JsArray::new(ctx)?;
                        for (k, v) in resp.headers {
                            let pair = JsArray::new(ctx)?;
                            pair.push(JsValue::from(JsString::from(k)), ctx)?;
                            pair.push(JsValue::from(JsString::from(v)), ctx)?;
                            headers_arr.push(pair, ctx)?;
                        }
                        let ab = JsArrayBuffer::new(resp.body.len(), ctx)?;
                        if !resp.body.is_empty() {
                            let mut dst = ab.data_mut().ok_or_else(|| {
                                JsNativeError::error()
                                    .with_message("Failed to write response ArrayBuffer")
                            })?;
                            dst.copy_from_slice(&resp.body);
                        }
                        ObjectInitializer::new(ctx)
                            .property(js_string!("id"), id as f64, Attribute::all())
                            .property(js_string!("ok"), true, Attribute::all())
                            .property(js_string!("status"), resp.status as i32, Attribute::all())
                            .property(
                                js_string!("statusText"),
                                JsString::from(resp.status_text),
                                Attribute::all(),
                            )
                            .property(js_string!("url"), JsString::from(resp.url), Attribute::all())
                            .property(js_string!("redirected"), resp.redirected, Attribute::all())
                            .property(js_string!("headers"), headers_arr, Attribute::all())
                            .property(js_string!("body"), ab, Attribute::all())
                            .build()
                    }
                    Err(FetchError::Cancelled) => {
                        return Err(JsError::from_opaque(JsValue::from(js_string!(
                            CANCEL_SENTINEL
                        ))));
                    }
                    Err(FetchError::RunTimedOut) => {
                        return Err(JsError::from_opaque(JsValue::from(js_string!(
                            TIMEOUT_SENTINEL
                        ))));
                    }
                    Err(FetchError::Aborted(msg)) => ObjectInitializer::new(ctx)
                        .property(js_string!("id"), id as f64, Attribute::all())
                        .property(js_string!("ok"), false, Attribute::all())
                        .property(
                            js_string!("errorName"),
                            js_string!("AbortError"),
                            Attribute::all(),
                        )
                        .property(js_string!("message"), JsString::from(msg), Attribute::all())
                        .build(),
                    Err(FetchError::RequestTimedOut(msg)) => ObjectInitializer::new(ctx)
                        .property(js_string!("id"), id as f64, Attribute::all())
                        .property(js_string!("ok"), false, Attribute::all())
                        .property(
                            js_string!("errorName"),
                            js_string!("TimeoutError"),
                            Attribute::all(),
                        )
                        .property(js_string!("message"), JsString::from(msg), Attribute::all())
                        .build(),
                    Err(FetchError::TypeError(msg)) => ObjectInitializer::new(ctx)
                        .property(js_string!("id"), id as f64, Attribute::all())
                        .property(js_string!("ok"), false, Attribute::all())
                        .property(
                            js_string!("errorName"),
                            js_string!("TypeError"),
                            Attribute::all(),
                        )
                        .property(js_string!("message"), JsString::from(msg), Attribute::all())
                        .build(),
                };
                arr.push(entry, ctx)?;
            }
            Ok(arr.into())
        })
    };

    let env_abort = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let fetch_abort_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let id_num = args.get_or_undefined(0).to_number(ctx)?;
            if id_num.is_finite() && id_num > 0.0 {
                env_abort.pending_fetches.abort_fetch(id_num as u64);
            }
            Ok(JsValue::undefined())
        })
    };

    let buffer_to_text_fn = NativeFunction::from_fn_ptr(|_this, args, ctx| {
        let val = args.get_or_undefined(0);
        let bytes = extract_binary_bytes(val, ctx)?.unwrap_or_default();
        let text = String::from_utf8_lossy(&bytes).into_owned();
        Ok(JsValue::from(JsString::from(text)))
    });

    let text_to_buffer_fn = NativeFunction::from_fn_ptr(|_this, args, ctx| {
        let val = args.get_or_undefined(0);
        let bytes = if val.is_null_or_undefined() {
            Vec::new()
        } else {
            val.to_string(ctx)?.to_std_string_escaped().into_bytes()
        };
        let ab = JsArrayBuffer::new(bytes.len(), ctx)?;
        if !bytes.is_empty() {
            let mut dst = ab.data_mut().ok_or_else(|| {
                JsNativeError::error().with_message("Failed to allocate ArrayBuffer")
            })?;
            dst.copy_from_slice(&bytes);
        }
        Ok(ab.into())
    });

    context.register_global_builtin_callable(
        js_string!("__flowloomFetchStart"),
        1,
        fetch_start_fn,
    )?;
    context.register_global_builtin_callable(
        js_string!("__flowloomFetchPoll"),
        1,
        fetch_poll_fn,
    )?;
    context.register_global_builtin_callable(
        js_string!("__flowloomFetchAbort"),
        1,
        fetch_abort_fn,
    )?;
    context.register_global_builtin_callable(
        js_string!("__flowloomBufferToText"),
        1,
        buffer_to_text_fn,
    )?;
    context.register_global_builtin_callable(
        js_string!("__flowloomTextToBuffer"),
        1,
        text_to_buffer_fn,
    )?;
    Ok(())
}

fn parse_fetch_request_spec(val: &JsValue, ctx: &mut Context) -> JsResult<FetchRequestSpec> {
    let obj = val.as_object().ok_or_else(|| {
        JsNativeError::typ().with_message("fetch internal request spec must be an object")
    })?;

    let url = obj
        .get(js_string!("url"), ctx)?
        .to_string(ctx)?
        .to_std_string_escaped();

    let method_val = obj.get(js_string!("method"), ctx)?;
    let method = if method_val.is_null_or_undefined() {
        "GET".to_string()
    } else {
        method_val.to_string(ctx)?.to_std_string_escaped()
    };

    let mut headers = Vec::new();
    let headers_val = obj.get(js_string!("headers"), ctx)?;
    if let Some(headers_obj) = headers_val.as_object() {
        let len = headers_obj
            .get(js_string!("length"), ctx)?
            .to_length(ctx)? as usize;
        for idx in 0..len {
            let pair_val = headers_obj.get(idx, ctx)?;
            if let Some(pair_obj) = pair_val.as_object() {
                let k = pair_obj
                    .get(0usize, ctx)?
                    .to_string(ctx)?
                    .to_std_string_escaped();
                let v = pair_obj
                    .get(1usize, ctx)?
                    .to_string(ctx)?
                    .to_std_string_escaped();
                headers.push((k, v));
            }
        }
    }

    let body_val = obj.get(js_string!("body"), ctx)?;
    let body = if body_val.is_null_or_undefined() {
        None
    } else if let Some(s) = body_val.as_string() {
        Some(s.to_std_string_escaped().into_bytes())
    } else if let Some(bytes) = extract_binary_bytes(&body_val, ctx)? {
        Some(bytes)
    } else {
        Some(body_val.to_string(ctx)?.to_std_string_escaped().into_bytes())
    };

    let redirect_val = obj.get(js_string!("redirect"), ctx)?;
    let redirect = if redirect_val.is_null_or_undefined() {
        FetchRedirectMode::Follow
    } else {
        match redirect_val.to_string(ctx)?.to_std_string_escaped().as_str() {
            "follow" => FetchRedirectMode::Follow,
            "manual" => FetchRedirectMode::Manual,
            "error" => FetchRedirectMode::Error,
            other => {
                return Err(JsNativeError::typ()
                    .with_message(format!("Unsupported fetch redirect mode: {other}"))
                    .into());
            }
        }
    };

    let timeout_val = obj.get(js_string!("timeoutMs"), ctx)?;
    let timeout_ms = if timeout_val.is_null_or_undefined() {
        None
    } else {
        let num = timeout_val.to_number(ctx)?;
        if !num.is_finite() || num <= 0.0 {
            return Err(JsNativeError::typ()
                .with_message("fetch timeoutMs must be a positive number")
                .into());
        }
        Some(num.floor() as u64)
    };

    let insecure = obj.get(js_string!("insecure"), ctx)?.to_boolean();

    Ok(FetchRequestSpec {
        url,
        method,
        headers,
        body,
        redirect,
        timeout_ms,
        insecure,
    })
}

fn extract_binary_bytes(val: &JsValue, ctx: &mut Context) -> JsResult<Option<Vec<u8>>> {
    let Some(obj) = val.as_object() else {
        return Ok(None);
    };
    if let Ok(ab) = JsArrayBuffer::from_object(obj.clone()) {
        return Ok(ab.data().map(|slice| slice.to_vec()));
    }
    if let Ok(ta) = JsTypedArray::from_object(obj) {
        let buf_val = ta.buffer(ctx)?;
        let byte_offset = ta.byte_offset(ctx)?;
        let byte_length = ta.byte_length(ctx)?;
        if let Some(buf_obj) = buf_val.as_object()
            && let Ok(ab) = JsArrayBuffer::from_object(buf_obj)
            && let Some(data) = ab.data()
        {
            let end = byte_offset.saturating_add(byte_length).min(data.len());
            let start = byte_offset.min(end);
            return Ok(Some(data[start..end].to_vec()));
        }
    }
    Ok(None)
}

fn install_core_orchestration_hooks(
    context: &mut Context,
    env: &ContextEnv,
) -> JsResult<()> {
    let env_emit = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let emit_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let mut json_args = Vec::with_capacity(args.len());
            for arg in args {
                json_args.push(js_value_to_json(arg, ctx).unwrap_or(Value::Null));
            }
            let result = env_emit.call_core_host("core", "emitEvent", json_args)?;
            JsValue::from_json(&result, ctx)
        })
    };

    let env_trigger = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let trigger_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let mut json_args = Vec::with_capacity(args.len());
            for arg in args {
                json_args.push(js_value_to_json(arg, ctx).unwrap_or(Value::Null));
            }
            let result = env_trigger.call_core_host("core", "triggerTask", json_args)?;
            JsValue::from_json(&result, ctx)
        })
    };

    context.register_global_builtin_callable(js_string!("emitEvent"), 2, emit_fn)?;
    context.register_global_builtin_callable(js_string!("triggerTask"), 2, trigger_fn)?;
    Ok(())
}

fn install_shell_api(context: &mut Context, env: &ContextEnv) -> JsResult<()> {
    let env_exec = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let exec_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            env_exec.check_active()?;
            let cmd_arg = args.get_or_undefined(0);
            if cmd_arg.is_null_or_undefined() {
                return Err(JsNativeError::typ()
                    .with_message("shell.exec(command, options?) requires a non-empty command string")
                    .into());
            }
            let command = cmd_arg.to_string(ctx)?.to_std_string_escaped();
            if command.trim().is_empty() {
                return Err(JsNativeError::typ()
                    .with_message("shell.exec(command, options?) requires a non-empty command string")
                    .into());
            }

            let (options, custom_shell) = parse_shell_options(args.get_or_undefined(1), ctx)?;
            run_shell_and_convert(
                &env_exec,
                ShellInvocation::Exec {
                    command,
                    shell: custom_shell,
                },
                options,
                ctx,
            )
        })
    };

    let env_run = env.clone();
    // SAFETY: 闭包仅捕获纯 Rust ContextEnv，不持有任何 Boa GC 对象。
    let run_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            env_run.check_active()?;
            let prog_arg = args.get_or_undefined(0);
            if prog_arg.is_null_or_undefined() {
                return Err(JsNativeError::typ()
                    .with_message("shell.run(program, args?, options?) requires a non-empty program")
                    .into());
            }
            let program = prog_arg.to_string(ctx)?.to_std_string_escaped();
            if program.trim().is_empty() {
                return Err(JsNativeError::typ()
                    .with_message("shell.run(program, args?, options?) requires a non-empty program")
                    .into());
            }

            let argv = parse_string_array(args.get_or_undefined(1), ctx)?;
            let (options, _) = parse_shell_options(args.get_or_undefined(2), ctx)?;
            run_shell_and_convert(
                &env_run,
                ShellInvocation::Run {
                    program,
                    args: argv,
                },
                options,
                ctx,
            )
        })
    };

    let shell_obj = ObjectInitializer::new(context)
        .function(exec_fn, js_string!("exec"), 2)
        .function(run_fn, js_string!("run"), 3)
        .build();

    context.register_global_property(js_string!("shell"), shell_obj, Attribute::READONLY)?;
    Ok(())
}

fn run_shell_and_convert(
    env: &ContextEnv,
    invocation: ShellInvocation,
    mut options: ShellOptions,
    ctx: &mut Context,
) -> JsResult<JsValue> {
    let mut merged_env = HashMap::with_capacity(
        env.shared.runtime_env.len() + env.shared.run_env.len() + options.env.len(),
    );
    for (k, v) in &env.shared.runtime_env {
        merged_env.insert(k.clone(), v.clone());
    }
    for (k, v) in &env.shared.run_env {
        merged_env.insert(k.clone(), v.clone());
    }
    for (k, v) in options.env {
        merged_env.insert(k, v);
    }
    options.env = merged_env;

    let cancel_flag = Arc::clone(&env.effective_cancel);
    let deadline = env.shared.deadline;
    let log_env = env.clone();
    let log_sink: ShellLogSink = Arc::new(move |stream, text| {
        log_env.emit_log_chunk(stream, text);
    });
    let res = env
        .shared
        .tokio_handle
        .block_on(execute_shell(invocation, options, cancel_flag, deadline, Some(log_sink)));

    match res {
        Ok(out) => {
            let val = json!({
                "ok": out.ok,
                "exitCode": out.exit_code,
                "stdout": out.stdout,
                "stderr": out.stderr,
                "durationMs": out.duration_ms,
            });
            JsValue::from_json(&val, ctx)
        }
        Err(ShellError::Cancelled) => Err(JsError::from_opaque(JsValue::from(js_string!(
            CANCEL_SENTINEL
        )))),
        Err(ShellError::TimedOut(msg)) => {
            if Instant::now() >= env.shared.deadline {
                Err(JsError::from_opaque(JsValue::from(js_string!(
                    TIMEOUT_SENTINEL
                ))))
            } else {
                Err(JsNativeError::error().with_message(msg).into())
            }
        }
        Err(ShellError::Failed(msg)) => Err(JsNativeError::error().with_message(msg).into()),
    }
}

fn parse_string_array(val: &JsValue, ctx: &mut Context) -> JsResult<Vec<String>> {
    if val.is_null_or_undefined() {
        return Ok(Vec::new());
    }
    let json = js_value_to_json(val, ctx).ok_or_else(|| {
        JsNativeError::typ().with_message("shell.run args must be an array of strings")
    })?;
    let arr = json.as_array().ok_or_else(|| {
        JsNativeError::typ().with_message("shell.run args must be an array of strings")
    })?;
    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        match item {
            Value::String(s) => out.push(s.clone()),
            Value::Number(n) => out.push(n.to_string()),
            Value::Bool(b) => out.push(b.to_string()),
            Value::Null => {}
            other => out.push(other.to_string()),
        }
    }
    Ok(out)
}

fn parse_shell_options(
    val: &JsValue,
    ctx: &mut Context,
) -> JsResult<(ShellOptions, Option<String>)> {
    if val.is_null_or_undefined() {
        return Ok((ShellOptions::default(), None));
    }
    let json = js_value_to_json(val, ctx).ok_or_else(|| {
        JsNativeError::typ().with_message("shell options must be a plain object")
    })?;
    let obj = json.as_object().ok_or_else(|| {
        JsNativeError::typ().with_message("shell options must be a plain object")
    })?;

    let cwd = obj
        .get("cwd")
        .and_then(Value::as_str)
        .map(ToString::to_string);
    let stdin = obj
        .get("stdin")
        .and_then(Value::as_str)
        .map(ToString::to_string);
    let shell = obj
        .get("shell")
        .and_then(Value::as_str)
        .map(ToString::to_string);
    let timeout_ms = obj.get("timeoutMs").and_then(Value::as_u64);
    let throw_on_error = obj
        .get("throwOnError")
        .and_then(Value::as_bool)
        .unwrap_or(false);

    let mut env = HashMap::new();
    if let Some(env_obj) = obj.get("env").and_then(Value::as_object) {
        for (k, v) in env_obj {
            if let Some(s) = v.as_str() {
                env.insert(k.clone(), s.to_string());
            } else if !v.is_null() {
                env.insert(k.clone(), v.to_string());
            }
        }
    }

    Ok((
        ShellOptions {
            cwd,
            env,
            stdin,
            timeout_ms,
            throw_on_error,
        },
        shell,
    ))
}

fn js_value_to_json(val: &JsValue, ctx: &mut Context) -> Option<Value> {
    if val.is_undefined() {
        return None;
    }
    match val.to_json(ctx) {
        Ok(Some(v)) => Some(v),
        Ok(None) => None,
        Err(_) => val
            .to_string(ctx)
            .ok()
            .map(|s| Value::String(s.to_std_string_escaped())),
    }
}

fn format_js_arg(val: &JsValue, ctx: &mut Context) -> String {
    if let Some(s) = val.as_string() {
        return s.to_std_string_escaped();
    }
    if val.is_undefined() {
        return "undefined".to_string();
    }
    if val.is_null() {
        return "null".to_string();
    }
    if val.is_object()
        && let Ok(Some(json_val)) = val.to_json(ctx)
        && let Ok(text) = serde_json::to_string(&json_val)
    {
        return text;
    }
    val.to_string(ctx)
        .map(|s| s.to_std_string_escaped())
        .unwrap_or_else(|_| "[object]".to_string())
}

fn classify_error(
    err: JsError,
    shared: &RunShared,
    started_at: Instant,
) -> WorkflowExecutionOutcome {
    let raw = err.to_string();
    if shared.cancel_flag.load(Ordering::Relaxed) || raw.contains(CANCEL_SENTINEL) {
        return WorkflowExecutionOutcome {
            status: "CANCELLED",
            output: None,
            logs: shared.snapshot_logs(),
            duration_ms: elapsed_ms(started_at),
            error_code: Some("EXECUTION_CANCELLED"),
            error_message: Some("Execution was cancelled".to_string()),
        };
    }
    if Instant::now() >= shared.deadline || raw.contains(TIMEOUT_SENTINEL) {
        return WorkflowExecutionOutcome {
            status: "TIMEOUT",
            output: None,
            logs: shared.snapshot_logs(),
            duration_ms: elapsed_ms(started_at),
            error_code: Some("SCRIPT_EXECUTION_TIMEOUT"),
            error_message: Some("Workflow script execution timed out on agent".to_string()),
        };
    }

    let lower = raw.to_ascii_lowercase();
    let error_code = if lower.contains("loop iteration limit") {
        "SCRIPT_INSTRUCTION_LIMIT"
    } else if lower.contains("recursion limit") || lower.contains("stack") {
        "SCRIPT_STACK_OVERFLOW"
    } else {
        "SCRIPT_RUNTIME_ERROR"
    };

    WorkflowExecutionOutcome {
        status: "FAILED",
        output: None,
        logs: shared.snapshot_logs(),
        duration_ms: elapsed_ms(started_at),
        error_code: Some(error_code),
        error_message: Some(raw),
    }
}

fn is_reserved_global(name: &str) -> bool {
    matches!(
        name,
        "execution"
            | "env"
            | "runtimeEnv"
            | "console"
            | "shell"
            | "trigger"
            | "step"
            | "defineWorkflow"
            | "emitEvent"
            | "triggerTask"
            | "fetch"
            | "Headers"
            | "Request"
            | "Response"
            | "AbortController"
            | "AbortSignal"
            | "URLSearchParams"
            | "__flowloomDslMode"
            | "__flowloomRunJobs"
            | "__flowloomFetchStart"
            | "__flowloomFetchPoll"
            | "__flowloomFetchAbort"
            | "__flowloomBufferToText"
            | "__flowloomTextToBuffer"
            | "__flowloomSettlePromise"
            | "__flowloomParams"
            | "__flowloomEnv"
            | "__flowloomRuntimeEnv"
            | "__flowloomStepBegin"
            | "__flowloomStepEnd"
            | "__flowloomSleep"
            | "__flowloomRunDag"
            | "__flowloomDagWorkerResult"
            | "__flowloomTargetStepIndex"
            | "__flowloomStepOutputs"
    )
}

fn elapsed_ms(started_at: Instant) -> u64 {
    started_at.elapsed().as_millis().min(u64::MAX as u128) as u64
}

fn format_utc_now() -> String {
    let dur = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    let total_secs = dur.as_secs();
    let millis = dur.subsec_millis();
    let days = (total_secs / 86_400) as i64;
    let secs_of_day = total_secs % 86_400;
    let hour = secs_of_day / 3_600;
    let min = (secs_of_day % 3_600) / 60;
    let sec = secs_of_day % 60;

    // Howard Hinnant's civil_from_days algorithm (UTC proleptic Gregorian calendar)
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{min:02}:{sec:02}.{millis:03}Z")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    fn load_real_prelude() -> String {
        let manifest_dir = Path::new(env!("CARGO_MANIFEST_DIR"));
        let prelude_path = manifest_dir
            .join("../../../core/src/main/resources/workflow/dsl-prelude.js");
        std::fs::read_to_string(&prelude_path)
            .unwrap_or_else(|e| panic!("Failed to read prelude at {}: {e}", prelude_path.display()))
    }

    async fn spawn_test_http_server<F, Fut>(handler: F) -> String
    where
        F: Fn(String) -> Fut + Send + Sync + 'static,
        Fut: std::future::Future<Output = Vec<u8>> + Send,
    {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let handler = Arc::new(handler);
        tokio::spawn(async move {
            loop {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let handler = Arc::clone(&handler);
                tokio::spawn(async move {
                    let mut buf = vec![0u8; 8192];
                    let n = socket.read(&mut buf).await.unwrap_or(0);
                    if n == 0 {
                        return;
                    }
                    let req = String::from_utf8_lossy(&buf[..n]).to_string();
                    let resp = handler(req).await;
                    let _ = socket.write_all(&resp).await;
                    let _ = socket.shutdown().await;
                });
            }
        });
        format!("http://{addr}")
    }

    fn base_spec(script: String, enabled_hosts: Vec<String>) -> WorkflowRunSpec {
        WorkflowRunSpec {
            run_id: "test-run-1".to_string(),
            script,
            prelude: load_real_prelude(),
            timeout_ms: 10_000,
            max_instructions: 500_000,
            execution: json!({
                "runId": "test-run-1",
                "taskId": "task-1",
                "runNumber": 1,
                "triggerSource": "MANUAL",
                "chainDepth": 0
            }),
            params: json!({}),
            bindings: json!({}),
            env: HashMap::new(),
            enabled_hosts,
        }
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn workflow_fetch_async_steps_and_promise_all() {
        let base_url = spawn_test_http_server(|req| async move {
            if req.starts_with("POST /submit ") {
                let body = req.split("\r\n\r\n").nth(1).unwrap_or("");
                let resp_json = json!({ "echo": body, "method": "POST" }).to_string();
                format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nX-Result: ok\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    resp_json.len(),
                    resp_json
                )
                .into_bytes()
            } else if req.starts_with("GET /item?") {
                let path_line = req.lines().next().unwrap_or("");
                let resp_json = json!({ "line": path_line }).to_string();
                format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    resp_json.len(),
                    resp_json
                )
                .into_bytes()
            } else {
                let txt = "hello-binary";
                format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    txt.len(),
                    txt
                )
                .into_bytes()
            }
        })
        .await;

        let script = format!(
            r#"
            defineWorkflow({{
              name: 'fetch-e2e',
              steps: [
                step('parallel-get', async function(ctx) {{
                  var q = new URLSearchParams({{ tag: 'alpha beta' }});
                  var hdrs = new Headers({{ 'X-Trace': '123' }});
                  var results = await Promise.all([
                    fetch('{base_url}/item?' + q.toString(), {{ headers: hdrs }}),
                    fetch('{base_url}/plain')
                  ]);
                  var itemJson = await results[0].json();
                  var cloned = results[1].clone();
                  var plainText = await results[1].text();
                  var byteArr = await cloned.bytes();
                  return {{
                    ok0: results[0].ok,
                    line: itemJson.line,
                    plainText: plainText,
                    byteLen: byteArr.length
                  }};
                }}),
                step('post-step', async function(ctx, prev) {{
                  var res = await fetch('{base_url}/submit', {{
                    method: 'POST',
                    headers: {{ 'Content-Type': 'application/json' }},
                    body: JSON.stringify({{ fromPrev: prev.plainText }})
                  }});
                  var body = await res.json();
                  return {{
                    prev: prev,
                    status: res.status,
                    headerVal: res.headers.get('X-RESULT'),
                    echo: body.echo
                  }};
                }})
              ]
            }});
            "#
        );

        let handle = Handle::current();
        let (tx, _rx) = mpsc::channel(32);
        let next_id = Arc::new(AtomicU64::new(1));
        let cancel = Arc::new(AtomicBool::new(false));
        let spec = base_spec(script, vec!["shell".to_string(), "fetch".to_string()]);

        let outcome = tokio::task::spawn_blocking(move || {
            run_workflow_blocking(spec, handle, tx, next_id, cancel)
        })
        .await
        .unwrap();

        assert_eq!(outcome.status, "SUCCEEDED", "err={:?}", outcome.error_message);
        let out = outcome.output.unwrap();
        assert_eq!(out["status"], 200);
        assert_eq!(out["headerVal"], "ok");
        assert_eq!(out["prev"]["ok0"], true);
        assert_eq!(out["prev"]["plainText"], "hello-binary");
        assert_eq!(out["prev"]["byteLen"], 12);
        assert!(out["prev"]["line"].as_str().unwrap().contains("tag=alpha+beta"));
        assert!(out["echo"].as_str().unwrap().contains("hello-binary"));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn workflow_fetch_dag_retry_and_top_level_promise() {
        let attempts = Arc::new(AtomicUsize::new(0));
        let attempts_srv = Arc::clone(&attempts);
        let base_url = spawn_test_http_server(move |req| {
            let attempts_srv = Arc::clone(&attempts_srv);
            async move {
                if req.starts_with("GET /flaky ") {
                    let count = attempts_srv.fetch_add(1, Ordering::SeqCst);
                    if count == 0 {
                        return b"HTTP/1.1 503 Service Unavailable\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy".to_vec();
                    }
                    return b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 15\r\nConnection: close\r\n\r\n{\"recovered\":1}".to_vec();
                }
                let payload = r#"{"dag":"ok"}"#;
                format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    payload.len(),
                    payload
                )
                .into_bytes()
            }
        })
        .await;

        let dag_script = format!(
            r#"
            defineWorkflow({{
              name: 'dag-fetch',
              steps: [
                step('branch-a', async function() {{
                  var r = await fetch('{base_url}/flaky');
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return await r.json();
                }}, {{ retry: {{ times: 1, delayMs: 10 }} }}),
                step('branch-b', async function() {{
                  var r = await fetch('{base_url}/other');
                  return await r.json();
                }}),
                step('join', function(ctx, prev) {{
                  return {{ a: prev['branch-a'], b: prev['branch-b'] }};
                }}, {{ dependsOn: ['branch-a', 'branch-b'] }})
              ]
            }});
            "#
        );

        let handle = Handle::current();
        let (tx, _rx) = mpsc::channel(32);
        let next_id = Arc::new(AtomicU64::new(1));
        let cancel = Arc::new(AtomicBool::new(false));
        let spec = base_spec(dag_script, vec!["fetch".to_string()]);
        let outcome = tokio::task::spawn_blocking(move || {
            run_workflow_blocking(spec, handle, tx, next_id, cancel)
        })
        .await
        .unwrap();
        assert_eq!(outcome.status, "SUCCEEDED", "err={:?}", outcome.error_message);
        let out = outcome.output.unwrap();
        assert_eq!(out["a"]["recovered"], 1);
        assert_eq!(out["b"]["dag"], "ok");

        // Top-level bare Promise without defineWorkflow + AbortController check
        let top_script = format!(
            r#"
            (async function() {{
              var ac = new AbortController();
              ac.abort();
              var abortedCaught = false;
              try {{
                await fetch('{base_url}/other', {{ signal: ac.signal }});
              }} catch (e) {{
                abortedCaught = e && e.name === 'AbortError';
              }}
              var r = await fetch('{base_url}/other');
              var j = await r.json();
              return {{ abortedCaught: abortedCaught, dag: j.dag }};
            }})();
            "#
        );
        let handle2 = Handle::current();
        let (tx2, _rx2) = mpsc::channel(32);
        let next_id2 = Arc::new(AtomicU64::new(1));
        let cancel2 = Arc::new(AtomicBool::new(false));
        let spec2 = base_spec(top_script, vec!["fetch".to_string()]);
        let outcome2 = tokio::task::spawn_blocking(move || {
            run_workflow_blocking(spec2, handle2, tx2, next_id2, cancel2)
        })
        .await
        .unwrap();
        assert_eq!(outcome2.status, "SUCCEEDED", "err={:?}", outcome2.error_message);
        let out2 = outcome2.output.unwrap();
        assert_eq!(out2["abortedCaught"], true);
        assert_eq!(out2["dag"], "ok");

        // Disabled when fetch is omitted from enabled_hosts
        let disabled_script = "typeof fetch;";
        let handle3 = Handle::current();
        let (tx3, _rx3) = mpsc::channel(32);
        let next_id3 = Arc::new(AtomicU64::new(1));
        let cancel3 = Arc::new(AtomicBool::new(false));
        let spec3 = base_spec(disabled_script.to_string(), vec!["shell".to_string()]);
        let outcome3 = tokio::task::spawn_blocking(move || {
            run_workflow_blocking(spec3, handle3, tx3, next_id3, cancel3)
        })
        .await
        .unwrap();
        assert_eq!(outcome3.status, "SUCCEEDED");
        assert_eq!(outcome3.output.unwrap(), "undefined");
    }
}
