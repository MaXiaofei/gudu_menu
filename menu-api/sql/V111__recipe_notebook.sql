CREATE TABLE IF NOT EXISTS recipe_personal_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    family_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    category VARCHAR(24) NOT NULL,
    state VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    body MEDIUMTEXT,
    approver_id BIGINT,
    UNIQUE (family_id,account_id,request_id),
    INDEX idx_personal_visible (family_id,state,id),
    INDEX idx_personal_cleanup (account_id,profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS recipe_family_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    family_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    category VARCHAR(24) NOT NULL,
    state VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    body MEDIUMTEXT,
    approver_id BIGINT,
    UNIQUE (family_id,account_id,request_id),
    INDEX idx_shared_visible (family_id,state,id),
    INDEX idx_shared_cleanup (account_id,profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS recipe_creation_draft (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    family_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    profile_id BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    category VARCHAR(24) NOT NULL,
    state VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    body MEDIUMTEXT,
    approver_id BIGINT,
    UNIQUE (family_id,account_id,request_id),
    INDEX idx_creation_visible (family_id,state,id),
    INDEX idx_creation_cleanup (account_id,profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
