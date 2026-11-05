-- 在已经部署迁移登记的 ERP 主库执行；不包含数据库连接或业务账号密码。
SET XACT_ABORT ON;
IF OBJECT_ID(N'dbo.pass_hd',N'U') IS NULL OR OBJECT_ID(N'dbo.voion_maxkey_migration',N'U') IS NULL
    THROW 51000,N'请先在正确 ERP 主库完成 V1 迁移登记初始化。',1;
GO
BEGIN TRANSACTION;
IF OBJECT_ID(N'dbo.voion_maxkey_source',N'U') IS NULL
 CREATE TABLE dbo.voion_maxkey_source (
  singleton tinyint NOT NULL PRIMARY KEY CHECK(singleton=1), source_id nvarchar(80) NOT NULL UNIQUE,
  source_instance_id uniqueidentifier NOT NULL UNIQUE, enrolled_at datetime2(6) NOT NULL DEFAULT SYSUTCDATETIME());
IF COL_LENGTH('dbo.voion_maxkey_migration','credential_version') IS NULL
 ALTER TABLE dbo.voion_maxkey_migration ADD credential_version bigint NULL;
IF COL_LENGTH('dbo.voion_maxkey_migration','password_changed_at') IS NULL
 ALTER TABLE dbo.voion_maxkey_migration ADD password_changed_at datetime2(6) NULL;
IF COL_LENGTH('dbo.voion_maxkey_migration','password_time_origin') IS NULL
 ALTER TABLE dbo.voion_maxkey_migration ADD password_time_origin varchar(32) NOT NULL DEFAULT 'UNKNOWN';
IF COL_LENGTH('dbo.voion_maxkey_migration','last_password_operation_id') IS NULL
 ALTER TABLE dbo.voion_maxkey_migration ADD last_password_operation_id uniqueidentifier NULL;
IF OBJECT_ID(N'dbo.voion_maxkey_auth_operation',N'U') IS NULL
 CREATE TABLE dbo.voion_maxkey_auth_operation (
  operation_id uniqueidentifier NOT NULL PRIMARY KEY, source_id nvarchar(80) NOT NULL,
  source_instance_id uniqueidentifier NOT NULL, source_row_id bigint NOT NULL, account_id uniqueidentifier NOT NULL,
  maxkey_user_id varchar(45) NOT NULL, user_name varchar(100) NOT NULL,
  app_code nvarchar(100) NOT NULL, company_id nvarchar(100) NOT NULL, site_code nvarchar(100) NULL,
  input_fingerprint char(64) NOT NULL, fingerprint_key_id varchar(64) NOT NULL,
  bridge_fingerprint char(64) NULL, original_version bigint NULL, result_version bigint NULL,
  password_changed_at datetime2(6) NULL, state varchar(32) NOT NULL DEFAULT 'PREPARED',
  session_id uniqueidentifier NULL, created_at datetime2(6) NOT NULL DEFAULT SYSUTCDATETIME(),
  expires_at datetime2(6) NOT NULL DEFAULT DATEADD(MINUTE,10,SYSUTCDATETIME()),
  completed_at datetime2(6) NULL, error_code varchar(64) NULL, row_version rowversion);
IF NOT EXISTS(SELECT 1 FROM sys.indexes WHERE object_id=OBJECT_ID('dbo.voion_maxkey_auth_operation') AND name='UX_voion_auth_session')
 CREATE UNIQUE INDEX UX_voion_auth_session ON dbo.voion_maxkey_auth_operation(session_id) WHERE session_id IS NOT NULL;
IF OBJECT_ID(N'dbo.voion_maxkey_event_inbox',N'U') IS NULL
 CREATE TABLE dbo.voion_maxkey_event_inbox (
  event_id uniqueidentifier NOT NULL PRIMARY KEY, operation_id uniqueidentifier NOT NULL,
  maxkey_user_id varchar(45) NOT NULL, credential_version bigint NOT NULL,
  applied_at datetime2(6) NOT NULL DEFAULT SYSUTCDATETIME());
-- 会话/审计表由宿主原有初始化负责，不能给已有业务表伪造历史版本或成功记录。
IF OBJECT_ID(N'dbo.SSO_Session',N'U') IS NOT NULL AND COL_LENGTH('dbo.SSO_Session','MaxKeyCredentialVersion') IS NULL
 ALTER TABLE dbo.SSO_Session ADD MaxKeyCredentialVersion bigint NULL;
IF OBJECT_ID(N'dbo.SSO_OperationLog',N'U') IS NOT NULL AND COL_LENGTH('dbo.SSO_OperationLog','MaxKeyOperationId') IS NULL
 ALTER TABLE dbo.SSO_OperationLog ADD MaxKeyOperationId uniqueidentifier NULL;
COMMIT;
GO
IF OBJECT_ID(N'dbo.SSO_OperationLog',N'U') IS NOT NULL AND NOT EXISTS
 (SELECT 1 FROM sys.indexes WHERE object_id=OBJECT_ID('dbo.SSO_OperationLog') AND name='UX_voion_password_audit')
 EXEC('CREATE UNIQUE INDEX UX_voion_password_audit ON dbo.SSO_OperationLog(MaxKeyOperationId,OperationType) WHERE MaxKeyOperationId IS NOT NULL');
GO
-- 由 DBA 使用已确认的 sourceId 显式登记，不能把试点来源或数据库克隆的 GUID 带入生产。
CREATE OR ALTER PROCEDURE dbo.voion_maxkey_enroll_source @source_id nvarchar(80)
AS
BEGIN
 SET NOCOUNT ON; SET XACT_ABORT ON;
 IF NULLIF(LTRIM(RTRIM(@source_id)),N'') IS NULL THROW 51000,N'来源标识不能为空。',1;
 BEGIN TRANSACTION;
 IF EXISTS(SELECT 1 FROM dbo.voion_maxkey_source WITH(UPDLOCK,HOLDLOCK) WHERE singleton=1 AND source_id<>@source_id)
 BEGIN ROLLBACK; THROW 51000,N'该数据库已绑定其他永久来源。',1; END;
 IF NOT EXISTS(SELECT 1 FROM dbo.voion_maxkey_source WITH(UPDLOCK,HOLDLOCK) WHERE singleton=1)
  INSERT dbo.voion_maxkey_source(singleton,source_id,source_instance_id) VALUES(1,@source_id,NEWID());
 COMMIT;
 SELECT source_id,source_instance_id FROM dbo.voion_maxkey_source WHERE singleton=1;
END;
GO

-- 登记后拒绝旧宿主写入无版本会话；须先升级全部认证宿主，再显式登记来源。
IF OBJECT_ID(N'dbo.SSO_Session',N'U') IS NOT NULL
EXEC(N'CREATE OR ALTER TRIGGER dbo.tr_voion_maxkey_session_guard ON dbo.SSO_Session AFTER INSERT,UPDATE AS
BEGIN
 SET NOCOUNT ON;
 IF EXISTS(SELECT 1 FROM dbo.voion_maxkey_source) AND EXISTS(
  SELECT 1 FROM inserted i WHERE EXISTS(SELECT 1 FROM dbo.pass_hd owned JOIN dbo.voion_maxkey_migration ownership ON ownership.source_row_id=owned.autokey WHERE owned.user_name=i.UserName) AND NOT EXISTS(
   SELECT 1 FROM dbo.pass_hd p JOIN dbo.voion_maxkey_migration m ON m.source_row_id=p.autokey
   JOIN dbo.voion_maxkey_source o ON o.source_id=m.source_id
   WHERE p.user_name=i.UserName AND m.migration_state=''COMPLETE'' AND m.credential_version=i.MaxKeyCredentialVersion
     AND p.valid=''Y'' AND ISNULL(p.delmark,'''')<>''Y''))
  THROW 51000,N''统一认证来源拒绝未绑定当前密码版本的会话。'',1;
END');
GO

-- 迁移意图一旦登记，旧写入者也不能在目标库故障期间修改或删除源密码。
CREATE OR ALTER TRIGGER dbo.tr_pass_hd_maxkey_password_guard ON dbo.pass_hd AFTER UPDATE,DELETE AS
BEGIN
 SET NOCOUNT ON;
 IF EXISTS(SELECT 1 FROM deleted d JOIN dbo.voion_maxkey_migration m ON m.source_row_id=d.autokey
 LEFT JOIN inserted i ON i.autokey=d.autokey
 WHERE i.autokey IS NULL OR ISNULL(CONVERT(varbinary(8000),i.pwd),0x)<>ISNULL(CONVERT(varbinary(8000),d.pwd),0x))
 THROW 51001,N'该账号已由 MaxKey 托管，请通过统一凭据服务修改。',1;
END;
GO

-- 拒绝的自包含元数据也须持久保存后才确认投递，避免毒事件阻塞其他账号的撤销。
IF OBJECT_ID(N'dbo.voion_maxkey_event_quarantine',N'U') IS NULL
 CREATE TABLE dbo.voion_maxkey_event_quarantine(
 event_id uniqueidentifier NOT NULL PRIMARY KEY,payload nvarchar(max) NOT NULL,error_code varchar(64) NOT NULL,
 first_seen_at datetime2(6) NOT NULL DEFAULT SYSUTCDATETIME(),last_retry_at datetime2(6) NULL,resolved_at datetime2(6) NULL);
GO
