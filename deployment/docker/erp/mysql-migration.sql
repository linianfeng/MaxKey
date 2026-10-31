-- 在 MaxKey MySQL 数据库执行；不修改已有用户和权限。
CREATE TABLE IF NOT EXISTS mxk_voion_migration (
    source_id varchar(80) NOT NULL,
    source_row_id bigint NOT NULL,
    account_id varchar(36) NOT NULL,
    user_id varchar(45) NOT NULL,
    username varchar(100) NOT NULL,
    inst_id varchar(45) NOT NULL,
    operation_id varchar(36) NOT NULL,
    phase varchar(30) NOT NULL,
    credential_version bigint NOT NULL DEFAULT 1,
    created_at datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at datetime NULL,
    PRIMARY KEY (source_id, source_row_id),
    UNIQUE KEY uq_voion_user (user_id),
    UNIQUE KEY uq_voion_name (inst_id, username),
    UNIQUE KEY uq_voion_operation (operation_id)
);
CREATE TABLE IF NOT EXISTS mxk_voion_operation (
    operation_id varchar(36) NOT NULL PRIMARY KEY,
    user_id varchar(45) NOT NULL,
    request_digest varchar(64) NOT NULL,
    result_code varchar(40) NOT NULL,
    credential_version bigint NOT NULL,
    created_at datetime NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS mxk_voion_nonce (
    nonce varchar(80) NOT NULL PRIMARY KEY,
    created_at datetime NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS mxk_voion_attempt (
    username varchar(100) NOT NULL,
    inst_id varchar(45) NOT NULL,
    failures int NOT NULL DEFAULT 0,
    last_failure datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (inst_id, username)
);
CREATE TABLE IF NOT EXISTS mxk_voion_password_history (
    user_id varchar(45) NOT NULL,
    version bigint NOT NULL,
    password_hash varchar(500) NOT NULL,
    PRIMARY KEY (user_id, version)
);
