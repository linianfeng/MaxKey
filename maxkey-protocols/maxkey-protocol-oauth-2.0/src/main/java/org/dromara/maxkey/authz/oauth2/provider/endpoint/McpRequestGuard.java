package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.client.McpClientPolicy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 在 MVC 折叠参数前校验 MCP 请求；历史未登记客户端继续使用既有流程。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
@ConditionalOnProperty(name = "maxkey.mcp.enabled", havingValue = "true")
public final class McpRequestGuard extends OncePerRequestFilter {
    private final ClientDetailsService clients;

    /** 客户端登记每次从权威存储读取，不沿用客户端缓存。 */
    public McpRequestGuard(@Qualifier("oauth20JdbcClientDetailsService") ClientDetailsService clients) {
        this.clients = clients;
    }

    /** 拒绝重复 resource、scope、client_id 等参数及非 TLS、非 POST 换码。 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        if (!Set.of("/authz/oauth/v20/authorize", "/authz/oauth/v20/token").contains(path)) {
            chain.doFilter(request, response);
            return;
        }
        Set<String> candidates = new HashSet<>();
        String[] ids = request.getParameterValues("client_id");
        if (ids != null) java.util.Collections.addAll(candidates, ids);
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6) && authorization.length() <= 4096) {
            try {
                String decoded = new String(Base64.getDecoder().decode(authorization.substring(6)), StandardCharsets.UTF_8);
                candidates.add(URLDecoder.decode(decoded.substring(0, decoded.indexOf(':')), StandardCharsets.UTF_8));
            } catch (RuntimeException ignored) { /* 凭据格式错误由既有认证处理器拒绝。 */ }
        }
        boolean mcp = false;
        for (String id : candidates) {
            try { mcp |= McpClientPolicy.enabled(clients.loadClientByClientId(id, false)); }
            catch (RuntimeException ignored) { /* 不存在的客户端由既有认证链拒绝。 */ }
        }
        if (mcp && (!request.isSecure() || request.getParameterMap().values().stream().anyMatch(values -> values.length != 1)
                || (path.endsWith("/token") && (!"POST".equals(request.getMethod()) || request.getQueryString() != null)))) {
            response.setStatus(400);
            response.setHeader("Cache-Control", "no-store");
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"invalid_request\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
