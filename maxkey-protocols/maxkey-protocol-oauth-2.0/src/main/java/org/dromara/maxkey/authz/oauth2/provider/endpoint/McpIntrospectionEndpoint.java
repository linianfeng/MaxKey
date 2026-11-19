package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.util.Base64;
import java.util.Map;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.client.McpClientPolicy;
import org.dromara.maxkey.authz.oauth2.provider.client.PublicPkceClient;
import org.dromara.maxkey.authz.oauth2.provider.token.TokenStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;

/** MCP 专用 RFC 7662 入口；只接受登记资源服务器的机密认证，不记录或回显令牌。 */
@RestController
@ConditionalOnProperty(name = "maxkey.mcp.enabled", havingValue = "true")
public class McpIntrospectionEndpoint {
    private final ClientDetailsService clients;
    private final TokenStore tokens;
    private final ProviderManager authenticationManager;
    private final String issuer;

    /** 注入同一权威 TokenStore 以及部署固定 issuer，不接受请求 Host 推导。 */
    public McpIntrospectionEndpoint(@Qualifier("oauth20JdbcClientDetailsService") ClientDetailsService clients,
            @Qualifier("oauth20TokenStore") TokenStore tokens,
            @Qualifier("mcpClientAuthenticationManager") ProviderManager authenticationManager,
            @Value("${maxkey.mcp.issuer:https://sso.voion.com/sign/maxkey}") String issuer) {
        this.clients = clients;
        this.tokens = tokens;
        this.authenticationManager = authenticationManager;
        this.issuer = issuer;
    }

    /** HTTPS POST 检查当前有效期、客户端配置、scope 和资源；无效令牌统一 inactive。 */
    @PostMapping(value = "/authz/oauth/v20/mcp/introspect", consumes = "application/x-www-form-urlencoded", produces = "application/json")
    public ResponseEntity<Map<String, Object>> introspect(HttpServletRequest request) {
        if (!request.isSecure()) return response(400, Map.of("error", "invalid_request"));
        org.dromara.maxkey.entity.apps.oauth2.provider.ClientDetails caller;
        try {
            var headers = java.util.Collections.list(request.getHeaders("Authorization"));
            if (headers.size() != 1 || !headers.get(0).regionMatches(true, 0, "Basic ", 0, 6) || headers.get(0).length() > 4096) throw new IllegalArgumentException();
            String basic = new String(Base64.getDecoder().decode(headers.get(0).substring(6)), StandardCharsets.UTF_8);
            int separator = basic.indexOf(':');
            if (separator <= 0) throw new IllegalArgumentException();
            String id = URLDecoder.decode(basic.substring(0, separator), StandardCharsets.UTF_8);
            String secret = URLDecoder.decode(basic.substring(separator + 1), StandardCharsets.UTF_8);
            caller = clients.loadClientByClientId(id, false);
            if (PublicPkceClient.isPublic(caller) || secret.isBlank() || caller.getAdditionalInformation() == null
                    || !Boolean.TRUE.equals(caller.getAdditionalInformation().get("mcp_introspection"))
                    || !authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(id, secret)).isAuthenticated()) throw new IllegalArgumentException();
        } catch (RuntimeException ex) {
            return ResponseEntity.status(401).header("WWW-Authenticate", "Basic realm=\"mcp-introspection\"")
                    .header("Cache-Control", "no-store").body(Map.of("error", "invalid_client"));
        }
        String[] values = request.getParameterValues("token");
        if (request.getQueryString() != null || values == null || values.length != 1 || values[0].length() > 4096
                || values[0].isBlank() || values[0].contains(".")) return response(200, Map.of("active", false));
        try {
            var token = tokens.readAccessToken(values[0]);
            if (token == null || token.isExpired() || token.getExpiration() == null) return response(200, Map.of("active", false));
            var authentication = tokens.readAuthentication(values[0]);
            if (authentication == null) return response(200, Map.of("active", false));
            var saved = authentication.getOAuth2Request();
            var client = clients.loadClientByClientId(saved.getClientId(), false);
            if (!McpClientPolicy.enabled(client)) return response(200, Map.of("active", false));
            McpClientPolicy.validateStored(client, saved);
            if (caller.getResourceIds() == null || !caller.getResourceIds().containsAll(saved.getResourceIds())) return response(200, Map.of("active", false));
            String subject;
            if (authentication.isClientOnly()) subject = "client:" + saved.getClientId();
            else if (authentication.getPrincipal() instanceof SignPrincipal principal) subject = principal.getUserId();
            else return response(200, Map.of("active", false));
            if (subject == null || subject.isBlank()) return response(200, Map.of("active", false));
            return response(200, Map.of("active", true, "iss", issuer, "sub", subject, "client_id", saved.getClientId(),
                    "scope", String.join(" ", saved.getScope()), "aud", saved.getResourceIds(),
                    "exp", token.getExpiration().getTime() / 1000, "delegation_type", authentication.isClientOnly() ? "service" : "delegated"));
        } catch (RuntimeException ex) {
            // TokenStore、配置和结构错误同样关闭访问；禁止记录异常中可能包含的令牌值。
            return response(200, Map.of("active", false));
        }
    }

    /** 所有响应禁止缓存，日志只由外围记录状态和耗时。 */
    private static ResponseEntity<Map<String, Object>> response(int status, Map<String, Object> body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(body);
    }
}
