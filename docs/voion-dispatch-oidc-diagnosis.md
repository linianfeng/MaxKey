# 智能派车本地测试应用 OIDC 接入排查

检查日期：2026-11-02，文内日志时间使用北京时间。应用：`Voion 智能派车（本地测试）`，客户端编号 `1314545298676170752`。本次读取正式服务器 `/opt/voion-sso` 的容器日志、数据库配置及公开元数据接口；未更改应用、账号或服务配置。

## 结论

截图中的“提交失败”直接对应授权请求上下文缺失。它发生在 SSO 的授权确认阶段，尚未进入派车系统回调或换取 Token。除此之外还确认了两个独立问题：此前请求中的 localhost 回调与注册地址不一致，以及当前 JWKS 生成失败。主问题涉及授权流程代码和会话衔接，不能只通过修改回调地址解决。

## 正式环境证据

| 时间 | 请求或检查 | 实际结果 |
| --- | --- | --- |
| 08:45:09、08:46:46 | `/sign/authz/oauth/v20/authorize` | `Invalid redirect: http://localhost:8091/api/v1/auth/callback does not match one of the registered values: [http://10.10.7.10:8091/api/v1/auth/callback]` |
| 09:31:33 至 09:36:45 | `/sign/authz/oauth/v20/authorize/approval` | 13 次 `invalid_request`，`Cannot approve uninitialized authorization request.` |
| 09:35:20 | 指定应用的 `authorize` 请求 | 携带正确的 IP 回调、`openid profile email` 及 `S256` challenge，HTTP 200 |
| 09:35:28 | `approval_confirm/get/<已脱敏票据>` | HTTP 200，响应体 35 字节，与服务端空模型响应一致 |
| 09:35:29 | `authorize/approval` | HTTP 200，但服务端记录上述 `invalid_request`；HTTP 成功不等于授权成功 |
| 排查时 | 四个 Compose 容器 | 均运行，MySQL 健康；auth 从 11-01 21:25:36 持续运行，RestartCount 为 0 |
| 排查时 | 全局 `/sign/authz/oauth/v20/jwks` | HTTP 200，业务码 2，`Range [169, 2026) out of bounds for length 63` |
| 排查时 | 应用专属 `/sign/authz/oauth/v20/1/1314545298676170752/jwks` | HTTP 200，业务码 2，`Cannot invoke "java.util.Map.get(Object)" because "o" is null` |

09:25 以后的所查网关日志有该应用 4 次初始授权请求、2 次上述空授权信息响应和 13 次授权提交，未见 Token 端点请求。所提供链接的 `exp` 对应北京时间 10:05:20；09:35 的错误并非该链接已达到 JWT 到期时间。

## 当前配置

| 项目 | 数据库值 |
| --- | --- |
| 应用状态 / 机构 | 启用 / `1` |
| 协议 | `OpenID_Connect_v1.0` |
| 登录入口 | `http://10.10.7.10:8091/api/v1/auth/login` |
| 回调 | `http://10.10.7.10:8091/api/v1/auth/callback` |
| Grant | `authorization_code` |
| Scope | `openid,profile,email` |
| PKCE | `yes`；实际请求使用 `S256` |
| APPROVALPROMPT / AUTOAPPROVE | `auto` / `openid,profile,email` |
| 签名 | `RS256`，签名 JWK 为有效 JSON，类型 RSA |
| 加密算法 / 加密方法 | `ALGORITHM=NULL` / `EncryptionMethod=NULL` |
| Issuer | `https://sso.voion.com/sign/maxkey` |
| Audience | 当前客户端编号 |
| 应用授权组 | `ROLE_ADMINISTRATORS` |

最新授权请求的回调已与登记值相同，所以早先的 localhost 错配不能解释截图中后续的授权提交错误。客户端密钥、私钥和会话票据未写入本文。

## 代码定位及判断

### 授权上下文衔接

`AuthorizationEndpoint.authorize` 在 217 行按 `currentUser.getSessionId()` 保存 `authorizationRequest`。提交处理在 241–244 行使用当前用户的会话编号查回该对象；取不到时抛出日志中的原文错误。

初始浏览器授权经过 `SingleSignOnInterceptor`，使用 `congress` Cookie 认证。前端加载授权信息经过 `PermissionInterceptor`，使用 Authorization Bearer 认证。授权事务没有通过 URL 中的 `oauth_approval` 与原始会话、客户端及请求建立独立绑定，依赖两种入口得到相同会话。

缓存默认 5 分钟，但 09:35 的新请求在 8–9 秒内就已失败，且 auth 没有重启，因此普通缓存到期和容器重启不能解释这次失败。Cookie 与前端 Bearer 会话不一致是优先验证的方向；现有 INFO 日志没有记录可关联的脱敏会话指纹，尚不能确认是哪一次登录或会话切换造成差异。

`OAuth20AccessConfirmationEndpoint.getAccess` 遇到异常只记 DEBUG，然后仍返回 `code=0` 的空模型。`Oauth2ApproveComponent.ngOnInit` 没有验证应用名、客户端或授权请求是否存在；提交失败分支又调用 `msg.success('提交失败')`，因此出现截图中的空应用信息和绿色失败通知。这是可从源码确认的错误处理缺陷。

此外，`AuthorizationEndpoint` 默认直接创建 `DefaultUserApprovalHandler`，其预授权方法不读取客户端 AUTOAPPROVE；虽然自动配置注册了 `oauth20UserApprovalHandler`，当前端点没有注入它的声明，也没有搜索到配置调用对应 setter。它解释了数据库已配置 auto 后仍会进入确认页的代码原因。修订时需显式接入既有审批处理器，并同步前端提交实际批准的 `scope.*` 表单参数，因为该审批处理器按每项 scope 读取批准结果。

### JWKS

全局发现文档给出的 `jwks_uri` 不含 client_id。`OauthJwksEndpoint` 按客户端加载密钥，不传客户端时查询失败，随后错误提示路径又触发版本字符串处理异常。

应用专属 JWKS 的失败原因不同：`ALGORITHM` 为 NULL，而 `buildMetadata` 只将字符串 `none` 视为无加密。NULL 会进入添加加密密钥的分支，把空密钥拼入 JWK 数组，最终解析空成员失败。这是空配置触发服务端空值处理缺陷；即使授权确认恢复，OIDC 客户端仍会因读不到有效 JWKS 而无法正常验签。

## 建议实施顺序

1. 派车客户端统一使用上述 IP 回调，从 `/api/v1/auth/login` 重新发起完整登录，生成新的 state、nonce 和 PKCE 参数，关闭之前的确认页。先使用单个前台登录会话复测，以排除不同登录会话混用。
2. 修复 SSO 授权流程：记录 Cookie/Bearer 解析后的会话指纹和授权事务编号；保持同一会话贯穿初始授权、页面信息加载和提交；把授权事务与用户、客户端、原始回调和 PKCE 绑定。缺失或过期时明确报错并引导重新发起登录，避免继续展示空白授权表单。
3. 明确注入原有 `oauth20UserApprovalHandler`，让应用已配置的自动审批策略生效；需要人工确认时，以与服务端一致的表单格式提交被选择的 `scope.*`，错误信息用错误通知展示。
4. 若派车系统只要求 RS256 签名而不使用 JWE，在后台把“加密算法”明确保存为 `none`，签名保持 `RS256`。同时服务端将 NULL、空值按无加密规范处理并禁止加入空 JWK。若应用需要 JWE，则配置完整加密算法及对应公钥。
5. 派车客户端改用应用专属发现地址：`https://sso.voion.com/sign/authz/oauth/v20/1/1314545298676170752/.well-known/openid-configuration`。该文档会给出专属 JWKS 地址。当前公开 issuer 与应用 issuer 均为 `https://sso.voion.com/sign/maxkey`，接入方需按发现文档校验 issuer。
6. 发布后刷新 auth 进程的该客户端配置缓存；配置服务当前缓存 30 分钟，管理端修改或直接改数据库不保证刷新认证进程内的缓存。随后使用全新授权流程验收。

验收应覆盖：自动审批和人工审批、同意和拒绝、空请求和过期请求、不同会话切换、无效回调、JWKS 仅含公钥、真实回调、code 换 Token、PKCE 以及 ID Token 的签名、issuer、audience 和 nonce 校验。本次没有提交同意授权或执行 Token 交换，也没有调整正式环境配置。
