use reqwest::Method;
use serde::{Deserialize, Serialize};

use crate::api::client::send_signed_json;
use crate::api::error::{ApiError, code};
use crate::api::metadata::update_metadata;
use crate::device::{DeviceMetadata, SystemSnapshot};
use crate::identity::DeviceIdentity;

const HEARTBEAT_ENDPOINT: &str = "/api/v1/agent/heartbeat";

#[derive(Serialize)]
struct CoreHeartbeatBody<'a> {
    fingerprint: &'a str,
    snapshot: &'a SystemSnapshot,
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

/// 发送一次设备心跳（附带系统状态快照）；若 Core 返回 `FINGERPRINT_MISMATCH`，自动向 Core 上报最新设备信息。
pub async fn send_heartbeat_or_update(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
    tags: &[String],
    snapshot: &SystemSnapshot,
) -> Result<HeartbeatOutcome, ApiError> {
    let metadata = DeviceMetadata::collect(tags)?;
    let fingerprint = metadata.fingerprint();

    match send_heartbeat(http, core_url, identity, &fingerprint, snapshot).await {
        Ok(()) => Ok(HeartbeatOutcome::Alive),
        Err(ref err) if err.is_core_code(code::FINGERPRINT_MISMATCH) => {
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
    snapshot: &SystemSnapshot,
) -> Result<(), ApiError> {
    let body = CoreHeartbeatBody {
        fingerprint,
        snapshot,
    };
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
        return Err(ApiError::InvalidCoreResponse {
            endpoint: HEARTBEAT_ENDPOINT,
            detail: format!(
                "heartbeat agentId '{}' does not match local Ed25519 public key",
                data.agent_id
            ),
        });
    }
    Ok(())
}
