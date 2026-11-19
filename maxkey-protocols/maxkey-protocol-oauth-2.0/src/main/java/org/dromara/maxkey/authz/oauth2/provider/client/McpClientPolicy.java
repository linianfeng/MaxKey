package org.dromara.maxkey.authz.oauth2.provider.client;

import java.io.Serializable;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidGrantException;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidRequestException;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidScopeException;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.entity.apps.oauth2.provider.ClientDetails;

/** 显式 MCP 客户端策略；历史 SSO 客户端不受资源绑定规则影响。 */
public final class McpClientPolicy {
    /** 服务器生成的授权扩展标识，绝不从请求参数复制。 */
    public static final String RESOURCE_BINDING = "mcp_resource";

    /** 此类仅提供协议策略。 */
    private McpClientPolicy() { }

    /** 判断客户端是否由管理员显式启用 MCP。 */
    public static boolean enabled(ClientDetails client) {
        return client.getAdditionalInformation() != null
                && Boolean.TRUE.equals(client.getAdditionalInformation().get("mcp_enabled"));
    }

    /** 校验 scope 与单一 HTTPS resource；未登记资源不能成为 audience。 */
    public static String validate(ClientDetails client, Map<String, String> parameters, Set<String> scopes) {
        if (!enabled(client)) return null;
        String resource = parameters.get("resource");
        try {
            URI uri = URI.create(resource);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getFragment() != null
                    || uri.getQuery() != null || uri.getUserInfo() != null || client.getResourceIds() == null
                    || !client.getResourceIds().contains(resource)) throw new IllegalArgumentException();
        } catch (RuntimeException ex) {
            throw new InvalidRequestException("MCP requires one registered HTTPS resource.");
        }
        if (scopes == null || !scopes.contains("mcp:data.read") || client.getScope() == null
                || !client.getScope().containsAll(scopes) || !Set.of("mcp:data.read", "mcp:data.audit").containsAll(scopes)) {
            throw new InvalidScopeException("MCP scope is not registered.");
        }
        return resource;
    }

    /** 授权阶段固定 S256 与精确回调，MCP 不支持 implicit 或密码授权。 */
    public static void validateAuthorization(ClientDetails client, Map<String, String> parameters, Set<String> scopes) {
        if (!enabled(client)) return;
        validate(client, parameters, scopes);
        if (!PublicPkceClient.isPublic(client) || !"code".equals(parameters.get("response_type"))
                || !"S256".equals(parameters.get("code_challenge_method"))
                || parameters.get("code_challenge") == null || !parameters.get("code_challenge").matches("[A-Za-z0-9_-]{43}")) {
            throw new InvalidRequestException("MCP delegated clients require authorization_code and S256.");
        }
        PublicPkceClient.validateRedirect(client, parameters.get("redirect_uri"));
    }

    /** 换码与服务凭据入口均需重新检查配置，首期不启用刷新令牌。 */
    public static void validateToken(ClientDetails client, Map<String, String> parameters, Set<String> scopes, String grant) {
        if (!enabled(client)) return;
        // 授权码请求可不重复 scope；最终以授权码保存的 scope 校验。
        validate(client, parameters, scopes);
        if (PublicPkceClient.isPublic(client)) {
            PublicPkceClient.validateTokenRequest(client, parameters);
        } else if (!"client_credentials".equals(grant)
                || !Set.of("client_credentials").equals(client.getAuthorizedGrantTypes())) {
            throw new InvalidGrantException("MCP service clients require client_credentials only.");
        }
    }

    /** 生成只包含一个目标资源的存储请求，同时记录不可由请求伪造的扩展。 */
    public static OAuth2Request bind(ClientDetails client, OAuth2Request request) {
        if (!enabled(client)) return request;
        String resource = validate(client, request.getRequestParameters(), request.getScope());
        Map<String, Serializable> extensions = new HashMap<>(request.getExtensions());
        extensions.put(RESOURCE_BINDING, resource);
        return new OAuth2Request(request.getRequestParameters(), request.getClientId(), request.getAuthorities(),
                request.isApproved(), request.getScope(), Set.of(resource), request.getRedirectUri(),
                request.getResponseTypes(), request.getCodeChallenge(), request.getCodeChallengeMethod(), extensions);
    }

    /** 资源不可在换码阶段替换，旧的未绑定授权码不能用于 MCP。 */
    public static void validateCode(ClientDetails client, OAuth2Request saved, Map<String, String> parameters) {
        if (!enabled(client)) return;
        String resource = validate(client, parameters, saved.getScope());
        if (!resource.equals(saved.getExtensions().get(RESOURCE_BINDING)) || !Set.of(resource).equals(saved.getResourceIds())) {
            throw new InvalidGrantException("MCP resource binding mismatch.");
        }
    }

    /** 保存或复用令牌前验证资源绑定，拒绝其他授权路径构造的未受控请求。 */
    public static void validateStored(ClientDetails client, OAuth2Request request) {
        if (!enabled(client)) return;
        validateCode(client, request, request.getRequestParameters());
        String grant = request.getGrantType();
        // 令牌存储中的历史授权不能覆盖管理员刚收紧的客户端授权模式。
        boolean delegated = PublicPkceClient.isPublic(client) && "authorization_code".equals(grant)
                && Set.of("authorization_code").equals(client.getAuthorizedGrantTypes())
                && "S256".equals(request.getCodeChallengeMethod()) && "YES".equalsIgnoreCase(client.getPkce());
        boolean service = !PublicPkceClient.isPublic(client) && "client_credentials".equals(grant)
                && Set.of("client_credentials").equals(client.getAuthorizedGrantTypes());
        if (!delegated && !service) {
            throw new InvalidGrantException("Unsupported MCP grant.");
        }
    }
}
