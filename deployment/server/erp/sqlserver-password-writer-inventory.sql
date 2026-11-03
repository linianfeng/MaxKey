-- 正式环境只读盘点：只输出对象标识，不输出可能含密码的 SQL 正文。
USE [ERPDATANEW];
GO
SELECT OBJECT_SCHEMA_NAME(m.object_id) AS schema_name, OBJECT_NAME(m.object_id) AS object_name,
       o.type_desc, CASE WHEN m.definition IS NULL THEN 1 ELSE 0 END AS encrypted_definition
FROM sys.sql_modules m
JOIN sys.objects o ON o.object_id=m.object_id
WHERE (m.definition LIKE '%pass_hd%' AND (m.definition LIKE '%pwd%' OR m.definition LIKE '%password%'))
   OR m.definition IS NULL;

SELECT name, is_disabled FROM sys.triggers WHERE parent_id=OBJECT_ID(N'dbo.pass_hd');
GO
-- SQL Agent 盘点需具备 msdb 只读访问；失败时由 DBA 单独执行，不提升运行账号权限。
USE [msdb];
GO
SELECT j.name AS job_name, s.step_id, s.step_name, s.database_name
FROM dbo.sysjobs j JOIN dbo.sysjobsteps s ON s.job_id=j.job_id
WHERE s.command LIKE '%pass_hd%' AND (s.command LIKE '%pwd%' OR s.command LIKE '%password%');
