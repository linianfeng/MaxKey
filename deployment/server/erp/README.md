# ERP 首次初始化

连接 SQL Server 192.168.8.125，使用有建表和创建触发器权限的账号，在 SSMS 中整份执行一次 [sqlserver-migration.production.sql](sqlserver-migration.production.sql)。脚本会选择 ERPDATANEW 数据库。

脚本只创建两个对象：

1. dbo.voion_maxkey_migration：记录已经迁移到 MaxKey 的账号，与当前程序的八个字段保持一致。
2. dbo.tr_pass_hd_maxkey_password_guard：已迁移账号禁止直接改密码、改账号名或删除；未迁移账号和普通资料更新不受影响。

这是空白环境的一次性初始化脚本。对象已存在时不要重复执行。没有版本标记、角色授权、升级或重复部署逻辑，原有业务触发器保持不变。

执行后可选运行 [sqlserver-verify.production.sql](sqlserver-verify.production.sql)：应看到一个登记表、一个 is_disabled=0 的保护触发器；首次迁移数量为 0。

该脚本只初始化 ERP 数据库。MaxKey 的 ERP 开关、正式连接配置及旧 ERP 服务适配仍需另外部署。

[隔离测试](tests/test_production_migration.py) 使用一次性本地 SQL Server 容器和合成账号验证建表及触发器行为，不连接正式库。验证记录位于 [docs/evidence](../../../docs/evidence/voion-erp-production-ddl-tests-20261030.json)。
