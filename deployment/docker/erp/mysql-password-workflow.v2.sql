-- MaxKey V2 元数据增量；只能由发布账号执行。历史改密时间保持未知，不回填当前时间。
DELIMITER $$
DROP PROCEDURE IF EXISTS voion_add_password_column$$
CREATE PROCEDURE voion_add_password_column(IN tab VARCHAR(64), IN col VARCHAR(64), IN definition TEXT)
BEGIN
 IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=tab AND column_name=col) THEN
  SET @ddl=CONCAT('ALTER TABLE `',tab,'` ADD COLUMN `',col,'` ',definition);
  PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
 END IF;
END$$
DELIMITER ;
CALL voion_add_password_column('mxk_voion_migration','password_changed_at','datetime(6) NULL');
CALL voion_add_password_column('mxk_voion_migration','password_time_origin',"varchar(32) NOT NULL DEFAULT 'UNKNOWN'");
CALL voion_add_password_column('mxk_voion_migration','source_instance_id','varchar(36) NULL');
CALL voion_add_password_column('mxk_voion_migration','last_password_operation_id','varchar(36) NULL');
CALL voion_add_password_column('mxk_voion_operation','password_changed_at','datetime(6) NULL');
CALL voion_add_password_column('mxk_voion_operation','action_type','varchar(32) NULL');
CALL voion_add_password_column('mxk_voion_operation','identity_json','text NULL');
DROP PROCEDURE voion_add_password_column;
CREATE TABLE IF NOT EXISTS mxk_voion_password_event (
 event_id varchar(36) NOT NULL PRIMARY KEY, operation_id varchar(36) NOT NULL,
 source_id varchar(80) NOT NULL, source_instance_id varchar(36) NOT NULL,
 source_row_id bigint NOT NULL, account_id varchar(36) NOT NULL, user_id varchar(45) NOT NULL,
 username varchar(100) NOT NULL, credential_version bigint NOT NULL,
 password_changed_at datetime(6) NOT NULL, password_time_origin varchar(32) NOT NULL,
 action_type varchar(32) NOT NULL, schema_version int NOT NULL DEFAULT 2,
 created_at datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), acknowledged_at datetime(6) NULL,
 UNIQUE KEY uq_password_event_operation(operation_id), KEY ix_password_event_source(source_id,acknowledged_at,created_at));
CREATE TABLE IF NOT EXISTS mxk_voion_password_baseline (
 source_id varchar(80) NOT NULL, source_history_id bigint NOT NULL, user_id varchar(45) NOT NULL,
 password_hash varchar(500) NOT NULL, changed_at datetime(6) NULL,
 PRIMARY KEY(source_id,source_history_id,user_id), KEY ix_password_baseline(user_id,source_history_id));
