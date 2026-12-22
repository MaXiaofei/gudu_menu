CREATE TABLE IF NOT EXISTS recipe_migration (
 id VARCHAR(36) PRIMARY KEY, family_id BIGINT, consent_version BIGINT NOT NULL,
 operator_id BIGINT NOT NULL, fingerprint CHAR(64) NOT NULL,
 space_id VARCHAR(128) NOT NULL, token_hash CHAR(64), expires_at BIGINT NOT NULL,
 upper_id BIGINT NOT NULL, total INT NOT NULL DEFAULT 0,
 max_nano BIGINT NOT NULL DEFAULT 0, max_attempts INT NOT NULL DEFAULT 0,
 rate_nano BIGINT NOT NULL, status VARCHAR(24) NOT NULL,
 cursor_id BIGINT NOT NULL DEFAULT 0, round_no INT NOT NULL DEFAULT 0,
 reason VARCHAR(32), INDEX recipe_migration_scope(family_id,consent_version,status)
);
CREATE TABLE IF NOT EXISTS recipe_migration_item (
 batch_id VARCHAR(36) NOT NULL, dish_id BIGINT NOT NULL,
 target_rev BIGINT NOT NULL, source_hash CHAR(64) NOT NULL,
 old_hash CHAR(64) NOT NULL, chunks_hash CHAR(64) NOT NULL,
 requests INT NOT NULL, status VARCHAR(24) NOT NULL, reason VARCHAR(32),
 PRIMARY KEY(batch_id,dish_id), INDEX recipe_migration_pending(batch_id,status,dish_id)
);
