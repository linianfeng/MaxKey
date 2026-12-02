# MCP OAuth 登录闭环故障修复

> **历史故障记录。** 本文提到的 MCP 专用发现、introspection 和 `service` 委托字段已撤销。当前 MaxKey 只提供通用 OAuth/OIDC，MCP 模式由 AgentMcp 从受信客户端登记推导；现行说明见 [mcp-integration.md](mcp-integration.md)。

更新：2026-11-19。

## 故障

本地 MCP 登录在进入 OAuth 授权页后失败。检查确认
`mxk_apps_oauth_client_details` 中存在 MCP 客户端，但缺少同 ID 的
`mxk_apps` 应用主记录及 `mxk_access` 登录入口授权。

登录拦截器取得空应用后继续执行，`AppsServiceImpl` 又把空值写入不接受
`null` 的 Caffeine 缓存，触发 `NullPointerException`。拒绝页随后在空
`model` 上求值 Freemarker，返回不完整错误响应。

## 代码修复

- `AppsServiceImpl.get(String, boolean)` 统一使用 `appId + DETAIL_SUFFIX`
  缓存键；空加载结果不写入 Caffeine。
- `SingleSignOnInterceptor` 在应用未登记时跳转 `/authz/refused` 并停止请求，
  不再把空应用交给协议层。
- `authorize_refused.ftl` 允许空模型安全渲染。
- `AuthorizationEndpoint` 对配置中的 MCP issuer 回传 RFC 9207 `iss`。
- `McpAuthorizationMetadataEndpoint` 声明
  `authorization_response_iss_parameter_supported=true`。

登录访问授权只允许使用 MCP OAuth 应用，不授予业务数据读取权限。业务数据仍由
平台 System 服务的产品、应用、用户、行范围、字段和显式拒绝规则决定。

## 登记修复

MCP 配置脚本必须幂等保证以下记录存在且使用同一客户端标识：

- `mxk_apps`
- `mxk_apps_oauth_client_details`
- `mxk_access`

`mxk_access` 使用普通全用户登录角色，仅使已认证用户能够进入该 OAuth 客户端；
该角色不是 MCP 数据权限。

## 本地构建

联网构建继续使用 `Dockerfile`。Docker Hub 元数据不可用时，可在本地使用
`Dockerfile.local` 从已验证的 MaxKey 运行镜像叠加最新 boot JAR。

本次镜像：

```text
voion-sso/auth:20261119-mcp-oauth3
```

旧镜像保留用于回退。

## 验证

以下检查已通过：

```powershell
.\gradlew.bat :maxkey-persistence:test --tests org.dromara.maxkey.persistence.service.impl.AppsServiceImplCacheTest
.\gradlew.bat :maxkey-protocols:maxkey-protocol-oauth-2.0:test --tests org.dromara.maxkey.authz.oauth2.provider.endpoint.McpIntrospectionTest
.\gradlew.bat :maxkey-webs:maxkey-web-maxkey:bootJar
```

运行容器验证：

- OAuth 授权服务器发现返回 200，声明 S256、MCP scopes 和 RFC 9207。
- OIDC 发现返回相同 issuer 和端点。
- 匿名 MCP 请求返回标准 401 `WWW-Authenticate`。
- 服务客户端 `client_credentials` 取得 opaque token。
- introspection 返回活动状态、issuer、`client_id`、`sub`、scope、audience、
  过期时间及 `service` 委托类型。
- AgentMcp 使用该令牌完成官方 SDK 初始化、工具发现和真实采购分析查询。
- 修复后的容器日志没有新增空引用、模板异常或令牌输出。

## 回退

停止新 MCP 入口并恢复上一 MaxKey 镜像即可回退运行程序。不能为了回退重新允许
未登记应用继续执行，也不能恢复绕过授权的数据入口。回退保留身份、授权和审计数据。
