-- 仅由发布账号执行；不创建登录名、不保存密码、不授予 DDL/db_owner。
USE [ERPDATANEW];
GO
IF DATABASE_PRINCIPAL_ID(N'voion_maxkey_source_reader') IS NULL
    CREATE ROLE voion_maxkey_source_reader;
IF DATABASE_PRINCIPAL_ID(N'voion_maxkey_source_bridge') IS NULL
    CREATE ROLE voion_maxkey_source_bridge;
GO
-- ERP 宿主只解析来源身份和读取登记，不需要读取旧密码。
GRANT SELECT ON dbo.pass_hd (autokey, user_name, idno) TO voion_maxkey_source_reader;
GRANT SELECT ON dbo.voion_maxkey_migration TO voion_maxkey_source_reader;

-- MaxKey 首次迁移读取旧哈希，在独立短事务中仅插入完成登记。
GRANT SELECT ON dbo.pass_hd
    (autokey, user_name, idno, name_desc, valid, delmark, custflag, companyid, pwd, email, mobile, user_group)
    TO voion_maxkey_source_bridge;
GRANT SELECT ON dbo.sys_account_lockout (user_name, is_locked, unlock_time) TO voion_maxkey_source_bridge;
GRANT SELECT, INSERT ON dbo.voion_maxkey_migration TO voion_maxkey_source_bridge;
GO
-- 发布时将已由 DBA 创建的独立数据库用户加入对应角色；不得赋予 db_datawriter。
-- ALTER ROLE voion_maxkey_source_reader ADD MEMBER [ERP_READONLY_USER];
-- ALTER ROLE voion_maxkey_source_bridge ADD MEMBER [MAXKEY_BRIDGE_USER];
