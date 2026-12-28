-- Only objects created by a day action have a row. An edit consumes it.
CREATE TABLE IF NOT EXISTS recipe_day_undo_guard (
    family_id BIGINT NOT NULL,
    object_kind VARCHAR(8) NOT NULL,
    object_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    expires_ms BIGINT NOT NULL,
    PRIMARY KEY (family_id, object_kind, object_id),
    INDEX day_guard_expiry (family_id, expires_ms)
);
