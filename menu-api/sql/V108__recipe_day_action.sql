-- One current revision per task and action. Superseded revisions cannot be submitted.
CREATE TABLE IF NOT EXISTS recipe_day_action (
 family_id BIGINT NOT NULL,
 account_id BIGINT NOT NULL,
 member_id BIGINT NOT NULL,
 task_id BIGINT NOT NULL,
 action_kind VARCHAR(12) NOT NULL,
 revision INT NOT NULL,
 gate_version BIGINT NOT NULL,
 source_hash CHAR(64) NOT NULL,
 payload TEXT,
 state VARCHAR(12) NOT NULL,
 expires_ms BIGINT NOT NULL,
 confirm_key CHAR(64),
 undo_key CHAR(64),
 undo_ticket VARCHAR(36),
 result_data TEXT,
 result_ids TEXT,
 PRIMARY KEY(family_id,account_id,member_id,task_id,action_kind),
 INDEX day_action_expiry(family_id,account_id,member_id,expires_ms)
);
-- Share one compare-and-set counter across tasks and members targeting the same list.
CREATE TABLE IF NOT EXISTS recipe_day_target (
 family_id BIGINT NOT NULL,
 list_id BIGINT NOT NULL,
 revision BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(family_id,list_id)
);
