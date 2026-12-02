/*
 * Copyright [2023] [MaxKey of copyright http://www.maxkey.top]
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.common.OAuth2AccessToken;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.authz.oauth2.provider.client.PublicPkceClient;
import org.dromara.maxkey.authz.oauth2.provider.token.TokenStore;
import org.dromara.maxkey.entity.apps.oauth2.provider.ClientDetails;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

/**
 * RFC 7662 标准令牌检查端点。
 *
 * <p>授权服务器只解释通用 OAuth 数据，不包含 MCP、委托模式或具体资源服务器策略。
 * 资源服务器使用自身机密凭据检查令牌，再根据本地登记解释业务身份。</p>
 */
@Tag(name = "2-1-OAuth v2.0 API文档模块")
@RestController
public class IntrospectEndpoint {
    private final ClientDetailsService clients;
    private final TokenStore tokens;
    private final ProviderManager authenticationManager;
    private final String issuer;

    /**
     * 注入权威客户端、令牌存储、资源服务器认证和可信 issuer。
     *
     * @param clients 持久化 OAuth 客户端
     * @param tokens 当前授权服务器令牌存储
     * @param authenticationManager 不缓存客户端密文的认证器
     * @param issuer 部署配置中的标准授权服务器 issuer
     */
    public IntrospectEndpoint(
            @Qualifier("oauth20JdbcClientDetailsService") ClientDetailsService clients,
            @Qualifier("oauth20TokenStore") TokenStore tokens,
            @Qualifier("introspectionClientAuthenticationManager") ProviderManager authenticationManager,
            @Value("${maxkey.oauth.authorization-server.issuer}") String issuer) {
        this.clients = clients;
        this.tokens = tokens;
        this.authenticationManager = authenticationManager;
        if (!isCanonicalHttpsUri(issuer)) {
            throw new IllegalArgumentException("OAuth issuer must be a canonical HTTPS URI.");
        }
        this.issuer = issuer;
    }

    /**
     * 按 RFC 7662 返回活动令牌元数据，不回显访问令牌或客户端机密。
     *
     * @param request 仅允许 form-urlencoded POST
     * @return active 及标准令牌声明
     */
    @Operation(summary = "OAuth 2.0 令牌验证接口",
            description = "使用客户端 Basic 认证提交 token，返回标准 active/iss/sub/client_id/scope/aud/exp",
            method = "POST")
    @PostMapping(value = "/authz/oauth/v20/introspect",
            consumes = "application/x-www-form-urlencoded",
            produces = "application/json")
    public ResponseEntity<Map<String, Object>> introspect(HttpServletRequest request) {
        ClientDetails caller;
        try {
            caller = authenticateCaller(request);
        } catch (RuntimeException ex) {
            return ResponseEntity.status(401)
                    .header("Cache-Control", "no-store")
                    .header("Pragma", "no-cache")
                    .header("WWW-Authenticate", "Basic realm=\"oauth2/introspect\"")
                    .body(Map.of("error", "invalid_client"));
        }

        if (request.getQueryString() != null) {
            return response(400, Map.of("error", "invalid_request"));
        }
        String[] values = request.getParameterValues("token");
        if (values == null || values.length != 1 || StringUtils.isBlank(values[0])
                || values[0].length() > 4096 || values[0].contains(".")
                || values[0].chars().anyMatch(Character::isWhitespace)) {
            return response(200, Map.of("active", false));
        }

        try {
            OAuth2AccessToken token = tokens.readAccessToken(values[0]);
            if (token == null || token.isExpired() || token.getExpiration() == null) {
                return response(200, Map.of("active", false));
            }
            OAuth2Authentication authentication = tokens.readAuthentication(values[0]);
            if (authentication == null) {
                return response(200, Map.of("active", false));
            }
            OAuth2Request saved = authentication.getOAuth2Request();
            // 重新读取客户端，确保已删除的客户端不能继续使用旧令牌。
            clients.loadClientByClientId(saved.getClientId(), false);
            if (!isAudienceAuthorized(caller, saved)) {
                return response(200, Map.of("active", false));
            }

            String subject = resolveSubject(authentication, saved);
            if (StringUtils.isBlank(subject)) {
                return response(200, Map.of("active", false));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("active", true);
            body.put("iss", issuer);
            body.put("sub", subject);
            body.put("client_id", saved.getClientId());
            body.put("scope", saved.getScope() == null ? "" : String.join(" ", saved.getScope()));
            body.put("aud", saved.getResourceIds() == null ? Set.of() : saved.getResourceIds());
            body.put("exp", token.getExpiration().getTime() / 1000);
            return response(200, body);
        } catch (RuntimeException ex) {
            // TokenStore 或登记结构异常同样按 inactive 失败关闭；异常正文不得进入日志。
            return response(200, Map.of("active", false));
        }
    }

    /**
     * 只接受单个 Basic 头，并验证调用方是未禁用的机密 OAuth 客户端。
     */
    private ClientDetails authenticateCaller(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders("Authorization"));
        if (headers.size() != 1 || !headers.get(0).regionMatches(true, 0, "Basic ", 0, 6)
                || headers.get(0).length() > 4096) {
            throw new IllegalArgumentException("A single Basic credential is required.");
        }
        String basic = new String(Base64.getDecoder().decode(headers.get(0).substring(6)), StandardCharsets.UTF_8);
        int separator = basic.indexOf(':');
        if (separator <= 0) {
            throw new IllegalArgumentException("Malformed Basic credential.");
        }
        String clientId = URLDecoder.decode(basic.substring(0, separator), StandardCharsets.UTF_8);
        String clientSecret = URLDecoder.decode(basic.substring(separator + 1), StandardCharsets.UTF_8);
        ClientDetails caller = clients.loadClientByClientId(clientId, false);
        if (PublicPkceClient.isPublic(caller) || StringUtils.isBlank(clientSecret)
                || !authenticationManager.authenticate(
                        new UsernamePasswordAuthenticationToken(clientId, clientSecret)).isAuthenticated()) {
            throw new IllegalArgumentException("Invalid resource server credential.");
        }
        return caller;
    }

    /**
     * 调用方必须登记目标 audience，避免资源服务器检查不相关资源的令牌。
     */
    private static boolean isAudienceAuthorized(ClientDetails caller, OAuth2Request saved) {
        return caller.getResourceIds() != null && saved.getResourceIds() != null
                && !saved.getResourceIds().isEmpty()
                && caller.getResourceIds().containsAll(saved.getResourceIds());
    }

    /**
     * 用户令牌优先返回永久用户 ID；客户端凭据令牌使用客户端 ID。
     */
    private static String resolveSubject(OAuth2Authentication authentication, OAuth2Request saved) {
        if (authentication.isClientOnly()) {
            return saved.getClientId();
        }
        if (authentication.getPrincipal() instanceof SignPrincipal principal
                && StringUtils.isNotBlank(principal.getUserId())) {
            return principal.getUserId();
        }
        return authentication.getName();
    }

    /**
     * 禁止相对地址、凭据、查询串和片段，issuer 必须来自部署配置。
     */
    private static boolean isCanonicalHttpsUri(String value) {
        if (!StringUtils.isNotBlank(value)) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * RFC 7662 响应必须禁止缓存。
     */
    private static ResponseEntity<Map<String, Object>> response(int status, Map<String, Object> body) {
        return ResponseEntity.status(status)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .body(body);
    }
}
