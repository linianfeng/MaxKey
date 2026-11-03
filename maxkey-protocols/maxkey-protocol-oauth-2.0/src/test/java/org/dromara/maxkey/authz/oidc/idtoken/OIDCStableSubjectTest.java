package org.dromara.maxkey.authz.oidc.idtoken;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.common.DefaultOAuth2AccessToken;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Authentication;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/** 用实际签名 ID Token 验证客户端配置的永久 subject，不以用户名替代来源映射。 */
class OIDCStableSubjectTest {
    /** userId 模式必须签出与 UserInfo 一致的稳定 ID，改名不会改变身份。 */
    @Test
    void configuredUserIdIsStableAcrossRename() throws Exception {
        assertSubject("userId", "before-rename", "stable-user-id");
        assertSubject("userId", "after-rename", "stable-user-id");
    }

    /** 默认用户名模式保持旧客户端兼容。 */
    @Test
    void defaultSubjectRetainsUsername() throws Exception {
        assertSubject(null, "existing-user", "existing-user");
    }

    /** 通过公开增强入口签名并验证 claims、nonce 和 kid。 */
    private void assertSubject(String configured, String username, String expected) throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("erp-test_sig").generate();
        var client = new BaseClientDetails();
        client.setClientId("erp-test"); client.setIssuer("https://sso.example.test");
        client.setSubject(configured); client.setSignature("RS256"); client.setSignatureKey(key.toJSONString());
        var enhancer = new OIDCIdTokenEnhancer();
        enhancer.setClientDetailsService((id, cached) -> client);
        var user = new UserInfo(); user.setId("stable-user-id"); user.setUsername(username);
        var principal = new SignPrincipal(user);
        var userAuthentication = new UsernamePasswordAuthenticationToken(principal, null, Set.of());
        var request = new OAuth2Request(Map.of("nonce", "test-nonce"), "erp-test", Set.of(), true,
                Set.of("openid", "profile"), Set.of(), "https://erp.example.test/callback", Set.of("code"),
                "challenge", "S256", Map.of());
        var access = new DefaultOAuth2AccessToken("test-access-token");
        access.setExpiration(new Date(System.currentTimeMillis() + 60000));
        var result = enhancer.enhance(access, new OAuth2Authentication(request, userAuthentication));
        var jwt = SignedJWT.parse((String)result.getAdditionalInformation().get("id_token"));
        assertTrue(jwt.verify(new RSASSAVerifier(key.toRSAPublicKey())));
        assertEquals(expected, jwt.getJWTClaimsSet().getSubject());
        assertEquals("test-nonce", jwt.getJWTClaimsSet().getStringClaim("nonce"));
        assertEquals("erp-test_sig", jwt.getHeader().getKeyID());
    }
}
