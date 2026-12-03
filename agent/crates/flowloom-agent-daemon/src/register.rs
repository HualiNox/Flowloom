use std::time::{SystemTime, UNIX_EPOCH};

use aes_gcm::aead::Aead;
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use ed25519_dalek::Signer;
use hkdf::Hkdf;
use rand::RngCore;
use rand::rngs::OsRng;
use reqwest::header::CONTENT_TYPE;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use x25519_dalek::PublicKey as X25519PublicKey;
use zeroize::Zeroizing;

use crate::config::format_tags_for_core;
use crate::error::RegistrationError;
use crate::identity::DeviceIdentity;

const MAX_TOKEN_LENGTH: usize = 128;
const MAX_HOSTNAME_LENGTH: usize = 255;
const REQUEST_NONCE_BYTES: usize = 16;
const GCM_NONCE_BYTES: usize = 12;
const HKDF_INFO_PREFIX: &str = "flowloom-s2c-v1:";

const HEADER_EPHEMERAL_PUBKEY: &str = "X-Ephemeral-Pubkey";
pub(crate) const HEADER_TIMESTAMP: &str = "X-Timestamp";
const HEADER_NONCE: &str = "X-Nonce";
const HEADER_SERVER_PUBKEY: &str = "X-Server-Pubkey";
pub(crate) const HEADER_AGENT_ID: &str = "X-Agent-Id";
pub(crate) const HEADER_SIGNATURE: &str = "X-Signature";

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CoreRegisterBody<'a> {
    token: &'a str,
    ed25519_public_key: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CoreConfirmBody<'a> {
    challenge: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    hostname: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    tag: Option<&'a str>,
    agent_version: &'a str,
    os: &'a str,
    arch: &'a str,
}

/// 注册确认阶段采集并上报给 Core 的设备不变量与元数据。
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct DeviceMetadata {
    pub(crate) hostname: Option<String>,
    pub(crate) tag: Option<String>,
    pub(crate) agent_version: &'static str,
    pub(crate) os: &'static str,
    pub(crate) arch: &'static str,
}

impl DeviceMetadata {
    pub(crate) fn collect(tags: &[String]) -> Result<Self, RegistrationError> {
        let joined_tag = format_tags_for_core(tags)?;
        Ok(Self {
            hostname: current_hostname(),
            tag: joined_tag,
            agent_version: env!("CARGO_PKG_VERSION"),
            os: std::env::consts::OS,
            arch: std::env::consts::ARCH,
        })
    }

    /// 基于设备组合信息（`hostname`、`tag`、`agentVersion`、`os`、`arch`）计算规范化 SHA-256 设备指纹，供后续心跳比对使用。
    pub(crate) fn fingerprint(&self) -> String {
        let mut hasher = Sha256::new();
        let fields: [(&str, Option<&str>); 5] = [
            ("hostname", self.hostname.as_deref()),
            ("tag", self.tag.as_deref()),
            ("agentVersion", Some(self.agent_version)),
            ("os", Some(self.os)),
            ("arch", Some(self.arch)),
        ];
        for (name, value) in fields {
            hasher.update(name.as_bytes());
            hasher.update([0u8]);
            match value {
                None => {
                    hasher.update([0u8]);
                }
                Some(text) => {
                    let bytes = text.as_bytes();
                    let len = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
                    hasher.update([1u8]);
                    hasher.update(len.to_be_bytes());
                    hasher.update(bytes);
                }
            }
        }
        let digest = hasher.finalize();
        let mut out = String::with_capacity(digest.len() * 2);
        for byte in digest {
            use std::fmt::Write as _;
            let _ = write!(out, "{byte:02x}");
        }
        out
    }
}

#[derive(Deserialize)]
pub(crate) struct CoreApiResponse<T> {
    pub(crate) code: String,
    pub(crate) data: Option<T>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CoreRegisterData {
    request_id: String,
    challenge: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CoreConfirmData {
    agent_id: String,
}

/// 校验一次性注册 Token 的基本格式（与 Core `AgentService` 规则保持一致）。
pub fn validate_token(token: &str) -> Result<&str, RegistrationError> {
    if token.is_empty() {
        return Err(RegistrationError::InvalidToken("token must not be empty"));
    }
    if token.len() > MAX_TOKEN_LENGTH {
        return Err(RegistrationError::InvalidToken(
            "token exceeds 128 characters",
        ));
    }
    if token.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return Err(RegistrationError::InvalidToken(
            "token must not contain whitespace or control characters",
        ));
    }
    Ok(token)
}

/// 执行向 Flowloom Core 的两阶段设备注册握手（`/register` + `/register/confirm`）。
///
/// 成功后返回已确认的 `agentId`（即无填充 Base64URL 编码的 32 字节 Ed25519 公钥）。
pub async fn register_with_core(
    http: &reqwest::Client,
    core_url: &str,
    token: &str,
    identity: &DeviceIdentity,
    tags: &[String],
) -> Result<String, RegistrationError> {
    validate_token(token)?;
    let metadata = DeviceMetadata::collect(tags)?;

    let register_endpoint = "/api/v1/agent/register";
    let confirm_endpoint = "/api/v1/agent/register/confirm";
    let register_url = format!("{core_url}{register_endpoint}");
    let confirm_url = format!("{core_url}{confirm_endpoint}");

    let ed_pub_b64 = identity.ed25519_public_key_b64();
    let x_pub_b64 = identity.x25519_public_key_b64();

    let mut nonce_bytes = [0u8; REQUEST_NONCE_BYTES];
    OsRng.fill_bytes(&mut nonce_bytes);
    let req_nonce_b64 = URL_SAFE_NO_PAD.encode(nonce_bytes);
    let timestamp = unix_timestamp_secs().to_string();

    let reg_resp = http
        .post(&register_url)
        .header(HEADER_EPHEMERAL_PUBKEY, &x_pub_b64)
        .header(HEADER_TIMESTAMP, &timestamp)
        .header(HEADER_NONCE, &req_nonce_b64)
        .json(&CoreRegisterBody {
            token,
            ed25519_public_key: &ed_pub_b64,
        })
        .send()
        .await?;

    if !reg_resp.status().is_success() {
        return Err(map_rejected(register_endpoint, reg_resp).await);
    }

    let server_pub_header = required_header(&reg_resp, HEADER_SERVER_PUBKEY)?;
    let gcm_nonce_header = required_header(&reg_resp, HEADER_NONCE)?;

    let reg_api: CoreApiResponse<CoreRegisterData> =
        reg_resp
            .json()
            .await
            .map_err(|err| RegistrationError::InvalidCoreResponse {
                endpoint: register_endpoint,
                detail: err.to_string(),
            })?;

    if reg_api.code != "OK" {
        return Err(RegistrationError::CoreRejected {
            endpoint: register_endpoint,
            http_status: 200,
            code: Some(reg_api.code),
        });
    }

    let reg_data = reg_api
        .data
        .ok_or_else(|| RegistrationError::InvalidCoreResponse {
            endpoint: register_endpoint,
            detail: "missing 'data' field in response".to_string(),
        })?;

    let plaintext_challenge = decrypt_challenge(
        identity,
        &server_pub_header,
        &gcm_nonce_header,
        &reg_data.request_id,
        &reg_data.challenge,
    )?;

    // 严格按原始 JSON 字节流签名后直接作为 HTTP body 发送，避免二次序列化改动字节。
    let raw_confirm_body = serde_json::to_vec(&CoreConfirmBody {
        challenge: &plaintext_challenge,
        hostname: metadata.hostname.as_deref(),
        tag: metadata.tag.as_deref(),
        agent_version: metadata.agent_version,
        os: metadata.os,
        arch: metadata.arch,
    })?;
    let signature = identity.ed25519_signing_key().sign(&raw_confirm_body);
    let signature_b64 = URL_SAFE_NO_PAD.encode(signature.to_bytes());
    let confirm_timestamp = unix_timestamp_secs().to_string();

    let confirm_resp = http
        .post(&confirm_url)
        .header(HEADER_AGENT_ID, &ed_pub_b64)
        .header(HEADER_TIMESTAMP, &confirm_timestamp)
        .header(HEADER_SIGNATURE, &signature_b64)
        .header(CONTENT_TYPE, "application/json")
        .body(raw_confirm_body)
        .send()
        .await?;

    if !confirm_resp.status().is_success() {
        return Err(map_rejected(confirm_endpoint, confirm_resp).await);
    }

    let confirm_api: CoreApiResponse<CoreConfirmData> =
        confirm_resp
            .json()
            .await
            .map_err(|err| RegistrationError::InvalidCoreResponse {
                endpoint: confirm_endpoint,
                detail: err.to_string(),
            })?;

    if confirm_api.code != "OK" {
        return Err(RegistrationError::CoreRejected {
            endpoint: confirm_endpoint,
            http_status: 200,
            code: Some(confirm_api.code),
        });
    }

    let confirm_data = confirm_api
        .data
        .ok_or_else(|| RegistrationError::InvalidCoreResponse {
            endpoint: confirm_endpoint,
            detail: "missing 'data' field in response".to_string(),
        })?;

    if confirm_data.agent_id != ed_pub_b64 {
        return Err(RegistrationError::InvalidCoreResponse {
            endpoint: confirm_endpoint,
            detail: format!(
                "confirmed agentId '{}' does not match local Ed25519 public key",
                confirm_data.agent_id
            ),
        });
    }

    Ok(confirm_data.agent_id)
}

/// 解密 Core `/register` 下发的 AES-256-GCM 挑战密文。
fn decrypt_challenge(
    identity: &DeviceIdentity,
    server_pub_b64: &str,
    gcm_nonce_b64: &str,
    request_id: &str,
    ciphertext_b64: &str,
) -> Result<String, RegistrationError> {
    let server_pub_bytes = decode_fixed::<32>(server_pub_b64, HEADER_SERVER_PUBKEY)?;
    if server_pub_bytes.iter().all(|&b| b == 0) {
        return Err(RegistrationError::InvalidResponseHeader {
            header: HEADER_SERVER_PUBKEY,
            detail: "all-zero X25519 public key".to_string(),
        });
    }

    let gcm_nonce_bytes = decode_fixed::<GCM_NONCE_BYTES>(gcm_nonce_b64, HEADER_NONCE)?;

    let server_pub = X25519PublicKey::from(server_pub_bytes);
    let shared_secret = Zeroizing::new(
        identity
            .x25519_secret()
            .diffie_hellman(&server_pub)
            .to_bytes(),
    );
    if shared_secret.iter().all(|&b| b == 0) {
        return Err(RegistrationError::ZeroSharedSecret);
    }

    // salt = Q_client(32B) || Q_server(32B)，info = "flowloom-s2c-v1:" + requestId
    let client_pub_bytes = identity.x25519_public_key_bytes();
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(&client_pub_bytes);
    salt[32..].copy_from_slice(&server_pub_bytes);

    let info = format!("{HKDF_INFO_PREFIX}{request_id}");
    let hkdf = Hkdf::<Sha256>::new(Some(&salt), &*shared_secret);
    let mut aes_key = Zeroizing::new([0u8; 32]);
    hkdf.expand(info.as_bytes(), &mut *aes_key)
        .map_err(|_| RegistrationError::ChallengeDecryptionFailed)?;

    let ciphertext = URL_SAFE_NO_PAD
        .decode(ciphertext_b64.trim())
        .map_err(|err| RegistrationError::InvalidCoreResponse {
            endpoint: "/api/v1/agent/register",
            detail: format!("invalid challenge ciphertext encoding: {err}"),
        })?;

    let cipher = Aes256Gcm::new_from_slice(&*aes_key)
        .map_err(|_| RegistrationError::ChallengeDecryptionFailed)?;
    let plaintext = cipher
        .decrypt(Nonce::from_slice(&gcm_nonce_bytes), ciphertext.as_slice())
        .map_err(|_| RegistrationError::ChallengeDecryptionFailed)?;

    String::from_utf8(plaintext).map_err(|_| RegistrationError::InvalidChallengeUtf8)
}

fn current_hostname() -> Option<String> {
    #[cfg(unix)]
    {
        unsafe extern "C" {
            fn gethostname(name: *mut std::ffi::c_char, len: usize) -> std::ffi::c_int;
        }
        let mut buf = [0u8; 256];
        // SAFETY: `buf` 是长度为 256 的可写缓冲区，指针在调用期间有效。
        let rc = unsafe { gethostname(buf.as_mut_ptr().cast::<std::ffi::c_char>(), buf.len()) };
        if rc == 0 {
            let text = match std::ffi::CStr::from_bytes_until_nul(&buf) {
                Ok(cstr) => cstr.to_string_lossy().into_owned(),
                Err(_) => String::from_utf8_lossy(&buf).into_owned(),
            };
            if let Some(hostname) = sanitize_metadata_text(&text, MAX_HOSTNAME_LENGTH) {
                return Some(hostname);
            }
        }
    }

    #[cfg(windows)]
    if let Ok(name) = std::env::var("COMPUTERNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    if let Ok(name) = std::env::var("HOSTNAME")
        && let Some(hostname) = sanitize_metadata_text(&name, MAX_HOSTNAME_LENGTH)
    {
        return Some(hostname);
    }

    None
}

fn sanitize_metadata_text(raw: &str, max_chars: usize) -> Option<String> {
    let cleaned: String = raw
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(max_chars)
        .collect();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}

fn required_header(
    resp: &reqwest::Response,
    name: &'static str,
) -> Result<String, RegistrationError> {
    let value = resp
        .headers()
        .get(name)
        .ok_or(RegistrationError::MissingResponseHeader { header: name })?;
    let text = value
        .to_str()
        .map_err(|err| RegistrationError::InvalidResponseHeader {
            header: name,
            detail: err.to_string(),
        })?;
    Ok(text.trim().to_string())
}

fn decode_fixed<const N: usize>(
    encoded: &str,
    header: &'static str,
) -> Result<[u8; N], RegistrationError> {
    let raw = URL_SAFE_NO_PAD.decode(encoded.trim()).map_err(|err| {
        RegistrationError::InvalidResponseHeader {
            header,
            detail: format!("invalid Base64URL: {err}"),
        }
    })?;
    if raw.len() != N {
        return Err(RegistrationError::InvalidResponseHeader {
            header,
            detail: format!("expected {N} bytes, got {}", raw.len()),
        });
    }
    let mut out = [0u8; N];
    out.copy_from_slice(&raw);
    Ok(out)
}

pub(crate) async fn map_rejected(endpoint: &'static str, resp: reqwest::Response) -> RegistrationError {
    let http_status = resp.status().as_u16();
    let code = resp
        .json::<CoreApiResponse<serde_json::Value>>()
        .await
        .ok()
        .map(|body| body.code);
    RegistrationError::CoreRejected {
        endpoint,
        http_status,
        code,
    }
}

pub(crate) fn unix_timestamp_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

#[cfg(test)]
pub(crate) mod tests {
    use std::collections::HashMap;
    use std::env;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex};

    use ed25519_dalek::{Signature, Verifier, VerifyingKey};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;
    use x25519_dalek::StaticSecret as X25519StaticSecret;

    use super::*;

    fn temp_home(label: &str) -> PathBuf {
        static COUNTER: AtomicUsize = AtomicUsize::new(0);
        let id = COUNTER.fetch_add(1, Ordering::Relaxed);
        env::temp_dir().join(format!(
            "flowloom-register-{label}-{}-{id}",
            std::process::id()
        ))
    }

    pub(crate) struct MockCoreResult {
        pub base_url: String,
        pub received_token: Arc<Mutex<Option<String>>>,
        pub confirmed_agent_id: Arc<Mutex<Option<String>>>,
        pub confirmed_metadata: Arc<Mutex<Option<serde_json::Value>>>,
        pub handle: tokio::task::JoinHandle<()>,
    }

    /// 启动本地模拟 Core HTTP 服务器，完整校验与执行 `/register` 及 `/register/confirm` 密码学握手。
    pub(crate) async fn spawn_mock_core_server(expected_token: &str) -> MockCoreResult {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let expected_token = expected_token.to_string();
        let received_token = Arc::new(Mutex::new(None));
        let confirmed_agent_id = Arc::new(Mutex::new(None));
        let confirmed_metadata = Arc::new(Mutex::new(None));

        let rec_tok = Arc::clone(&received_token);
        let conf_id = Arc::clone(&confirmed_agent_id);
        let conf_meta = Arc::clone(&confirmed_metadata);

        let handle = tokio::spawn(async move {
            let mut pending: HashMap<String, (String, [u8; 32])> = HashMap::new();

            for _ in 0..2 {
                let (mut stream, _) = listener.accept().await.unwrap();
                let (method, path, headers, body) = read_http_request(&mut stream).await;

                if method == "POST" && path == "/api/v1/agent/register" {
                    let client_x_pub_raw = decode_fixed::<32>(
                        headers.get("x-ephemeral-pubkey").unwrap(),
                        "X-Ephemeral-Pubkey",
                    )
                    .unwrap();
                    assert!(headers.get("x-timestamp").unwrap().parse::<u64>().is_ok());
                    assert!(!headers.get("x-nonce").unwrap().is_empty());

                    let req_json: serde_json::Value = serde_json::from_slice(&body).unwrap();
                    let token = req_json["token"].as_str().unwrap().to_string();
                    *rec_tok.lock().unwrap() = Some(token.clone());

                    if token != expected_token {
                        write_http_response(
                            &mut stream,
                            400,
                            &[],
                            r#"{"code":"INVALID_REGISTRATION_TOKEN"}"#,
                        )
                        .await;
                        return;
                    }

                    let ed_pub_b64 = req_json["ed25519PublicKey"].as_str().unwrap().to_string();
                    let ed_pub_raw = decode_fixed::<32>(&ed_pub_b64, "ed25519PublicKey").unwrap();

                    let server_priv = X25519StaticSecret::random_from_rng(OsRng);
                    let server_pub_bytes = X25519PublicKey::from(&server_priv).to_bytes();
                    let client_pub = X25519PublicKey::from(client_x_pub_raw);
                    let shared = server_priv.diffie_hellman(&client_pub).to_bytes();

                    let request_id = "11111111-2222-3333-4444-555555555555".to_string();
                    let challenge = "plain_challenge_secret_token_42".to_string();

                    let mut salt = [0u8; 64];
                    salt[..32].copy_from_slice(&client_x_pub_raw);
                    salt[32..].copy_from_slice(&server_pub_bytes);

                    let info = format!("flowloom-s2c-v1:{request_id}");
                    let mut aes_key = [0u8; 32];
                    Hkdf::<Sha256>::new(Some(&salt), &shared)
                        .expand(info.as_bytes(), &mut aes_key)
                        .unwrap();

                    let gcm_nonce = [9u8; 12];
                    let cipher = Aes256Gcm::new_from_slice(&aes_key).unwrap();
                    let encrypted = cipher
                        .encrypt(Nonce::from_slice(&gcm_nonce), challenge.as_bytes())
                        .unwrap();

                    pending.insert(ed_pub_b64, (challenge, ed_pub_raw));

                    let resp_body = serde_json::json!({
                        "code": "OK",
                        "data": {
                            "requestId": request_id,
                            "challenge": URL_SAFE_NO_PAD.encode(encrypted),
                        }
                    })
                    .to_string();

                    write_http_response(
                        &mut stream,
                        200,
                        &[
                            ("X-Server-Pubkey", URL_SAFE_NO_PAD.encode(server_pub_bytes)),
                            ("X-Nonce", URL_SAFE_NO_PAD.encode(gcm_nonce)),
                        ],
                        &resp_body,
                    )
                    .await;
                } else if method == "POST" && path == "/api/v1/agent/register/confirm" {
                    let agent_id = headers.get("x-agent-id").unwrap().clone();
                    assert!(headers.get("x-timestamp").unwrap().parse::<u64>().is_ok());
                    let sig_raw =
                        decode_fixed::<64>(headers.get("x-signature").unwrap(), "X-Signature")
                            .unwrap();

                    let (expected_challenge, ed_pub_raw) = pending.remove(&agent_id).unwrap();
                    let verifying = VerifyingKey::from_bytes(&ed_pub_raw).unwrap();
                    let sig = Signature::from_bytes(&sig_raw);
                    verifying.verify(&body, &sig).unwrap();

                    let req_json: serde_json::Value = serde_json::from_slice(&body).unwrap();
                    assert_eq!(req_json["challenge"], expected_challenge);

                    *conf_id.lock().unwrap() = Some(agent_id.clone());
                    *conf_meta.lock().unwrap() = Some(req_json);

                    let resp_body = serde_json::json!({
                        "code": "OK",
                        "data": {
                            "agentId": agent_id,
                        }
                    })
                    .to_string();
                    write_http_response(&mut stream, 200, &[], &resp_body).await;
                } else {
                    panic!("unexpected HTTP request: {method} {path}");
                }
            }
        });

        MockCoreResult {
            base_url: format!("http://{addr}"),
            received_token,
            confirmed_agent_id,
            confirmed_metadata,
            handle,
        }
    }

    async fn read_http_request(
        stream: &mut tokio::net::TcpStream,
    ) -> (String, String, HashMap<String, String>, Vec<u8>) {
        let mut buf = Vec::new();
        let mut tmp = [0u8; 4096];
        let header_end = loop {
            let n = stream.read(&mut tmp).await.unwrap();
            assert!(n > 0, "unexpected EOF reading HTTP headers");
            buf.extend_from_slice(&tmp[..n]);
            if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                break pos;
            }
        };

        let header_text = std::str::from_utf8(&buf[..header_end]).unwrap();
        let mut lines = header_text.split("\r\n");
        let req_line = lines.next().unwrap();
        let mut parts = req_line.split_whitespace();
        let method = parts.next().unwrap().to_string();
        let path = parts.next().unwrap().to_string();

        let mut headers = HashMap::new();
        for line in lines {
            if let Some((k, v)) = line.split_once(':') {
                headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
            }
        }

        let content_len: usize = headers
            .get("content-length")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let body_start = header_end + 4;
        while buf.len() - body_start < content_len {
            let n = stream.read(&mut tmp).await.unwrap();
            assert!(n > 0, "unexpected EOF reading HTTP body");
            buf.extend_from_slice(&tmp[..n]);
        }

        let body = buf[body_start..body_start + content_len].to_vec();
        (method, path, headers, body)
    }

    async fn write_http_response(
        stream: &mut tokio::net::TcpStream,
        status: u16,
        extra_headers: &[(&str, String)],
        body: &str,
    ) {
        let reason = if status == 200 { "OK" } else { "Bad Request" };
        let mut head = format!(
            "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n",
            body.len()
        );
        for (k, v) in extra_headers {
            head.push_str(&format!("{k}: {v}\r\n"));
        }
        head.push_str("\r\n");
        stream.write_all(head.as_bytes()).await.unwrap();
        stream.write_all(body.as_bytes()).await.unwrap();
        stream.flush().await.unwrap();
    }

    #[test]
    fn decrypts_challenge_and_rejects_wrong_request_id() {
        let home = temp_home("crypto");
        let identity = DeviceIdentity::init_or_load(&home).unwrap().identity;

        let server_priv = X25519StaticSecret::random_from_rng(OsRng);
        let server_pub_bytes = X25519PublicKey::from(&server_priv).to_bytes();
        let client_pub = X25519PublicKey::from(identity.x25519_public_key_bytes());
        let shared = server_priv.diffie_hellman(&client_pub).to_bytes();

        let request_id = "req-123";
        let mut salt = [0u8; 64];
        salt[..32].copy_from_slice(&identity.x25519_public_key_bytes());
        salt[32..].copy_from_slice(&server_pub_bytes);

        let mut aes_key = [0u8; 32];
        Hkdf::<Sha256>::new(Some(&salt), &shared)
            .expand(
                format!("flowloom-s2c-v1:{request_id}").as_bytes(),
                &mut aes_key,
            )
            .unwrap();

        let gcm_nonce = [4u8; 12];
        let encrypted = Aes256Gcm::new_from_slice(&aes_key)
            .unwrap()
            .encrypt(
                Nonce::from_slice(&gcm_nonce),
                b"my-challenge-value".as_slice(),
            )
            .unwrap();

        let server_pub_b64 = URL_SAFE_NO_PAD.encode(server_pub_bytes);
        let nonce_b64 = URL_SAFE_NO_PAD.encode(gcm_nonce);
        let ct_b64 = URL_SAFE_NO_PAD.encode(encrypted);

        let plain =
            decrypt_challenge(&identity, &server_pub_b64, &nonce_b64, request_id, &ct_b64).unwrap();
        assert_eq!(plain, "my-challenge-value");

        let wrong_id =
            decrypt_challenge(&identity, &server_pub_b64, &nonce_b64, "wrong-id", &ct_b64);
        assert!(matches!(
            wrong_id,
            Err(RegistrationError::ChallengeDecryptionFailed)
        ));

        let _ = fs::remove_dir_all(&home);
    }

    #[tokio::test]
    async fn registers_with_mock_core_server_and_reports_metadata() {
        let home = temp_home("flow");
        let identity = DeviceIdentity::init_or_load(&home).unwrap().identity;
        let expected_agent_id = identity.ed25519_public_key_b64();

        let mock = spawn_mock_core_server("tok_abc_123").await;
        let http = reqwest::Client::new();

        let tags = vec!["  office-mac  ".to_string(), "prod".to_string()];
        let agent_id = register_with_core(&http, &mock.base_url, "tok_abc_123", &identity, &tags)
            .await
            .unwrap();
        assert_eq!(agent_id, expected_agent_id);
        assert_eq!(
            mock.received_token.lock().unwrap().as_deref(),
            Some("tok_abc_123")
        );
        assert_eq!(
            mock.confirmed_agent_id.lock().unwrap().as_deref(),
            Some(expected_agent_id.as_str())
        );

        let meta = mock.confirmed_metadata.lock().unwrap().clone().unwrap();
        assert_eq!(meta["tag"], "office-mac,prod");
        assert_eq!(meta["agentVersion"], env!("CARGO_PKG_VERSION"));
        assert_eq!(meta["os"], std::env::consts::OS);
        assert_eq!(meta["arch"], std::env::consts::ARCH);

        mock.handle.await.unwrap();
        let _ = fs::remove_dir_all(&home);
    }
}
