# ERP 正式启用核查与数据库脚本清单

核查日期：2026-10-30。结论：服务器已经部署 ERP 迁移认证相关代码与 MaxKey 扩展表，但没有配置、启用正式 ERP 集成，当前不能直接开放正式账号迁移。

本次只读检查部署主机、运行镜像及 `192.168.8.125/ERPDATANEW` 的结构和聚合数据，未执行 ERP DDL/DML、修改账号密码或启用迁移开关。数据库凭据未写入仓库或服务器配置。SQL Server 认证查询从工作站执行，部署服务器至 SQL Server 1433 端口的 TCP 连通性另行验证；未把 TCP 成功当作容器内 JDBC 认证通过。

## 服务器当前具备什么

| 检查项 | 实际状态 |
| --- | --- |
| `/opt/voion-sso/config/application-deploy.properties` | `maxkey.voion.erp.enabled=false` |
| Compose、`.env` 与容器环境 | 没有 ERP JDBC 地址、账号密码、来源标识、迁移白名单及两类桥接密钥 |
| 运行中的认证 JAR | 包含 `ErpMigrationService` 和 SQL Server JDBC 驱动 |
| 运行 JAR 的目标库限制 | `ErpMigrationConfiguration` 仍限制本地主机及 `ERPDATANEW_LOCAL`；`SqlServerErpRepository` 再次检查实际 `DB_NAME()` |
| MaxKey MySQL | 五张 `mxk_voion_*` 扩展表已创建，列及唯一索引与当前迁移脚本一致 |
| 已发生的迁移 | `mxk_voion_migration=0`，`mxk_voion_operation=0` |
| 部署主机 → ERP SQL Server | `192.168.8.125:1433` TCP 可达 |
| 内部凭据接口 | 未启用 ERP 控制器；无签名探测返回 HTTP 200、业务码 2，不能据 HTTP 200 判断集成成功 |

`init/50-erp-schema.sql` 只创建 MaxKey MySQL 扩展表，不会连接 ERP、安装 ERP 登记表或触发器，也不会打开迁移功能。MySQL 容器的初始化目录只在空数据目录首次初始化时执行；之后把新脚本复制进去或重启容器，不代表完成了数据库升级。

## 正式 ERP 数据库的只读结果

SQL Server 版本为 `16.0.4295.3`，数据库排序规则为 `Chinese_PRC_CI_AS`。当前代码需要的 `pass_hd` 和 `sys_account_lockout` 字段均存在。

| 检查项 | 结果 | 上线含义 |
| --- | --- | --- |
| 全部账号 | 46,022 | 不能将所有记录直接视为可迁移用户 |
| `valid=Y` 且未删除 | 14,770 | 尚未扣除账号锁定、空密码及业务批次限制 |
| 重复 `autokey` 组 | 0 | 当前没有来源行歧义；现有 `autokey` 索引不是唯一索引 |
| 规范化用户名重复组 | 0 | 本次未发现去首尾空格并转大写后的重名 |
| 重复工号组 | 全库 2,156；有效账号范围 1,391 | 当前代码查询全库后判定唯一性；工号重复会拒绝迁移，应优先使用精确用户名 |
| 含小写字母的用户名 | 全库 1,742；有效账号 556 | 白名单被转为大写，而返回的来源用户名保留大小写，当前直接 `contains` 可能拒绝这些用户 |
| 空密码 | 全库 264；有效账号 13 | 这些有效账号不具备密码首次迁移条件，应通过受控流程处理，不能给予默认密码 |
| ERP 迁移登记表 | 不存在 | 需正式 DDL 建立 `dbo.voion_maxkey_migration` |
| MaxKey 密码保护触发器 | 不存在 | 需发布独立保护逻辑，不能把本地试点脚本直接用于正式库 |
| 现有业务触发器 | `trg_pass_hd_update`、`trg_sync_pass_hd`，均启用 | 新保护逻辑必须与现有触发器及同步路径联调，不能覆盖它们 |

密码格式聚合为 BCrypt 外形 6,771、MD5 十六进制外形 9,198、历史组合 SHA Base64 外形 29,789、空值 264。格式统计没有导出具体哈希，也没有验证用户的真实密码；不能据此宣称所有账号都已通过认证兼容验收。

当前检查账号具备建表、读取账号/锁定记录及更新账号表的权限，但没有 `pass_hd` 的 ALTER 权限。正式触发器发布应交由具备相应权限的 DBA 发布身份；运行身份则单独收敛到必要权限，不能直接沿用发布权限。

诊断连接进行了加密，但为结构检查信任了服务器证书。这不是正式 JDBC 证书校验验收；正式配置还需完成证书信任与服务器名称校验。

## 正式发布需要哪些数据库脚本

正式 ERP 脚本已按“一次性首次初始化”简化，只创建迁移登记表和用户表保护触发器；尚未在正式库执行。执行方法见 [初始化说明](../deployment/server/erp/README.md)。

| 顺序 | 数据库 | 脚本或交付项 | 当前状态及用途 |
| --- | --- | --- | --- |
| 1 | ERP SQL Server `ERPDATANEW` | `deployment/server/erp/sqlserver-preflight.sql` | 本次新增并已只读执行；核对目标库、字段、数据歧义、密码格式、索引、触发器和权限 |
| 2 | MaxKey MySQL `maxkey` | `deployment/docker/erp/mysql-migration.sql` | 已存在，且服务器已经执行；创建五张扩展表，本次无需重复初始化数据库 |
| 3 | ERP SQL Server `ERPDATANEW` | `deployment/server/erp/sqlserver-migration.production.sql` | 已生成；首次执行一次，创建登记表及一个用户表保护触发器 |
| 4 | ERP SQL Server `ERPDATANEW` | `deployment/server/erp/sqlserver-verify.production.sql` | 可选；只读查看表、触发器及登记数量 |
| 5 | ERP SQL Server 与 MaxKey MySQL | 两库正式状态核对脚本 | 待编制；检查两边来源行、永久身份、用户、操作号及 COMPLETE 状态一致，识别待完成和冲突记录 |

正式脚本沿用当前 Java 的八列登记契约，直接选择 `ERPDATANEW` 建表和创建触发器，不包含版本标记、角色授权、升级或重复部署逻辑。数据库账号和权限由现有部署另行管理；对象已存在时不要重复执行。

`pass_hd` 目前存在非唯一 `autokey` 索引，本次没有发现重复值。是否增加唯一约束、外键及额外索引，应结合已有同步逻辑和执行计划由 DBA 评审；不得直接复制本地 fixture 的约束。当前 Java 提交过程使用 `UPDLOCK/HOLDLOCK`，最小权限账户必须实测该锁查询；若需调整为受控存储过程，应同步修改访问代码，不能通过授予任意业务密码写权限省略设计。

以下现有文件**不能在正式 ERP 库执行**：

- `deployment/docker/erp/sqlserver-fixture.sql`：创建本地测试库及最小业务表。
- `deployment/docker/erp/sqlserver-migration.sql`：明确校验 `DB_NAME()=ERPDATANEW_LOCAL`，在正式库会主动报错；不能只删除保护检查后直接执行。
- `Initialize-ErpPilot.ps1`、`New-ErpPilotEnvironment.ps1`、`Test-ErpBridge.ps1`：用于本地复制、容器初始化或合成账号测试，不是正式上线迁移工具。
- `/opt/voion-sso/init/99-bootstrap.sql`：用于全新 SSO 的演示账号清理及初始管理员建立，不能拿它升级已有身份库。

正式首次迁移会向 ERP 的登记表写入 COMPLETE 标记，因此启用后不是只读 ERP 集成。当前方案不需要批量重写 `pass_hd.pwd`，也不能把已有密码哈希直接转换为新 BCrypt；由用户首次通过 MaxKey 输入真实密码后，验证旧格式并在 MaxKey 建立新凭据。

## 数据库之外还缺哪些正式启用条件

1. **改造目标库保护并重新发布镜像。** 将 Java 两处硬编码的本地限制改为显式环境、目标主机与预期数据库校验，保留防误连边界。不能仅把部署开关改为 true；当前镜像会拒绝正式地址或正式库名。
2. **注入正式配置。** 两个 MaxKey 服务均需要稳定 `source-id`、机构 ID、首批白名单、ERP JDBC 参数和受限运行身份，以及相互独立的普通桥接密钥和重置密钥。主 MySQL 数据源保持不变。现有部署只激活 `http,maxkey,deploy` 或 `http,maxkey-mgt,deploy`；单独放一个 `application-erp.properties` 而不激活对应 profile 不会生效。
3. **统一账号规则。** 修复白名单大小写比较，明确工号歧义及有效性规则；13 个有效空密码账号通过业务流程处理。来源标识启用后不能随发布改名，不能导入本地 `local-erp-pilot` 的登记代替正式映射。
4. **部署 ERP 旧服务适配。** 所有在用登录、改密、重置、解锁、同步和 CAP 路径必须识别托管身份；已迁移账号不能继续用 ERP 旧密码认证。仅安装数据库触发器不能替代旧登录流程升级。本次没有连接 ERP 应用宿主核对实际发布版本。
5. **验证代理与桥接。** ERP 服务通过公司负载均衡器的正式 HTTPS 地址调用 `/sign/internal/voion/credentials`，使用 HMAC、防重放及独立特权密钥；本机继续 HTTP，无需在该服务器安装 SSL。保持 `local-http=false`，核对代理后的安全请求识别及接口访问范围。
6. **按批次验收。** 先在等价预发布环境完成认证、密码修改、重置授权、锁定/解锁、现有 ERP 会话、写保护、故障及补偿恢复验证，再开放少量正式白名单。既有 [上线评审](voion-erp-rollout-review.md) 中的 ERP 宿主授权、统一解锁和失败响应问题需要关闭，不能以此次数据库检查代替验收。

当前首次迁移入口是 MaxKey 普通登录。内部 VERIFY 只验证已迁移身份，不创建用户；不能假设用户第一次登录原 ERP 页面就会自动迁移。此凭据兼容桥也不等同于已经完成 ERP 浏览器 OAuth/OIDC 单点登录接入。

## 证据与结论对应

| Evidence | Finding | Path |
| --- | --- | --- |
| SSH 读取运行配置、容器环境键名及运行 JAR 内的 class 常量 | 部署包含迁移能力，但关闭且仍限制本地试点库 | [服务器检查记录](evidence/voion-erp-server-readiness-20261030.json)、`ErpMigrationConfiguration.java:48`、`SqlServerErpRepository.java:19` |
| SQL Server 只读字段、聚合和元数据查询 | 正式库业务字段存在，登记表/保护触发器缺失，存在工号及账号规则待处理项 | [正式库预检结果](evidence/voion-erp-production-preflight-20261030.json)、[只读脚本](../deployment/server/erp/sqlserver-preflight.sql) |
| MySQL INFORMATION_SCHEMA 及行数查询 | 五张表与当前扩展脚本一致，没有已登记迁移 | `deployment/docker/erp/mysql-migration.sql`、服务器 `init/50-erp-schema.sql` |
| 读取本地 SQL 目标库检查 | 当前 SQL Server 安装脚本不是正式版 | `deployment/docker/erp/sqlserver-migration.sql:3` |
| 读取首次迁移与来源完成逻辑 | 首次输入真实密码迁移，ERP 登记需要写权限，后续认证仍读取 ERP 状态 | `ErpMigrationService.java:91`、`SqlServerErpRepository.java:69` |

已新增只读预检、正式 DDL、发布核对脚本、运行说明及隔离验证证据；没有改动运行中的认证代码、正式数据库结构或服务器 ERP 配置。
