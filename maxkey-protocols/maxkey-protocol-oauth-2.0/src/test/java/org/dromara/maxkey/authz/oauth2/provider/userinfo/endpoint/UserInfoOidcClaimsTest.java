package org.dromara.maxkey.authz.oauth2.provider.userinfo.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import java.util.Set;
import com.nimbusds.jwt.JWTClaimsSet;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.authz.oauth2.provider.token.DefaultTokenServices;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

/** 验证 UserInfo 的永久标识、登录名和展示姓名各自保留正确语义。 */
class UserInfoOidcClaimsTest {
    /** 通过真实 UserInfo 入口输出 profile，不能把展示姓名作为 preferred_username。 */
    @Test void profileUsesLoginNameAndStableSubject() throws Exception {
        var user = new UserInfo(); user.setId("stable-user-id"); user.setUsername("test-50125"); user.setDisplayName("测试姓名");
        var client = new BaseClientDetails(); client.setClientId("erp-test"); client.setSubject("userId");
        client.setUserInfoResponse("NORMAL"); client.setAccessTokenValiditySeconds(600);
        var request = new OAuth2Request(Map.of(), "erp-test", Set.of(), true, Set.of("openid", "profile"),
                Set.of(), "https://erp.example.test/callback", Set.of("code"), "challenge", "S256", Map.of());
        var authentication = new OAuth2Authentication(request,
                new UsernamePasswordAuthenticationToken(new SignPrincipal(user), null, Set.of()));
        var endpoint = new UserInfoOIDCEndpoint() {
            /** 用测试员工替代资料库，仍走真实声明构造入口。 */
            @Override public UserInfo queryUserInfo(String username) { return user; }
        };
        endpoint.setOauth20tokenServices(new DefaultTokenServices() {
            /** 提供已验证的测试访问令牌身份。 */
            @Override public OAuth2Authentication loadAuthentication(String token) { return authentication; }
        });
        ReflectionTestUtils.setField(endpoint, "clientDetailsService", (ClientDetailsService)(id, cached) -> client);
        var http = new MockHttpServletRequest(); http.addHeader("Authorization", "Bearer 10000000-0000-0000-0000-000000000001");
        var claims = JWTClaimsSet.parse(endpoint.connect10aUserInfo(http, new MockHttpServletResponse()));
        assertEquals("stable-user-id", claims.getSubject());
        assertEquals("test-50125", claims.getStringClaim("preferred_username"));
        assertEquals("test-50125", claims.getStringClaim("user"));
        assertEquals("测试姓名", claims.getStringClaim("name"));
    }
}
