"""在一次性 SQL Server 2022 容器验证正式 DDL；只操作自动创建的本地合成数据。"""
import hashlib
import json
import os
import re
import secrets
import subprocess
import time
import uuid
from pathlib import Path

import pyodbc


def execute(connection, sql):
    """按 SSMS 的 GO 分批执行，并消费所有结果集；测试遇错即停止。"""
    results = []
    for batch in re.split(r"(?mi)^GO\s*$", sql):
        if not batch.strip():
            continue
        cursor = connection.cursor()
        try:
            cursor.execute(batch)
            while True:
                if cursor.description:
                    results.append(cursor.fetchall())
                if not cursor.nextset():
                    break
        finally:
            cursor.close()
    return results


def scalar(connection, sql):
    """读取测试断言所需的单值，不输出凭据或账号资料。"""
    return connection.cursor().execute(sql).fetchval()


def reject(connection, sql, expected):
    """验证指定操作被拒绝，并恢复事务及模拟用户上下文。"""
    try:
        execute(connection, sql)
    except pyodbc.Error as error:
        if not any(f"({code})" in str(error) for code in expected):
            raise AssertionError(f"Unexpected SQL state for expected errors {expected}: {error}") from error
    else:
        raise AssertionError(f"SQL unexpectedly succeeded; expected {expected}")
    finally:
        execute(connection, "IF XACT_STATE() <> 0 ROLLBACK TRANSACTION; REVERT;")


def fixture(connection):
    """建立与已核对生产字段相符的最小表及两个合成业务触发器，不复制真实数据。"""
    execute(connection, """
CREATE TABLE dbo.pass_hd (
    user_name varchar(20) NOT NULL PRIMARY KEY, name_desc varchar(120),
    user_group varchar(20), idno varchar(10), valid varchar(1),
    pwd varchar(100), companyid varchar(10) NOT NULL, delmark char(1) NOT NULL,
    email varchar(30), mobile varchar(20), custflag char(1),
    autokey bigint IDENTITY NOT NULL
);
CREATE INDEX idx_uq_sync_pass_hd_autokey ON dbo.pass_hd(autokey);
CREATE TABLE dbo.sys_account_lockout (
    id int IDENTITY PRIMARY KEY, user_name nvarchar(50), is_locked bit, unlock_time datetime
);
CREATE TABLE dbo.test_trigger_audit (event_name varchar(40));
INSERT dbo.pass_hd(user_name,name_desc,idno,valid,pwd,companyid,delmark)
VALUES ('JIT_PROD_A','Synthetic A','A','Y','synthetic-old-a','TEST','N'),
       ('JIT_PROD_B','Synthetic B','B','Y','synthetic-old-b','TEST','N'),
       ('JIT_PROD_NULL','Synthetic Null','C','Y',NULL,'TEST','N');
""")
    for name in ["trg_pass_hd_update", "trg_sync_pass_hd"]:
        execute(connection, f"""
CREATE TRIGGER dbo.{name} ON dbo.pass_hd AFTER UPDATE AS
BEGIN SET NOCOUNT ON; INSERT dbo.test_trigger_audit VALUES ('{name}'); END;
""")


def registration(name, user_id, source="voion-erp-prod-primary", row_id=None):
    """为合成账号生成符合当前 Java 插入契约的登记语句。"""
    source_row = str(row_id) if row_id is not None else f"(SELECT autokey FROM dbo.pass_hd WHERE user_name='{name}')"
    return f"""
INSERT dbo.voion_maxkey_migration
(source_id,source_row_id,account_id,maxkey_user_id,user_name,operation_id,migration_state)
VALUES (N'{source}',{source_row},'{uuid.uuid4()}','{user_id}','{name}','{uuid.uuid4()}','COMPLETE');
"""


def run_checks(connection, source_sql, verify_sql):
    """验证一次性建表、当前程序登记契约及用户表触发器的实际行为。"""
    checks = []
    original_triggers = scalar(connection, """
SELECT CHECKSUM_AGG(CHECKSUM(name,OBJECT_DEFINITION(object_id)))
FROM sys.triggers WHERE parent_id=OBJECT_ID('dbo.pass_hd');
""")
    execute(connection, source_sql)
    assert scalar(connection, "SELECT COUNT(*) FROM sys.columns WHERE object_id=OBJECT_ID('dbo.voion_maxkey_migration')") == 8
    checks.append("one_time_initialization_matches_eight_column_contract")
    assert original_triggers == scalar(connection, """
SELECT CHECKSUM_AGG(CHECKSUM(name,OBJECT_DEFINITION(object_id))) FROM sys.triggers
WHERE name IN ('trg_pass_hd_update','trg_sync_pass_hd');
""")
    checks.append("existing_business_trigger_definitions_preserved")
    assert scalar(connection, "SELECT COUNT(*) FROM sys.extended_properties WHERE name='VOION.MaxKey.SchemaVersion'") == 0
    assert scalar(connection, "SELECT COUNT(*) FROM sys.database_principals WHERE name LIKE 'voion_maxkey_%'") == 0
    checks.append("no_schema_version_or_database_roles_created")
    execute(connection, "UPDATE dbo.pass_hd SET pwd='synthetic-new-b' WHERE user_name='JIT_PROD_B';")
    checks.append("unmanaged_password_update_allowed")
    execute(connection, registration("JIT_PROD_A", "test-user-a"))
    checks.append("current_java_registration_insert_supported")
    execute(connection, "UPDATE dbo.pass_hd SET name_desc='Updated display name',valid='N' WHERE user_name='JIT_PROD_A';")
    checks.append("managed_profile_and_disable_updates_allowed")
    reject(connection, "UPDATE dbo.pass_hd SET pwd='forbidden' WHERE user_name='JIT_PROD_A';", [51001])
    checks.append("managed_password_update_blocked")
    reject(connection, "UPDATE dbo.pass_hd SET user_name='jit_prod_a' WHERE user_name='JIT_PROD_A';", [51001])
    checks.append("managed_case_only_username_change_blocked")
    reject(connection, "DELETE dbo.pass_hd WHERE user_name='JIT_PROD_A';", [51001])
    checks.append("managed_identity_delete_blocked")
    reject(connection, "UPDATE dbo.pass_hd SET pwd='bulk-forbidden' WHERE user_name IN ('JIT_PROD_A','JIT_PROD_B');", [51001])
    assert scalar(connection, "SELECT pwd FROM dbo.pass_hd WHERE user_name='JIT_PROD_B'") == "synthetic-new-b"
    checks.append("mixed_multirow_update_rolls_back_entire_statement")
    execute(connection, registration("JIT_PROD_NULL", "test-user-null"))
    reject(connection, "UPDATE dbo.pass_hd SET pwd='' WHERE user_name='JIT_PROD_NULL';", [51001])
    checks.append("null_to_empty_password_change_blocked")
    execute(connection, verify_sql)
    checks.append("optional_readonly_verification_executes")
    return checks


def main():
    """创建随机命名的隔离容器，运行验证并在退出时清理；凭据仅存在于进程内存。"""
    root = Path(__file__).resolve().parents[4]
    scripts = root / "deployment/server/erp"
    name = "voion-erp-ddl-check-" + uuid.uuid4().hex[:10]
    image = "mcr.microsoft.com/mssql/server:2022-latest"
    password = secrets.token_urlsafe(32) + "aA9!"
    environment = dict(os.environ, MSSQL_SA_PASSWORD=password)
    subprocess.run(["docker", "run", "-d", "--name", name, "--memory", "3g",
                    "-e", "ACCEPT_EULA=Y", "-e", "MSSQL_PID=Developer", "-e", "MSSQL_SA_PASSWORD",
                    "-p", "127.0.0.1::1433", image], env=environment, check=True, capture_output=True)
    try:
        info = json.loads(subprocess.check_output(["docker", "inspect", name], text=True))[0]
        port = info["NetworkSettings"]["Ports"]["1433/tcp"][0]["HostPort"]
        connection = None
        for attempt in range(90):
            try:
                connection = pyodbc.connect(
                    "DRIVER={ODBC Driver 18 for SQL Server};SERVER=127.0.0.1," + port
                    + ";DATABASE=master;UID=sa;PWD={" + password
                    + "};Encrypt=yes;TrustServerCertificate=yes;APP=VoionDdlIsolatedTests",
                    timeout=2, autocommit=True)
                break
            except pyodbc.Error:
                if attempt % 10 == 0:
                    print("Waiting for disposable SQL Server", flush=True)
                time.sleep(2)
        if connection is None:
            raise RuntimeError("Disposable SQL Server did not become ready")
        connection.timeout = 20
        execute(connection, "CREATE DATABASE ERPDATANEW COLLATE Chinese_PRC_CI_AS;")
        execute(connection, "USE ERPDATANEW;")
        fixture(connection)
        checks = run_checks(connection, (scripts / "sqlserver-migration.production.sql").read_text(encoding="utf-8"),
                            (scripts / "sqlserver-verify.production.sql").read_text(encoding="utf-8"))
        report = {
            "date": "2026-10-30", "result": "passed", "checks": checks,
            "sqlServerVersion": scalar(connection, "SELECT CONVERT(varchar(40),SERVERPROPERTY('ProductVersion'))"),
            "imageId": info["Image"],
            "scriptSha256": {name: hashlib.sha256((scripts / name).read_bytes()).hexdigest()
                             for name in ["sqlserver-migration.production.sql", "sqlserver-verify.production.sql"]},
            "scope": "Disposable local container, synthetic data; delivered SQL executed without rewriting. No production DDL executed."
        }
        connection.close()
        evidence = root / "docs/evidence/voion-erp-production-ddl-tests-20261030.json"
        evidence.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps({"result": "passed", "checks": len(checks), "evidence": str(evidence)}), flush=True)
    finally:
        subprocess.run(["docker", "rm", "-f", name], check=True, capture_output=True)


if __name__ == "__main__":
    main()
