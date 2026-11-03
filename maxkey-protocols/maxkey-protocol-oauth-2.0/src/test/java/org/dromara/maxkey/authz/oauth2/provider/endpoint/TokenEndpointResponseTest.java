package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authz.oauth2.common.DefaultOAuth2AccessToken;
import org.dromara.maxkey.authz.oauth2.common.DefaultOAuth2RefreshToken;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidGrantException;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.dromara.maxkey.authn.web.AuthorizationUtils;
import tools.jackson.databind.json.JsonMapper;

/** 使用与线上 MVC 相同的 Jackson 3 转换器验证 Token 端点的协议输出。 */
class TokenEndpointResponseTest {
    /** 避免测试客户端身份污染后续测试。 */
    @AfterEach void clearAuthentication() { RequestContextHolder.resetRequestAttributes(); }

    /** 授权成功应输出标准扁平字段，不能泄漏内部 Java Bean 结构。 */
    @Test void serializesStandardTokenFieldsWithJackson3() throws Exception {
        var endpoint = endpoint();
        var token = new DefaultOAuth2AccessToken("test-access-token");
        token.setExpiration(new Date(System.currentTimeMillis() + 600000));
        token.setRefreshToken(new DefaultOAuth2RefreshToken("test-refresh-token"));
        token.setScope(Set.of("openid", "profile"));
        token.setAdditionalInformation(Map.of("id_token", "test-id-token"));
        endpoint.setTokenGranter((grant, request) -> token);
        var response = endpoint.postAccessToken(parameters());
        var output = new MockHttpOutputMessage();
        new JacksonJsonHttpMessageConverter().write(response.getBody(), MediaType.APPLICATION_JSON, output);
        var json = JsonMapper.builder().build().readTree(output.getBodyAsString());
        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("test-access-token", json.path("access_token").asString());
        assertEquals("test-id-token", json.path("id_token").asString());
        assertEquals("test-refresh-token", json.path("refresh_token").asString());
        assertEquals("bearer", json.path("token_type").asString().toLowerCase(java.util.Locale.ROOT));
        assertTrue(json.path("expires_in").asInt() > 0);
        assertEquals(Set.of("openid", "profile"), Set.of(json.path("scope").asString().split(" ")));
        assertFalse(json.has("additionalInformation"));
        assertFalse(json.has("value"));
        assertFalse(json.has("OAuth2Exception"));
    }

    /** 授权失败必须返回标准错误状态和不含授权码的错误体。 */
    @Test void returnsProtocolErrorWithoutInternalException() throws Exception {
        var endpoint = endpoint();
        endpoint.setTokenGranter((grant, request) -> { throw new InvalidGrantException("Invalid code: secret-code"); });
        var response = endpoint.postAccessToken(parameters());
        var output = new MockHttpOutputMessage();
        new JacksonJsonHttpMessageConverter().write(response.getBody(), MediaType.APPLICATION_JSON, output);
        var json = JsonMapper.builder().build().readTree(output.getBodyAsString());
        assertEquals(400, response.getStatusCode().value());
        assertEquals("invalid_grant", json.path("error").asString());
        assertFalse(output.getBodyAsString().contains("secret-code"));
        assertFalse(json.has("OAuth2Exception"));
        assertFalse(json.has("access_token"));
    }

    /** 初始化真实端点的请求工厂与已认证客户端边界，仅替代签发服务。 */
    private TokenEndpoint endpoint() throws Exception {
        var client = new BaseClientDetails(); client.setClientId("test-client");
        client.setAuthorizedGrantTypes(Set.of("authorization_code")); client.setScope(Set.of("openid", "profile"));
        var principal = new SignPrincipal(new User("test-client", "", Set.of()));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        AuthorizationUtils.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, Set.of()));
        var endpoint = new TokenEndpoint();
        endpoint.setClientDetailsService((id, cached) -> client);
        endpoint.setTokenGranter((grant, request) -> null);
        endpoint.afterPropertiesSet();
        return endpoint;
    }

    /** 构造符合现有授权码格式检查的请求。 */
    private Map<String, String> parameters() {
        return Map.of("grant_type", "authorization_code", "client_id", "test-client", "code", "10000000-0000-0000-0000-000000000001");
    }
}
