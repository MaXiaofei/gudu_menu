CREATE TABLE IF NOT EXISTS recipe_route_run (
 run_id VARCHAR(36) PRIMARY KEY,
 phase VARCHAR(8) NOT NULL UNIQUE,
 fingerprint CHAR(64) NOT NULL,
 switch_epoch BIGINT NOT NULL,
 eval_expiry BIGINT NOT NULL,
 route_expiry BIGINT NOT NULL,
 max_attempts INT NOT NULL,
 state VARCHAR(16) NOT NULL
);
CREATE TABLE IF NOT EXISTS recipe_route_attempt (
 attempt VARCHAR(36) PRIMARY KEY,
 run_id VARCHAR(36) NOT NULL,
 question_id VARCHAR(32) NOT NULL,
 question_hash CHAR(64) NOT NULL,
 state VARCHAR(16) NOT NULL,
 input_rate BIGINT NOT NULL,
 output_rate BIGINT NOT NULL,
 input_tokens INT NULL,
 output_tokens INT NULL,
 UNIQUE KEY uq_route_question(run_id,question_id)
);
CREATE TABLE IF NOT EXISTS recipe_route_frozen (
 run_id VARCHAR(36) NOT NULL,
 question_id VARCHAR(32) NOT NULL,
 question_hash CHAR(64) NOT NULL,
 PRIMARY KEY(run_id,question_id)
);
