-- 将注册握手挑战状态合并到 agent_registration 表，移除服务端内存 pendingChallenges Map
-- `agent_id`: 当前绑定本次注册挑战的 Agent 32 字节 Ed25519 公钥（Base64URL），confirm 核销后清空
-- `challenge`: 当前握手阶段生成的明文挑战串，confirm 核销后清空
ALTER TABLE agent_registration
    ADD COLUMN IF NOT EXISTS agent_id  VARCHAR(64),
    ADD COLUMN IF NOT EXISTS challenge VARCHAR(128);

-- 加速 /register/confirm 按 agent_id 查询未核销挑战，以及 /register 清理同一 agent_id 的旧挑战
CREATE INDEX IF NOT EXISTS idx_agent_registration_pending_agent_id
    ON agent_registration (agent_id)
    WHERE NOT used AND agent_id IS NOT NULL;
