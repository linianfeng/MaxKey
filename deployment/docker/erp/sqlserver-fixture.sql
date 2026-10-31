-- 最小隔离库结构。真实账号由本地初始化工具参数化导入，不在脚本中保存凭据。
IF DB_ID(N'ERPDATANEW_LOCAL') IS NULL CREATE DATABASE ERPDATANEW_LOCAL;
GO
USE ERPDATANEW_LOCAL;
GO
IF OBJECT_ID(N'dbo.pass_hd',N'U') IS NULL
    CREATE TABLE dbo.pass_hd (
        autokey bigint NOT NULL PRIMARY KEY,
        user_name varchar(20) NOT NULL UNIQUE,
        idno varchar(20) NULL,
        name_desc nvarchar(120) NULL,
        valid varchar(1) NULL,
        delmark char(1) NOT NULL,
        custflag char(1) NULL,
        companyid varchar(20) NOT NULL,
        pwd varchar(100) NULL,
        email varchar(100) NULL,
        mobile varchar(30) NULL,
        user_group nvarchar(100) NULL,
        lastupdate datetime NULL
    );
IF OBJECT_ID(N'dbo.sys_account_lockout',N'U') IS NULL
    CREATE TABLE dbo.sys_account_lockout (
        id int IDENTITY PRIMARY KEY, user_name nvarchar(50) NOT NULL,
        ip_address nvarchar(100) NULL, fail_count int NOT NULL DEFAULT 0,
        is_locked bit NOT NULL DEFAULT 0, lock_time datetime NULL,
        unlock_time datetime NULL, last_fail_time datetime NULL, updated_date datetime NULL
    );
GO
