-- 业务库。只记录版本与凭证，不复制家庭原文。新记录由业务事务登记。
CREATE TABLE IF NOT EXISTS recipe_sync (
 dish_id BIGINT PRIMARY KEY,
 revision BIGINT NOT NULL DEFAULT 1,
 active_rev BIGINT NOT NULL DEFAULT 0,
 digest CHAR(64),
 state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 attempts INT NOT NULL DEFAULT 0,
 resume_at BIGINT NOT NULL DEFAULT 0,
 error_code VARCHAR(32), batch_id VARCHAR(36),
 INDEX recipe_pending (state,resume_at,dish_id)
);
CREATE TABLE IF NOT EXISTS recipe_worker (
 id INT PRIMARY KEY, owner VARCHAR(36), lease_until BIGINT NOT NULL DEFAULT 0,
 upper_id BIGINT NOT NULL DEFAULT 0, cursor_id BIGINT NOT NULL DEFAULT 0,
 audit_id BIGINT NOT NULL DEFAULT 0, total INT NOT NULL DEFAULT 0,
 running INT NOT NULL DEFAULT 0, batch_id VARCHAR(36)
);
INSERT INTO recipe_worker(id) SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM recipe_worker WHERE id=1);
-- 缺省无外发授权。PUBLIC/QUERY/EVAL 以 0 为主体，FAMILY 按具体家庭授权。
CREATE TABLE IF NOT EXISTS recipe_cloud_grant (
 purpose VARCHAR(16) NOT NULL, subject_id BIGINT NOT NULL,
 expires_at BIGINT NOT NULL, PRIMARY KEY(purpose,subject_id)
);
CREATE TABLE IF NOT EXISTS recipe_month (
 month_key CHAR(7) PRIMARY KEY, spent BIGINT NOT NULL DEFAULT 0,
 reserved BIGINT NOT NULL DEFAULT 0, warned INT NOT NULL DEFAULT 0, blocked INT NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS recipe_charge (
 attempt VARCHAR(36) PRIMARY KEY, month_key CHAR(7) NOT NULL, billed_on DATE NOT NULL,
 purpose VARCHAR(32) NOT NULL, space_id VARCHAR(128) NOT NULL, rate_nano BIGINT NOT NULL,
 reserved BIGINT NOT NULL, actual BIGINT, tokens INT, created_ms BIGINT NOT NULL,
 sync_id BIGINT, INDEX recipe_unsettled(sync_id,actual), INDEX recipe_daily(billed_on,actual)
);
CREATE TABLE IF NOT EXISTS recipe_eval (
 id VARCHAR(36) PRIMARY KEY, operator_id BIGINT NOT NULL, fingerprint CHAR(64) NOT NULL,
 expires_at BIGINT NOT NULL, status VARCHAR(24) NOT NULL, report TEXT
);
