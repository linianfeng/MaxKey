-- 只读预检，在 DBA 已确认的 ERP ORM 主库执行；不输出密码、哈希或连接串。
SET NOCOUNT ON;
SELECT DB_NAME() database_name,
 OBJECT_ID('dbo.voion_maxkey_source','U') source_table,
 OBJECT_ID('dbo.voion_maxkey_auth_operation','U') operation_table,
 OBJECT_ID('dbo.voion_maxkey_event_inbox','U') inbox_table,
 OBJECT_ID('dbo.voion_maxkey_event_quarantine','U') quarantine_table,
 OBJECT_ID('dbo.tr_voion_maxkey_session_guard','TR') session_guard,
 COL_LENGTH('dbo.SSO_Session','MaxKeyCredentialVersion') session_version_column;
IF OBJECT_ID('dbo.voion_maxkey_source','U') IS NOT NULL
 SELECT source_id,source_instance_id,enrolled_at FROM dbo.voion_maxkey_source;
SELECT user_name,COUNT(*) duplicate_count FROM dbo.pass_hd GROUP BY user_name HAVING COUNT(*)>1;
SELECT idno,COUNT(*) duplicate_count FROM dbo.pass_hd WHERE NULLIF(LTRIM(RTRIM(idno)),'') IS NOT NULL GROUP BY idno HAVING COUNT(*)>1;
IF OBJECT_ID('dbo.voion_maxkey_migration','U') IS NOT NULL AND COL_LENGTH('dbo.voion_maxkey_migration','password_changed_at') IS NOT NULL
 SELECT source_id,migration_state,password_time_origin,COUNT(*) account_count,
 SUM(CASE WHEN password_changed_at IS NULL THEN 1 ELSE 0 END) unknown_time_count
 FROM dbo.voion_maxkey_migration GROUP BY source_id,migration_state,password_time_origin;
-- 简单筛查可疑历史格式。Java 的成本/字节规则是最终检查，预检不能代替真实迁移验证。
IF OBJECT_ID('dbo.sys_password_history','U') IS NOT NULL
 SELECT user_name,COUNT(*) suspicious_history_count FROM dbo.sys_password_history
 WHERE password_hash IS NULL OR NOT ((LEN(password_hash)=60 AND LEFT(password_hash,4) IN('$2a$','$2b$','$2y$'))
 OR (LEN(password_hash)=32 AND password_hash NOT LIKE '%[^0-9a-fA-F]%') OR (LEN(password_hash)=28 AND RIGHT(password_hash,1)='='))
 GROUP BY user_name;
-- 宿主/桌面版本、真实加密绑定及监控需结合发布清单核对，SQL 不推测这些外部事实。

IF OBJECT_ID('dbo.voion_maxkey_event_quarantine','U') IS NOT NULL
 SELECT event_id,error_code,first_seen_at,last_retry_at FROM dbo.voion_maxkey_event_quarantine WHERE resolved_at IS NULL;
