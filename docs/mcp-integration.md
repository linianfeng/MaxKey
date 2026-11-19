# MaxKey MCP 认证接入

本次新增 MCP 专用发现、资源绑定和 introspection，默认关闭。既有 ERP、派车及其他未标记 MCP 的客户端继续原流程。源码变更尚未发布到 `sso.voion.com`。

## 客户端登记与开启

在 MaxKey 管理端创建独立客户端，参考 [登记字段示例](../deployment/server/mcp/client-registration.example.json)。文件是字段说明，不能直接作为数据库导入脚本；真实 ID、resource、回调和密钥必须由部署登记确定。

| 客户端 | 必需登记 |
| --- | --- |
| 公共 Agent 客户端 | `mcp_enabled:true`、`token_endpoint_auth_method:none`、`pkce:YES`、仅 authorization_code、精确回调、mcp:data.read、精确 resource_ids |
| 服务客户端 | `mcp_enabled:true`、独立机密、仅 client_credentials、read scope 和精确 resource；平台还要登记明确服务主体 |
| introspection 资源服务器 | `mcp_introspection:true`、独立机密、所负责 resource_ids；不与 Agent 或现有 SSO 客户端共用 |

只有经授权的审计客户端额外登记 `mcp:data.audit`，scope 本身不授予平台数据管理权。公共客户端首期无 refresh_token。MCP 授权与换码必须带相同 resource，例如正式的 `https://平台域名/api/agent/mcp`，不能携带多个 resource 或重复参数。所有机密通过管理端及部署机密注入，不写入示例文件。

设置 `MAXKEY_MCP_ENABLED=true` 后发布 auth 服务。`application-deploy.properties` 固定：

```properties
maxkey.mcp.issuer=https://sso.voion.com/sign/maxkey
maxkey.mcp.public-base-url=https://sso.voion.com/sign
```

发现地址：

- `https://sso.voion.com/.well-known/oauth-authorization-server/sign/maxkey`
- `https://sso.voion.com/sign/maxkey/.well-known/openid-configuration`

`deployment/server/nginx.conf.template` 和当前生成配置都补上根发现映射。生产仍由现有渲染脚本生成 Nginx 配置，不能让渲染覆盖新 location。`/sign/authz/oauth/v20/mcp/introspect` 只接受 HTTPS POST，使用资源服务器 Basic 凭据，禁止 query-string token，返回标准 active/iss/sub/client_id/scope/aud/exp/delegation_type，不回显 token。

当前部署通过受信任 Nginx 提供固定 Forwarded headers，已有 `server.forward-headers-strategy=framework`。auth 内部端口必须仅供受信任代理访问，不能把该端口公开给客户端伪造 HTTPS。部署前确认负载均衡与 Nginx 的 HTTPS 信任链，不能放宽端点的 isSecure 检查。

## 令牌和身份语义

access_token 保持不透明，JWT id_token 不用于 MCP 数据访问。授权、换码、存储/复用、introspection 均验证登记 resource；服务器生成的绑定不能由客户端扩展参数覆盖。令牌复用键包含 MCP resource 与永久用户主体，防止同用户、scope 的访问令牌跨资源复用。公共客户端继续 S256、一次性授权码、精确回调规则。

introspection 每次重新读取客户端登记及凭据，绕过旧的客户端缓存。授权模式、scope、resource、PKCE 登记收紧后旧令牌被拒绝。用户 sub 固定 `SignPrincipal.getUserId()`，服务 sub 为 `client:client_id`。平台须显式映射永久 sub，不能以用户名自动匹配。

共享 TokenStore/授权处理器中的令牌及凭据对象日志已移除。MCP 请求守卫在 MVC 参数折叠前拒绝重复参数和非 TLS 请求；未登记 MCP 的历史客户端不受新增资源规则影响。

## 验证证据与路径

| 证据 | 结果 | 对应实现 |
| --- | --- | --- |
| McpResourceBindingTest | 正常换码、重放拒绝、resource 替换/缺失、scope、PKCE 降级、复用键与旧客户端兼容 | McpClientPolicy、DefaultOAuth2RequestFactory、AuthorizationCodeTokenGranter、DefaultAuthenticationKeyGenerator |
| McpIntrospectionTest | 永久 sub、资源服务器认证、ID Token/HTTP/错误资源/到期/撤销/登记变更拒绝 | McpIntrospectionEndpoint、mcpClientAuthenticationManager |
| McpRequestGuardTest | 重复参数和 HTTP 拒绝，旧客户端保持原链路 | McpRequestGuard |
| 原 OAuth 测试 | 与本次新增测试共同运行成功 | 原 PKCE/授权确认等测试 |

从仓库根目录执行（JDK 21）：

```powershell
./gradlew.bat :maxkey-protocols:maxkey-protocol-oauth-2.0:test --console=plain
```

本次使用隔离内存 TokenStore 和 Servlet 请求，没有使用线上凭据。正式启用前还需：真实 S256 浏览器授权及精确回调、正式 discovery 域名、当前客户端密码校验、撤销后平台最终复核、服务主体绑定、多副本代理与 TLS。平台侧官方客户端与 Ocelot 的真实 HTTP 测试在 VoionPD 仓库 `tests/AgentMcpProtocolChecks`。

## 发布与回滚

先发布默认关闭的兼容能力，再登记新客户端/用户绑定，最后灰度启用 MCP。停止 MCP 时关闭平台入口和 `MAXKEY_MCP_ENABLED`；既有客户端无需更换 issuer。保留 TokenStore 和授权审计，不删除旧 SSO 客户端，不把 MCP 请求回退到旧通用 introspection。

本仓库原有未提交修改已保留；本次只修改 OAuth/MCP 相关实现、必要日志与部署映射。变更与平台仓库分别审查。

依据：[官方 C# SDK OAuth](https://csharp.sdk.modelcontextprotocol.io/v2/concepts/transports/transports.html)、[RFC 7662](https://www.rfc-editor.org/rfc/rfc7662)、[RFC 8707](https://www.rfc-editor.org/rfc/rfc8707)。
