-- 旧调用没有批次。四列与索引使用同一原子 DDL 添加。
SET @has_batch := (SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'recipe_charge' AND COLUMN_NAME = 'batch_id');
SET @charge_sql := IF(@has_batch=0,
 'ALTER TABLE recipe_charge ADD COLUMN batch_id VARCHAR(36) NULL, ADD COLUMN target_rev BIGINT NULL, ADD COLUMN consent_version BIGINT NULL, ADD COLUMN input_hash CHAR(64) NULL, ADD INDEX recipe_charge_batch(batch_id,sync_id)',
 'SELECT 1');
PREPARE charge_statement FROM @charge_sql;
EXECUTE charge_statement;
DEALLOCATE PREPARE charge_statement;

-- 明确未发送的预留仍保留批次、授权版本和输入摘要，但不计入调用次数。
SET @has_cancelled := (SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'recipe_charge' AND COLUMN_NAME = 'cancelled');
SET @cancel_sql := IF(@has_cancelled=0,
 'ALTER TABLE recipe_charge ADD COLUMN cancelled BOOLEAN NOT NULL DEFAULT FALSE',
 'SELECT 1');
PREPARE cancel_statement FROM @cancel_sql;
EXECUTE cancel_statement;
DEALLOCATE PREPARE cancel_statement;
