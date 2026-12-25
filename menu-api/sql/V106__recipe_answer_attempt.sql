CREATE TABLE IF NOT EXISTS recipe_answer_run (
 run_id VARCHAR(36) PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS recipe_answer_attempt (
 attempt VARCHAR(36) PRIMARY KEY,
 run_id VARCHAR(36) NOT NULL,
 phase VARCHAR(8) NOT NULL,
 question_id VARCHAR(3) NOT NULL,
 round_no INT NOT NULL,
 question_hash CHAR(64) NOT NULL,
 state VARCHAR(12) NOT NULL,
 input_nano_per_token BIGINT NOT NULL DEFAULT 200,
 output_nano_per_token BIGINT NOT NULL DEFAULT 800,
 input_tokens INT,
 output_tokens INT,
 UNIQUE (run_id,phase,question_id,round_no),
 INDEX recipe_answer_state (run_id,state)
);
