use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use boa_engine::object::ObjectInitializer;
use boa_engine::property::Attribute;
use boa_engine::{
    Context, JsArgs, JsError, JsNativeError, JsResult, JsString, JsValue, NativeFunction, Source,
    js_string,
};
use serde_json::{Value, json};
use tokio::runtime::Handle;
use tokio::sync::{mpsc, oneshot};

use crate::api::ws::WsClientFrame;
use crate::server::WsOutboundMessage;
use crate::workflow::shell::{
    ShellError, ShellInvocation, ShellLogSink, ShellOptions, execute_shell,
};

const MAX_LOG_ENTRIES: usize = 200;
const MAX_LOG_LINE_CHARS: usize = 1024;
const MAX_STREAMED_LOG_BYTES: usize = 1024 * 1024;
const MAX_SINGLE_SLEEP_MS: u64 = 30_000;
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
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
    next_frame_id: Arc<AtomicU64>,
    cancel_flag: Arc<AtomicBool>,
    deadline: Instant,
    logs: Mutex<Vec<Value>>,
    current_step_index: AtomicI32,
    streamed_log_bytes: AtomicUsize,
}

impl RunShared {
    fn check_active(&self) -> JsResult<()> {
        if self.cancel_flag.load(Ordering::Relaxed) {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                CANCEL_SENTINEL
            ))));
        }
        if Instant::now() >= self.deadline {
            return Err(JsError::from_opaque(JsValue::from(js_string!(
                TIMEOUT_SENTINEL
            ))));
        }
        Ok(())
    }

    fn set_current_step(&self, step_index: i32) {
        self.current_step_index.store(step_index, Ordering::Relaxed);
    }

    fn clear_current_step(&self) {
        self.current_step_index.store(-1, Ordering::Relaxed);
    }

    fn emit_log_chunk(&self, stream: &str, text: &str) {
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
        let raw_idx = self.current_step_index.load(Ordering::Relaxed);
        let step_index = (raw_idx >= 0).then_some(raw_idx);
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

    fn push_log(&self, level: &str, message: String) {
        let clipped: String = message.chars().take(MAX_LOG_LINE_CHARS).collect();
        self.emit_log_chunk("console", &format!("[{level}] {clipped}\n"));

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

    fn call_core_host(&self, target: &str, method: &str, args: Vec<Value>) -> JsResult<Value> {
        self.check_active()?;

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
                if cancel_flag.load(Ordering::Relaxed) {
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

/// 在独立阻塞线程上使用内嵌纯 Rust Boa ES6 引擎执行工作流脚本。
pub(crate) fn run_workflow_blocking(
    spec: WorkflowRunSpec,
    tokio_handle: Handle,
    outbound_tx: mpsc::Sender<WsOutboundMessage>,
    next_frame_id: Arc<AtomicU64>,
    cancel_flag: Arc<AtomicBool>,
) -> WorkflowExecutionOutcome {
    let started_at = Instant::now();
    let deadline = started_at + Duration::from_millis(spec.timeout_ms.max(100));

    let shared = Arc::new(RunShared {
        run_id: spec.run_id.clone(),
        tokio_handle,
        outbound_tx,
        next_frame_id,
        cancel_flag: Arc::clone(&cancel_flag),
        deadline,
        logs: Mutex::new(Vec::new()),
        current_step_index: AtomicI32::new(-1),
        streamed_log_bytes: AtomicUsize::new(0),
    });

    let mut context = Context::default();
    context
        .runtime_limits_mut()
        .set_loop_iteration_limit(spec.max_instructions.max(1_000));
    context.runtime_limits_mut().set_recursion_limit(64);

    if let Err(err) = install_runtime_globals(&mut context, &spec, &shared) {
        return classify_error(err, &shared, started_at);
    }

    if !spec.prelude.trim().is_empty()
        && let Err(err) = context.eval(Source::from_bytes(spec.prelude.as_bytes()))
    {
        return classify_error(err, &shared, started_at);
    }

    match context.eval(Source::from_bytes(spec.script.as_bytes())) {
        Ok(js_val) => {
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
            let output = js_value_to_json(&js_val, &mut context);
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

fn install_runtime_globals(
    context: &mut Context,
    spec: &WorkflowRunSpec,
    shared: &Arc<RunShared>,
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
    context.register_global_property(
        js_string!("__flowloomDslMode"),
        JsValue::from(js_string!("execute")),
        Attribute::all(),
    )?;
    let params_val = JsValue::from_json(&spec.params, context)?;
    context.register_global_property(js_string!("__flowloomParams"), params_val, Attribute::all())?;

    // 3. 注入 console
    install_console(context, shared)?;

    // 4. 注入步骤上报、可取消 sleep、以及 Core 编排级联 RPC（emitEvent / triggerTask）
    install_step_hooks(context, shared)?;
    install_sleep_hook(context, shared)?;
    install_core_orchestration_hooks(context, shared)?;

    // 5. 注入 Agent 本地 Shell 能力（默认启用，除非明确禁用）
    let shell_enabled = spec.enabled_hosts.is_empty()
        || spec.enabled_hosts.iter().any(|h| h == "shell");
    if shell_enabled {
        install_shell_api(context, shared)?;
    }

    Ok(())
}

fn install_console(context: &mut Context, shared: &Arc<RunShared>) -> JsResult<()> {
    let make_log_fn = |level: &'static str, shared: Arc<RunShared>| -> NativeFunction {
        // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
        unsafe {
            NativeFunction::from_closure(move |_this, args, ctx| {
                let mut parts = Vec::with_capacity(args.len());
                for arg in args {
                    parts.push(format_js_arg(arg, ctx));
                }
                shared.push_log(level, parts.join(" "));
                Ok(JsValue::undefined())
            })
        }
    };

    let console_obj = ObjectInitializer::new(context)
        .function(make_log_fn("DEBUG", Arc::clone(shared)), js_string!("debug"), 0)
        .function(make_log_fn("INFO", Arc::clone(shared)), js_string!("log"), 0)
        .function(make_log_fn("INFO", Arc::clone(shared)), js_string!("info"), 0)
        .function(make_log_fn("WARN", Arc::clone(shared)), js_string!("warn"), 0)
        .function(make_log_fn("ERROR", Arc::clone(shared)), js_string!("error"), 0)
        .build();

    context.register_global_property(js_string!("console"), console_obj, Attribute::READONLY)?;
    Ok(())
}

fn install_step_hooks(context: &mut Context, shared: &Arc<RunShared>) -> JsResult<()> {
    let shared_begin = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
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

            shared_begin.set_current_step(index);

            let frame = WsClientFrame::WorkflowStep {
                run_id: &shared_begin.run_id,
                step_phase: "begin",
                step_index: index,
                step_name: &name,
                step_status: None,
                attempts: attempt,
                output: None,
                error_message: None,
            };
            if let Ok(payload) = serde_json::to_vec(&frame) {
                shared_begin.send_notify(payload);
            }
            Ok(JsValue::undefined())
        })
    };

    let shared_end = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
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

            shared_end.clear_current_step();

            let frame = WsClientFrame::WorkflowStep {
                run_id: &shared_end.run_id,
                step_phase: "end",
                step_index: index,
                step_name: &name,
                step_status: Some(&status),
                attempts,
                output: output.as_ref(),
                error_message: error_message.as_deref(),
            };
            if let Ok(payload) = serde_json::to_vec(&frame) {
                shared_end.send_notify(payload);
            }
            Ok(JsValue::undefined())
        })
    };

    context.register_global_builtin_callable(js_string!("__flowloomStepBegin"), 3, step_begin)?;
    context.register_global_builtin_callable(js_string!("__flowloomStepEnd"), 6, step_end)?;
    Ok(())
}

fn install_sleep_hook(context: &mut Context, shared: &Arc<RunShared>) -> JsResult<()> {
    let shared_sleep = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
    let sleep_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            shared_sleep.check_active()?;
            let ms = args
                .get_or_undefined(0)
                .to_number(ctx)?
                .max(0.0)
                .min(MAX_SINGLE_SLEEP_MS as f64) as u64;
            if ms == 0 {
                return Ok(JsValue::undefined());
            }

            let target = (Instant::now() + Duration::from_millis(ms)).min(shared_sleep.deadline);
            while Instant::now() < target {
                shared_sleep.check_active()?;
                let remaining = target.saturating_duration_since(Instant::now());
                std::thread::sleep(remaining.min(Duration::from_millis(25)));
            }
            shared_sleep.check_active()?;
            Ok(JsValue::undefined())
        })
    };

    context.register_global_builtin_callable(js_string!("__flowloomSleep"), 1, sleep_fn)?;
    Ok(())
}

fn install_core_orchestration_hooks(
    context: &mut Context,
    shared: &Arc<RunShared>,
) -> JsResult<()> {
    let shared_emit = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
    let emit_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let mut json_args = Vec::with_capacity(args.len());
            for arg in args {
                json_args.push(js_value_to_json(arg, ctx).unwrap_or(Value::Null));
            }
            let result = shared_emit.call_core_host("core", "emitEvent", json_args)?;
            JsValue::from_json(&result, ctx)
        })
    };

    let shared_trigger = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
    let trigger_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            let mut json_args = Vec::with_capacity(args.len());
            for arg in args {
                json_args.push(js_value_to_json(arg, ctx).unwrap_or(Value::Null));
            }
            let result = shared_trigger.call_core_host("core", "triggerTask", json_args)?;
            JsValue::from_json(&result, ctx)
        })
    };

    context.register_global_builtin_callable(js_string!("emitEvent"), 2, emit_fn)?;
    context.register_global_builtin_callable(js_string!("triggerTask"), 2, trigger_fn)?;
    Ok(())
}

fn install_shell_api(context: &mut Context, shared: &Arc<RunShared>) -> JsResult<()> {
    let shared_exec = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
    let exec_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            shared_exec.check_active()?;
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
                &shared_exec,
                ShellInvocation::Exec {
                    command,
                    shell: custom_shell,
                },
                options,
                ctx,
            )
        })
    };

    let shared_run = Arc::clone(shared);
    // SAFETY: 闭包仅捕获纯 Rust Arc<RunShared>，不持有任何 Boa GC 对象。
    let run_fn = unsafe {
        NativeFunction::from_closure(move |_this, args, ctx| {
            shared_run.check_active()?;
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
                &shared_run,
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
    shared: &Arc<RunShared>,
    invocation: ShellInvocation,
    options: ShellOptions,
    ctx: &mut Context,
) -> JsResult<JsValue> {
    let cancel_flag = Arc::clone(&shared.cancel_flag);
    let deadline = shared.deadline;
    let log_shared = Arc::clone(shared);
    let log_sink: ShellLogSink = Arc::new(move |stream, text| {
        log_shared.emit_log_chunk(stream, text);
    });
    let res = shared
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
            if Instant::now() >= shared.deadline {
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
            | "console"
            | "shell"
            | "trigger"
            | "step"
            | "defineWorkflow"
            | "emitEvent"
            | "triggerTask"
            | "__flowloomDslMode"
            | "__flowloomParams"
            | "__flowloomStepBegin"
            | "__flowloomStepEnd"
            | "__flowloomSleep"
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
