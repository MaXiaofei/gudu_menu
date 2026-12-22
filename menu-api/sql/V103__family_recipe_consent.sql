CREATE TABLE IF NOT EXISTS family_recipe_consent (
  family_id BIGINT PRIMARY KEY,
  version BIGINT NOT NULL,
  owner_id BIGINT NOT NULL,
  notice_version VARCHAR(40) NOT NULL,
  enabled BOOLEAN NOT NULL,
  expires_at DATETIME NOT NULL
);
CREATE TABLE IF NOT EXISTS family_recipe_consent_audit (
  family_id BIGINT NOT NULL,
  version BIGINT NOT NULL,
  action VARCHAR(32) NOT NULL,
  actor_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (family_id, version, action)
);
CREATE TABLE IF NOT EXISTS family_recipe_cleanup (
  family_id BIGINT NOT NULL,
  version BIGINT NOT NULL,
  done BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (family_id, version)
);
CREATE TABLE IF NOT EXISTS family_recipe_challenge (
  token_hash VARCHAR(64) PRIMARY KEY,
  session_hash VARCHAR(64) NOT NULL,
  family_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  version BIGINT NOT NULL,
  expires_at DATETIME NOT NULL
);
