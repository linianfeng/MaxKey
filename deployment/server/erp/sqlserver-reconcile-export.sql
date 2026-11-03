-- 只读导出：将结果保存为 UTF-8 CSV，列名需保留。禁止导出 pwd。
USE [ERPDATANEW];
GO
SELECT source_id, source_row_id,
       LOWER(CONVERT(varchar(36), account_id)) AS account_id,
       maxkey_user_id AS user_id, user_name AS username,
       LOWER(CONVERT(varchar(36), operation_id)) AS operation_id,
       migration_state AS phase
FROM dbo.voion_maxkey_migration
ORDER BY source_id, source_row_id;

-- 必须为零：来源行缺失或账号名被替换，不能靠重新建同名账号修复。
SELECT m.source_id, m.source_row_id, 'SOURCE_IDENTITY_CONFLICT' AS issue
FROM dbo.voion_maxkey_migration m
LEFT JOIN dbo.pass_hd p ON p.autokey=m.source_row_id
WHERE p.autokey IS NULL
   OR CONVERT(varbinary(8000), p.user_name) <> CONVERT(varbinary(8000), m.user_name);
