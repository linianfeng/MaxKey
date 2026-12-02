# MaxKey 标准 OAuth/OIDC 与 MCP 集成

更新：2026-11-20。

## 组件边界

MaxKey 是通用 OAuth 2.0/OIDC 授权服务器，不解释 MCP 工具、数据产品、委托模式或数据权限。`mcp:data.read` 和 `mcp:data.audit` 是登记在普通 OAuth 客户端上的 scope 字符串，MaxKey 只负责签发和返回这些 scope，不据此授予业务数据访问权。

AgentMcp 是 MCP 资源服务器。它负责：

- 通过标准 RFC 7662 introspection 验证 opaque access token。
- 校验固定 issuer、精确 audience、有效期、scope 和客户端登记。
- 从自身受信配置推导 `delegated` 或 `service` 模式。
- 对服务令牌要求标准主体 `sub == client_id`。

System 继续负责应用与用户授权交集、产品消费授权、来源批准、行范围、字段权限和返回前复核。MaxKey 令牌不得直接传给 System。

以下概念不得重新加入 MaxKey：

- `mcp_enabled`、`mcp_introspection` 或其他 MCP 身份类型。
- `/mcp/introspect`、MCP 专用发现文档或私有 OAuth challenge 字段。
- `delegation_type`、业务租户、平台用户 ID 或数据权限版本。
- 仅在 MCP 客户端上生效的 token granter、request factory、token key 或认证缓存分支。

## 标准端点

公开地址以部署配置的 issuer 为准。Voion 使用的路径形式为：

| 用途 | 地址 |
| --- | --- |
| OAuth 授权服务器发现 | `https://sso.voion.com/.well-known/oauth-authorization-server/sign/maxkey` |
| OIDC 发现 | `https://sso.voion.com/sign/maxkey/.well-known/openid-configuration` |
| 授权 | `https://sso.voion.com/sign/authz/oauth/v20/authorize` |
| 换码 | `https://sso.voion.com/sign/authz/oauth/v20/token` |
| RFC 7662 introspection | `https://sso.voion.com/sign/authz/oauth/v20/introspect` |

发现文档由可信部署配置生成，至少声明实际支持的授权方式、S256、scope 和标准端点。不得依据任意请求 Host 动态生成 issuer 或回调地址。

## 客户端登记

参考 [登记字段示例](../deployment/server/mcp/client-registration.example.json)。示例只描述标准字段，不包含真实密钥。

| 用途 | 标准登记 |
| --- | --- |
| 用户委托客户端 | 公共客户端；`token_endpoint_auth_method:none`；S256 PKCE；仅 `authorization_code`；精确回调；`mcp:data.read`；正式 MCP 资源受众 |
| 服务账户客户端 | 机密客户端；仅 `client_credentials`；独立凭据；所需只读 scope；正式 MCP 资源受众 |
| Introspection 资源服务器 | 独立机密客户端；`client_secret_basic`；只拥有需要检查的令牌受众；不与用户或服务账户共享凭据 |

公共客户端必须在 MaxKey 中同时存在应用主记录和 OAuth 客户端详情。`mxk_access` 仅控制能否进入授权应用，不授予业务数据权限。公共客户端首期不发放 refresh token，过期后重新授权。

`resource_ids` 只表达标准令牌受众。MaxKey 不在授权、换码或令牌复用阶段执行 MCP 专用资源绑定；AgentMcp 在每次 introspection 后执行精确受众校验。

## RFC 7662 introspection

标准端点只接受 HTTPS POST 表单，不读取 query string 中的令牌。调用方必须使用唯一且格式正确的 Basic 客户端认证头，并已登记为该令牌受众的资源服务器。

成功响应只包含：

```json
{
  "active": true,
  "iss": "https://sso.voion.com/sign/maxkey",
  "sub": "stable-subject",
  "client_id": "registered-client",
  "scope": "mcp:data.read",
  "aud": "https://platform.example/api/agent/mcp",
  "exp": 1893456000
}
```

用户令牌的 `sub` 是 MaxKey 永久用户 ID，不是可变的用户名或登录名。服务令牌的 `sub` 等于 `client_id`。端点不返回原始令牌、密码、`delegation_type`、平台租户或数据权限信息，也不记录令牌。

无效、过期、撤销、受众不匹配或客户端登记失效的令牌返回 `{"active":false}`；调用方认证失败返回 401。TokenStore 或客户端登记读取异常时失败关闭。

## 部署与兼容

通用配置项位于 `application-deploy.properties`：

```properties
maxkey.oauth.authorization-server.issuer=https://sso.voion.com/sign/maxkey
maxkey.oauth.authorization-server.scopes-supported=openid,email,profile,address,phone,mcp:data.read,mcp:data.audit
```

仓库中的 Nginx 模板负责把根路径标准发现地址转发到 MaxKey 的 issuer 路径。生产环境必须确认现有渲染脚本不会覆盖该 location。MaxKey 内部端口只允许受信任代理访问，TLS 与 Forwarded headers 的信任边界由部署层固定。

历史数据库中的 `mcp_enabled` 和 `mcp_introspection` 附加字段不再被代码读取，可使用仓库提供的幂等清理脚本移除。客户端登记只保留标准字段，例如：

```json
{"token_endpoint_auth_method":"none"}
```

或：

```json
{"token_endpoint_auth_method":"client_secret_basic"}
```

既有 ERP、派车和其他 SSO 客户端不因 MCP 接入改变 issuer、授权方式或回调规则。

## 验证

使用 JDK 21：

```powershell
./gradlew.bat :maxkey-protocols:maxkey-protocol-oauth-2.0:test --console=plain
```

测试覆盖标准发现路径、S256、授权码、客户端 Basic 认证、永久用户主体、精确受众、撤销和失败关闭。AgentMcp 仓库的 `AgentMcpProtocolChecks` 负责证明官方 MCP Client 经真实 HTTP 调用时，无私有 `delegation_type` 的标准响应仍能由本地登记映射到正确模式。

## 回滚

MaxKey 没有 MCP 专用运行开关。回滚时关闭 AgentMcp 路由或停止 AgentMcp/System 数据入口，并恢复上一通用 OAuth/OIDC 镜像。保留令牌存储、身份绑定和审计数据；不得为了恢复兼容性重新开放未登记应用、MCP 专用认证分支或绕过数据授权的查询入口。

依据：[RFC 7662](https://www.rfc-editor.org/rfc/rfc7662)、[RFC 8707](https://www.rfc-editor.org/rfc/rfc8707)、[MCP C# SDK OAuth 说明](https://csharp.sdk.modelcontextprotocol.io/v2/concepts/transports/transports.html)。
