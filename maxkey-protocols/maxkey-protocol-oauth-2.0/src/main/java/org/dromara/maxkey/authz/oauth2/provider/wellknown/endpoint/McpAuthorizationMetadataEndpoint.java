package org.dromara.maxkey.authz.oauth2.provider.wellknown.endpoint;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 与 MaxKey issuer 一致的 MCP OAuth 发现，不修改历史客户端的专用 OIDC 元数据。 */
@RestController
@ConditionalOnProperty(name = "maxkey.mcp.enabled", havingValue = "true")
public class McpAuthorizationMetadataEndpoint {
    private final String issuer;
    private final String base;

    /** 固定可信公开地址；代理不得使用任意 Host 改写这些地址。 */
    public McpAuthorizationMetadataEndpoint(@Value("${maxkey.mcp.issuer:https://sso.voion.com/sign/maxkey}") String issuer,
            @Value("${maxkey.mcp.public-base-url:https://sso.voion.com/sign}") String base) {
        if (!"https".equals(URI.create(issuer).getScheme()) || !"https".equals(URI.create(base).getScheme())
                || URI.create(base).getHost() == null || URI.create(base).getUserInfo() != null
                || URI.create(base).getQuery() != null || URI.create(base).getFragment() != null
                || !issuer.equals(base + "/maxkey")) throw new IllegalArgumentException("Invalid MCP issuer deployment configuration");
        this.issuer = issuer;
        this.base = base;
    }

    /** 提供 RFC 8414 与 OIDC 标准路径；根路径的代理映射见部署配置。 */
    @GetMapping(value = { "/.well-known/oauth-authorization-server/maxkey", "/maxkey/.well-known/openid-configuration" }, produces = "application/json")
    public Map<String, Object> metadata() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("issuer", issuer);
        result.put("authorization_endpoint", base + "/authz/oauth/v20/authorize");
        result.put("token_endpoint", base + "/authz/oauth/v20/token");
        result.put("introspection_endpoint", base + "/authz/oauth/v20/mcp/introspect");
        result.put("jwks_uri", base + "/authz/oauth/v20/jwks");
        result.put("response_types_supported", List.of("code"));
        result.put("subject_types_supported", List.of("public"));
        result.put("id_token_signing_alg_values_supported", List.of("RS256"));
        result.put("grant_types_supported", List.of("authorization_code", "client_credentials"));
        result.put("token_endpoint_auth_methods_supported", List.of("none", "client_secret_basic", "client_secret_post"));
        result.put("code_challenge_methods_supported", List.of("S256"));
        result.put("scopes_supported", List.of("mcp:data.read", "mcp:data.audit"));
        result.put("introspection_endpoint_auth_methods_supported", List.of("client_secret_basic"));
        return result;
    }
}
