-- 正式 ERP 上线前只读预检：不修改业务表、密码、登记或权限。
-- 请以 ERPDATANEW 为当前数据库执行；结果仅包含结构及聚合数量，不返回账号或密码哈希明细。
SET NOCOUNT ON;
SET LOCK_TIMEOUT 5000;
SET DEADLOCK_PRIORITY LOW;
IF DB_NAME() <> N'ERPDATANEW'
    THROW 51000, 'This read-only preflight requires ERPDATANEW.', 1;
GO

SELECT N'database' AS section, DB_NAME() AS database_name,
    CAST(SERVERPROPERTY('ProductVersion') AS varchar(50)) AS product_version,
    CAST(DATABASEPROPERTYEX(DB_NAME(), 'Collation') AS varchar(128)) AS collation_name;
GO

-- 与当前 Java 仓库实际读取的字段逐项比对；不复制本地 fixture 的业务表定义。
SELECT N'required_columns' AS section, required.table_name, required.column_name,
    TYPE_NAME(c.user_type_id) AS type_name, c.max_length, c.is_nullable
FROM (VALUES
    (N'pass_hd', N'autokey'), (N'pass_hd', N'user_name'), (N'pass_hd', N'idno'),
    (N'pass_hd', N'name_desc'), (N'pass_hd', N'valid'), (N'pass_hd', N'delmark'),
    (N'pass_hd', N'custflag'), (N'pass_hd', N'companyid'), (N'pass_hd', N'pwd'),
    (N'pass_hd', N'email'), (N'pass_hd', N'mobile'), (N'pass_hd', N'user_group'),
    (N'sys_account_lockout', N'user_name'), (N'sys_account_lockout', N'is_locked'),
    (N'sys_account_lockout', N'unlock_time')
) required(table_name, column_name)
LEFT JOIN sys.columns c ON c.object_id = OBJECT_ID(N'dbo.' + required.table_name)
    AND c.name = required.column_name;
GO

SELECT N'account_summary' AS section, COUNT_BIG(*) AS total_accounts,
    SUM(CASE WHEN valid = 'Y' AND ISNULL(delmark, '') <> 'Y' THEN 1 ELSE 0 END) AS active_not_deleted,
    SUM(CASE WHEN user_name IS NULL OR LTRIM(RTRIM(user_name)) = '' THEN 1 ELSE 0 END) AS blank_usernames,
    SUM(CASE WHEN user_name COLLATE Latin1_General_100_BIN2 <> UPPER(user_name) COLLATE Latin1_General_100_BIN2 THEN 1 ELSE 0 END) AS usernames_not_uppercase,
    SUM(CASE WHEN valid = 'Y' AND ISNULL(delmark, '') <> 'Y'
        AND user_name COLLATE Latin1_General_100_BIN2 <> UPPER(user_name) COLLATE Latin1_General_100_BIN2 THEN 1 ELSE 0 END) AS active_usernames_not_uppercase
FROM dbo.pass_hd;
GO

-- 工号不是全局唯一键；存在重复时必须要求精确用户名登录，不能自动选择第一条记录。
SELECT N'duplicate_summary' AS section,
    (SELECT COUNT_BIG(*) FROM (SELECT autokey FROM dbo.pass_hd GROUP BY autokey HAVING COUNT_BIG(*) > 1) d) AS duplicate_row_id_groups,
    (SELECT COUNT_BIG(*) FROM (SELECT UPPER(LTRIM(RTRIM(user_name))) AS normalized_name FROM dbo.pass_hd
        GROUP BY UPPER(LTRIM(RTRIM(user_name))) HAVING COUNT_BIG(*) > 1) d) AS normalized_username_duplicate_groups,
    (SELECT COUNT_BIG(*) FROM (SELECT LTRIM(RTRIM(idno)) AS employee_number FROM dbo.pass_hd
        WHERE idno IS NOT NULL AND LTRIM(RTRIM(idno)) <> ''
        GROUP BY LTRIM(RTRIM(idno)) HAVING COUNT_BIG(*) > 1) d) AS employee_number_duplicate_groups,
    (SELECT COUNT_BIG(*) FROM (SELECT LTRIM(RTRIM(idno)) AS employee_number FROM dbo.pass_hd
        WHERE valid = 'Y' AND ISNULL(delmark, '') <> 'Y' AND idno IS NOT NULL AND LTRIM(RTRIM(idno)) <> ''
        GROUP BY LTRIM(RTRIM(idno)) HAVING COUNT_BIG(*) > 1) d) AS active_employee_number_duplicate_groups;
GO

-- 仅统计格式外形，不表示已验证真实密码，也不读取哈希到客户端。
WITH password_shapes AS (
    SELECT CASE
        WHEN pwd IS NULL OR LEN(pwd) = 0 THEN 'EMPTY'
        WHEN LEN(pwd) = 60 AND LEFT(pwd, 4) IN ('$2a$', '$2b$', '$2y$') THEN 'BCRYPT_SHAPE'
        WHEN LEN(pwd) = 32 AND pwd COLLATE Latin1_General_100_BIN2 NOT LIKE '%[^0-9a-fA-F]%' THEN 'MD5_HEX_SHAPE'
        WHEN LEN(pwd) = 28 AND RIGHT(pwd, 1) = '='
            AND LEFT(pwd, 27) COLLATE Latin1_General_100_BIN2 NOT LIKE '%[^A-Za-z0-9+/]%' THEN 'LEGACY_SHA_BASE64_SHAPE'
        ELSE 'OTHER'
    END AS format_shape, valid, delmark
    FROM dbo.pass_hd
)
SELECT N'password_shapes' AS section, format_shape, COUNT_BIG(*) AS total_accounts,
    SUM(CASE WHEN valid = 'Y' AND ISNULL(delmark, '') <> 'Y' THEN 1 ELSE 0 END) AS active_not_deleted
FROM password_shapes GROUP BY format_shape;
GO

SELECT N'indexes' AS section, OBJECT_NAME(i.object_id) AS table_name, i.name AS index_name,
    i.is_unique, c.name AS column_name, ic.key_ordinal, ic.is_included_column
FROM sys.indexes i
JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
WHERE i.object_id IN (OBJECT_ID(N'dbo.pass_hd'), OBJECT_ID(N'dbo.sys_account_lockout'));
GO

-- 元数据可见性受当前账号权限限制，NULL 需结合权限及 DBA 核对，不能作为删除重建依据。
SELECT N'migration_objects' AS section,
    OBJECT_ID(N'dbo.voion_maxkey_migration', N'U') AS migration_table_id,
    OBJECT_ID(N'dbo.tr_pass_hd_maxkey_password_guard', N'TR') AS guard_trigger_id,
    HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'VIEW DEFINITION') AS database_view_definition;
SELECT N'existing_triggers' AS section, name, is_disabled,
    CASE WHEN OBJECT_DEFINITION(object_id) IS NULL THEN 0 ELSE 1 END AS definition_visible
FROM sys.triggers WHERE parent_id = OBJECT_ID(N'dbo.pass_hd');
SELECT N'permissions' AS section, IS_SRVROLEMEMBER('sysadmin') AS is_sysadmin,
    IS_MEMBER('db_owner') AS is_db_owner,
    HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'CREATE TABLE') AS can_create_table,
    HAS_PERMS_BY_NAME(N'dbo.pass_hd', 'OBJECT', 'SELECT') AS can_read_accounts,
    HAS_PERMS_BY_NAME(N'dbo.pass_hd', 'OBJECT', 'UPDATE') AS can_update_accounts,
    HAS_PERMS_BY_NAME(N'dbo.pass_hd', 'OBJECT', 'ALTER') AS can_alter_accounts,
    HAS_PERMS_BY_NAME(N'dbo.sys_account_lockout', 'OBJECT', 'SELECT') AS can_read_locks;
GO
