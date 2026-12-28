-- 本表不保存菜谱正文，候选只能通过当前有效草稿读取。
CREATE TABLE IF NOT EXISTS recipe_draft_proof (
    family_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    proof_id VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    PRIMARY KEY (family_id, proof_id),
    INDEX idx_proof_draft (family_id, draft_id, revision, state),
    INDEX idx_proof_account (account_id, profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
