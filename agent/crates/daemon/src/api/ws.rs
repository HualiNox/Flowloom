use std::collections::HashMap;

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use ed25519_dalek::Signer;
use hkdf::Hkdf;
use rand::rngs::OsRng;
use reqwest::header::{
    CONNECTION, SEC_WEBSOCKET_ACCEPT, SEC_WEBSOCKET_KEY, SEC_WEBSOCKET_VERSION, UPGRADE,
};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use tokio_tungstenite::WebSocketStream;
use tokio_tungstenite::tungstenite::handshake::client::generate_key;
use tokio_tungstenite::tungstenite::handshake::derive_accept_key;
use tokio_tungstenite::tungstenite::protocol::Role;
use x25519_dalek::{EphemeralSecret, PublicKey as X25519PublicKey};
use zeroize::Zeroizing;

use crate::api::client::{
    HEADER_AGENT_ID, HEADER_EPHEMERAL_PUBKEY, HEADER_NONCE, HEADER_SERVER_PUBKEY, HEADER_SIGNATURE,
    HEADER_TIMESTAMP, HTTP_REQUEST_TIMEOUT, decode_fixed, map_rejected, random_nonce_b64,
    required_header, unix_timestamp_secs,
};
use crate::api::error::ApiError;
use crate::device::{DeviceMetadata, SystemSnapshot};
use crate::identity::DeviceIdentity;

pub(crate) const WS_ENDPOINT: &str = "/api/v1/agent/ws";
const WS_C2S_HKDF_INFO: &[u8] = b"flowloom-ws-c2s-v1";
const WS_S2C_HKDF_INFO: &[u8] = b"flowloom-ws-s2c-v1";
const SEQ_BYTES: usize = 8;
const GCM_TAG_BYTES: usize = 16;

pub(crate) type AgentWsStream = WebSocketStream<reqwest::Upgraded>;

/// 客户端通过加密 WS 通道发往 Core 的 JSON 帧。
#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub(crate) enum WsClientFrame<'a> {
    Heartbeat {
        id: &'a str,
        fingerprint: &'a str,
        snapshot: &'a SystemSnapshot,
    },
    Metadata {
        id: &'a str,
        #[serde(skip_serializing_if = "Option::is_none")]
        hostname: Option<&'a str>,
        #[serde(skip_serializing_if = "Option::is_none")]
        tag: Option<&'a str>,
        #[serde(rename = "agentVersion")]
        agent_version: &'a str,
        os: &'a str,
        arch: &'a str,
    },
    TerminalOpened {
        id: &'a str,
        #[serde(rename = "sessionId")]
        session_id: &'a str,
        ok: bool,
        #[serde(skip_serializing_if = "Option::is_none")]
        code: Option<&'a str>,
        #[serde(skip_serializing_if = "Option::is_none")]
        message: Option<&'a str>,
    },
    TerminalOutput {
        #[serde(rename = "sessionId")]
        session_id: &'a str,
        #[serde(rename = "dataB64")]
        data_b64: &'a str,
    },
    TerminalClosed {
        #[serde(rename = "sessionId")]
        session_id: &'a str,
        #[serde(rename = "exitCode", skip_serializing_if = "Option::is_none")]
        exit_code: Option<i32>,
        #[serde(skip_serializing_if = "Option::is_none")]
        reason: Option<&'a str>,
    },
    WorkflowStep {
        #[serde(rename = "runId")]
        run_id: &'a str,
        #[serde(rename = "stepPhase")]
        step_phase: &'a str,
        #[serde(rename = "stepIndex")]
        step_index: i32,
        #[serde(rename = "stepName")]
        step_name: &'a str,
        #[serde(rename = "stepStatus", skip_serializing_if = "Option::is_none")]
        step_status: Option<&'a str>,
        attempts: i32,
        #[serde(skip_serializing_if = "Option::is_none")]
        output: Option<&'a serde_json::Value>,
        #[serde(rename = "errorMessage", skip_serializing_if = "Option::is_none")]
        error_message: Option<&'a str>,
    },
    WorkflowHostCall {
        id: &'a str,
        #[serde(rename = "runId")]
        run_id: &'a str,
        target: &'a str,
        method: &'a str,
        args: &'a [serde_json::Value],
    },
    WorkflowLog {
        #[serde(rename = "runId")]
        run_id: &'a str,
        #[serde(rename = "stepIndex", skip_serializing_if = "Option::is_none")]
        step_index: Option<i32>,
        stream: &'a str,
        text: &'a str,
        timestamp: &'a str,
    },
    WorkflowResult {
        #[serde(rename = "runId")]
        run_id: &'a str,
        status: &'a str,
        #[serde(skip_serializing_if = "Option::is_none")]
        output: Option<&'a serde_json::Value>,
        logs: &'a [serde_json::Value],
        #[serde(rename = "durationMs")]
        duration_ms: u64,
        #[serde(rename = "errorCode", skip_serializing_if = "Option::is_none")]
        error_code: Option<&'a str>,
        #[serde(rename = "errorMessage", skip_serializing_if = "Option::is_none")]
        error_message: Option<&'a str>,
    },
}

impl<'a> WsClientFrame<'a> {
    pub(crate) fn metadata(id: &'a str, metadata: &'a DeviceMetadata) -> Self {
        Self::Metadata {
            id,
            hostname: metadata.hostname.as_deref(),
            tag: metadata.tag.as_deref(),
            agent_version: metadata.agent_version,
            os: metadata.os,
            arch: metadata.arch,
        }
    }
}

/// Core 通过加密 WS 通道下发的 JSON 帧。
#[derive(Debug, Deserialize)]
pub(crate) struct WsServerFrame {
    #[serde(rename = "type")]
    pub(crate) frame_type: String,
    pub(crate) id: Option<String>,
    pub(crate) ok: Option<bool>,
    pub(crate) code: Option<String>,
    pub(crate) message: Option<String>,
    pub(crate) data: Option<serde_json::Value>,
    #[serde(rename = "sessionId")]
    pub(crate) session_id: Option<String>,
    pub(crate) cols: Option<u16>,
    pub(crate) rows: Option<u16>,
    #[serde(rename = "dataB64")]
    pub(crate) data_b64: Option<String>,
    pub(crate) reason: Option<String>,
    #[serde(rename = "runId")]
    pub(crate) run_id: Option<String>,
    #[serde(rename = "taskId")]
    pub(crate) task_id: Option<String>,
    pub(crate) script: Option<String>,
    pub(crate) prelude: Option<String>,
    #[serde(rename = "sourceName")]
    pub(crate) source_name: Option<String>,
    #[serde(rename = "timeoutMs")]
    pub(crate) timeout_ms: Option<u64>,
    #[serde(rename = "maxInstructions")]
    pub(crate) max_instructions: Option<u64>,
    pub(crate) execution: Option<serde_json::Value>,
    pub(crate) params: Option<serde_json::Value>,
    pub(crate) bindings: Option<serde_json::Value>,
    #[serde(default)]
    pub(crate) env: Option<HashMap<String, String>>,
    #[serde(rename = "enabledHosts")]
    pub(crate) enabled_hosts: Option<Vec<String>>,
}

/// 单条 WebSocket 会话的双向 AES-256-GCM 帧加密上下文。
pub(crate) struct WsCryptoSession {
    c2s_key: Zeroizing<[u8; 32]>,
    s2c_key: Zeroizing<[u8; 32]>,
    next_send_seq: u64,
    last_recv_seq: u64,
}

impl WsCryptoSession {
    fn new(c2s_key: Zeroizing<[u8; 32]>, s2c_key: Zeroizing<[u8; 32]>) -> Self {
        Self {
            c2s_key,
            s2c_key,
            next_send_seq: 1,
            last_recv_seq: 0,
        }
    }

    pub(crate) fn encrypt_client_frame(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, ApiError> {
        let seq = self.next_send_seq;
        if seq > i64::MAX as u64 {
            return Err(ApiError::PayloadEncryptionFailed);
        }
        self.next_send_seq = seq
            .checked_add(1)
            .ok_or(ApiError::PayloadEncryptionFailed)?;

        let seq_bytes = seq.to_be_bytes();
        let nonce = build_nonce(*b"C2S1", &seq_bytes);
        let cipher = Aes256Gcm::new_from_slice(&*self.c2s_key)
            .map_err(|_| ApiError::PayloadEncryptionFailed)?;
        let ciphertext = cipher
            .encrypt(
                Nonce::from_slice(&nonce),
                Payload {
                    msg: plaintext,
                    aad: &seq_bytes,
                },
            )
            .map_err(|_| ApiError::PayloadEncryptionFailed)?;

        let mut out = Vec::with_capacity(SEQ_BYTES + ciphertext.len());
        out.extend_from_slice(&seq_bytes);
        out.extend_from_slice(&ciphertext);
        Ok(out)
    }

    pub(crate) fn decrypt_server_frame(&mut self, frame: &[u8]) -> Result<Vec<u8>, ApiError> {
        if frame.len() < SEQ_BYTES + GCM_TAG_BYTES {
            return Err(ApiError::PayloadDecryptionFailed);
        }

        let seq_bytes: [u8; SEQ_BYTES] = frame[..SEQ_BYTES]
            .try_into()
            .map_err(|_| ApiError::PayloadDecryptionFailed)?;
        let seq = u64::from_be_bytes(seq_bytes);
        if seq == 0 || seq <= self.last_recv_seq {
            return Err(ApiError::PayloadDecryptionFailed);
        }

        let nonce = build_nonce(*b"S2C1", &seq_bytes);
        let cipher = Aes256Gcm::new_from_slice(&*self.s2c_key)
            .map_err(|_| ApiError::PayloadDecryptionFailed)?;
        let plaintext = cipher
            .decrypt(
                Nonce::from_slice(&nonce),
                Payload {
                    msg: &frame[SEQ_BYTES..],
                    aad: &seq_bytes,
                },
            )
            .map_err(|_| ApiError::PayloadDecryptionFailed)?;

        self.last_recv_seq = seq;
        Ok(plaintext)
    }
}

fn build_nonce(prefix: [u8; 4], seq_bytes: &[u8; SEQ_BYTES]) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[..4].copy_from_slice(&prefix);
    nonce[4..].copy_from_slice(seq_bytes);
    nonce
}

/// 创建强制使用 HTTP/1.1 发起 WebSocket Upgrade 的客户端，保持与 HTTP 客户端一致的代理与 TLS 信任行为。
/// 不设置全请求级 `.timeout(...)`，改为仅在握手请求阶段施加超时，避免升级后的长连接被请求超时中断。
pub fn build_ws_http_client() -> Result<reqwest::Client, ApiError> {
    reqwest::Client::builder()
        .http1_only()
        .connect_timeout(HTTP_REQUEST_TIMEOUT)
        .pool_max_idle_per_host(0)
        .build()
        .map_err(ApiError::Http)
}

/// 通过 HTTP/1.1 Upgrade 建立并完成双向密钥协商的 Agent WebSocket 会话。
pub(crate) async fn connect_ws(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
) -> Result<(AgentWsStream, WsCryptoSession), ApiError> {
    let client_secret = EphemeralSecret::random_from_rng(OsRng);
    let client_pub_bytes = X25519PublicKey::from(&client_secret).to_bytes();
    let ephemeral_pub_b64 = URL_SAFE_NO_PAD.encode(client_pub_bytes);

    let timestamp = unix_timestamp_secs().to_string();
    let nonce = random_nonce_b64();
    let canonical = format!("GET\n{WS_ENDPOINT}\n{timestamp}\n{nonce}\n{ephemeral_pub_b64}");
    let signature = identity.ed25519_signing_key().sign(canonical.as_bytes());
    let signature_b64 = URL_SAFE_NO_PAD.encode(signature.to_bytes());
    let agent_id = identity.ed25519_public_key_b64();

    let ws_key = generate_key();
    let expected_accept = derive_accept_key(ws_key.as_bytes());
    let url = format!("{core_url}{WS_ENDPOINT}");

    let req = http
        .get(&url)
        .header(CONNECTION, "Upgrade")
        .header(UPGRADE, "websocket")
        .header(SEC_WEBSOCKET_VERSION, "13")
        .header(SEC_WEBSOCKET_KEY, &ws_key)
        .header(HEADER_AGENT_ID, &agent_id)
        .header(HEADER_EPHEMERAL_PUBKEY, &ephemeral_pub_b64)
        .header(HEADER_TIMESTAMP, &timestamp)
        .header(HEADER_NONCE, &nonce)
        .header(HEADER_SIGNATURE, &signature_b64);

    let resp = tokio::time::timeout(HTTP_REQUEST_TIMEOUT, req.send())
        .await
        .map_err(|_| ApiError::CoreRejected {
            endpoint: WS_ENDPOINT,
            http_status: 408,
            code: None,
        })??;

    if resp.status() != reqwest::StatusCode::SWITCHING_PROTOCOLS {
        return Err(map_rejected(WS_ENDPOINT, resp).await);
    }

    let accept_header = required_header(&resp, SEC_WEBSOCKET_ACCEPT.as_str())?;
    if accept_header != expected_accept {
        return Err(ApiError::InvalidResponseHeader {
            header: SEC_WEBSOCKET_ACCEPT.as_str(),
            detail: "mismatched Sec-WebSocket-Accept".to_string(),
        });
    }

    let server_pub_b64 = required_header(&resp, HEADER_SERVER_PUBKEY)?;
    let server_pub_bytes = decode_fixed::<32>(&server_pub_b64, HEADER_SERVER_PUBKEY)?;
    if server_pub_bytes.iter().all(|&b| b == 0) {
        return Err(ApiError::InvalidResponseHeader {
            header: HEADER_SERVER_PUBKEY,
            detail: "all-zero X25519 public key".to_string(),
        });
    }

    let server_pub = X25519PublicKey::from(server_pub_bytes);
    let shared_secret = Zeroizing::new(client_secret.diffie_hellman(&server_pub).to_bytes());
    if shared_secret.iter().all(|&b| b == 0) {
        return Err(ApiError::ZeroSharedSecret);
    }

    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(&client_pub_bytes);
    salt[32..].copy_from_slice(&server_pub_bytes);

    let hkdf = Hkdf::<Sha256>::new(Some(&salt), &*shared_secret);
    let mut c2s_key = Zeroizing::new([0u8; 32]);
    let mut s2c_key = Zeroizing::new([0u8; 32]);
    hkdf.expand(WS_C2S_HKDF_INFO, &mut *c2s_key)
        .map_err(|_| ApiError::PayloadDecryptionFailed)?;
    hkdf.expand(WS_S2C_HKDF_INFO, &mut *s2c_key)
        .map_err(|_| ApiError::PayloadDecryptionFailed)?;

    let upgraded = resp.upgrade().await?;
    let stream = WebSocketStream::from_raw_socket(upgraded, Role::Client, None).await;
    Ok((stream, WsCryptoSession::new(c2s_key, s2c_key)))
}
