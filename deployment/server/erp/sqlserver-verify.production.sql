-- 可选：首次初始化后的简单检查，只读。
USE [ERPDATANEW];
GO

SELECT name AS migration_table
FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.voion_maxkey_migration');

SELECT name AS protection_trigger, is_disabled
FROM sys.triggers WHERE object_id = OBJECT_ID(N'dbo.tr_pass_hd_maxkey_password_guard');

SELECT COUNT_BIG(*) AS migrated_accounts FROM dbo.voion_maxkey_migration;
