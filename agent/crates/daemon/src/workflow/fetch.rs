use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use reqwest::Method;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use reqwest::redirect::Policy;
use tokio::runtime::Handle;
use tokio::sync::{Notify, mpsc};
use tokio::task::JoinHandle;
use url::Url;

const DEFAULT_FETCH_TIMEOUT_MS: u64 = 30_000;
const MAX_FETCH_BODY_BYTES: usize = 10 * 1024 * 1024;
const MAX_IN_FLIGHT_FETCHES: usize = 64;
const CANCEL_POLL_INTERVAL: Duration = Duration::from_millis(25);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) enum FetchRedirectMode {
    #[default]
    Follow,
    Manual,
    Error,
}

#[derive(Debug, Clone)]
pub(crate) struct FetchRequestSpec {
    pub(crate) url: String,
    pub(crate) method: String,
    pub(crate) headers: Vec<(String, String)>,
    pub(crate) body: Option<Vec<u8>>,
    pub(crate) redirect: FetchRedirectMode,
    pub(crate) timeout_ms: Option<u64>,
    pub(crate) insecure: bool,
}

#[derive(Debug)]
pub(crate) struct FetchResponseData {
    pub(crate) status: u16,
    pub(crate) status_text: String,
    pub(crate) url: String,
    pub(crate) redirected: bool,
    pub(crate) headers: Vec<(String, String)>,
    pub(crate) body: Vec<u8>,
}

#[derive(Debug)]
pub(crate) enum FetchError {
    Cancelled,
    RunTimedOut,
    Aborted(String),
    RequestTimedOut(String),
    TypeError(String),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum PollTermination {
    Cancelled,
    RunTimedOut,
}

type FetchOutcome = (u64, Result<FetchResponseData, FetchError>);

struct ActiveFetchHandle {
    abort_flag: Arc<AtomicBool>,
    abort_notify: Arc<Notify>,
    join_handle: JoinHandle<()>,
}

/// 纯 Rust 异步 `fetch` 任务注册表，绑定到单个 Boa `Context`（主运行或单个 DAG Worker），
/// 不持有任何 Boa GC 对象，通过 `mpsc` 通道与 Tokio 运行时协同驱动并发 HTTP 请求。
pub(crate) struct PendingFetchRegistry {
    tokio_handle: Handle,
    http_client: reqwest::Client,
    run_cancel_flag: Arc<AtomicBool>,
    effective_cancel_flag: Arc<AtomicBool>,
    run_deadline: Instant,
    next_id: AtomicU64,
    tx: mpsc::UnboundedSender<FetchOutcome>,
    rx: tokio::sync::Mutex<mpsc::UnboundedReceiver<FetchOutcome>>,
    active_handles: Mutex<HashMap<u64, ActiveFetchHandle>>,
}

impl Drop for PendingFetchRegistry {
    fn drop(&mut self) {
        let mut guard = self
            .active_handles
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        for (_, handle) in guard.drain() {
            handle.abort_flag.store(true, Ordering::Relaxed);
            handle.abort_notify.notify_waiters();
            handle.join_handle.abort();
        }
    }
}

impl PendingFetchRegistry {
    pub(crate) fn new(
        tokio_handle: Handle,
        http_client: reqwest::Client,
        run_cancel_flag: Arc<AtomicBool>,
        effective_cancel_flag: Arc<AtomicBool>,
        run_deadline: Instant,
    ) -> Self {
        let (tx, rx) = mpsc::unbounded_channel();
        Self {
            tokio_handle,
            http_client,
            run_cancel_flag,
            effective_cancel_flag,
            run_deadline,
            next_id: AtomicU64::new(0),
            tx,
            rx: tokio::sync::Mutex::new(rx),
            active_handles: Mutex::new(HashMap::new()),
        }
    }

    fn is_cancelled(&self) -> bool {
        self.run_cancel_flag.load(Ordering::Relaxed)
            || self.effective_cancel_flag.load(Ordering::Relaxed)
    }

    pub(crate) fn start_fetch(&self, spec: FetchRequestSpec) -> Result<u64, String> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed) + 1;
        let abort_flag = Arc::new(AtomicBool::new(false));
        let abort_notify = Arc::new(Notify::new());

        let mut guard = self
            .active_handles
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if guard.len() >= MAX_IN_FLIGHT_FETCHES {
            return Err(format!(
                "Too many concurrent fetch requests (limit {MAX_IN_FLIGHT_FETCHES})"
            ));
        }

        let tx = self.tx.clone();
        let client = self.http_client.clone();
        let run_cancel_flag = Arc::clone(&self.run_cancel_flag);
        let effective_cancel_flag = Arc::clone(&self.effective_cancel_flag);
        let req_abort_flag = Arc::clone(&abort_flag);
        let req_abort_notify = Arc::clone(&abort_notify);
        let run_deadline = self.run_deadline;

        let join_handle = self.tokio_handle.spawn(async move {
            let result = execute_fetch(
                spec,
                client,
                run_cancel_flag,
                effective_cancel_flag,
                req_abort_flag,
                req_abort_notify,
                run_deadline,
            )
            .await;
            let _ = tx.send((id, result));
        });

        guard.insert(
            id,
            ActiveFetchHandle {
                abort_flag,
                abort_notify,
                join_handle,
            },
        );
        Ok(id)
    }

    pub(crate) fn abort_fetch(&self, id: u64) {
        let handle = {
            let guard = self
                .active_handles
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            guard
                .get(&id)
                .map(|h| (Arc::clone(&h.abort_flag), Arc::clone(&h.abort_notify)))
        };
        if let Some((flag, notify)) = handle {
            flag.store(true, Ordering::Relaxed);
            notify.notify_waiters();
        }
    }

    pub(crate) fn has_pending(&self) -> bool {
        !self
            .active_handles
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_empty()
    }

    pub(crate) fn poll_ready(
        &self,
        max_wait: Option<Duration>,
    ) -> Result<Vec<FetchOutcome>, PollTermination> {
        let mut ready = Vec::new();
        {
            let mut rx = self.rx.blocking_lock();
            while let Ok(item) = rx.try_recv() {
                self.remove_handle(item.0);
                ready.push(item);
            }
        }
        if !ready.is_empty() {
            return Ok(ready);
        }

        if self.is_cancelled() {
            return Err(PollTermination::Cancelled);
        }
        let now = Instant::now();
        if now >= self.run_deadline {
            return Err(PollTermination::RunTimedOut);
        }

        if !self.has_pending() || matches!(max_wait, Some(d) if d.is_zero()) {
            return Ok(ready);
        }

        let wait_deadline = match max_wait {
            Some(d) => (now + d).min(self.run_deadline),
            None => self.run_deadline,
        };

        let run_cancel_flag = Arc::clone(&self.run_cancel_flag);
        let effective_cancel_flag = Arc::clone(&self.effective_cancel_flag);
        let run_deadline = self.run_deadline;

        let wait_res = self.tokio_handle.block_on(async {
            let mut rx = self.rx.lock().await;
            let mut collected = Vec::new();

            while let Ok(item) = rx.try_recv() {
                collected.push(item);
            }
            if !collected.is_empty() {
                return Ok(collected);
            }

            loop {
                if run_cancel_flag.load(Ordering::Relaxed)
                    || effective_cancel_flag.load(Ordering::Relaxed)
                {
                    return Err(PollTermination::Cancelled);
                }
                let curr = Instant::now();
                if curr >= run_deadline {
                    return Err(PollTermination::RunTimedOut);
                }
                if curr >= wait_deadline {
                    return Ok(collected);
                }

                let slice = CANCEL_POLL_INTERVAL.min(wait_deadline.saturating_duration_since(curr));
                tokio::select! {
                    maybe_item = rx.recv() => {
                        if let Some(item) = maybe_item {
                            collected.push(item);
                            while let Ok(extra) = rx.try_recv() {
                                collected.push(extra);
                            }
                        }
                        return Ok(collected);
                    }
                    _ = tokio::time::sleep(slice) => {}
                }
            }
        })?;

        for item in &wait_res {
            self.remove_handle(item.0);
        }
        Ok(wait_res)
    }

    fn remove_handle(&self, id: u64) {
        let mut guard = self
            .active_handles
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        guard.remove(&id);
    }
}

pub(crate) fn build_default_fetch_client() -> reqwest::Client {
    reqwest::Client::builder()
        .redirect(Policy::limited(10))
        .build()
        .unwrap_or_else(|_| reqwest::Client::new())
}

async fn execute_fetch(
    spec: FetchRequestSpec,
    default_client: reqwest::Client,
    run_cancel_flag: Arc<AtomicBool>,
    effective_cancel_flag: Arc<AtomicBool>,
    abort_flag: Arc<AtomicBool>,
    abort_notify: Arc<Notify>,
    run_deadline: Instant,
) -> Result<FetchResponseData, FetchError> {
    if run_cancel_flag.load(Ordering::Relaxed) || effective_cancel_flag.load(Ordering::Relaxed) {
        return Err(FetchError::Cancelled);
    }
    if abort_flag.load(Ordering::Relaxed) {
        return Err(FetchError::Aborted("The operation was aborted".to_string()));
    }

    let now = Instant::now();
    if now >= run_deadline {
        return Err(FetchError::RunTimedOut);
    }

    let parsed_url = Url::parse(spec.url.trim())
        .map_err(|err| FetchError::TypeError(format!("Invalid fetch URL '{}': {err}", spec.url)))?;
    match parsed_url.scheme() {
        "http" | "https" => {}
        other => {
            return Err(FetchError::TypeError(format!(
                "Fetch URL scheme '{other}:' is not supported (only http: and https: are allowed)"
            )));
        }
    }

    let normalized_method = normalize_method(&spec.method);
    let method = Method::from_bytes(normalized_method.as_bytes()).map_err(|err| {
        FetchError::TypeError(format!("Invalid HTTP method '{}': {err}", spec.method))
    })?;

    if matches!(method, Method::GET | Method::HEAD) && spec.body.is_some() {
        return Err(FetchError::TypeError(
            "Request with GET/HEAD method cannot have body".to_string(),
        ));
    }

    let mut header_map = HeaderMap::new();
    for (raw_name, raw_value) in &spec.headers {
        let trimmed_name = raw_name.trim();
        let name = HeaderName::from_bytes(trimmed_name.as_bytes()).map_err(|err| {
            FetchError::TypeError(format!("Invalid header name '{trimmed_name}': {err}"))
        })?;
        let value = HeaderValue::from_str(raw_value).map_err(|err| {
            FetchError::TypeError(format!("Invalid header value for '{trimmed_name}': {err}"))
        })?;
        header_map.append(name, value);
    }

    let client = if !spec.insecure && spec.redirect == FetchRedirectMode::Follow {
        default_client
    } else {
        let mut builder = reqwest::Client::builder();
        if spec.insecure {
            builder = builder.danger_accept_invalid_certs(true);
        }
        builder = match spec.redirect {
            FetchRedirectMode::Follow => builder.redirect(Policy::limited(10)),
            FetchRedirectMode::Manual => builder.redirect(Policy::none()),
            FetchRedirectMode::Error => builder.redirect(Policy::custom(|attempt| {
                attempt.error(std::io::Error::other(
                    "Fetch failed: redirect mode is set to 'error'",
                ))
            })),
        };
        builder
            .build()
            .map_err(|err| FetchError::TypeError(format!("Failed to build HTTP client: {err}")))?
    };

    let requested_timeout =
        Duration::from_millis(spec.timeout_ms.unwrap_or(DEFAULT_FETCH_TIMEOUT_MS).max(1));
    let remaining_run = run_deadline.saturating_duration_since(now);
    let effective_timeout = requested_timeout.min(remaining_run);
    let req_deadline = now + effective_timeout;

    let mut req_builder = client
        .request(method, parsed_url.clone())
        .headers(header_map);
    if let Some(body_bytes) = spec.body {
        req_builder = req_builder.body(body_bytes);
    }

    let send_fut = req_builder.send();
    tokio::pin!(send_fut);

    let mut response = loop {
        if run_cancel_flag.load(Ordering::Relaxed) || effective_cancel_flag.load(Ordering::Relaxed)
        {
            return Err(FetchError::Cancelled);
        }
        if abort_flag.load(Ordering::Relaxed) {
            return Err(FetchError::Aborted("The operation was aborted".to_string()));
        }
        let curr = Instant::now();
        if curr >= run_deadline {
            return Err(FetchError::RunTimedOut);
        }
        if curr >= req_deadline {
            return Err(FetchError::RequestTimedOut(format!(
                "Fetch request timed out after {}ms",
                requested_timeout.as_millis()
            )));
        }
        let slice = CANCEL_POLL_INTERVAL.min(req_deadline.saturating_duration_since(curr));
        tokio::select! {
            biased;
            _ = abort_notify.notified() => {
                return Err(FetchError::Aborted("The operation was aborted".to_string()));
            }
            res = &mut send_fut => {
                break res.map_err(|err| classify_reqwest_error(err, requested_timeout, run_deadline))?;
            }
            _ = tokio::time::sleep(slice) => {}
        }
    };

    let status = response.status().as_u16();
    let status_text = response
        .status()
        .canonical_reason()
        .unwrap_or("")
        .to_string();
    let final_url = response.url().as_str().to_string();
    let redirected = strip_fragment(parsed_url.as_str()) != strip_fragment(response.url().as_str());

    let headers: Vec<(String, String)> = response
        .headers()
        .iter()
        .map(|(name, value)| {
            (
                name.as_str().to_string(),
                value.to_str().unwrap_or("").to_string(),
            )
        })
        .collect();

    let mut body = Vec::new();
    loop {
        if run_cancel_flag.load(Ordering::Relaxed) || effective_cancel_flag.load(Ordering::Relaxed)
        {
            return Err(FetchError::Cancelled);
        }
        if abort_flag.load(Ordering::Relaxed) {
            return Err(FetchError::Aborted("The operation was aborted".to_string()));
        }
        let curr = Instant::now();
        if curr >= run_deadline {
            return Err(FetchError::RunTimedOut);
        }
        if curr >= req_deadline {
            return Err(FetchError::RequestTimedOut(format!(
                "Fetch body read timed out after {}ms",
                requested_timeout.as_millis()
            )));
        }

        let slice = CANCEL_POLL_INTERVAL.min(req_deadline.saturating_duration_since(curr));
        let chunk_fut = response.chunk();
        tokio::pin!(chunk_fut);

        let chunk_opt = loop {
            tokio::select! {
                biased;
                _ = abort_notify.notified() => {
                    return Err(FetchError::Aborted("The operation was aborted".to_string()));
                }
                res = &mut chunk_fut => {
                    break res.map_err(|err| classify_reqwest_error(err, requested_timeout, run_deadline))?;
                }
                _ = tokio::time::sleep(slice) => {
                    if run_cancel_flag.load(Ordering::Relaxed)
                        || effective_cancel_flag.load(Ordering::Relaxed)
                    {
                        return Err(FetchError::Cancelled);
                    }
                    if abort_flag.load(Ordering::Relaxed) {
                        return Err(FetchError::Aborted("The operation was aborted".to_string()));
                    }
                    let tick_now = Instant::now();
                    if tick_now >= run_deadline {
                        return Err(FetchError::RunTimedOut);
                    }
                    if tick_now >= req_deadline {
                        return Err(FetchError::RequestTimedOut(format!(
                            "Fetch body read timed out after {}ms",
                            requested_timeout.as_millis()
                        )));
                    }
                }
            }
        };

        let Some(chunk) = chunk_opt else {
            break;
        };
        if body.len().saturating_add(chunk.len()) > MAX_FETCH_BODY_BYTES {
            return Err(FetchError::TypeError(format!(
                "Response body exceeded maximum allowed size of {MAX_FETCH_BODY_BYTES} bytes"
            )));
        }
        body.extend_from_slice(&chunk);
    }

    Ok(FetchResponseData {
        status,
        status_text,
        url: final_url,
        redirected,
        headers,
        body,
    })
}

fn normalize_method(raw: &str) -> String {
    let trimmed = raw.trim();
    match trimmed.to_ascii_uppercase().as_str() {
        m @ ("DELETE" | "GET" | "HEAD" | "OPTIONS" | "POST" | "PUT") => m.to_string(),
        _ => trimmed.to_string(),
    }
}

fn strip_fragment(url: &str) -> &str {
    url.split('#').next().unwrap_or(url)
}

fn classify_reqwest_error(
    err: reqwest::Error,
    requested_timeout: Duration,
    run_deadline: Instant,
) -> FetchError {
    if Instant::now() >= run_deadline {
        return FetchError::RunTimedOut;
    }
    if err.is_timeout() {
        return FetchError::RequestTimedOut(format!(
            "Fetch request timed out after {}ms",
            requested_timeout.as_millis()
        ));
    }
    FetchError::TypeError(format!("Fetch failed: {err}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    async fn spawn_http_server<F, Fut>(handler: F) -> String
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

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn fetch_get_and_post_roundtrip() {
        let base_url = spawn_http_server(|req| async move {
            if req.starts_with("POST /echo ") {
                let body = req.split("\r\n\r\n").nth(1).unwrap_or("");
                format!(
                    "HTTP/1.1 201 Created\r\nContent-Type: application/json\r\nX-Custom: hello\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                )
                .into_bytes()
            } else {
                let payload = r#"{"ok":true}"#;
                format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    payload.len(),
                    payload
                )
                .into_bytes()
            }
        })
        .await;

        let handle = Handle::current();
        let client = build_default_fetch_client();
        let cancel = Arc::new(AtomicBool::new(false));
        let deadline = Instant::now() + Duration::from_secs(10);
        let registry =
            PendingFetchRegistry::new(handle, client, Arc::clone(&cancel), cancel, deadline);

        let get_id = registry
            .start_fetch(FetchRequestSpec {
                url: format!("{base_url}/hello"),
                method: "GET".to_string(),
                headers: vec![],
                body: None,
                redirect: FetchRedirectMode::Follow,
                timeout_ms: Some(5000),
                insecure: false,
            })
            .unwrap();

        let post_id = registry
            .start_fetch(FetchRequestSpec {
                url: format!("{base_url}/echo"),
                method: "POST".to_string(),
                headers: vec![("Content-Type".to_string(), "application/json".to_string())],
                body: Some(br#"{"ping":"pong"}"#.to_vec()),
                redirect: FetchRedirectMode::Follow,
                timeout_ms: Some(5000),
                insecure: false,
            })
            .unwrap();

        let mut results = HashMap::new();
        while results.len() < 2 {
            let batch = tokio::task::block_in_place(|| {
                registry.poll_ready(Some(Duration::from_secs(5))).unwrap()
            });
            for (id, res) in batch {
                results.insert(id, res);
            }
        }

        let get_res = results.remove(&get_id).unwrap().unwrap();
        assert_eq!(get_res.status, 200);
        assert_eq!(get_res.body, br#"{"ok":true}"#);

        let post_res = results.remove(&post_id).unwrap().unwrap();
        assert_eq!(post_res.status, 201);
        assert_eq!(post_res.body, br#"{"ping":"pong"}"#);
        assert!(
            post_res
                .headers
                .iter()
                .any(|(k, v)| k == "x-custom" && v == "hello")
        );
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn fetch_rejects_non_http_scheme_and_get_body() {
        let handle = Handle::current();
        let client = build_default_fetch_client();
        let cancel = Arc::new(AtomicBool::new(false));
        let deadline = Instant::now() + Duration::from_secs(5);
        let registry =
            PendingFetchRegistry::new(handle, client, Arc::clone(&cancel), cancel, deadline);

        let bad_scheme_id = registry
            .start_fetch(FetchRequestSpec {
                url: "file:///etc/passwd".to_string(),
                method: "GET".to_string(),
                headers: vec![],
                body: None,
                redirect: FetchRedirectMode::Follow,
                timeout_ms: None,
                insecure: false,
            })
            .unwrap();

        let bad_get_id = registry
            .start_fetch(FetchRequestSpec {
                url: "http://127.0.0.1:1".to_string(),
                method: "GET".to_string(),
                headers: vec![],
                body: Some(b"illegal".to_vec()),
                redirect: FetchRedirectMode::Follow,
                timeout_ms: None,
                insecure: false,
            })
            .unwrap();

        let mut results = HashMap::new();
        while results.len() < 2 {
            let batch = tokio::task::block_in_place(|| {
                registry.poll_ready(Some(Duration::from_secs(5))).unwrap()
            });
            for (id, res) in batch {
                results.insert(id, res);
            }
        }

        assert!(matches!(
            results.get(&bad_scheme_id).unwrap(),
            Err(FetchError::TypeError(_))
        ));
        assert!(matches!(
            results.get(&bad_get_id).unwrap(),
            Err(FetchError::TypeError(_))
        ));
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn fetch_supports_redirect_modes_and_abort() {
        let base_url = spawn_http_server(|req| async move {
            if req.starts_with("GET /redirect ") {
                b"HTTP/1.1 302 Found\r\nLocation: /target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_vec()
            } else if req.starts_with("GET /slow ") {
                tokio::time::sleep(Duration::from_secs(5)).await;
                b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".to_vec()
            } else {
                b"HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: close\r\n\r\ntarget".to_vec()
            }
        })
        .await;

        let handle = Handle::current();
        let client = build_default_fetch_client();
        let cancel = Arc::new(AtomicBool::new(false));
        let deadline = Instant::now() + Duration::from_secs(10);
        let registry =
            PendingFetchRegistry::new(handle, client, Arc::clone(&cancel), cancel, deadline);

        let manual_id = registry
            .start_fetch(FetchRequestSpec {
                url: format!("{base_url}/redirect"),
                method: "GET".to_string(),
                headers: vec![],
                body: None,
                redirect: FetchRedirectMode::Manual,
                timeout_ms: Some(5000),
                insecure: false,
            })
            .unwrap();

        let follow_id = registry
            .start_fetch(FetchRequestSpec {
                url: format!("{base_url}/redirect"),
                method: "GET".to_string(),
                headers: vec![],
                body: None,
                redirect: FetchRedirectMode::Follow,
                timeout_ms: Some(5000),
                insecure: false,
            })
            .unwrap();

        let abort_id = registry
            .start_fetch(FetchRequestSpec {
                url: format!("{base_url}/slow"),
                method: "GET".to_string(),
                headers: vec![],
                body: None,
                redirect: FetchRedirectMode::Follow,
                timeout_ms: Some(5000),
                insecure: false,
            })
            .unwrap();

        registry.abort_fetch(abort_id);

        let mut results = HashMap::new();
        while results.len() < 3 {
            let batch = tokio::task::block_in_place(|| {
                registry.poll_ready(Some(Duration::from_secs(5))).unwrap()
            });
            for (id, res) in batch {
                results.insert(id, res);
            }
        }

        let manual_res = results.remove(&manual_id).unwrap().unwrap();
        assert_eq!(manual_res.status, 302);
        assert!(!manual_res.redirected);

        let follow_res = results.remove(&follow_id).unwrap().unwrap();
        assert_eq!(follow_res.status, 200);
        assert!(follow_res.redirected);
        assert_eq!(follow_res.body, b"target");

        assert!(matches!(
            results.get(&abort_id).unwrap(),
            Err(FetchError::Aborted(_))
        ));
    }
}
