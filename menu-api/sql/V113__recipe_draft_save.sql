-- 草稿转正式菜谱：只保存编号，不重复保存正文。草稿删除不删除正式菜谱。
CREATE TABLE IF NOT EXISTS recipe_draft_save (
    family_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    draft_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    dish_id BIGINT NOT NULL,
    PRIMARY KEY (family_id, draft_id, revision),
    INDEX idx_draft_save_account (account_id, profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
