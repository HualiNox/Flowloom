use agent_core::{IpcAddr, IpcRequest, IpcResponse, TagOperation};
use thiserror::Error;

use crate::args::TagAction;
use crate::ipc::{IpcClientError, send_request};

/// `flowloom tag` 子命令执行错误。
#[derive(Debug, Error)]
pub enum TagError {
    /// 本地 IPC 通信失败。
    #[error(transparent)]
    Ipc(#[from] IpcClientError),

    /// 守护进程返回标签修改失败。
    #[error("{0}")]
    Failed(String),

    /// 守护进程返回与标签更新请求不匹配的响应类型。
    #[error("unexpected IPC response: {0}")]
    UnexpectedResponse(String),
}

/// 执行 `flowloom tag`：通过 IPC 通知 `flowloomd` 增加、删除或整体替换设备标签。
pub async fn execute(addr: &IpcAddr, action: TagAction) -> Result<(), TagError> {
    let clear = matches!(action, TagAction::Set { clear: true, .. });
    let (op, sent_tags) = match action {
        TagAction::Add { tags } => (TagOperation::Add, tags),
        TagAction::Remove { tags } => (TagOperation::Remove, tags),
        TagAction::Set { tags, clear } => {
            (TagOperation::Replace, if clear { Vec::new() } else { tags })
        }
    };

    let req = IpcRequest::UpdateTags {
        op,
        tags: sent_tags.clone(),
    };
    match send_request(addr, &req).await? {
        IpcResponse::TagsUpdated { tags, changed } => {
            let effective_changed = if op == TagOperation::Remove && changed.is_empty() {
                &sent_tags
            } else {
                &changed
            };
            println!(
                "{}",
                format_tag_update_message(op, clear, &tags, effective_changed)
            );
            Ok(())
        }
        IpcResponse::Error { error } => Err(TagError::Failed(error)),
        other => Err(TagError::UnexpectedResponse(format!("{other:?}"))),
    }
}

fn tag_noun(count: usize) -> &'static str {
    if count == 1 { "tag" } else { "tags" }
}

fn format_tag_update_message(
    op: TagOperation,
    clear: bool,
    tags: &[String],
    changed: &[String],
) -> String {
    match op {
        TagOperation::Add => {
            if changed.is_empty() {
                format!("Tags unchanged (current: {})", tags.join(", "))
            } else {
                let noun = tag_noun(changed.len());
                if changed.len() == tags.len() {
                    format!("Added {noun}: {}", changed.join(", "))
                } else {
                    format!(
                        "Added {noun}: {} (current: {})",
                        changed.join(", "),
                        tags.join(", ")
                    )
                }
            }
        }
        TagOperation::Remove => {
            let noun = tag_noun(changed.len());
            if tags.is_empty() {
                format!("Removed {noun}: {} (no tags remaining)", changed.join(", "))
            } else {
                format!(
                    "Removed {noun}: {} (remaining: {})",
                    changed.join(", "),
                    tags.join(", ")
                )
            }
        }
        TagOperation::Replace => {
            if clear || tags.is_empty() {
                "Cleared all tags".to_string()
            } else {
                let noun = tag_noun(tags.len());
                format!("Set {noun}: {}", tags.join(", "))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn s(items: &[&str]) -> Vec<String> {
        items.iter().map(|item| (*item).to_string()).collect()
    }

    #[test]
    fn formats_idiomatic_tag_messages() {
        assert_eq!(
            format_tag_update_message(
                TagOperation::Add,
                false,
                &s(&["agent", "test"]),
                &s(&["agent", "test"]),
            ),
            "Added tags: agent, test"
        );
        assert_eq!(
            format_tag_update_message(
                TagOperation::Add,
                false,
                &s(&["agent", "test", "gpu"]),
                &s(&["gpu"]),
            ),
            "Added tag: gpu (current: agent, test, gpu)"
        );
        assert_eq!(
            format_tag_update_message(TagOperation::Add, false, &s(&["agent", "test"]), &[]),
            "Tags unchanged (current: agent, test)"
        );

        assert_eq!(
            format_tag_update_message(
                TagOperation::Remove,
                false,
                &s(&["gpu"]),
                &s(&["agent", "test"]),
            ),
            "Removed tags: agent, test (remaining: gpu)"
        );
        assert_eq!(
            format_tag_update_message(TagOperation::Remove, false, &[], &s(&["gpu"])),
            "Removed tag: gpu (no tags remaining)"
        );

        assert_eq!(
            format_tag_update_message(
                TagOperation::Replace,
                false,
                &s(&["canary", "arm64"]),
                &s(&["canary", "arm64"]),
            ),
            "Set tags: canary, arm64"
        );
        assert_eq!(
            format_tag_update_message(
                TagOperation::Replace,
                false,
                &s(&["canary"]),
                &s(&["canary"]),
            ),
            "Set tag: canary"
        );
        assert_eq!(
            format_tag_update_message(TagOperation::Replace, true, &[], &[]),
            "Cleared all tags"
        );
    }
}
