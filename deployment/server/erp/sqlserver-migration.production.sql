-- 正式 ERP 首次初始化：连接 192.168.8.125，整份执行一次。
-- 只创建迁移登记表和用户表保护触发器；不修改现有用户数据。
USE [ERPDATANEW];
GO

-- 1. 记录哪些 ERP 账号已经迁移到 MaxKey，字段与当前认证程序一致。
CREATE TABLE dbo.voion_maxkey_migration (
    source_id nvarchar(80) NOT NULL,             -- ERP 来源标识
    source_row_id bigint NOT NULL,              -- pass_hd.autokey
    account_id uniqueidentifier NOT NULL,       -- 永久账号标识
    maxkey_user_id varchar(45) NOT NULL,         -- MaxKey 用户 ID
    user_name varchar(100) NOT NULL,            -- ERP 用户名
    operation_id uniqueidentifier NOT NULL,     -- 本次迁移操作 ID
    migration_state varchar(30) NOT NULL,       -- 完成迁移时写入 COMPLETE
    completed_at datetime2 NOT NULL DEFAULT SYSUTCDATETIME(), -- 完成时间（UTC）
    CONSTRAINT PK_voion_maxkey_migration PRIMARY KEY (source_id, source_row_id),
    CONSTRAINT UQ_voion_maxkey_account UNIQUE (account_id),
    CONSTRAINT UQ_voion_maxkey_operation UNIQUE (operation_id)
);
GO

-- 2. 已迁移账号统一由 MaxKey 管理密码，防止旧 ERP 路径继续改密或删除身份。
-- 未迁移账号不受影响；已迁移账号仍可修改姓名、部门及启用状态等普通资料。
CREATE TRIGGER dbo.tr_pass_hd_maxkey_password_guard
ON dbo.pass_hd
AFTER UPDATE, DELETE
AS
BEGIN
    SET NOCOUNT ON;

    IF EXISTS (
        SELECT 1
        FROM deleted d
        JOIN dbo.voion_maxkey_migration m ON m.source_row_id = d.autokey
        LEFT JOIN inserted i ON i.autokey = d.autokey
        WHERE m.migration_state = 'COMPLETE'
          AND (
              i.autokey IS NULL  -- 删除账号
              OR (i.pwd IS NULL AND d.pwd IS NOT NULL)
              OR (i.pwd IS NOT NULL AND d.pwd IS NULL)
              -- 按字节比较，避免忽略密码大小写或把 NULL 与空密码视为相同。
              OR CONVERT(varbinary(8000), i.pwd) <> CONVERT(varbinary(8000), d.pwd)
              OR CONVERT(varbinary(8000), i.user_name) <> CONVERT(varbinary(8000), d.user_name)
          )
    )
        THROW 51001, N'该账号已迁移到 MaxKey，请通过统一认证服务修改密码；不能直接改账号名或删除账号。', 1;
END;
GO
