use std::time::{Duration, SystemTime, UNIX_EPOCH};

use aes_gcm::aead::Aead;
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use ed25519_dalek::Signer;
use hkdf::Hkdf;
use rand::RngCore;
use rand::rngs::OsRng;
use reqwest::Method;
use reqwest::header::CONTENT_TYPE;
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use x25519_dalek::PublicKey as X25519PublicKey;
use zeroize::Zeroizing;

use crate::api::error::{ApiError, code};
use crate::identity::DeviceIdentity;

pub(crate) const HTTP_REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
const REQUEST_NONCE_BYTES: usize = 16;
const GCM_NONCE_BYTES: usize = 12;
const HKDF_INFO: &[u8] = b"flowloom-s2c-v1";

pub(crate) const HEADER_EPHEMERAL_PUBKEY: &str = "X-Ephemeral-Pubkey";
pub(crate) const HEADER_TIMESTAMP: &str = "X-Timestamp";
pub(crate) const HEADER_NONCE: &str = "X-Nonce";
pub(crate) const HEADER_SERVER_PUBKEY: &str = "X-Server-Pubkey";
pub(crate) const HEADER_AGENT_ID: &str = "X-Agent-Id";
pub(crate) const HEADER_SIGNATURE: &str = "X-Signature";

#[derive(Deserialize)]
pub(crate) struct CoreApiResponse<T> {
    pub(crate) code: String,
    pub(crate) data: Option<T>,
}

/// 创建无空闲连接池缓存的 HTTP 客户端，确保每次请求实时读取代理环境、证书信任与 DNS 解析状态。
pub fn build_http_client() -> Result<reqwest::Client, ApiError> {
    reqwest::Client::builder()
        .timeout(HTTP_REQUEST_TIMEOUT)
        .pool_max_idle_per_host(0)
        .build()
        .map_err(ApiError::Http)
}

pub(crate) fn random_nonce_b64() -> String {
    let mut nonce_bytes = [0u8; REQUEST_NONCE_BYTES];
    OsRng.fill_bytes(&mut nonce_bytes);
    URL_SAFE_NO_PAD.encode(nonce_bytes)
}

pub(crate) fn unix_timestamp_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

/// 向受 `AgentAuthFilter` 与 `AgentResponseEncryptionFilter` 保护的 Core 接口发送签名 JSON 请求，并解密响应体。
pub(crate) async fn send_signed_json<TReq: Serialize, TResp: for<'de> Deserialize<'de>>(
    http: &reqwest::Client,
    method: Method,
    core_url: &str,
    endpoint: &'static str,
    identity: &DeviceIdentity,
    body: &TReq,
) -> Result<TResp, ApiError> {
    let url = format!("{core_url}{endpoint}");
    // 严格按原始 JSON 字节流签名后直接作为 HTTP body 发送，避免二次序列化改动字节。
    let raw_body = serde_json::to_vec(body)?;
    let signature = identity.ed25519_signing_key().sign(&raw_body);
    let signature_b64 = URL_SAFE_NO_PAD.encode(signature.to_bytes());
    let agent_id = identity.ed25519_public_key_b64();
    let ephemeral_pub_b64 = identity.x25519_public_key_b64();
    let timestamp = unix_timestamp_secs().to_string();

    let resp = http
        .request(method, &url)
        .header(HEADER_AGENT_ID, &agent_id)
        .header(HEADER_EPHEMERAL_PUBKEY, &ephemeral_pub_b64)
        .header(HEADER_TIMESTAMP, &timestamp)
        .header(HEADER_SIGNATURE, &signature_b64)
        .header(CONTENT_TYPE, "application/json")
        .body(raw_body)
        .send()
        .await?;

    if !resp.status().is_success() {
        return Err(map_signed_rejected(endpoint, identity, resp).await);
    }

    let server_pub_header = required_header(&resp, HEADER_SERVER_PUBKEY)?;
    let gcm_nonce_header = required_header(&resp, HEADER_NONCE)?;
    let encrypted_bytes = resp.bytes().await?;
    let plaintext_bytes = decrypt_s2c_payload(
        identity,
        &server_pub_header,
        &gcm_nonce_header,
        &encrypted_bytes,
    )?;

    let api: CoreApiResponse<TResp> =
        serde_json::from_slice(&plaintext_bytes).map_err(|err| ApiError::InvalidCoreResponse {
            endpoint,
            detail: err.to_string(),
        })?;

    if api.code != code::OK {
        return Err(ApiError::CoreRejected {
            endpoint,
            http_status: 200,
            code: Some(api.code),
        });
    }

    api.data.ok_or_else(|| ApiError::InvalidCoreResponse {
        endpoint,
        detail: "missing 'data' field in response".to_string(),
    })
}

/// 使用 X25519 + HKDF-SHA256（`info = "flowloom-s2c-v1"`）+ AES-256-GCM 解密服务端加密载荷。
pub(crate) fn decrypt_s2c_payload(
    identity: &DeviceIdentity,
    server_pub_b64: &str,
    gcm_nonce_b64: &str,
    ciphertext: &[u8],
) -> Result<Vec<u8>, ApiError> {
    let server_pub_bytes = decode_fixed::<32>(server_pub_b64, HEADER_SERVER_PUBKEY)?;
    if server_pub_bytes.iter().all(|&b| b == 0) {
        return Err(ApiError::InvalidResponseHeader {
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
        return Err(ApiError::ZeroSharedSecret);
    }

    // salt = Q_client(32B) || Q_server(32B)，info = "flowloom-s2c-v1"
    let client_pub_bytes = identity.x25519_public_key_bytes();
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(&client_pub_bytes);
    salt[32..].copy_from_slice(&server_pub_bytes);

    let hkdf = Hkdf::<Sha256>::new(Some(&salt), &*shared_secret);
    let mut aes_key = Zeroizing::new([0u8; 32]);
    hkdf.expand(HKDF_INFO, &mut *aes_key)
        .map_err(|_| ApiError::PayloadDecryptionFailed)?;

    let cipher =
        Aes256Gcm::new_from_slice(&*aes_key).map_err(|_| ApiError::PayloadDecryptionFailed)?;
    cipher
        .decrypt(Nonce::from_slice(&gcm_nonce_bytes), ciphertext)
        .map_err(|_| ApiError::PayloadDecryptionFailed)
}

pub(crate) fn required_header(
    resp: &reqwest::Response,
    name: &'static str,
) -> Result<String, ApiError> {
    let value = resp
        .headers()
        .get(name)
        .ok_or(ApiError::MissingResponseHeader { header: name })?;
    let text = value
        .to_str()
        .map_err(|err| ApiError::InvalidResponseHeader {
            header: name,
            detail: err.to_string(),
        })?;
    Ok(text.trim().to_string())
}

fn optional_header(resp: &reqwest::Response, name: &'static str) -> Option<String> {
    resp.headers()
        .get(name)
        .and_then(|value| value.to_str().ok())
        .map(|text| text.trim().to_string())
        .filter(|text| !text.is_empty())
}

pub(crate) fn decode_fixed<const N: usize>(
    encoded: &str,
    header: &'static str,
) -> Result<[u8; N], ApiError> {
    let raw =
        URL_SAFE_NO_PAD
            .decode(encoded.trim())
            .map_err(|err| ApiError::InvalidResponseHeader {
                header,
                detail: format!("invalid Base64URL: {err}"),
            })?;
    if raw.len() != N {
        return Err(ApiError::InvalidResponseHeader {
            header,
            detail: format!("expected {N} bytes, got {}", raw.len()),
        });
    }
    let mut out = [0u8; N];
    out.copy_from_slice(&raw);
    Ok(out)
}

pub(crate) async fn map_rejected(endpoint: &'static str, resp: reqwest::Response) -> ApiError {
    let http_status = resp.status().as_u16();
    let code = resp
        .json::<CoreApiResponse<serde_json::Value>>()
        .await
        .ok()
        .map(|body| body.code);
    ApiError::CoreRejected {
        endpoint,
        http_status,
        code,
    }
}

async fn map_signed_rejected(
    endpoint: &'static str,
    identity: &DeviceIdentity,
    resp: reqwest::Response,
) -> ApiError {
    let http_status = resp.status().as_u16();
    let server_pub = optional_header(&resp, HEADER_SERVER_PUBKEY);
    let gcm_nonce = optional_header(&resp, HEADER_NONCE);

    let Ok(body_bytes) = resp.bytes().await else {
        return ApiError::CoreRejected {
            endpoint,
            http_status,
            code: None,
        };
    };

    let json_bytes = match (server_pub, gcm_nonce) {
        (Some(sp), Some(nonce)) => match decrypt_s2c_payload(identity, &sp, &nonce, &body_bytes) {
            Ok(plain) => plain,
            Err(_) => {
                return ApiError::CoreRejected {
                    endpoint,
                    http_status,
                    code: None,
                };
            }
        },
        _ => body_bytes.to_vec(),
    };

    let code = serde_json::from_slice::<CoreApiResponse<serde_json::Value>>(&json_bytes)
        .ok()
        .map(|body| body.code);
    ApiError::CoreRejected {
        endpoint,
        http_status,
        code,
    }
}
