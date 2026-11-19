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
import org.dromara.maxkey.authz.oauth2.provider.TokenRequest;
import org.dromara.maxkey.authz.oauth2.provider.request.DefaultOAuth2RequestFactory;
import org.dromara.maxkey.authz.oauth2.provider.token.DefaultAuthenticationKeyGenerator;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/** 通过真实请求工厂和一次性授权码验证 MCP resource 与 PKCE 的组合约束。 */
class McpResourceBindingTest {
    private static final String RESOURCE = "https://platform.test/api/agent/mcp";
    private static final String OTHER = "https://other.test/api/agent/mcp";
    private static final String REDIRECT = "http://127.0.0.1:4199/callback";
    private static final String VERIFIER = "v".repeat(64);

    /** 授权与换码绑定同一资源；成功后授权码不能重放。 */
    @Test void exchangeBindsResourceAndConsumesCode() throws Exception {
        var f = new Fixture();
        var request = f.token(RESOURCE);
        var authentication = f.granter.getOAuth2Authentication(f.client, request);
        assertEquals(Set.of(RESOURCE), authentication.getOAuth2Request().getResourceIds());
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, request));
    }

    /** 即使另一个 resource 也已登记，也不能交换本授权码的 audience。 */
    @Test void alternateAudienceAndMissingResourceAreRejected() throws Exception {
        var f = new Fixture();
        assertThrows(OAuth2Exception.class, () -> f.granter.getOAuth2Authentication(f.client, f.token(OTHER)));
        var parameters = new HashMap<>(f.authorization()); parameters.remove("resource");
        assertThrows(OAuth2Exception.class, () -> f.factory.createAuthorizationRequest(parameters));
    }

    /** 未登记 scope 与 plain PKCE 均在生成授权码前拒绝。 */
    @Test void scopeAndPkceDowngradeRejected() throws Exception {
        var f = new Fixture();
        var parameters = new HashMap<>(f.authorization()); parameters.put("scope", "mcp:data.read mcp:data.audit");
        assertThrows(OAuth2Exception.class, () -> f.factory.createAuthorizationRequest(parameters));
        parameters.put("scope", "mcp:data.read"); parameters.put("code_challenge_method", "plain");
        assertThrows(OAuth2Exception.class, () -> f.factory.createAuthorizationRequest(parameters));
    }

    /** 同用户、客户端和 scope 的令牌不能在不同资源之间复用。 */
    @Test void reuseKeyIncludesResourceButLegacyClientIsUnchanged() throws Exception {
        var f = new Fixture();
        var first = f.factory.createOAuth2Request(f.factory.createAuthorizationRequest(f.authorization()));
        var parameters = new HashMap<>(f.authorization()); parameters.put("resource", OTHER);
        var second = f.factory.createOAuth2Request(f.factory.createAuthorizationRequest(parameters));
        var generator = new DefaultAuthenticationKeyGenerator();
        assertNotEquals(generator.extractKey(new OAuth2Authentication(first, null)), generator.extractKey(new OAuth2Authentication(second, null)));
        f.client.setAdditionalInformation(Map.of("token_endpoint_auth_method", "none"));
        parameters.remove("resource");
        assertNotNull(f.factory.createAuthorizationRequest(parameters));
    }

    /** 使用随机隔离授权码存储，不连接生产 MaxKey。 */
    private static final class Fixture {
        final BaseClientDetails client = new BaseClientDetails();
        final DefaultOAuth2RequestFactory factory;
        final AuthorizationCodeTokenGranter granter;
        final String code;

        /** 完整登记公共 MCP 客户端并创建已绑定授权码。 */
        Fixture() throws Exception {
            client.setClientId("mcp-test"); client.setPkce("YES"); client.setProtocol("OpenID_Connect_v1.0");
            client.setAuthorizedGrantTypes(Set.of("authorization_code")); client.setRegisteredRedirectUri(Set.of(REDIRECT));
            client.setScope(Set.of("mcp:data.read")); client.setResourceIds(Set.of(RESOURCE, OTHER));
            client.setAdditionalInformation(Map.of("token_endpoint_auth_method", "none", "mcp_enabled", true));
            factory = new DefaultOAuth2RequestFactory((id, cached) -> client);
            var codes = new InMemoryAuthorizationCodeServices();
            var saved = factory.createAuthorizationRequest(authorization()); saved.setApproved(true);
            code = codes.createAuthorizationCode(new OAuth2Authentication(factory.createOAuth2Request(saved),
                    new UsernamePasswordAuthenticationToken("permanent-user", null, Set.of())));
            granter = new AuthorizationCodeTokenGranter(null, codes, (id, cached) -> client, factory);
        }

        /** 与官方客户端相同的 S256 授权参数。 */
        Map<String, String> authorization() throws Exception {
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
            return Map.of("client_id", "mcp-test", "scope", "mcp:data.read", "response_type", "code", "redirect_uri", REDIRECT,
                    "resource", RESOURCE, "code_challenge_method", "S256", "code_challenge", challenge);
        }

        /** 通过实际工厂构造换码请求。 */
        TokenRequest token(String resource) {
            return factory.createTokenRequest(Map.of("client_id", "mcp-test", "grant_type", "authorization_code", "code", code,
                    "redirect_uri", REDIRECT, "resource", resource, "code_verifier", VERIFIER), client);
        }
    }
}
