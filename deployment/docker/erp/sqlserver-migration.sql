-- 仅对本地隔离 ERP 数据库执行。登记表与业务账号表分离。
SET XACT_ABORT ON;
IF DB_NAME() <> N'ERPDATANEW_LOCAL'
    THROW 51000, 'This pilot script only supports ERPDATANEW_LOCAL.', 1;
IF OBJECT_ID(N'dbo.voion_maxkey_migration', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.voion_maxkey_migration (
        source_id nvarchar(80) NOT NULL,
        source_row_id bigint NOT NULL,
        account_id uniqueidentifier NOT NULL,
        maxkey_user_id varchar(45) NOT NULL,
        user_name varchar(100) NOT NULL,
        operation_id uniqueidentifier NOT NULL,
        migration_state varchar(30) NOT NULL,
        completed_at datetime2 NOT NULL DEFAULT SYSUTCDATETIME(),
        CONSTRAINT PK_voion_maxkey_migration PRIMARY KEY(source_id, source_row_id),
        CONSTRAINT UQ_voion_maxkey_account UNIQUE(account_id),
        CONSTRAINT UQ_voion_maxkey_operation UNIQUE(operation_id)
    );
END;
GO
-- 迁移提交持有来源行锁；提交后的触发器阻止遗漏的旧路径写回旧密码或删除身份。
CREATE OR ALTER TRIGGER dbo.tr_pass_hd_maxkey_password_guard
ON dbo.pass_hd AFTER UPDATE, DELETE AS
BEGIN
    SET NOCOUNT ON;
    IF EXISTS (
        SELECT 1 FROM deleted d
        JOIN dbo.voion_maxkey_migration m ON m.source_row_id=d.autokey
        LEFT JOIN inserted i ON i.autokey=d.autokey
        WHERE m.migration_state='COMPLETE'
          AND (i.autokey IS NULL OR ISNULL(CONVERT(varbinary(8000),i.pwd),0x)<>ISNULL(CONVERT(varbinary(8000),d.pwd),0x))
    )
        THROW 51001, 'The account is managed by MaxKey; use its credential service.', 1;
END;
GO
