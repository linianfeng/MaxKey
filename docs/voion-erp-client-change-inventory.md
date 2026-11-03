# ERP 端 MaxKey 接入修改清单

核查日期：2026-11-02（Asia/Shanghai）。本清单核对独立 ERP 仓库 `D:/Lee/Project/Voion/VoionCore` 的当前磁盘源码及 `git diff HEAD`，HEAD 为 `f4feee9d`。该仓库不是当前 MaxKey 仓库，以下修改不能归入 MaxKey 的 Git 提交记录。

## 结论与范围

ERP 端已经存在 MaxKey 凭据桥接适配代码。它保留 ERP 的原登录请求、会话及业务权限体系，将已迁移用户的密码验证和密码修改转交 MaxKey。当前核对到 **22 个相关文件：16 个已跟踪文件的未提交修改、6 个未跟踪新增文件**。其中包含认证改造和为统一使用新核心程序集而做的构建兼容修订。

这些源码仍有明确的本地试点限制：`MaxKeyCredentialClient` 构造函数只允许迁移登记数据库名为 `ERPDATANEW_LOCAL`。因此，不能据此认定 ERP 生产宿主已经完成发布或正式接入。见 [客户端数据库限制](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialClient.cs:37)。本次未访问生产、未构建或运行测试、未修改 ERP 仓库。

## 全部相关文件

下表 `M` 表示相对上述 HEAD 的工作区修改，`??` 表示未跟踪新增。混合文件只将与 MaxKey 接入有关的差异纳入清单，不把其他任务的修改一并归因。

| 状态 | 文件与定位 | 具体修改 |
| --- | --- | --- |
| ?? | [MaxKeyCredentialClient.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialClient.cs:13) | 新增旧 .NET Framework 可调用的内部凭据客户端；同文件新增 `MaxKeyCredentialResult` 响应模型。 |
| ?? | [MaxKeyCredentialRouter.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialRouter.cs:7) | 新增默认关闭的路由开关、迁移状态判断、已托管用户验密及改密路由。 |
| M | [Core/Framework/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSOManage.cs:355) | 两个 `ValidUser` 实现分别在第 369、432 行接入 `TryValidate`，位于旧密码、超级密码和模拟登录分支之前。 |
| M | [Core/Framework/Services/SSOWCFService.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:426) | 自助改密调用 `CHANGE`；统一写密方法转交 `TOKEN_CHANGE` / `RESET`；托管登录限制动作类型；避免重复使用 ERP 失败计数；保留旧会话和业务权限生成过程。 |
| M | [PasswordSyncCapHandler.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/PasswordSyncCapHandler.cs:36) | 收到旧 CAP 密码事件时，存在托管登记的用户直接跳过，防止迟到事件覆盖旧库密码。 |
| M | [Voion.Framework/SSO/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Framework/SSO/SSOManage.cs:239) | 兼容版本 `ValidUser` 接入统一验密路由。 |
| M | [Voion.Framework/SSO/SSOWCFService.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Framework/SSO/SSOWCFService.cs:319) | 兼容版本普通改密调用 `CHANGE`；`ServiceLogin` 对托管账号只接受普通登录动作。 |
| M | [Voion.Core.WebAPI/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core.WebAPI/SSOManage.cs:238) | WebAPI 的 `ValidUser` 在旧验证分支前接入 `TryValidate`。 |
| M | [Voion.Core.WebAPI2/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core.WebAPI2/SSOManage.cs:207) | WebAPI2 的 `ValidUser` 接入同一路由。 |
| M | [Voion.Core.Mvc/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core.Mvc/SSOManage.cs:206) | MVC 的 `ValidUser` 接入同一路由。 |
| M | [Voion.WebCore/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.WebCore/SSOManage.cs:186) | WebCore 的 `ValidUser` 接入同一路由。 |
| M | [Mobile.WebService/SSOManage.cs](D:/Lee/Project/Voion/VoionCore/Services/Voion.Mobile.WebService/SSOManage.cs:35) | 移动服务接入统一验密；将核心登录状态映射到旧移动枚举，不支持的状态按失败处理。 |
| M | [Voion.Core.csproj](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Voion.Core.csproj:708) | 编译清单加入两个 MaxKey 客户端文件；同文件其他服务站点配置类加入编译的差异不属于本接入。 |
| M | [Voion.Core.Mvc.csproj](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core.Mvc/Voion.Core.Mvc.csproj:56) | 将仓库外旧 DLL 引用替换为本仓库 `Voion.Core` 项目引用；补齐已有 BCL 运行库及构建导入。 |
| M | [Voion.WebCore.csproj](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.WebCore/Voion.WebCore.csproj:167) | 替换为本仓库核心项目引用；补充现有 Newtonsoft.Json 依赖。 |
| M | [Voion.Mobile.WebService.csproj](D:/Lee/Project/Voion/VoionCore/Services/Voion.Mobile.WebService/Voion.Mobile.WebService.csproj:60) | 替换为本仓库核心项目引用；补齐 BCL 引用及构建导入，避免打包旧核心而遗漏托管路由。 |
| M | [MVC/SqlController.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core.Mvc/SqlController.cs:33) | 构建兼容修订：原 `ISqlWCFService.ExecuteScalar` 已不存在，改用控制器已有数据访问方式执行标量查询，保留先验票和字符串结果契约；不是新增 SSO 协议能力。 |
| M | [SimpleAuthorizationServerProvider.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.WebCore/Provider/SimpleAuthorizationServerProvider.cs:43) | 创建现行 `SSOWCFService` 时提供 `ModuleRightRepository` 构造参数，继续沿用原 OAuth 密码授权及业务权限输出；不是在此新增 OIDC 客户端。 |
| ?? | [Tests/Voion.MaxKey.Tests/Program.cs](D:/Lee/Project/Voion/VoionCore/Tests/Voion.MaxKey.Tests/Program.cs:13) | 新增真实 HTTP/.NET Framework 合成账号联调程序，覆盖路由、验密、版本、改密、重试、重置及禁止旧密码回退。 |
| ?? | [Tests/Voion.MaxKey.Tests/Voion.MaxKey.Tests.csproj](D:/Lee/Project/Voion/VoionCore/Tests/Voion.MaxKey.Tests/Voion.MaxKey.Tests.csproj:1) | 新增 .NET Framework 4.8 控制台测试工程，引用同仓库核心项目；不代表修改了各旧宿主的目标框架。 |
| ?? | [MaxKeyMigration.example.config](D:/Lee/Project/Voion/VoionCore/docs/MaxKeyMigration.example.config:1) | 新增默认关闭的宿主配置模板，包含接口、来源标识、两类服务密钥及隔离迁移库连接串占位项。 |
| ?? | [maxkey-compatibility.md](D:/Lee/Project/Voion/VoionCore/docs/maxkey-compatibility.md:1) | 新增本地宿主配置、改密入口、CAP 处理、构建联调及正式切换前提说明。 |

## 认证和改密行为

### 统一客户端

`MaxKeyCredentialClient` 的公开调用包括：

| 方法 | 行号 | 行为 |
| --- | --- | --- |
| 构造函数 | 27 | 接口只允许 HTTPS 或本地回环 HTTP；拒绝嵌入凭据、查询和片段；要求来源及不同的普通/重置服务密钥；保留本地数据库限制。 |
| `GetMigrationState` | 51、61 | 查询中央登记；先精确用户名，再唯一工号，返回规范用户名；参数化 SQL、5 秒超时；歧义或读库故障抛出异常。 |
| `Verify` | 100 | 调用内部 `VERIFY`，不会创建首次迁移用户或 ERP 会话。 |
| `GetManagedVersion` | 108 | 调用 `VERSION` 获取乐观并发版本，不作为登录证明。 |
| `Change` | 121 | 调用 `CHANGE` / `TOKEN_CHANGE` / `RESET`，携带版本和操作 GUID；HTTP 异常后按同一操作号查询提交状态。 |
| `GetOperationStatus` | 146 | 调用 `STATUS`，返回原操作结果。 |
| 私有 `Send` | 154 | 对原始 JSON 生成 HMAC-SHA256，发送 `X-Voion-Time`、`X-Voion-Nonce` 和 `X-Voion-Signature`；10 秒超时、禁止自动跳转、响应限制 16,384 字符、校验成功响应的身份和版本。 |

上述定位均在 [MaxKeyCredentialClient.cs](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialClient.cs:27)。`MaxKeyCredentialResult` 位于同文件第 196 行，包含 `Code`、`UserId`、`CredentialVersion`、`OperationId`，不包含密码。

### 登录路由

`MaxKeyCredentialRouter.Enabled` 读取 `MaxKeyMigrationEnabled`，默认不接管。启用后：

1. 无迁移登记才允许继续原 ERP 密码路径。
2. 有登记但不是 `COMPLETE` 时返回失败，禁止落回旧哈希或旧超级密码分支。
3. 完成迁移的用户通过 MaxKey `VERIFY` 验密，并转换为旧 ERP 的 `LoginStatus`。
4. 登记查询失败、验密服务异常不会返回“未托管”，因此不能以服务故障为理由回退旧密码。

见 [TryValidate](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialRouter.cs:28)。当前共在 **7 个 `SSOManage.cs` 文件、8 个直接验证位置**接入此路由（核心文件有两个重载）。

核心 `ServiceLogin` 对托管身份只保留 `Login`、`ValidPassword` 两种动作；兼容 Framework 版本仅保留 `Login`，阻止原模拟、工号免密或仅凭应用签名创建新会话的分支。见 [核心动作限制](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:1424)、[兼容版本动作限制](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Framework/SSO/SSOWCFService.cs:816)。这不等于增加 Windows 桌面浏览器 OIDC 回调。

### 密码写入与旧同步

`TryChange` 先查登记状态，获取版本后调用带操作 GUID 的统一改密接口。普通 `CHANGE` 携带旧密码；`TOKEN_CHANGE` / `RESET` 使用独立特权密钥，原入口的操作者授权仍由 ERP 服务负责，路由器不替代权限检查。见 [TryChange](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/MaxKeyCredentialRouter.cs:56)。

核心服务的实际接入点：

- [ChangePassword](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:426)：普通改密转 `CHANGE`。
- [ChangePasswordByToken](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:466)：原流程处理后经统一写密方法转 `TOKEN_CHANGE`。
- [DoChangeUserPassword](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:506)：托管用户在更新 ERP 主库、子库及发布 CAP 密码事件之前返回。
- [ResetUserPassword](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/Services/SSOWCFService.cs:2029)：原签名校验后传入 `RESET`。
- [PasswordSyncCapHandler](D:/Lee/Project/Voion/VoionCore/Libraries/Voion.Core/Framework/SSO/PasswordSyncCapHandler.cs:36)：历史/迟到 CAP 事件跳过已有托管登记用户。

## 配置、测试及发布状态

模板提供 `MaxKeyMigrationEnabled`、`MaxKeyCredentialEndpoint`、`MaxKeySourceId`、`MaxKeyBridgeSecret`、`MaxKeyResetSecret` 以及 `connectionStrings/MaxKeyMigration`。模板中的开关为 `false`，其余凭据为占位符，不能作为现网开启的证据。见 [配置模板](D:/Lee/Project/Voion/VoionCore/docs/MaxKeyMigration.example.config:1)。

现存测试程序直接调用实际 Java 凭据入口，覆盖唯一工号解析、静态登录路由、带签名验密、凭据版本、普通改密、相同操作重试、状态查询、旧密码拒绝、路由改密、管理重置、Token 改密及错误服务密钥拒绝。这里只核查测试源码；历史运行结果记录在 MaxKey 仓库 [本地验收记录](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-verification.md:1)，本次未重跑。

本次不能从源码推断每一个现网 ERP 宿主已发布新版 DLL、启用开关或通过完整业务回归。尤其客户端当前仍硬编码隔离数据库名，与 MaxKey Java 侧可配置正式来源的能力需要区别说明。

## 独立 OIDC 产品的取证边界

本次核查早期的 `git status`、文件读取和 CodeGraph 返回曾显示未跟踪的 `Services/Voion.Identity*`、相关测试、`Voion.Identity.slnx` 以及 `docs/identity-oidc*.md`。当时读取内容属于另一个 .NET 10 / OpenIddict 身份服务：它通过 ERP `ServiceLogin` 验证普通密码，自身提供标准 OIDC 端点，并非 MaxKey 凭据桥。

**在交付前再次以文件系统及 Git 验证时，这些目录和文件已不在当前工作区，且不在当前 HEAD 的跟踪树中。** 已在 `VoionCore-worktrees`、`VoionCore/.worktrees` 及 `VoionNext` 范围内按原文件名查找，未找到可核验的新位置；不能确认其移动或删除原因。CodeGraph 索引中仍可能保留旧路径，不能据此证明当前磁盘存在。

因此，本附录删除了对应失效文件链接，不把该独立服务计入上述 22 个当前存在的 MaxKey 接入文件，也不将其作为“ERP Windows 已接入当前 MaxKey”或“已部署到 sso.voion.com”的证据。当前可核验的部署文档仍将 MaxKey 的 HMAC 凭据桥与 Windows 桌面 OIDC 客户端登记区分说明，见 [ERP 正式认证配置](D:/Lee/Project/VoionNext/MaxKey/docs/voion-erp-production-runtime.md:1)。

## 明确不归入本次 MaxKey 集成的工作区差异

ERP 仓库还有服务站点配置加密、配置持久化、发布工具、`DataMapping`、`ServiceClientFactory` 及相关测试等工作区修改。它们不因为同样未提交就自动成为 MaxKey 接入内容。

特别是两个 `CommonService.cs` 当前差异均是改用 `ServiceSiteConfigurationProtection.LoadSitesForService()`，属于服务站点配置保护，而非 MaxKey 凭据路由；`Voion.Core.csproj` 同时新增的三个 `ServiceSiteConfig*` 编译项也按此排除。上述文件保留原状。
