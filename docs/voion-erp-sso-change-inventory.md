# ERP 接入 MaxKey：当前项目变更清单

核对日期：2026-11-02（Asia/Shanghai）。本次只核查本地源码、Git 差异和已保存的验收资料，没有连接正式数据库、执行迁移或修改服务器。

## 1. 审计范围与口径

审计基线为 `d7c9d9af1`，当前提交为 `6ba618726`，分支为 `voion-sso`。命令为 `git diff --name-status d7c9d9af1..6ba618726`。基线之后共 8 次提交、178 个变更文件，其中新增 112 个、修改 66 个；此数字覆盖 ERP 集成、企业微信、登录 UI、根路径部署、后台管理修复和验收图片，不能全部解释为 ERP 认证代码。

本次新建的分析文档、已有未跟踪文档和 `.codegraph/` 不计入上述 178 个文件。完整逐文件清单见末尾附录；新增 A、修改 M 均由 Git 差异直接生成。

| 目录 | 变更文件数 | 内容 |
| --- | ---: | --- |
| `maxkey-authentications/` | 21 | ERP 核心认证、员工/管理端 Provider、配置、依赖、测试 |
| `maxkey-persistence/` | 2 | 托管凭据接口及通用改密入口 |
| `maxkey-starter/` | 11 | 企业微信授权与 ERP 自动关联、测试、验证码配色 |
| `maxkey-webs/` | 3 | SQL Server 运行驱动及员工前端路径配置 |
| `deployment/` | 31 | 本地隔离验证、正式 DDL、Compose、反向代理、备份、交付验证 |
| `maxkey-web-frontend/` | 61 | 两端登录品牌、企微面板、回调、后台入口、资源 |
| `docs/` | 44 | ERP/企微/部署历史分析、测试记录及图像证据 |
| `maxkey-commons/` | 1 | 通用产品环境信息展示 |
| 仓库根目录 | 4 | Docker/Git 忽略、Linux 行尾、设计检查记录 |

## 2. 当前已经实现什么

当前改造包括“ERP 密码首次认证迁移”“迁移后的统一凭据管理”“ERP 服务端 HMAC 兼容桥”“企业微信已验证身份自动匹配 ERP”四部分。MySQL 仍是 SSO 主身份库，SQL Server 是独立 ERP 来源库，不是把 MaxKey 的数据库整体替换为 SQL Server。

ERP Windows 桌面程序的 OIDC 回调、应用登记和浏览器登录衔接是另一条接入链路。本仓库保存的正式说明记录当时仍需单独配置；本次所列修改也不能证明桌面客户端已经完成该链路。HMAC 密钥与 OIDC 客户端密钥、Token 验签证书用途不同。参见 [docs/voion-erp-production-runtime.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-production-runtime.md:13)。

历史文档同时记录另一个 VoionCore 仓库曾新增 `MaxKeyCredentialClient` / `MaxKeyCredentialRouter`，并适配旧 WCF、WebAPI、MVC、移动及 CAP 密码路径。本 MaxKey 仓库的差异不包含 `.cs` / `.csproj`，因此不能凭本仓库的清单断言那些 ERP 端代码未实现，也不能声称已经在此处核实所有 ERP 宿主正式部署。原始记录见 [docs/voion-erp-migration.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-migration.md:72)、[docs/voion-erp-verification.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-verification.md:22)。

本次已进一步核实 VoionCore 当前源码：另有 **22 个 MaxKey 接入相关文件，其中 16 个是未提交修改、6 个是未跟踪新增**，不计入本仓库的 178 个文件。7 个 `SSOManage.cs` 的 8 个验密位置、两套 WCF 密码入口及 CAP 密码事件均有适配；但客户端仍只接受 `ERPDATANEW_LOCAL`，不能据此认定正式 ERP 宿主已经接通。完整文件与行号见 [ERP 端变更附录](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-client-change-inventory.md)。附录另说明早期独立身份产品资料的取证边界，这些资料未纳入当前 MaxKey 接入交付清单。

## 3. 数据库修改

### 3.1 MaxKey MySQL：新增五张扩展表

交付脚本为 [deployment/docker/erp/mysql-migration.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/mysql-migration.sql:1)。脚本使用 `CREATE TABLE IF NOT EXISTS`，不对既有用户或授权执行批量修改。

| 新增表 | 作用与约束 | 来源 |
| --- | --- | --- |
| `mxk_voion_migration` | ERP 来源行、永久账号、SSO 用户、机构、操作号、迁移阶段及凭据版本；来源行主键，用户、机构用户名、操作号唯一 | 同文件第 2 行 |
| `mxk_voion_operation` | 改密/重置操作号、请求摘要、结果及版本，供幂等重试及状态查询 | 第 19 行 |
| `mxk_voion_nonce` | 跨实例记录签名请求 nonce，防止重放 | 第 27 行 |
| `mxk_voion_attempt` | 按机构和用户名保存错误认证计数 | 第 31 行 |
| `mxk_voion_password_history` | 按用户和版本保存迁移后密码历史 | 第 38 行 |

企业微信自动建档复用 `mxk_voion_migration`，增加 `IDENTITY_ONLY` 状态值；未新增一套企业微信密码表，也不把这一步伪装为密码迁移完成。实施说明见 [docs/voion-wecom-auto-binding.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-auto-binding.md:13)。

### 3.2 正式 ERP SQL Server：一张表、一个保护触发器

正式一次性脚本为 [deployment/server/erp/sqlserver-migration.production.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-migration.production.sql:1)，选择 `ERPDATANEW` 后创建：

1. `dbo.voion_maxkey_migration`：8 个字段，记录来源、`pass_hd.autokey`、永久账号 GUID、SSO 用户 ID、ERP 用户名、操作号、完成状态和 UTC 时间；来源加行号为主键，账号和操作号唯一。
2. `dbo.tr_pass_hd_maxkey_password_guard`：对 `pass_hd` 的 UPDATE/DELETE 生效。已有 COMPLETE 登记时，阻止密码改变、账号名改变或删除来源行；按字节比较密码和用户名，并区分 NULL 与空值。普通资料、启用状态及未迁移账号的更新仍可执行。参见同文件第 24 行。

当前正式版本没有 `VOION.MaxKey.SchemaVersion` 扩展属性，没有新增角色或复杂版本判断；对象已存在时不能重复执行。这是用户要求的一次性初始化版本，不能与早期评估稿中的“计划增加”混用。现有业务表列和既有触发器定义没有由该脚本重建。参见 [deployment/server/erp/README.md](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/README.md:5)。

另外新增：

- [deployment/server/erp/sqlserver-preflight.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-preflight.sql:1)：只读核对数据库身份、必需字段、账号汇总、用户名/工号歧义、哈希外形、索引、触发器及权限，避免直接套用测试库表定义。
- [deployment/server/erp/sqlserver-verify.production.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-verify.production.sql:1)：只读检查登记表、触发器是否启用及迁移账号数量。
- [deployment/server/erp/tests/test_production_migration.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/tests/test_production_migration.py:89)：一次性 SQL Server 容器测试正式交付 DDL，包括保持业务触发器、普通更新、托管改密/改名/删除拦截、多行回滚、NULL 改空值等。

### 3.3 本地隔离库脚本与正式脚本分开

- [deployment/docker/erp/sqlserver-fixture.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/sqlserver-fixture.sql:1) 仅创建最小 `ERPDATANEW_LOCAL` 测试表：`pass_hd`、`sys_account_lockout`，不是正式业务表升级脚本。
- [deployment/docker/erp/sqlserver-migration.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/sqlserver-migration.sql:1) 校验当前库必须为 `ERPDATANEW_LOCAL`，创建本地登记表和保护触发器。它的早期本地触发器主要保护密码/删除，正式版进一步覆盖用户名改变和 NULL 边界，不能拿它替代正式脚本。

## 4. 部署、配置与交付修改

### 4.1 本地验证环境

| 文件 | 已实现内容 |
| --- | --- |
| [deployment/docker/docker-compose.erp.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-compose.erp.yml:1) | 增加独立 SQL Server 2022 容器、数据卷、回环 11433 端口及健康检查；员工端和管理端从本仓库构建并加载 ERP profile/外置配置 |
| [deployment/docker/docker-compose.local.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-compose.local.yml:1) | MySQL 独立持久卷和健康检查；应用内部端口收敛，统一入口仅绑定回环 18080 |
| [deployment/docker/erp/application-erp.properties.example](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/application-erp.properties.example:1) | 提供启用开关、稳定来源、机构、试点白名单、SQL Server 地址、两类服务密钥及仅本地 HTTP 例外；密码均为占位值 |
| [deployment/docker/erp/New-ErpPilotEnvironment.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/New-ErpPilotEnvironment.ps1:1) | 首次生成随机 SQL 密码和两类独立服务密钥，写入 Git 忽略的本地配置；拒绝覆盖已有环境 |
| [deployment/docker/erp/Initialize-ErpPilot.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/Initialize-ErpPilot.ps1:1) | 在本机初始化两库扩展结构；可从外部来源精确只读复制一个试点账号及锁定记录到隔离库，拒绝覆盖已有试点，不写来源 |
| [deployment/docker/erp/Test-ErpBridge.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/Test-ErpBridge.ps1:1) | 建立专用合成账号，调用外部 VoionCore 的 .NET 测试程序联调真实 Java 接口；最后核对 ERP 哈希未被修改并清理合成数据 |

### 4.2 正式环境

| 文件 | 已实现内容 |
| --- | --- |
| [deployment/server/application-deploy.properties](D:/Lee/Project/VoionNext/MaxKey/deployment/server/application-deploy.properties:22) | 把 `ERP_ENABLED`、来源、白名单、预期主机/库名、JDBC、数据库身份、普通/特权 HMAC 密钥和企微自动关联配置映射为外置环境变量；正式关闭本地 HTTP 例外 |
| [deployment/server/compose.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/server/compose.yml:1) | MySQL、auth、admin、gateway 四个服务；两端共同加载 `.env.erp`，MySQL/配置/静态资源持久化，仅网关发布 HTTP 80，日志轮转及自动重启 |
| [deployment/server/bootstrap.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/bootstrap.py:9) | 新环境生成管理员、数据库、JWT/刷新签名凭据；创建默认关闭 ERP 的 `.env.erp`；停用演示身份和应用，不导入本地 ERP 身份；已有 `.env` 时拒绝重跑 |
| [deployment/server/backup.sh](D:/Lee/Project/VoionNext/MaxKey/deployment/server/backup.sh:11) | 数据库事务快照包含触发器；将 `.env.erp`、secrets、配置、镜像清单和完整静态目录一并备份，保持迁移映射与密钥一致 |
| [deployment/server/README.md](D:/Lee/Project/VoionNext/MaxKey/deployment/server/README.md:40) | 保存实际架构、启动/更新/恢复步骤、配置与密钥位置及发布验证记录 |
| [.gitignore](D:/Lee/Project/VoionNext/MaxKey/.gitignore:61)、[.dockerignore](D:/Lee/Project/VoionNext/MaxKey/.dockerignore:1) | 排除运行密码、ERP 本地快照、secrets、数据库、备份、发布包等，避免纳入 Git 或镜像构建上下文 |
| [.gitattributes](D:/Lee/Project/VoionNext/MaxKey/.gitattributes:3) | Linux 部署文件保持 LF 行尾，避免 Windows 检出后不能在 Linux 执行 |

正式配置中的 MySQL 仍为主身份库，ERP JDBC 额外连接独立 SQL Server。主机/库名并非从任意客户端请求读取；代码和配置还显式约束预期环境。

`bootstrap.py` 不是一键注册 ERP OIDC 应用或导出 OIDC 证书的工具，它默认写 `ERP_ENABLED=false`，负责初始部署凭据与平台初始化。五张 MySQL ERP 扩展表仍由独立 SQL 脚本交付。真实启用值和 `secrets/erp-service-integration.json` 属于服务器运行文件，不在 Git 差异中保存。相关交付说明见 [docs/voion-erp-production-runtime.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-production-runtime.md:13)。

### 4.3 通用 SSO 部署配套变化

这些修改支持 ERP、MES 等应用共用当前 SSO，但不等于新增 ERP 业务认证逻辑：

- `deployment/server/nginx.conf.template`、`nginx.conf` 和 `render_nginx.py`：公开域名/协议/端口参数化，把 LB 终止 HTTPS 后的公开地址传给应用；员工入口根路径、旧 `/maxkey/` 兼容、管理端、认证 API 和企微域名认证文件分流。证据：[deployment/server/nginx.conf.template](D:/Lee/Project/VoionNext/MaxKey/deployment/server/nginx.conf.template:65)、[deployment/server/render_nginx.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/render_nginx.py:9)。
- `activate-root-frontend.py`：检查归档 SHA-256、路径和根路径构建，完整备份静态资源，保留旧目录，原子替换入口；`verify_root_deployment.py` 做只读发布检查。证据：[deployment/server/activate-root-frontend.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/activate-root-frontend.py:48)、[deployment/server/verify_root_deployment.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/verify_root_deployment.py:23)。
- `deployment/docker/docker-compose.yml`、`docker-nginx/default.conf`，员工前端 Dockerfile/`angular.json`/`nginx.conf` 及 `application-maxkey.properties`：使用本地构建的根路径员工 SPA，默认后端前端路径为空，兼容旧链接。
- `admin_entry.py`、管理端静态 CAS 回调、`repair-voion-branding.sql`、后台入口/中文显示及各自测试：修复内置后台应用和品牌显示，保留管理员组授权边界。它们不授予迁移员工管理员权限，也不注册 ERP OIDC 客户端。

员工前端还有以下登录链路配套修订：`callback.component.ts` 增加验证中、错误及返回登录状态，识别持久化 Token，确保集团企微始终回到服务端核验，避免残留其他账号会话导致错误关联；`authn.service.ts` 兼容外部授权返回时缺少 referrer；手工关联组件修复模态数据、可选页签服务、短信按钮及成功/失败处理，供其他提供者和兼容入口使用。集团企微自动关联不再依赖这个手工窗口。登录 TS/HTML/LESS 及 spec 则接入官方 WWLogin 的客户端快速确认/扫码能力并稳定页签布局。这些是用户界面和第三方登录修订，不是新增 ERP HMAC 或 OIDC 协议。

## 5. 构建依赖修改

| 文件 | 差异 |
| --- | --- |
| [maxkey-authentications/maxkey-authentication-provider/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/build.gradle:4) | 增加 `mssql-jdbc:13.4.0.jre11`，JUnit Platform launcher，启用 `useJUnitPlatform()` |
| [maxkey-authentications/maxkey-authentication-provider-mgt/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider-mgt/build.gradle:4) | 增加 SQL Server 驱动；第 26 行直接共享认证模块的 `authn/erp` 源码目录，避免引入两个模块的同名 Provider |
| [maxkey-starter/maxkey-starter-social/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/build.gradle:6) | 增加 JUnit Platform 和 SQL Server 测试运行驱动，使企微/ERP 两库测试可独立运行 |
| [maxkey-webs/maxkey-web-maxkey/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-webs/maxkey-web-maxkey/build.gradle:32) | 员工认证应用打包 SQL Server 运行驱动 |
| [maxkey-webs/maxkey-web-mgt/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-webs/maxkey-web-mgt/build.gradle:32) | 管理应用打包 SQL Server 运行驱动 |

因此当前是既有 MaxKey 员工端/管理端内的 ERP 适配模块，并没有在本仓库新增独立 ERP 中间层产品或另一个必须部署的业务应用。

## 6. 自动化测试与历史验收资料

本次只做代码清单核对，没有重新运行测试或修改合成账号。下列为已新增的测试文件及历史记录，不能将历史通过记录等同于本次重新验收正式 ERP。

认证模块新增四个 Java 测试文件：

- `ErpPasswordVerifierTest.java`：历史 ERP 密码算法兼容。
- `ErpMigrationSettingsTest.java`：白名单大小写、全量开关及预期主机限制。
- `ErpMigrationIntegrationTest.java`：当前源码定义 21 个测试方法，覆盖真实隔离 MySQL/SQL Server 的迁移、并发、恢复、禁回退、状态、写保护、改密幂等及签名检查；需显式设置 `VOION_ERP_INTEGRATION=true` 才运行。
- `ErpFederatedLoginCredentialTest.java`：受信登录按稳定用户 ID/用户名/机构读取，避免宽泛用户名别名歧义。

企微模块新增 `WecomErpAutoBindIntegrationTest.java`、`AuthWeChatEnterpriseWebRequestCostTest.java`，覆盖自动关联及 OAuth state/回调契约。另有前端 `login.component.spec.ts`、`Test-ErpBridge.ps1`、正式 DDL Python 测试、根路径及管理回调测试。所有文件逐项列于附录。

历史资料：

- [docs/voion-erp-verification.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-verification.md:5) 记录本地两库、.NET 桥、构建及真实用户浏览器试点；该文档第 62 行明确完整 ERP 宿主的权限/会话等回归边界。
- [docs/voion-erp-production-runtime.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-production-runtime.md:5) 记录正式配置启用及接口签名检查，以及当时 Windows 桌面 OIDC 尚需独立接入的阶段边界；ERP 端当前凭据桥修改及取证范围见附录。
- `docs/evidence/voion-erp-*.json`、两张 ERP 试点登录图及 `docs/ui/voion-login/erp-enabled-*.png` 为保存的脱敏验收材料。
- `docs/voion-wecom-auto-binding.md` 和对应 JSON 为后续企业微信与 ERP 身份衔接的实现、测试和发布记录。

早期 `voion-erp-migration.md` / `voion-erp-rollout-review.md` 中“只能连接本地”“正式部署需另行修订”属于当时阶段说明；应以当前代码、正式 DDL 和 `voion-erp-production-runtime.md` 判断现状，不能把全部待办直接认定为当前仍未完成。

## 7. 认证、迁移、凭据管理及企微关联代码

### 7.1 新增九个 ERP 核心类

| 文件 | 实现内容 |
| --- | --- |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:61) | 统一入口：首次密码认证迁移、企微只建立身份、已迁移认证、跨库补偿、统一改密/重置、版本及幂等状态查询、密码历史和错误计数 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/SqlServerErpRepository.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/SqlServerErpRepository.java:46) | 通过独立 JDBC 读取 `pass_hd`、`sys_account_lockout`；用户名优先、唯一工号兜底，企微仅精确用户名；核对数据库身份及状态；短事务再次核验来源后写迁移完成登记 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifier.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifier.java:23) | 兼容 BCrypt（$2a/$2b/$2y，成本 4–16）、MD5 十六进制、Base64(SHA1(SHA256(UTF8(password)))) 历史密码；不把旧超级密码作为普通身份凭据 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java:46) | `POST /internal/voion/credentials`，在认证端公开上下文下为 `/sign/internal/voion/credentials`；支持 VERIFY、VERSION、CHANGE、TOKEN_CHANGE、RESET、STATUS |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationConfiguration.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationConfiguration.java:19) | 默认关闭的 ERP 装配；创建配置、SQL Server 独立数据源、仓库和迁移服务；验证预期主机与实际库名。桥接控制器另以相同开关控制注册 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationSettings.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationSettings.java:14) | 保存来源、机构、白名单及两类服务密钥；普通/特权密钥至少 32 字符且不能相同，诊断文本隐藏凭据。主机、库名、HTTP 例外与企微配置由各入口另行注入 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpServiceSignature.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpServiceSignature.java:1) | 服务端 HMAC-SHA256 签名计算，支持 .NET 客户端的原始 JSON 协议；签名比较由桥接控制器执行 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpAuthenticationException.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpAuthenticationException.java:1) | 承载可区分的凭据、身份歧义/冲突、状态、迁移忙/未完成、服务不可用、密码策略等结果码 |
| [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredential.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredential.java:1) | 承载已由受信 ERP/企微流程验证的稳定 userId、username、instid，避免再用手机号/邮箱别名解析身份 |

### 7.2 迁移和认证行为

- 员工普通登录在原验证码等检查后进入 `authenticate`；原生账号仍走既有认证，来源账号首次成功时创建 SSO 身份，使用 BCrypt 工作因子 11 保存新哈希，不保存可还原密码，不把 ERP 权限等级转换为管理员权限。
- 首登凭据与 MySQL 迁移状态一起写入，使用来源账号的 MySQL `GET_LOCK` 使并发首登串行；通过 PREPARING、PENDING_ERP、FAILED、COMPLETE 状态恢复同一操作和同一身份。SQL Server 完成登记在短事务中再次验证来源，不长期持有两个数据库事务。
- 已完成迁移的认证仍读取 ERP 有效/删除/锁定状态，但只校验 MySQL 当前凭据；错误、超时、半完成迁移均不恢复旧 ERP 哈希认证。
- 普通用户资料只在规定建档流程复制。该实现没有因首次认证而建立全集团组织树或持续增量同步，也没有将旧 ERP 历史密码表整体导入。
- 企微首登走 `authenticateFederated`，只创建 `IDENTITY_ONLY` 身份，密码为空、凭据版本为 0，不写 ERP 密码迁移 COMPLETE。以后用户正确输入 ERP 密码时复用同一身份转入正常迁移；不生成第二个账号。

方法位置见 [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:84)（企微身份）、[maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:167)（首迁移）、[maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:221)（建档）、[maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:241)（已迁移验证）、[maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:419)（串行锁）。

### 7.3 修改既有认证与改密入口

| 范围 | 变更文件 | 作用 |
| --- | --- | --- |
| 员工认证模块 | `NormalAuthenticationProvider.java` | 保留验证码和普通登录前置检查，调用 ERP 首次迁移或托管认证；原生用户保留既有逻辑 |
| 管理认证模块 | `NormalAuthenticationProvider.java` | 只接入已托管用户验证，不通过管理登录自动创建 ERP 身份；保留原管理端用户类型限制 |
| 两个认证模块 | 各自 `TrustedAuthenticationProvider.java` | 针对受信 ERP 凭证用 userId、username、instid 加载并核对同一用户 |
| 两个认证模块 | 各自 `AuthnProviderAutoConfiguration.java` | 导入 ERP 配置，注入迁移服务 |
| 持久层 | 新增 `ManagedCredentialService.java` | 提供托管凭据归属判断及改密服务契约 |
| 持久层 | 修改 `UserInfoServiceImpl.java` | 在用户改密、管理重置、找回改密及通用密码保存路径显式路由托管凭据，避免普通保存逻辑绕过版本、历史和统一密码策略 |

具体路径见末尾逐文件附录。`ErpMigrationService` 第 276 行及第 301 行统一执行改密、版本冲突、操作号幂等、载荷摘要和最近五次密码历史校验。哈希、版本、历史和结果在同一个 MySQL 事务提交，不向 ERP 密码字段写回新密码。

### 7.4 内部凭据协议与服务边界

- HTTPS 默认必需；只有显式本地配置例外。原始 JSON 最大 16,384 字符。
- 请求头 `X-Voion-Time`、`X-Voion-Nonce`、`X-Voion-Signature`；签名为 HMAC-SHA256(time + 换行 + nonce + 换行 + 原始 JSON)；时间窗 ±120 秒。
- nonce 写入共享 MySQL，拒绝跨实例重放。普通密钥与 TOKEN_CHANGE/RESET 所需特权密钥分开。
- VERIFY 仅处理已有托管映射，不为完全未建档用户隐式创建身份。COMPLETE 只验证新哈希；IDENTITY_ONLY 或待完成映射可在验证当前 ERP 密码后推进/恢复迁移。VERSION 返回并发版本；CHANGE 校验旧密码；TOKEN_CHANGE/RESET 由 ERP 服务先完成操作者授权；STATUS 查询原操作结果。此处以当前 `ErpMigrationService.verify` 的实现为准，历史说明中“只验证已迁移”的简写不能扩大为“只接受 COMPLETE”。
- 该桥不签发 OIDC access_token/id_token，不建立 ERP 业务会话，也不把密码与 HMAC 密钥下发 Windows 终端。

入口证据：[maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java:49)；协议示例及结果码见 [docs/voion-erp-migration.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-migration.md:91)。

### 7.5 企业微信与 ERP 自动关联

新增 `WecomErpAutoBindService`。在服务端 OAuth code 验证得到企业微信 UserId 后，限制指定 corpId、agentId、机构，按 ERP `pass_hd.user_name` 唯一匹配，不按姓名、手机号或有歧义的 `idno` 回退。每次登录仍核对 ERP 身份和状态；事务锁下建立或复用 SSO 对应关系，不覆盖其他身份。

改动 `AbstractSocialSignOnEndpoint`、`SocialSignOnEndpoint`、`JdbcSocialsAssociateService`、`SocialSignOnProviderService`、`SocialSignOnAutoConfiguration` 及 `AuthWeChatEnterpriseWebRequestCost`，包括回调先自动关联、受信登录传递、禁止手工覆盖托管企微关联、OAuth state 与回调行为、企微内授权和普通浏览器登录面板。这里既有 ERP 身份联动，也有通用企微授权/桌面浏览器修订。

证据：[maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/WecomErpAutoBindService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/WecomErpAutoBindService.java:63)，实施及身份阶段说明见 [docs/voion-wecom-auto-binding.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-auto-binding.md:5)。

### 7.6 当前 MaxKey 差异未改写的范围

Git 在本审计范围没有列出任何 `maxkey-protocols/` 或 `maxkey-synchronizers/` 文件变化。OIDC/OAuth/CAS 协议主体沿用现有框架；“企微自动登录”也没有实现一套部门/员工持续同步。前一轮企微通讯录同步配置方案属于分析建议，尚未转为本清单中的代码。

VoionCore 仓库的服务端凭据桥适配由独立清单列明，不能仅凭本 MaxKey 仓库的差异将其视为“未实现”。早期核查还曾看到非 MaxKey 的独立身份产品资料，但交付前复核时已不在当前工作区，本次不作为现有交付或生产部署证据。参见 [ERP 端变更附录](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-client-change-inventory.md)。


## 8. 提交记录

| 提交 | 主题 |
| --- | --- |
| `f6636588a` | 完成旺盈统一登录及 ERP、企业微信集成，集中包含核心适配、本地/正式交付材料 |
| `c2bf2d319` | 稳定登录页签并接入企业微信桌面快速登录 |
| `757c19df1` | 员工 SSO 入口移至域名根路径 |
| `bb1fa804d` | 保留旧 SSO 资源路径 |
| `113c43eee` | 公开 URL 参数化及根路径发布验证 |
| `a50f706e4` | 保存根路径发布/恢复证据 |
| `f6463a3e6` | 对齐独立部署后端的默认前端路径 |
| `6ba618726` | 修复管理员中文显示和门户后台入口 |

## 附录：基线之后的全部 178 个变更文件

此附录包含“ERP 直接改造”和“同期平台配套改造”。图片、品牌、多语言及管理后台修复保留在清单中，但不能据此把它们归为 ERP 密码迁移算法。A 表示新增，M 表示修改。

| 变更 | 范围 | 文件 |
| --- | --- | --- |
| A | 工程交付/设计记录 | [.dockerignore](D:/Lee/Project/VoionNext/MaxKey/.dockerignore:1) |
| M | 工程交付/设计记录 | [.gitattributes](D:/Lee/Project/VoionNext/MaxKey/.gitattributes:1) |
| M | 工程交付/设计记录 | [.gitignore](D:/Lee/Project/VoionNext/MaxKey/.gitignore:1) |
| A | 数据库/部署/验证 | [deployment/docker/docker-compose.erp.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-compose.erp.yml:1) |
| A | 数据库/部署/验证 | [deployment/docker/docker-compose.local.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-compose.local.yml:1) |
| M | 数据库/部署/验证 | [deployment/docker/docker-compose.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-compose.yml:1) |
| M | 数据库/部署/验证 | [deployment/docker/docker-nginx/default.conf](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/docker-nginx/default.conf:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/Initialize-ErpPilot.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/Initialize-ErpPilot.ps1:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/New-ErpPilotEnvironment.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/New-ErpPilotEnvironment.ps1:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/Test-ErpBridge.ps1](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/Test-ErpBridge.ps1:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/application-erp.properties.example](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/application-erp.properties.example:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/mysql-migration.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/mysql-migration.sql:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/sqlserver-fixture.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/sqlserver-fixture.sql:1) |
| A | 数据库/部署/验证 | [deployment/docker/erp/sqlserver-migration.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/docker/erp/sqlserver-migration.sql:1) |
| A | 数据库/部署/验证 | [deployment/server/README.md](D:/Lee/Project/VoionNext/MaxKey/deployment/server/README.md:1) |
| A | 数据库/部署/验证 | [deployment/server/activate-root-frontend.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/activate-root-frontend.py:1) |
| A | 数据库/部署/验证 | [deployment/server/admin_entry.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/admin_entry.py:1) |
| A | 数据库/部署/验证 | [deployment/server/application-deploy.properties](D:/Lee/Project/VoionNext/MaxKey/deployment/server/application-deploy.properties:1) |
| A | 数据库/部署/验证 | [deployment/server/backup.sh](D:/Lee/Project/VoionNext/MaxKey/deployment/server/backup.sh:1) |
| A | 数据库/部署/验证 | [deployment/server/bootstrap.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/bootstrap.py:1) |
| A | 数据库/部署/验证 | [deployment/server/compose.yml](D:/Lee/Project/VoionNext/MaxKey/deployment/server/compose.yml:1) |
| A | 数据库/部署/验证 | [deployment/server/erp/README.md](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/README.md:1) |
| A | 数据库/部署/验证 | [deployment/server/erp/sqlserver-migration.production.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-migration.production.sql:1) |
| A | 数据库/部署/验证 | [deployment/server/erp/sqlserver-preflight.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-preflight.sql:1) |
| A | 数据库/部署/验证 | [deployment/server/erp/sqlserver-verify.production.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/sqlserver-verify.production.sql:1) |
| A | 数据库/部署/验证 | [deployment/server/erp/tests/test_production_migration.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/erp/tests/test_production_migration.py:1) |
| A | 数据库/部署/验证 | [deployment/server/nginx.conf](D:/Lee/Project/VoionNext/MaxKey/deployment/server/nginx.conf:1) |
| A | 数据库/部署/验证 | [deployment/server/nginx.conf.template](D:/Lee/Project/VoionNext/MaxKey/deployment/server/nginx.conf.template:1) |
| A | 数据库/部署/验证 | [deployment/server/render_nginx.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/render_nginx.py:1) |
| A | 数据库/部署/验证 | [deployment/server/repair-voion-branding.sql](D:/Lee/Project/VoionNext/MaxKey/deployment/server/repair-voion-branding.sql:1) |
| A | 数据库/部署/验证 | [deployment/server/tests/admin_callback.test.mjs](D:/Lee/Project/VoionNext/MaxKey/deployment/server/tests/admin_callback.test.mjs:1) |
| A | 数据库/部署/验证 | [deployment/server/tests/test_admin_entry.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/tests/test_admin_entry.py:1) |
| A | 数据库/部署/验证 | [deployment/server/tests/test_root_deployment.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/tests/test_root_deployment.py:1) |
| A | 数据库/部署/验证 | [deployment/server/verify_root_deployment.py](D:/Lee/Project/VoionNext/MaxKey/deployment/server/verify_root_deployment.py:1) |
| A | 工程交付/设计记录 | [design-qa.md](D:/Lee/Project/VoionNext/MaxKey/design-qa.md:1) |
| A | 文档/历史证据 | [docs/2026-10-30_ERP正式启用核查-report.md](D:/Lee/Project/VoionNext/MaxKey/docs/2026-10-30_ERP正式启用核查-report.md:1) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-login-ready.jpg](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-login-ready.jpg) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-login-success.jpg](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-login-success.jpg) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-pilot-status.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-pilot-status.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-production-ddl-tests-20261030.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-production-ddl-tests-20261030.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-production-enabled-20261030.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-production-enabled-20261030.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-production-preflight-20261030.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-production-preflight-20261030.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-erp-server-readiness-20261030.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-erp-server-readiness-20261030.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-sso-root-path-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-sso-root-path-20261031.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-wecom-autobind-deployment-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-wecom-autobind-deployment-20261031.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-wecom-autobind-tests-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-wecom-autobind-tests-20261031.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-wecom-browser-login-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-wecom-browser-login-20261031.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-wecom-identity-mapping-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-wecom-identity-mapping-20261031.json:1) |
| A | 文档/历史证据 | [docs/evidence/voion-wecom-login-panel-20261031.json](D:/Lee/Project/VoionNext/MaxKey/docs/evidence/voion-wecom-login-panel-20261031.json:1) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/captcha-1.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/captcha-1.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/captcha-2.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/captcha-2.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/captcha-3.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/captcha-3.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/captcha-4.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/captcha-4.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/captcha-palette.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/captcha-palette.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/deployed-login.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/deployed-login.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/live-employee.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/live-employee.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/captcha/live-management.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/captcha/live-management.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/comparison.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/comparison.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/desktop.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/desktop.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/erp-enabled-admin-captcha.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/erp-enabled-admin-captcha.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/erp-enabled-captcha.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/erp-enabled-captcha.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/form-comparison.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/form-comparison.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/mobile.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/mobile.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/provider-removed.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/provider-removed.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/reference.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/reference.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/server-admin-captcha.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/server-admin-captcha.png) |
| A | 文档/历史证据 | [docs/ui/voion-login/server-captcha.png](D:/Lee/Project/VoionNext/MaxKey/docs/ui/voion-login/server-captcha.png) |
| A | 文档/历史证据 | [docs/voion-admin-displayname-encoding.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-admin-displayname-encoding.md:1) |
| A | 文档/历史证据 | [docs/voion-admin-entry-repair.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-admin-entry-repair.md:1) |
| A | 文档/历史证据 | [docs/voion-admin-login-branding.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-admin-login-branding.md:1) |
| A | 文档/历史证据 | [docs/voion-erp-migration.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-migration.md:1) |
| A | 文档/历史证据 | [docs/voion-erp-production-runtime.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-production-runtime.md:1) |
| A | 文档/历史证据 | [docs/voion-erp-rollout-review.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-rollout-review.md:1) |
| A | 文档/历史证据 | [docs/voion-erp-verification.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-verification.md:1) |
| A | 文档/历史证据 | [docs/voion-sso-root-path-migration.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-sso-root-path-migration.md:1) |
| A | 文档/历史证据 | [docs/voion-wecom-auto-account-review.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-auto-account-review.md:1) |
| A | 文档/历史证据 | [docs/voion-wecom-auto-binding.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-auto-binding.md:1) |
| A | 文档/历史证据 | [docs/voion-wecom-browser-login.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-browser-login.md:1) |
| A | 文档/历史证据 | [docs/voion-wecom-login-troubleshooting.md](D:/Lee/Project/VoionNext/MaxKey/docs/voion-wecom-login-troubleshooting.md:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider-mgt/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider-mgt/build.gradle:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/authn/provider/impl/NormalAuthenticationProvider.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/authn/provider/impl/NormalAuthenticationProvider.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/authn/provider/impl/TrustedAuthenticationProvider.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/authn/provider/impl/TrustedAuthenticationProvider.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/autoconfigure/AuthnProviderAutoConfiguration.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider-mgt/src/main/java/org/dromara/maxkey/autoconfigure/AuthnProviderAutoConfiguration.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/build.gradle:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpAuthenticationException.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpAuthenticationException.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpBridgeController.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredential.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredential.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationConfiguration.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationConfiguration.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationService.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationSettings.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpMigrationSettings.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifier.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifier.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpServiceSignature.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/ErpServiceSignature.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/SqlServerErpRepository.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/erp/SqlServerErpRepository.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/provider/impl/NormalAuthenticationProvider.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/provider/impl/NormalAuthenticationProvider.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/provider/impl/TrustedAuthenticationProvider.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/authn/provider/impl/TrustedAuthenticationProvider.java:1) |
| M | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/autoconfigure/AuthnProviderAutoConfiguration.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/main/java/org/dromara/maxkey/autoconfigure/AuthnProviderAutoConfiguration.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredentialTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpFederatedLoginCredentialTest.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpMigrationIntegrationTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpMigrationIntegrationTest.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpMigrationSettingsTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpMigrationSettingsTest.java:1) |
| A | ERP 认证/凭据/测试 | [maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifierTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-authentications/maxkey-authentication-provider/src/test/java/org/dromara/maxkey/authn/erp/ErpPasswordVerifierTest.java:1) |
| M | 通用产品信息 | [maxkey-commons/maxkey-core/src/main/java/org/dromara/maxkey/web/ProductEnvironment.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-commons/maxkey-core/src/main/java/org/dromara/maxkey/web/ProductEnvironment.java:1) |
| A | ERP 托管改密入口 | [maxkey-persistence/src/main/java/org/dromara/maxkey/persistence/service/ManagedCredentialService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-persistence/src/main/java/org/dromara/maxkey/persistence/service/ManagedCredentialService.java:1) |
| M | ERP 托管改密入口 | [maxkey-persistence/src/main/java/org/dromara/maxkey/persistence/service/impl/UserInfoServiceImpl.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-persistence/src/main/java/org/dromara/maxkey/persistence/service/impl/UserInfoServiceImpl.java:1) |
| M | 验证码 UI | [maxkey-starter/maxkey-starter-captcha/src/main/resources/kaptcha.properties](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-captcha/src/main/resources/kaptcha.properties:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/build.gradle:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/anduin/request/AuthWeChatEnterpriseWebRequestCost.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/anduin/request/AuthWeChatEnterpriseWebRequestCost.java:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/AbstractSocialSignOnEndpoint.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/AbstractSocialSignOnEndpoint.java:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/SocialSignOnEndpoint.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/SocialSignOnEndpoint.java:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/JdbcSocialsAssociateService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/JdbcSocialsAssociateService.java:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/SocialSignOnProviderService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/SocialSignOnProviderService.java:1) |
| A | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/WecomErpAutoBindService.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/authn/support/socialsignon/service/WecomErpAutoBindService.java:1) |
| M | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/autoconfigure/SocialSignOnAutoConfiguration.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/main/java/org/dromara/maxkey/autoconfigure/SocialSignOnAutoConfiguration.java:1) |
| A | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/test/java/org/dromara/anduin/request/AuthWeChatEnterpriseWebRequestCostTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/test/java/org/dromara/anduin/request/AuthWeChatEnterpriseWebRequestCostTest.java:1) |
| A | 企微与 ERP 联动/授权 | [maxkey-starter/maxkey-starter-social/src/test/java/org/dromara/maxkey/authn/support/socialsignon/WecomErpAutoBindIntegrationTest.java](D:/Lee/Project/VoionNext/MaxKey/maxkey-starter/maxkey-starter-social/src/test/java/org/dromara/maxkey/authn/support/socialsignon/WecomErpAutoBindIntegrationTest.java:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/public/passport/trust/auth/index.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/public/passport/trust/auth/index.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/core/i18n/i18n.service.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/core/i18n/i18n.service.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/core/startup/startup.service.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/core/startup/startup.service.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.html:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.less](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.less:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/basic.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/widgets/i18n.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/basic/widgets/i18n.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.less](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.less:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/layout/passport/passport.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.less](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.less:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/routes/passport/login/login.component.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/service/authn.service.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/service/authn.service.ts:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/shared/branding.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/shared/branding.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/app/shared/utils/knowhost.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/app/shared/utils/knowhost.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/app-data.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/app-data.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/en-US.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/en-US.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/zh-CN.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/zh-CN.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/zh-TW.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/i18n/zh-TW.json:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/logo.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/logo.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/manufacturing.jpg](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/manufacturing.jpg) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/voion-auth-favicon.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/assets/voion/voion-auth-favicon.png) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/index.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/index.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-mgt-ng/src/style-icons.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-mgt-ng/src/style-icons.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/Dockerfile](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/Dockerfile:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/angular.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/angular.json:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/design-qa.md](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/design-qa.md:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/nginx.conf](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/nginx.conf:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/package.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/package.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/core/i18n/i18n.service.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/core/i18n/i18n.service.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.less](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.less:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/layout/passport/passport.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/callback.component.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/callback.component.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.less](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.less:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.spec.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.spec.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/login/login.component.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/socials-provider-bind-user/socials-provider-bind-user.component.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/socials-provider-bind-user/socials-provider-bind-user.component.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/socials-provider-bind-user/socials-provider-bind-user.component.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/routes/passport/socials-provider-bind-user/socials-provider-bind-user.component.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/service/authn.service.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/service/authn.service.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/app/shared/utils/knowhost.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/app/shared/utils/knowhost.ts:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/app-data.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/app-data.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/en-US.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/en-US.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/zh-CN.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/zh-CN.json:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/zh-TW.json](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/i18n/zh-TW.json:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/README.md](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/README.md:1) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/logo.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/logo.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/manufacturing.jpg](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/manufacturing.jpg) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon-ai.ico](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon-ai.ico) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon-ai.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon-ai.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.ico](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.ico) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.svg](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-auth-favicon.svg) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth-120.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth-120.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth-ai.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth-ai.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth.png](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth.png) |
| A | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth.svg](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/assets/voion/voion-wecom-auth.svg) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/index.html](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/index.html:1) |
| M | 前端/登录/品牌/回调 | [maxkey-web-frontend/maxkey-web-ng/src/style-icons.ts](D:/Lee/Project/VoionNext/MaxKey/maxkey-web-frontend/maxkey-web-ng/src/style-icons.ts:1) |
| M | 构建/公开路径配置 | [maxkey-webs/maxkey-web-maxkey/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-webs/maxkey-web-maxkey/build.gradle:1) |
| M | 构建/公开路径配置 | [maxkey-webs/maxkey-web-maxkey/src/main/resources/application-maxkey.properties](D:/Lee/Project/VoionNext/MaxKey/maxkey-webs/maxkey-web-maxkey/src/main/resources/application-maxkey.properties:1) |
| M | 构建/公开路径配置 | [maxkey-webs/maxkey-web-mgt/build.gradle](D:/Lee/Project/VoionNext/MaxKey/maxkey-webs/maxkey-web-mgt/build.gradle:1) |
