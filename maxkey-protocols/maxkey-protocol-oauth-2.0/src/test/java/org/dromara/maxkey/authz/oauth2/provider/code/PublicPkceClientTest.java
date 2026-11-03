package org.dromara.maxkey.authz.oauth2.provider.code;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.dromara.maxkey.authz.oauth2.common.exceptions.OAuth2Exception;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.authz.oauth2.provider.TokenRequest;
import org.dromara.maxkey.authz.oauth2.provider.client.PublicPkceClient;
import org.dromara.maxkey.authz.oauth2.provider.endpoint.DefaultRedirectResolver;
import org.dromara.maxkey.authz.oauth2.provider.endpoint.TokenEndpointAuthenticationFilter;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.web.WebContext;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/** 使用真实授权码存储和 TokenGranter 验证公共客户端的信任边界。 */
class PublicPkceClientTest {
    private static final String REDIRECT = "http://127.0.0.1:45873/voion-oidc/";
    private static final String VERIFIER = "v".repeat(64);

    /** S256 正确时可交换一次，第二次消费同一授权码必须失败。 */
    @Test void validPublicCodeCanBeUsedOnlyOnce() throws Exception {
        var fixture = new Fixture("S256", REDIRECT, "public-test");
        var request = fixture.request(VERIFIER, REDIRECT);
        assertNotNull(fixture.granter.getOAuth2Authentication(fixture.client, request));
        assertThrows(OAuth2Exception.class, () -> fixture.granter.getOAuth2Authentication(fixture.client, request));
    }

    /** 授权码有效也不能接受错误 verifier。 */
    @Test void wrongVerifierIsRejected() throws Exception {
        var f = new Fixture("S256", REDIRECT, "public-test");
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, f.request("w".repeat(64), REDIRECT)));
    }

    /** plain 模式不允许用于公共客户端。 */
    @Test void plainDowngradeIsRejected() throws Exception {
        var f = new Fixture("plain", REDIRECT, "public-test");
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, f.request(VERIFIER, REDIRECT)));
    }

    /** 即使另一个回调也已登记，不能把授权码换到另一个回调。 */
    @Test void redirectIsBoundToTheAuthorizationCode() throws Exception {
        var f = new Fixture("S256", REDIRECT + "other/", "public-test");
        f.client.setRegisteredRedirectUri(Set.of(REDIRECT, REDIRECT + "other/"));
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, f.request(VERIFIER, REDIRECT)));
    }

    /** 公共客户端不能交换其他客户端签发的授权码。 */
    @Test void crossClientCodeIsRejected() throws Exception {
        var f = new Fixture("S256", REDIRECT, "another-client");
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, f.request(VERIFIER, REDIRECT)));
    }

    /** 完整回调的端口、路径和查询串必须完全一致。 */
    @Test void authorizationRedirectMustMatchExactly() throws Exception {
        var client = new Fixture("S256", REDIRECT, "public-test").client;
        var resolver = new DefaultRedirectResolver();
        assertEquals(REDIRECT, resolver.resolveRedirect(REDIRECT, client));
        for (var redirect : new String[] { REDIRECT + "child", REDIRECT + "?x=1", REDIRECT.replace("45873", "45874") })
            assertThrows(OAuth2Exception.class, () -> resolver.resolveRedirect(redirect, client));
    }

    /** 现有机密客户端仅开启 PKCE 不会被当作公共客户端。 */
    @Test void pkceAloneDoesNotRemoveClientAuthentication() {
        var client = new BaseClientDetails(); client.setPkce("YES");
        assertFalse(PublicPkceClient.isPublic(client));
        assertThrows(OAuth2Exception.class, () -> PublicPkceClient.validateTokenRequest(client, Map.of()));
    }

    /** 普通管理端编辑往返不能丢失公共客户端的显式登记。 */
    @Test void managementDtoPreservesExplicitAuthenticationMethod() throws Exception {
        var client = new Fixture("S256", REDIRECT, "public-test").client;
        var app = new org.dromara.maxkey.entity.apps.Apps(); app.setId(client.getClientId());
        var dto = org.dromara.maxkey.entity.apps.AppsOAuth20Details.build(app, client);
        assertTrue(PublicPkceClient.isPublic(dto.clientDetailsRowMapper()));
    }

    /** 读取两种发现文档后，客户端缓存仍只能使用授权码授权，不能混入 response_type。 */
    @Test void discoveryDoesNotMutateCachedClientGrants() throws Exception {
        var f = new Fixture("S256", REDIRECT, "public-test");
        f.client.setSignature("RS256"); f.client.setIssuer("https://sso.example.test/sign");
        var request = new MockHttpServletRequest(); request.setScheme("https"); request.setServerName("sso.example.test");
        request.setServerPort(443); request.setContextPath("/sign");
        request.setRequestURI("/sign/authz/oauth/v20/.well-known/openid-configuration");
        var previous = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            var oidc = new org.dromara.maxkey.authz.oauth2.provider.wellknown.endpoint.OpenidConfigurationEndpoint();
            oidc.setClientDetailsService((id, cached) -> f.client);
            assertTrue(oidc.configurationByParam(null, "public-test").getResponse_types_supported().contains("code"));
            var oauth = new org.dromara.maxkey.authz.oauth2.provider.wellknown.endpoint.OauthAuthorizationServerEndpoint();
            oauth.setClientDetailsService((id, cached) -> f.client);
            assertTrue(oauth.configurationByParam(null, "public-test").getResponse_types_supported().contains("code"));
            assertEquals(Set.of("authorization_code"), f.client.getAuthorizedGrantTypes());
            PublicPkceClient.validateTokenRequest(f.client, f.request(VERIFIER, REDIRECT).getRequestParameters());
        } finally { org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(previous); }
    }

    /** 公共客户端不能用密码、客户端凭据或刷新授权。 */
    @Test void publicClientRejectsOtherGrantsAndInvalidVerifier() throws Exception {
        var f = new Fixture("S256", REDIRECT, "public-test");
        var parameters = new HashMap<>(f.request(VERIFIER, REDIRECT).getRequestParameters());
        for (var grant : new String[] { "password", "client_credentials", "refresh_token" }) {
            parameters.put("grant_type", grant);
            assertThrows(OAuth2Exception.class, () -> PublicPkceClient.validateTokenRequest(f.client, parameters));
        }
        parameters.put("grant_type", "authorization_code"); parameters.put("code_verifier", "short");
        assertThrows(OAuth2Exception.class, () -> PublicPkceClient.validateTokenRequest(f.client, parameters));
        parameters.put("code_verifier", VERIFIER); f.client.setPkce("NO");
        assertThrows(OAuth2Exception.class, () -> PublicPkceClient.validateTokenRequest(f.client, parameters));
    }

    /** 通过实际过滤器入口确认公共客户端可不传密钥，而机密客户端仍必须经过密钥认证器。 */
    @Test void tokenFilterHonorsOnlyExplicitPublicRegistration() throws Exception {
        var f = new Fixture("S256", REDIRECT, "public-test");
        var previous = WebContext.applicationContext;
        SecurityContextHolder.clearContext();
        try (var context = new GenericApplicationContext()) {
            context.getBeanFactory().registerSingleton("oauth20JdbcClientDetailsService", (ClientDetailsService)(id, cached) -> f.client);
            context.refresh(); WebContext.init(context);
            var filter = new TokenEndpointAuthenticationFilter();
            var clientAuthCalled = new java.util.concurrent.atomic.AtomicBoolean();
            ReflectionTestUtils.setField(filter, "oauth20ClientAuthenticationManager", (AuthenticationManager) authentication -> {
                clientAuthCalled.set(true); throw new BadCredentialsException("Client secret required");
            });
            var request = new MockHttpServletRequest(); request.setMethod("POST");
            f.request(VERIFIER, REDIRECT).getRequestParameters().forEach(request::setParameter);
            assertTrue(filter.ClientCredentials(request, new MockHttpServletResponse()).isAuthenticated());
            assertFalse(clientAuthCalled.get());
            ReflectionTestUtils.setField(filter, "authenticationManager", (AuthenticationManager) authentication -> authentication);
            ReflectionTestUtils.setField(filter, "oAuth2RequestFactory", new org.dromara.maxkey.authz.oauth2.provider.request.DefaultOAuth2RequestFactory((id, cached) -> f.client));
            request.setParameter("code_verifier", "short");
            var rejected = new MockHttpServletResponse();
            filter.doFilter(request, rejected, (req, res) -> fail("Invalid public request reached token endpoint"));
            assertEquals(400, rejected.getStatus());
            assertEquals("{\"error\":\"invalid_request\"}", rejected.getContentAsString());
            request.setParameter("code_verifier", VERIFIER);
            f.client.setAdditionalInformation(Map.of());
            assertThrows(BadCredentialsException.class, () -> filter.ClientCredentials(request, new MockHttpServletResponse()));
            assertTrue(clientAuthCalled.get());
        } finally { WebContext.applicationContext = previous; SecurityContextHolder.clearContext(); }
    }

    /** 隔离的客户端与授权码，避免依赖真实用户、数据库或密钥。 */
    private static final class Fixture {
        final BaseClientDetails client = new BaseClientDetails();
        final InMemoryAuthorizationCodeServices codes = new InMemoryAuthorizationCodeServices();
        final AuthorizationCodeTokenGranter granter;
        final String code;

        /** 按测试场景保存完整授权上下文和真实 S256 challenge。 */
        Fixture(String method, String redirect, String clientId) throws Exception {
            client.setClientId("public-test"); client.setPkce("yes"); client.setProtocol("OpenID_Connect_v1.0");
            client.setAuthorizedGrantTypes(Set.of("authorization_code")); client.setRegisteredRedirectUri(Set.of(REDIRECT));
            client.setAdditionalInformation(Map.of("token_endpoint_auth_method", "none"));
            var challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
            var request = new OAuth2Request(Map.of("redirect_uri", redirect), clientId, Set.of(), true,
                    Set.of("openid"), Set.of(), redirect, Set.of("code"),
                    "plain".equals(method) ? VERIFIER : challenge, method, Map.of());
            code = codes.createAuthorizationCode(new OAuth2Authentication(request,
                    new UsernamePasswordAuthenticationToken("test-user", null, Set.of())));
            granter = new AuthorizationCodeTokenGranter(null, codes, (id, cached) -> client, null);
        }

        /** 创建与真实公开 Token 请求相同的参数结构。 */
        TokenRequest request(String verifier, String redirect) {
            return new TokenRequest(Map.of("grant_type", "authorization_code", "client_id", "public-test", "code", code,
                    "redirect_uri", redirect, "code_verifier", verifier), "public-test", Set.of("openid"), "authorization_code");
        }
    }
}
