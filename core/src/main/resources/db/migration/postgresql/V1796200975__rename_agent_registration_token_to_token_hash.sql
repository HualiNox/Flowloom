-- 将 agent_registration.token 重命名为 token_hash，改为存储 SHA-256 十六进制摘要（64 位）
ALTER TABLE agent_registration
    RENAME COLUMN token TO token_hash;

UPDATE agent_registration
SET token_hash = ENCODE(SHA256(CONVERT_TO(token_hash, 'UTF8')), 'hex');

ALTER TABLE agent_registration
    ALTER COLUMN token_hash TYPE VARCHAR(64);
