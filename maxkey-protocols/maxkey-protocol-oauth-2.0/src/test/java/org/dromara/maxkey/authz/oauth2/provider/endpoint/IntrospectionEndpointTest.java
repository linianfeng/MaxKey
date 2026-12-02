package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.common.DefaultOAuth2AccessToken;
import org.dromara.maxkey.authz.oauth2.provider.NoSuchClientException;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.authz.oauth2.provider.token.store.InMemoryTokenStore;
import org.dromara.maxkey.authz.oauth2.provider.wellknown.endpoint.OauthAuthorizationServerEndpoint;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** RFC 7662 标准端点只验证通用 OAuth 数据，不解释任何资源服务器私有语义。 */
class IntrospectionEndpointTest {
    private static final String RESOURCE = "https://platform.test/api/agent/mcp";
    private static final String ISSUER = "https://sso.test/sign/maxkey";

    /** 返回永久用户 ID、scope、audience 和有效期，且不回显原始令牌。 */
    @Test
    void returnsStandardActiveClaimsWithoutEchoingToken() {
        var fixture = new Fixture();
        var result = fixture.endpoint.introspect(fixture.request()).getBody();
        assertEquals(true, result.get("active"));
        assertEquals(ISSUER, result.get("iss"));
        assertEquals("permanent-id", result.get("sub"));
        assertEquals("client", result.get("client_id"));
        assertEquals("mcp:data.read", result.get("scope"));
        assertEquals(Set.of(RESOURCE), result.get("aud"));
        assertFalse(result.containsKey("token"));
        assertFalse(result.containsKey("delegation_type"));

        fixture.tokens.removeAccessToken(fixture.token);
        assertEquals(Map.of("active", false), fixture.endpoint.introspect(fixture.request()).getBody());
    }

    /** 资源服务器凭据、ID Token、错误 audience 和登记移除均失败关闭。 */
    @Test
    void rejectsAuthenticationAndResourceFailures() {
        var fixture = new Fixture();
        var request = fixture.request();
        request.removeHeader("Authorization");
        assertEquals(401, fixture.endpoint.introspect(request).getStatusCode().value());

        request = fixture.request();
        request.removeHeader("Authorization");
        request.addHeader("Authorization", basic("resource", "wrong"));
        assertEquals(401, fixture.endpoint.introspect(request).getStatusCode().value());

        request = fixture.request();
        request.setParameter("token", "id.token.signature");
        assertEquals(false, fixture.endpoint.introspect(request).getBody().get("active"));

        fixture.resourceServer.setResourceIds(Set.of("https://wrong.test"));
        assertEquals(false, fixture.endpoint.introspect(fixture.request()).getBody().get("active"));

        fixture.resourceServer.setResourceIds(Set.of(RESOURCE));
        fixture.clients.remove("client");
        assertEquals(false, fixture.endpoint.introspect(fixture.request()).getBody().get("active"));
    }

    /** 标准发现入口只使用通用 issuer、S256 和普通 introspection 路径。 */
    @Test
    void exposesGenericAuthorizationServerMetadataPath() throws Exception {
        RequestMapping mapping = OauthAuthorizationServerEndpoint.class
                .getMethod("configurationByParam", String.class, String.class)
                .getAnnotation(RequestMapping.class);
        assertTrue(List.of(mapping.value()).contains("/.well-known/oauth-authorization-server/maxkey"));
        var request = new MockHttpServletRequest();
        request.setScheme("https");
        request.setServerName("sso.test");
        request.setServerPort(443);
        request.setContextPath("/sign");
        request.setRequestURI("/sign/authz/oauth/v20/.well-known/oauth-authorization-server");
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request, new MockHttpServletResponse()));
        try {
            var endpoint = new OauthAuthorizationServerEndpoint();
            var metadata = endpoint.configurationByParam(null, null);
            assertEquals("https://sso.test/sign/maxkey", metadata.getIssuer());
            assertEquals("https://sso.test/sign/authz/oauth/v20/introspect",
                    metadata.getIntrospection_endpoint());
            assertEquals(Set.of("S256"), metadata.getCode_challenge_methods_supported());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    /** 构造与生产配置一致的 issuer 和 URL 校验。 */
    @Test
    void rejectsInvalidIssuerConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> new IntrospectEndpoint((id, cached) -> new BaseClientDetails(),
                        new InMemoryTokenStore(), new ProviderManager(), "http://sso.test"));
    }

    private static String basic(String clientId, String secret) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    /** 隔离真实 TokenStore、永久用户 ID 和资源服务器认证。 */
    private static final class Fixture {
        final InMemoryTokenStore tokens = new InMemoryTokenStore();
        final Map<String, BaseClientDetails> clients = new HashMap<>();
        final BaseClientDetails client = new BaseClientDetails();
        final BaseClientDetails resourceServer = new BaseClientDetails();
        final DefaultOAuth2AccessToken token = new DefaultOAuth2AccessToken("opaque-test-token");
        final IntrospectEndpoint endpoint;

        /** 保存客户端固定资源和用户主体，测试不使用生产凭据。 */
        Fixture() {
            client.setClientId("client");
            client.setScope(Set.of("mcp:data.read"));
            client.setResourceIds(Set.of(RESOURCE));
            client.setAdditionalInformation(Map.of("token_endpoint_auth_method", "none"));
            client.setAuthorizedGrantTypes(Set.of("authorization_code"));
            client.setPkce("YES");
            resourceServer.setClientId("resource");
            resourceServer.setResourceIds(Set.of(RESOURCE));
            resourceServer.setAdditionalInformation(Map.of("token_endpoint_auth_method", "client_secret_basic"));
            clients.put("client", client);
            clients.put("resource", resourceServer);

            var saved = new OAuth2Request(Map.of("grant_type", "authorization_code"), "client",
                    Set.of(), true, Set.of("mcp:data.read"), Set.of(RESOURCE), null,
                    Set.of("code"), "A".repeat(43), "S256", Map.of());
            var user = new UserInfo();
            user.setId("permanent-id");
            user.setUsername("mutable-name");
            token.setExpiration(new Date(System.currentTimeMillis() + 60_000));
            tokens.storeAccessToken(token, new OAuth2Authentication(saved,
                    new UsernamePasswordAuthenticationToken(new SignPrincipal(user), null, Set.of())));

            AuthenticationProvider provider = new AuthenticationProvider() {
                /** 只接受测试资源服务器的独立凭据。 */
                @Override
                public Authentication authenticate(Authentication authentication) {
                    if (!"resource".equals(authentication.getName())
                            || !"secret".equals(authentication.getCredentials())) {
                        throw new BadCredentialsException("invalid");
                    }
                    return new UsernamePasswordAuthenticationToken("resource", null, Set.of());
                }

                /** 仅处理客户端用户名密码认证。 */
                @Override
                public boolean supports(Class<?> type) {
                    return type == UsernamePasswordAuthenticationToken.class;
                }
            };
            endpoint = new IntrospectEndpoint((id, cached) -> {
                BaseClientDetails value = clients.get(id);
                if (!cached && value == null) {
                    throw new NoSuchClientException("missing");
                }
                return value;
            }, tokens, new ProviderManager(provider), ISSUER);
        }

        /** 构造 form POST 和单值 Basic 请求。 */
        MockHttpServletRequest request() {
            var request = new MockHttpServletRequest();
            request.setMethod("POST");
            request.addHeader("Authorization", basic("resource", "secret"));
            request.setParameter("token", token.getValue());
            return request;
        }
    }
}
