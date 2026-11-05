-- 仅由发布账号执行；不创建登录名、不保存密码、不授予 DDL/db_owner。
USE [ERPDATANEW];
GO
IF DATABASE_PRINCIPAL_ID(N'voion_maxkey_source_reader') IS NULL
    CREATE ROLE voion_maxkey_source_reader;
IF DATABASE_PRINCIPAL_ID(N'voion_maxkey_source_bridge') IS NULL
    CREATE ROLE voion_maxkey_source_bridge;
GO
-- 这些权限用于 ERP 迁移登记查询；原有 ERP 业务权限不由此脚本撤销或替代。
GRANT SELECT ON dbo.pass_hd (autokey, user_name, idno) TO voion_maxkey_source_reader;
GRANT SELECT ON dbo.voion_maxkey_migration TO voion_maxkey_source_reader;

-- MaxKey 首次迁移读取旧哈希，在独立短事务中仅插入完成登记。
GRANT SELECT ON dbo.pass_hd
    (autokey, user_name, idno, name_desc, valid, delmark, custflag, companyid, pwd, email, mobile, user_group)
    TO voion_maxkey_source_bridge;
GRANT SELECT ON dbo.sys_account_lockout (user_name, is_locked, unlock_time) TO voion_maxkey_source_bridge;
GRANT SELECT, INSERT ON dbo.voion_maxkey_migration TO voion_maxkey_source_bridge;
GO
-- 发布时由 DBA 分别授权现有 ERP 运行用户和 MaxKey 桥接用户；MaxKey 桥接用户不得赋予 db_datawriter。
-- 将现有 ERP ORM 运行用户加入此角色，不需要新增 ERP 专用连接或账号。
-- ALTER ROLE voion_maxkey_source_reader ADD MEMBER [ERP_ORM_USER];
-- ALTER ROLE voion_maxkey_source_bridge ADD MEMBER [MAXKEY_BRIDGE_USER];

-- V2 来源身份与历史只读；绝不授予 MaxKey pass_hd 的 UPDATE。
IF OBJECT_ID(N'dbo.voion_maxkey_source',N'U') IS NOT NULL
BEGIN
 GRANT SELECT ON dbo.voion_maxkey_source TO voion_maxkey_source_reader;
 GRANT SELECT ON dbo.voion_maxkey_source TO voion_maxkey_source_bridge;
END;
IF OBJECT_ID(N'dbo.sys_password_history',N'U') IS NOT NULL
 GRANT SELECT ON dbo.sys_password_history(id,user_name,password_hash) TO voion_maxkey_source_bridge;
IF DATABASE_PRINCIPAL_ID(N'voion_maxkey_workflow_runtime') IS NULL CREATE ROLE voion_maxkey_workflow_runtime;
IF OBJECT_ID(N'dbo.voion_maxkey_auth_operation',N'U') IS NOT NULL
 GRANT SELECT,INSERT,UPDATE ON dbo.voion_maxkey_auth_operation TO voion_maxkey_workflow_runtime;
IF OBJECT_ID(N'dbo.voion_maxkey_event_inbox',N'U') IS NOT NULL
 GRANT SELECT,INSERT ON dbo.voion_maxkey_event_inbox TO voion_maxkey_workflow_runtime;
GRANT SELECT,UPDATE ON dbo.voion_maxkey_migration TO voion_maxkey_workflow_runtime;
-- 现有 ERP ORM 运行账号同时加入此角色；认证业务表权限沿用原宿主授权。
-- ALTER ROLE voion_maxkey_workflow_runtime ADD MEMBER [ERP_ORM_USER];
GO

-- 来源认领与完成仅更新登记状态和完成时刻，不写业务密码。
GRANT UPDATE ON dbo.voion_maxkey_migration(migration_state,completed_at) TO voion_maxkey_source_bridge;
GO

IF OBJECT_ID(N'dbo.voion_maxkey_event_quarantine',N'U') IS NOT NULL
 GRANT SELECT,INSERT,UPDATE ON dbo.voion_maxkey_event_quarantine TO voion_maxkey_workflow_runtime;
GO
