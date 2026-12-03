use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use reqwest::Method;
use serde::{Deserialize, Serialize};

use crate::api::client::{
    CoreApiResponse, HEADER_AGENT_ID, HEADER_EPHEMERAL_PUBKEY, HEADER_NONCE, HEADER_SERVER_PUBKEY,
    HEADER_TIMESTAMP, decrypt_s2c_payload, map_rejected, random_nonce_b64, required_header,
    send_signed_json, unix_timestamp_secs,
};
use crate::api::error::{ApiError, code};
use crate::device::DeviceMetadata;
use crate::identity::DeviceIdentity;

const REGISTER_ENDPOINT: &str = "/api/v1/agent/register";
const CONFIRM_ENDPOINT: &str = "/api/v1/agent/register/confirm";
const MAX_TOKEN_LENGTH: usize = 128;

#[derive(Serialize)]
struct CoreRegisterBody<'a> {
    token: &'a str,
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

#[derive(Deserialize)]
struct CoreRegisterData {
    challenge: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CoreConfirmData {
    agent_id: String,
}

/// 校验一次性注册 Token 的基本格式（与 Core `AgentService` 规则保持一致）。
pub fn validate_token(token: &str) -> Result<&str, ApiError> {
    if token.is_empty() {
        return Err(ApiError::InvalidToken("token must not be empty"));
    }
    if token.len() > MAX_TOKEN_LENGTH {
        return Err(ApiError::InvalidToken("token exceeds 128 characters"));
    }
    if token.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return Err(ApiError::InvalidToken(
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
) -> Result<String, ApiError> {
    validate_token(token)?;
    let metadata = DeviceMetadata::collect(tags)?;

    let register_url = format!("{core_url}{REGISTER_ENDPOINT}");
    let ed_pub_b64 = identity.ed25519_public_key_b64();
    let x_pub_b64 = identity.x25519_public_key_b64();
    let req_nonce_b64 = random_nonce_b64();
    let timestamp = unix_timestamp_secs().to_string();

    let reg_resp = http
        .post(&register_url)
        .header(HEADER_AGENT_ID, &ed_pub_b64)
        .header(HEADER_EPHEMERAL_PUBKEY, &x_pub_b64)
        .header(HEADER_TIMESTAMP, &timestamp)
        .header(HEADER_NONCE, &req_nonce_b64)
        .json(&CoreRegisterBody { token })
        .send()
        .await?;

    if !reg_resp.status().is_success() {
        return Err(map_rejected(REGISTER_ENDPOINT, reg_resp).await);
    }

    let server_pub_header = required_header(&reg_resp, HEADER_SERVER_PUBKEY)?;
    let gcm_nonce_header = required_header(&reg_resp, HEADER_NONCE)?;

    let reg_api: CoreApiResponse<CoreRegisterData> =
        reg_resp
            .json()
            .await
            .map_err(|err| ApiError::InvalidCoreResponse {
                endpoint: REGISTER_ENDPOINT,
                detail: err.to_string(),
            })?;

    if reg_api.code != code::OK {
        return Err(ApiError::CoreRejected {
            endpoint: REGISTER_ENDPOINT,
            http_status: 200,
            code: Some(reg_api.code),
        });
    }

    let reg_data = reg_api.data.ok_or_else(|| ApiError::InvalidCoreResponse {
        endpoint: REGISTER_ENDPOINT,
        detail: "missing 'data' field in response".to_string(),
    })?;

    let plaintext_challenge = decrypt_challenge(
        identity,
        &server_pub_header,
        &gcm_nonce_header,
        &reg_data.challenge,
    )?;

    let confirm_body = CoreConfirmBody {
        challenge: &plaintext_challenge,
        hostname: metadata.hostname.as_deref(),
        tag: metadata.tag.as_deref(),
        agent_version: metadata.agent_version,
        os: metadata.os,
        arch: metadata.arch,
    };
    let confirm_data: CoreConfirmData = send_signed_json(
        http,
        Method::POST,
        core_url,
        CONFIRM_ENDPOINT,
        identity,
        &confirm_body,
    )
    .await?;

    if confirm_data.agent_id != ed_pub_b64 {
        return Err(ApiError::InvalidCoreResponse {
            endpoint: CONFIRM_ENDPOINT,
            detail: format!(
                "confirmed agentId '{}' does not match local Ed25519 public key",
                confirm_data.agent_id
            ),
        });
    }

    Ok(confirm_data.agent_id)
}

/// 解密 Core `/register` 下发的 Base64URL 编码 AES-256-GCM 挑战密文。
fn decrypt_challenge(
    identity: &DeviceIdentity,
    server_pub_b64: &str,
    gcm_nonce_b64: &str,
    ciphertext_b64: &str,
) -> Result<String, ApiError> {
    let ciphertext = URL_SAFE_NO_PAD
        .decode(ciphertext_b64.trim())
        .map_err(|err| ApiError::InvalidCoreResponse {
            endpoint: REGISTER_ENDPOINT,
            detail: format!("invalid challenge ciphertext encoding: {err}"),
        })?;

    let plaintext = decrypt_s2c_payload(identity, server_pub_b64, gcm_nonce_b64, &ciphertext)?;
    String::from_utf8(plaintext).map_err(|_| ApiError::InvalidChallengeUtf8)
}
