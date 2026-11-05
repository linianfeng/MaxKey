# 通过 ERP 密码首次登录 MaxKey

本阶段在本地隔离库验证首次登录迁移和旧 ERP 凭据兼容接口。实际 ERP 服务器只读，不能通过当前配置把真实账号切换到本地 MaxKey。

试点白名单为 `50125`。已迁移账号后续只验证 MaxKey 密码；MaxKey 不可用、密码错误、版本冲突都不会回退 ERP。旧 ERP 数据库保留的哈希不再用于托管账号认证。

## 启动本地试点

要求 Windows PowerShell 7、Java 21 或更高版本、Docker Desktop/Compose 2.24.4 或更高版本，以及可用的 .NET Framework MSBuild。项目使用 Gradle Wrapper。

在仓库根目录构建：

```powershell
.\gradlew.bat :maxkey-authentications:maxkey-authentication-provider:test :maxkey-webs:maxkey-web-maxkey:bootJar :maxkey-webs:maxkey-web-mgt:bootJar --no-daemon
Set-Location deployment/docker
& ./erp/New-ErpPilotEnvironment.ps1
docker compose --env-file .env.erp.local -f docker-compose.yml -f docker-compose.local.yml -f docker-compose.erp.yml up -d mysql voion-erp-sql
```

`New-ErpPilotEnvironment.ps1` 只在首次安装运行。它生成独立 SQL Server 密码及两个不同的服务密钥，写入已忽略的 `.env.erp.local` 和 `.erp-local/config/application-erp.properties`；再次执行会拒绝覆盖已有密码。

等待 SQL Server 健康检查通过后，只读导入指定账号：

```powershell
$sourceServer = Read-Host '只读 ERP 来源服务器，格式 host,port'
$sourceUser = Read-Host '来源 SQL 登录账号'
$sourcePassword = Read-Host '来源 SQL 登录密码' -AsSecureString
& ./erp/Initialize-ErpPilot.ps1 -SourceServer $sourceServer -SourceDatabase ERPDATANEW -SourceUser $sourceUser -SourcePassword $sourcePassword -PilotUser 50125
docker compose --env-file .env.erp.local -f docker-compose.yml -f docker-compose.local.yml -f docker-compose.erp.yml up -d --build
```

初始化工具拒绝覆盖已存在的本地试点账号。来源连接使用只读意图，只执行定向 SELECT；安装脚本仅对本机 `ERPDATANEW_LOCAL` 执行。密码及快照不写入仓库文件。

访问 [认证端](http://127.0.0.1:18080/)，使用同一个 ERP 用户密码并手动输入验证码。管理端为 [本地管理页](http://127.0.0.1:18080/maxkey-mgt/)。迁移不会把 ERP 权限等级转换为 MaxKey 管理员权限。

端口仅绑定回环地址：MaxKey `18080`、隔离 SQL Server `11433`、MaxKey MySQL `13306`。数据存储在独立 Docker 卷中。正式 SQL Server 地址不能配置到试点认证数据源：启动时同时校验允许的本地地址及实际数据库名。

## 首次认证与恢复

```mermaid
sequenceDiagram
    participant U as 用户
    participant M as MaxKey 普通登录
    participant E as 本地 ERP SQL Server
    participant D as MaxKey MySQL
    U->>M: 密码及验证码
    M->>M: 验证码、输入检查
    M->>D: 查身份映射
    alt 尚未迁移
        M->>E: 精确用户名优先、唯一工号兜底
        M->>M: 状态、锁定、普通密码验证
        M->>D: 保存待回写用户及幂等操作
        M->>E: 短事务再次核对来源并登记 COMPLETE
        M->>D: 激活用户并完成映射
    else 已完成迁移
        M->>E: 检查来源账号仍有效
        M->>D: 只验证最新 MaxKey 哈希
    end
    M-->>U: 建立 MaxKey 会话
```

ERP 的 `dbo.voion_maxkey_migration` 记录来源行、永久 GUID、MaxKey 用户、操作号和完成状态。主键包含来源环境和 `autokey`，不会按同名或相同手机号自动合并身份。

MySQL 的 `mxk_voion_migration` 记录 `PREPARING`（身份及凭据已保存）、`PENDING_ERP`（待来源确认）、`COMPLETE`（双方确认）或 `FAILED`（回写/提交失败）状态。只有 `COMPLETE` 可登录；其余用户保持未启用。MySQL 会话锁使同一来源账号的并发首次登录串行恢复；两个数据库之间不保持长事务。

来源回写失败后保留待完成用户。用户下一次使用当前 ERP 密码登录时恢复同一操作；凭据发生变化时重新验证，禁止残留的临时哈希放行。来源提交成功但响应丢失时按原操作号确认，不重复创建身份。

`dbo.tr_pass_hd_maxkey_password_guard` 阻止旧程序覆盖已迁移账号的密码或删除其来源行。停用账号应使用状态字段，不能通过删除重建继承旧映射。

本地确认完成后，不通过删除迁移标记或关闭 ERP 适配开关“回滚”；这会重新启用旧密码。实际发布和反向迁移需要独立评审。

## 旧 ERP 接口如何接入

VoionCore 新增 `MaxKeyCredentialClient` 和 `MaxKeyCredentialRouter`。SSO 主入口保留原应用签名、RSA 密码传输、ERP 会话、原令牌、业务权限和单设备规则。已识别的 WCF、WebAPI、MVC 和移动端密码验证路径在旧哈希/超级密码分支前显式调用路由器。

将以下配置项注入 ERP 本地宿主的受控配置存储：

| 配置 | 用途 |
| --- | --- |
| `MaxKeyMigrationEnabled` | 本地联调设置为 `true`；未部署默认关闭 |
| `MaxKeyCredentialEndpoint` | `http://127.0.0.1:18080/sign/internal/voion/credentials` |
| `MaxKeySourceId` | `local-erp-pilot` |
| `MaxKeyBridgeSecret` | 与本地 MaxKey 普通服务密钥相同 |
| `MaxKeyResetSecret` | 与本地 MaxKey 特权服务密钥相同 |

ERP 侧通过现有 ORM 默认主库读取迁移登记，无需额外的 `MaxKeyMigration` 连接串或预期数据库名。本地联调应先把测试宿主现有的 ORM 默认数据源指向隔离库；MaxKey 服务自己的来源数据库连接配置仍单独保留。只有明确启用后才读取迁移登记。登记存在但未完成、登记读取失败、MaxKey 验证失败或超时均不进入旧密码验证。数据库连接串和密钥不能提交到 ERP 源码。

普通改密、Token 改密和管理员重置分别保留其原入口的凭据证明或权限检查，再调用统一凭据服务。已迁移账号不执行 ERP 密码写入及 CAP 分发。迟到的旧 CAP 密码事件也会跳过托管账号。

## 内部凭据协议

全部操作使用 `POST /sign/internal/voion/credentials`，JSON 请求体最多 16,384 个字符。该接口不提供公开用户登录，不签发 OIDC 令牌，也不创建 ERP 会话。

请求头：

| 请求头 | 规则 |
| --- | --- |
| `X-Voion-Time` | UTC Unix 秒，允许 120 秒时差 |
| `X-Voion-Nonce` | 每次 HTTP 请求使用新 UUID |
| `X-Voion-Signature` | `HMAC-SHA256(secret, time + "\n" + nonce + "\n" + 原始JSON)` 的小写十六进制 |

随机数写入共享 MySQL，跨进程和多实例拒绝重放。原始 JSON 字节语义必须一致，不能在计算签名后重新排版。生产默认只允许 HTTPS；本地 HTTP 由 `maxkey.voion.erp.local-http` 显式开启，Compose 代理仅绑定回环地址。

| `action` | 必需字段 | 结果 |
| --- | --- | --- |
| `VERIFY` | `username`, `password` | 只验证已迁移用户 |
| `VERSION` | `username` | 返回并发版本，不构成用户登录证明 |
| `CHANGE` | `username`, `password`, `newPassword`, `operationId`, `credentialVersion` | 校验旧密码及策略后提交 |
| `TOKEN_CHANGE` / `RESET` | `username`, `newPassword`, `operationId`, `credentialVersion` | 使用独立特权密钥，由 ERP 入口预先验证会话/管理授权 |
| `STATUS` | `operationId` | 查询原请求是否已经提交 |

成功结果包含 `code=SUCCESS`、`userId` 和正数 `credentialVersion`。普通改密及特权操作均执行密码策略和迁移以来最近五次密码历史检查；新凭据只保存 BCrypt，不写可还原值。重复操作号和相同请求返回原提交结果；相同操作号配不同内容返回 `OPERATION_CONFLICT`。

密码操作在一个 MySQL 事务内提交哈希、版本、历史和操作结果。发生超时时先查询原操作，不假定失败。日志不输出原始请求体、数据库凭据或密码哈希。

| 结果码 | 调用方处理 |
| --- | --- |
| `INVALID_CREDENTIALS` | 凭据不匹配，不回退 ERP |
| `ACCOUNT_INACTIVE` / `ACCOUNT_LOCKED` | 拒绝新认证 |
| `AMBIGUOUS_IDENTITY` / `IDENTITY_CONFLICT` | 停止自动迁移，核对来源 |
| `MIGRATION_PENDING` / `MIGRATION_BUSY` | 不建立普通会话，恢复同一操作 |
| `VERSION_CONFLICT` | 重新读取状态或重新认证，不能覆盖新凭据 |
| `PASSWORD_POLICY` / `PASSWORD_HISTORY` | 展示可理解的改密失败结果 |
| `CHANGE_REQUIRED` | 不授予普通登录成功；通过受控改密入口处理 |
| `SERVICE_UNAVAILABLE` | 暂时不可用，不计为密码错误、不回退 |
| `SERVICE_UNAUTHORIZED` | 检查服务身份或传输配置，不重试用户密码 |

## 重跑验收

从仓库根目录运行真实数据库测试：

```powershell
$env:VOION_ERP_INTEGRATION='true'
$env:VOION_TEST_MYSQL_URL='jdbc:mysql://127.0.0.1:13306/maxkey?allowPublicKeyRetrieval=true&useSSL=false'
$env:VOION_TEST_SQL_PASSWORD=([IO.File]::ReadAllText('deployment/docker/.env.erp.local').Trim()).Substring(17)
.\gradlew.bat :maxkey-authentications:maxkey-authentication-provider:test --no-daemon
```

测试只操作 `JIT_TEST_*` 合成账号，不修改 `50125`。报告在认证模块的 `build/test-results/test/` 和 `build/reports/tests/test/`。

编译 VoionCore 的 `Tests/Voion.MaxKey.Tests/Voion.MaxKey.Tests.csproj` 后，从 `deployment/docker` 运行：

```powershell
$voionCorePath=Read-Host 'VoionCore 仓库绝对路径'
& ./erp/Test-ErpBridge.ps1 -VoionCorePath $voionCorePath
```

它创建独立合成账号，通过真正的 .NET Framework 客户端调用运行中的 Java 接口，验证签名、改密、幂等、重置和旧密码拒绝，随后删除合成账号。它不会修改真实试点用户的密码。

## 验证证据与后续发布

| Evidence | Finding | Path |
| --- | --- | --- |
| 历史算法固定向量 | BCrypt/MD5/组合 SHA 的验证兼容 | `ErpPasswordVerifierTest` |
| 两种真实数据库集成测试 | 首次迁移、并发、补偿、状态和写保护可验收 | `ErpMigrationIntegrationTest` |
| .NET Framework 真实 HTTP 调用 | ERP 客户端与 Java 服务签名及操作契约互通 | `Test-ErpBridge.ps1` |
| `50125` 人工验证码后的浏览器会话及两库核对 | 实际用户已通过原普通登录入口迁移，双方 `COMPLETE` 且身份一致 | `docs/voion-erp-verification.md`、`docs/evidence/voion-erp-pilot-status.json` |

实际通过及尚未完成的范围见 [本地验收记录](voion-erp-verification.md)，不能把合成账号的自动测试视为 `50125` 的浏览器验收。

运行环境中仍需保留来源账号状态可用性；迁移后停止依赖 ERP 密码验证，不代表停止读取 ERP 有效性状态。

本地脚本不能用于实际 ERP 发布。后续发布须先部署所有在用认证及密码写入路径的适配，处理原有定时同步程序，提供受限数据库身份和 HTTPS 服务身份，再启用真实账号迁移。不得把本地 `sa` 权限、HTTP 例外或实际用户密码带入发布配置。
