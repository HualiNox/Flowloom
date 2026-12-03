use reqwest::Method;
use serde::{Deserialize, Serialize};

use crate::error::RegistrationError;
use crate::identity::DeviceIdentity;
use crate::register::{DeviceMetadata, send_signed_json};

const HEARTBEAT_ENDPOINT: &str = "/api/v1/agent/heartbeat";
const METADATA_ENDPOINT: &str = "/api/v1/agent/metadata";
const FINGERPRINT_MISMATCH_CODE: &str = "FINGERPRINT_MISMATCH";

#[derive(Serialize)]
struct CoreHeartbeatBody<'a> {
    fingerprint: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CoreUpdateMetadataBody<'a> {
    #[serde(skip_serializing_if = "Option::is_none")]
    hostname: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    tag: Option<&'a str>,
    agent_version: &'a str,
    os: &'a str,
    arch: &'a str,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CoreHeartbeatData {
    agent_id: String,
}

/// 单次心跳执行结果。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HeartbeatOutcome {
    /// 指纹校验一致，心跳成功。
    Alive,
    /// 指纹不一致，已自动向 Core 重新同步设备元数据。
    MetadataUpdated,
}

/// 发送一次设备心跳；若 Core 返回 `FINGERPRINT_MISMATCH`，自动向 Core 上报最新设备信息。
pub async fn send_heartbeat_or_update(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
    tags: &[String],
) -> Result<HeartbeatOutcome, RegistrationError> {
    let metadata = DeviceMetadata::collect(tags)?;
    let fingerprint = metadata.fingerprint();

    match send_heartbeat(http, core_url, identity, &fingerprint).await {
        Ok(()) => Ok(HeartbeatOutcome::Alive),
        Err(RegistrationError::CoreRejected {
            code: Some(ref code), ..
        }) if code == FINGERPRINT_MISMATCH_CODE => {
            tracing::info!(
                core_url = %core_url,
                fingerprint = %fingerprint,
                "device fingerprint mismatch reported by Core, syncing device metadata"
            );
            update_metadata(http, core_url, identity, &metadata).await?;
            Ok(HeartbeatOutcome::MetadataUpdated)
        }
        Err(err) => Err(err),
    }
}

async fn send_heartbeat(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
    fingerprint: &str,
) -> Result<(), RegistrationError> {
    let body = CoreHeartbeatBody { fingerprint };
    let data: CoreHeartbeatData = send_signed_json(
        http,
        Method::POST,
        core_url,
        HEARTBEAT_ENDPOINT,
        identity,
        &body,
    )
    .await?;

    let expected_agent_id = identity.ed25519_public_key_b64();
    if data.agent_id != expected_agent_id {
        return Err(RegistrationError::InvalidCoreResponse {
            endpoint: HEARTBEAT_ENDPOINT,
            detail: format!(
                "heartbeat agentId '{}' does not match local Ed25519 public key",
                data.agent_id
            ),
        });
    }
    Ok(())
}

async fn update_metadata(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
    metadata: &DeviceMetadata,
) -> Result<(), RegistrationError> {
    let body = CoreUpdateMetadataBody {
        hostname: metadata.hostname.as_deref(),
        tag: metadata.tag.as_deref(),
        agent_version: metadata.agent_version,
        os: metadata.os,
        arch: metadata.arch,
    };
    let _: serde_json::Value = send_signed_json(
        http,
        Method::PUT,
        core_url,
        METADATA_ENDPOINT,
        identity,
        &body,
    )
    .await?;
    Ok(())
}
