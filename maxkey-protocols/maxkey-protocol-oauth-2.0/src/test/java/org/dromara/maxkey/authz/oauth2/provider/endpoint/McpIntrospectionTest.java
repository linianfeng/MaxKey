package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.common.DefaultOAuth2AccessToken;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.authz.oauth2.provider.client.McpClientPolicy;
import org.dromara.maxkey.authz.oauth2.provider.token.store.InMemoryTokenStore;
import org.dromara.maxkey.authz.oauth2.provider.wellknown.endpoint.McpAuthorizationMetadataEndpoint;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

/** 专用 introspection 使用真实 TokenStore，覆盖资源服务器认证与撤销语义。 */
class McpIntrospectionTest {
    private static final String RESOURCE = "https://platform.test/api/agent/mcp";

    /** 返回永久 ID、scope、唯一 audience，不回显原始令牌。 */
    @Test void stableSubjectAndRevocation() {
        var f = new Fixture();
        var result = f.endpoint.introspect(f.request()).getBody();
        assertEquals(true, result.get("active"));
        assertEquals("permanent-id", result.get("sub"));
        assertEquals(Set.of(RESOURCE), result.get("aud"));
        assertFalse(result.containsKey("token"));
        f.tokens.removeAccessToken(f.token);
        assertEquals(Map.of("active", false), f.endpoint.introspect(f.request()).getBody());
    }

    /** 密钥缺失、HTTP、错误资源、ID Token、过期和配置撤销都不能读取身份。 */
    @Test void authenticationAndResourceFailures() {
        var f = new Fixture();
        var request = f.request(); request.removeHeader("Authorization");
        assertEquals(401, f.endpoint.introspect(request).getStatusCode().value());
        request = f.request(); request.setSecure(false);
        assertEquals(400, f.endpoint.introspect(request).getStatusCode().value());
        request = f.request(); request.setParameter("token", "id.token.signature");
        assertEquals(false, f.endpoint.introspect(request).getBody().get("active"));
        f.resourceServer.setResourceIds(Set.of("https://wrong.test"));
        assertEquals(false, f.endpoint.introspect(f.request()).getBody().get("active"));
        f.resourceServer.setResourceIds(Set.of(RESOURCE));
        f.client.setAdditionalInformation(Map.of("mcp_enabled", false));
        assertEquals(false, f.endpoint.introspect(f.request()).getBody().get("active"));
        f.client.setAdditionalInformation(Map.of("mcp_enabled", true, "token_endpoint_auth_method", "none"));
        f.token.setExpiration(new Date(0));
        assertEquals(false, f.endpoint.introspect(f.request()).getBody().get("active"));
    }

    /** 收紧登记后旧访问令牌立即失效，不等待旧访问令牌自然过期。 */
    @Test void changedGrantRegistrationInvalidatesToken() {
        var f = new Fixture();
        f.client.setAuthorizedGrantTypes(Set.of("client_credentials"));
        assertEquals(false, f.endpoint.introspect(f.request()).getBody().get("active"));
    }

    /** 官方 OAuth 客户端可以发现明确声明的 S256，所有地址来自部署配置。 */
    @Test void canonicalMetadata() {
        var metadata = new McpAuthorizationMetadataEndpoint("https://sso.test/sign/maxkey", "https://sso.test/sign").metadata();
        assertEquals(java.util.List.of("S256"), metadata.get("code_challenge_methods_supported"));
        assertEquals("https://sso.test/sign/authz/oauth/v20/mcp/introspect", metadata.get("introspection_endpoint"));
        assertThrows(IllegalArgumentException.class, () -> new McpAuthorizationMetadataEndpoint("https://other.test", "https://sso.test/sign"));
    }

    /** 隔离资源服务器、用户和不透明令牌。 */
    private static final class Fixture {
        final InMemoryTokenStore tokens = new InMemoryTokenStore();
        final BaseClientDetails client = new BaseClientDetails();
        final BaseClientDetails resourceServer = new BaseClientDetails();
        final DefaultOAuth2AccessToken token = new DefaultOAuth2AccessToken("opaque-test-token");
        final McpIntrospectionEndpoint endpoint;

        /** 保存服务器绑定的访问令牌，测试不依赖生产凭据。 */
        Fixture() {
            client.setClientId("client"); client.setScope(Set.of("mcp:data.read")); client.setResourceIds(Set.of(RESOURCE));
            client.setAdditionalInformation(Map.of("mcp_enabled", true, "token_endpoint_auth_method", "none"));
            client.setAuthorizedGrantTypes(Set.of("authorization_code"));
            client.setPkce("YES");
            resourceServer.setClientId("resource"); resourceServer.setResourceIds(Set.of(RESOURCE));
            resourceServer.setAdditionalInformation(Map.of("mcp_introspection", true));
            var saved = new OAuth2Request(Map.of("resource", RESOURCE, "grant_type", "authorization_code"), "client", Set.of(), true,
                    Set.of("mcp:data.read"), Set.of(RESOURCE), null, Set.of("code"), "A".repeat(43), "S256", Map.of(McpClientPolicy.RESOURCE_BINDING, RESOURCE));
            var user = new UserInfo(); user.setId("permanent-id"); user.setUsername("mutable-name");
            token.setExpiration(new Date(System.currentTimeMillis() + 60000));
            tokens.storeAccessToken(token, new OAuth2Authentication(saved,
                    new UsernamePasswordAuthenticationToken(new SignPrincipal(user), null, Set.of())));
            var provider = new AuthenticationProvider() {
                /** 测试资源服务器必须提供正确独立密钥。 */
                @Override public Authentication authenticate(Authentication authentication) {
                    if (!"resource".equals(authentication.getName()) || !"secret".equals(authentication.getCredentials())) throw new BadCredentialsException("invalid");
                    return new UsernamePasswordAuthenticationToken("resource", null, Set.of());
                }
                /** 仅处理本端点创建的客户端凭据。 */
                @Override public boolean supports(Class<?> type) { return type == UsernamePasswordAuthenticationToken.class; }
            };
            endpoint = new McpIntrospectionEndpoint((id, cached) -> {
                assertFalse(cached, "MCP introspection must re-read client registration");
                return "resource".equals(id) ? resourceServer : client;
            }, tokens, new ProviderManager(provider), "https://sso.test/sign/maxkey");
        }

        /** 构造 TLS POST，不允许查询串传递令牌。 */
        MockHttpServletRequest request() {
            var request = new MockHttpServletRequest(); request.setSecure(true); request.setMethod("POST");
            request.addHeader("Authorization", "bAsIc " + Base64.getEncoder().encodeToString("resource:secret".getBytes(StandardCharsets.UTF_8)));
            request.setParameter("token", token.getValue());
            return request;
        }
    }
}
