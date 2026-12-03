use reqwest::Method;
use serde::Serialize;

use crate::api::client::send_signed_json;
use crate::api::error::ApiError;
use crate::device::DeviceMetadata;
use crate::identity::DeviceIdentity;

const METADATA_ENDPOINT: &str = "/api/v1/agent/metadata";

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

/// 向 Flowloom Core 同步最新设备元数据（`PUT /api/v1/agent/metadata`）。
pub(crate) async fn update_metadata(
    http: &reqwest::Client,
    core_url: &str,
    identity: &DeviceIdentity,
    metadata: &DeviceMetadata,
) -> Result<(), ApiError> {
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
