# ERP 首次认证迁移：本地验收记录

记录日期：2026-10-29（Asia/Shanghai）。MaxKey 分支：`voion-sso`。变更尚未提交、推送或发布到实际 ERP 环境。

## 已运行的验证

| Evidence | Finding | Path |
| --- | --- | --- |
| Gradle 认证模块测试报告：13 项，失败 0，错误 0，跳过 0 | 历史哈希兼容以及 12 项真实 MySQL/SQL Server 集成测试通过 | `maxkey-authentications/maxkey-authentication-provider/build/test-results/test/` |
| 两个 `bootJar` 构建成功 | 认证端和管理端均可构建，管理端复用托管凭据能力 | `maxkey-webs/maxkey-web-maxkey/build/libs/`、`maxkey-webs/maxkey-web-mgt/build/libs/` |
| 本地 Compose 镜像启动；未签名请求返回 HTTP 401 | 新内部接口已随本地分支镜像运行，并要求服务身份 | `deployment/docker/docker-compose.erp.yml` |
| `.NET Framework` 真实 HTTP 联调通过 | 精确用户名、唯一工号解析、静态登录路由、普通改密路由、Token 改密、管理员重置、操作重试及状态查询互通 | `deployment/docker/erp/Test-ErpBridge.ps1`、VoionCore 的 `Tests/Voion.MaxKey.Tests/Program.cs` |
| 同一次联调结束前比较来源密码字段 | 合成账号经过多次 MaxKey 改密后，ERP 密码字段未更新 | `Test-ErpBridge.ps1` |
| 用户手动输入验证码后进入应用首页；登录历史为 `success`、`sessionStatus=1` | `50125` 已通过真实普通登录入口认证并建立会话 | `docs/evidence/voion-erp-login-success.jpg` |
| 定向只读核对两边登记、身份和密码存储属性 | `50125` 双方迁移完成且同一操作一致；BCrypt 工作因子 11，无可还原密码，无首次强制改密 | `docs/evidence/voion-erp-pilot-status.json` |
| 检查交付配置与 Git 忽略结果 | 实际 SQL 登录密码、ERP 测试密码未写入交付代码和报告；本地密钥配置被忽略 | `.gitignore`、`deployment/docker/erp/application-erp.properties.example` |

真实数据库集成场景覆盖：错误首次密码不建用户；首次成功迁移且不授予管理员权限；四路并发首次登录收敛；来源标记失败并恢复同一身份；恢复前 ERP 改密时拒绝旧凭据；改密幂等及不同载荷冲突；迁移后拒绝只在 ERP 有效的旧密码；账号停用和锁定；工号歧义；原生同名冲突；遗留 SQL 密码写保护；内部签名篡改和重放；改密入口错误旧密码也执行锁定；MaxKey 状态及必须改密限制。

MaxKey 两个本地镜像均连接隔离 SQL Server，实际 ERP 地址不能作为试点运行时数据源。实际 ERP 仅执行了定向只读查询；未在实际库创建登记表、修改密码或回写标记。

## ERP 构建结果

以下项目均使用本仓库的核心项目引用并构建成功：

- `Voion.Core`
- `Voion.Framework`
- `Voion.Core.WebAPI`
- `Voion.Core.WebAPI2`
- `Voion.WebCore`
- `Voion.Mobile.WebService`
- `Voion.Core.Mvc`
- `Voion.MaxKey.Tests`

MVC 宿主原来调用现行 `ISqlWCFService` 已不包含的 `ExecuteScalar`。该入口现已沿用同一控制器其他 SQL 入口的数据访问方式，保留先验票、原 SQL 文本、字符串标量及不缓存的契约，整项目编译通过；实际业务 SQL 调用仍需宿主回归。

旧宿主原来引用仓库外的过时核心 DLL。本次将 MVC、移动和 WebCore 改为项目引用；前两者补齐现有 BCL 构建依赖，WebCore 补齐已有 JSON 依赖及现行 SSO 服务权限仓库构造参数。未修改目标框架版本。

## 真实账号首次登录已通过

用户已在原普通登录页面手动输入验证码并提交，随后已核对浏览器进入 `/maxkey/#/dashboard/home`，页面显示 `50125` 的登录身份及正常应用列表。本次没有关闭或绕过验证码。

上述为 2026-10-29 的历史验收。2026-10-31 根路径迁移后的入口为 `/#/passport/login`，旧 `/maxkey/` 链接继续兼容；迁移验证记录另见 `voion-sso-root-path-migration.md`。

| 核对项 | 实际结果 |
| --- | --- |
| MaxKey 用户、迁移映射及本地 ERP 标记 | 各 1 条，无重复身份 |
| MaxKey / ERP 迁移状态 | 均为 `COMPLETE` |
| 来源环境、来源行、永久账号 GUID、MaxKey 用户 ID、操作 ID | 两边一致 |
| 账号状态 | 已启用、未锁定 |
| 凭据版本 | `1` |
| 新密码格式 | BCrypt，工作因子 `11` |
| 可还原密码字段 | 空 |
| 首次强制改密标记 | 未触发，`passwordsettype=0` |
| 直接用户组分配 | `0` 条，迁移未分配管理用户组 |
| 普通登录历史 | 已记录成功及正常会话状态 |

![真实账号通过原普通登录入口后的应用首页](evidence/voion-erp-login-success.jpg)

上述数据库核对只读取本机隔离库和 MaxKey MySQL；脱敏结果保存在 [账号迁移核对记录](evidence/voion-erp-pilot-status.json)，不包含密码、哈希、服务密钥或完整身份 GUID。`50125` 的真实账号首次认证与本地迁移验收已通过，实际 ERP 现网账号尚未切换。

## 尚未执行的业务回归

现有管理员和原生账号的浏览器会话回归、完整 ERP 宿主的应用签名/Token/业务权限回归尚未执行。真实试点登录、数据库集成、兼容客户端联调及各宿主编译结果，不能替代完整业务回归。真实试点账号本次没有执行改密；改密、禁止回退和故障恢复的证据来自隔离合成账号测试。

历史密码复用检查从迁移时建立的新凭据历史开始，本次未复制 ERP 的历史密码表。当前只导入试点所需的账号及锁定资料。

## 下一阶段实际切换的前提

先完成上述人工和在用宿主业务回归，再准备实际环境的受限数据库身份、HTTPS、监控及发布配置。必须先部署全部在用认证、改密和密码同步适配，才能开放真实账号迁移。当前本地 `sa`、回环 HTTP 例外及隔离数据库限制不属于生产方案。
