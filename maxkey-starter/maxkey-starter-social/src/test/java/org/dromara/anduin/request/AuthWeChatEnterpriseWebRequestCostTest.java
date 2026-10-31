package org.dromara.anduin.request;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.dromara.anduin.config.AuthConfig;
import org.dromara.anduin.enums.AuthResponseStatus;
import org.dromara.anduin.model.AuthCallback;
import org.dromara.anduin.model.AuthToken;
import org.dromara.anduin.model.AuthUser;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** 企业微信真实 HTTP 适配器的请求参数回归测试，使用本地服务代替腾讯接口。 */
class AuthWeChatEnterpriseWebRequestCostTest {

    /** 回调重建独立请求后仍能验证原 state，不能依赖控制器共享的授权客户端。 */
    @Test
    void freshCallbackRequestValidatesOriginalState() {
        String state = java.util.UUID.randomUUID().toString();
        localIdentityRequest().authorize(state);
        var callback = new AuthCallback();
        callback.setCode("synthetic-code");
        callback.setState(state);
        var response = localIdentityRequest().login(callback);
        assertEquals(AuthResponseStatus.SUCCESS.getCode(), response.getCode());
        assertEquals("test-user", ((AuthUser)response.getData()).getUuid());
    }

    /** 不允许缺失或伪造 state 的授权码进入自动关联。 */
    @Test
    void rejectsMissingAndForgedOAuthState() {
        var callback = new AuthCallback();
        callback.setCode("synthetic-code");
        assertNotEquals(AuthResponseStatus.SUCCESS.getCode(), localIdentityRequest().login(callback).getCode());
        callback.setState(java.util.UUID.randomUUID().toString());
        assertNotEquals(AuthResponseStatus.SUCCESS.getCode(), localIdentityRequest().login(callback).getCode());
    }

    /** 普通浏览器入口使用企业微信 PC 网页登录，不再返回只能在客户端打开的地址。 */
    @Test
    void buildsBrowserWebSsoAddress() {
        var request = new AuthWeChatEnterpriseWebRequestCost(AuthConfig.builder()
                .clientId("test-corp").clientSecret("test-secret").agentId("test-agent")
                .redirectUri("https://sso.example.com/callback").build());
        String url = request.authorizeBrowser("synthetic-state");
        assertEquals("https://login.work.weixin.qq.com/wwlogin/sso/login", url.split("\\?", 2)[0]);
        assertTrue(url.contains("login_type=CorpApp"));
        assertTrue(url.contains("appid=test-corp"));
        assertTrue(url.contains("agentid=test-agent"));
        assertTrue(url.contains("redirect_uri=https%3A%2F%2Fsso.example.com%2Fcallback"));
        assertTrue(url.contains("state="));
    }

    /** 使用真实 Anduin state 校验，仅隔离外部令牌及用户信息请求。 */
    private AuthWeChatEnterpriseWebRequestCost localIdentityRequest() {
        return new AuthWeChatEnterpriseWebRequestCost(AuthConfig.builder()
                .clientId("test-corp").clientSecret("test-secret")
                .redirectUri("https://sso.example.com/callback").build()) {
            /** 返回只能在该测试中使用的令牌。 */
            @Override public AuthToken getAccessToken(AuthCallback callback) {
                return AuthToken.builder().accessToken("synthetic-token").build();
            }
            /** 返回固定成员，以验证原 state 在不同请求对象之间的有效性。 */
            @Override public AuthUser getUserInfo(AuthToken token) {
                return AuthUser.builder().uuid("test-user").build();
            }
        };
    }

    /** 企业微信缺少可选资料或返回小写 userid 时仍应保留有效身份及姓名。 */
    @Test
    void acceptsMissingOptionalProfileFields() {
        var request = new AuthWeChatEnterpriseWebRequestCost(AuthConfig.builder()
                .clientId("test-corp").clientSecret("test-secret")
                .redirectUri("https://sso.example.com/callback").build()) {
            /** 模拟腾讯新版接口返回的小写成员标识。 */
            @Override
            protected String doGetUserInfo(org.dromara.anduin.model.AuthToken token) {
                return "{\"errcode\":0,\"userid\":\"test-user\"}";
            }

            /** 模拟权限受限的成员资料，不返回邮箱、头像、地址等可选字段。 */
            @Override
            protected String getUserDetail(String accessToken, String userId) {
                return "{\"errcode\":0,\"name\":\"测试成员\"}";
            }
        };
        var user = request.getUserInfo(org.dromara.anduin.model.AuthToken.builder().accessToken("test-token").build());
        assertEquals("test-user", user.getUuid());
        assertEquals("测试成员", user.getUsername());
    }

    /** 令牌请求不能在密钥末尾追加问号，否则腾讯会返回 40001。 */
    @Test
    void preservesCredentialsInTokenRequest() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gettoken", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "{\"errcode\":0,\"access_token\":\"test-token\",\"expires_in\":7200}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            String tokenUrl = "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/gettoken?corpid=test-corp&corpsecret=test-secret";
            var request = new AuthWeChatEnterpriseWebRequestCost(AuthConfig.builder()
                    .clientId("test-corp").clientSecret("test-secret")
                    .redirectUri("https://sso.example.com/callback").build()) {
                /** 将生产令牌请求定向到本地测试服务器。 */
                @Override
                protected String accessTokenUrl(String code) {
                    return tokenUrl;
                }
            };
            request.getAccessToken(new AuthCallback());
            assertEquals("corpid=test-corp&corpsecret=test-secret", query.get().replaceAll("&$", ""));
        } finally {
            server.stop(0);
        }
    }

    /** 扫码后的用户标识请求必须保留授权码，不能把额外问号当成授权码的一部分。 */
    @Test
    void preservesCodeInUserInfoRequest() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/getuserinfo", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "{\"errcode\":0,\"UserId\":\"test-corp/test-user\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            String userUrl = "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/getuserinfo?access_token=test-token&code=test-code";
            var request = new AuthWeChatEnterpriseWebRequestCost(AuthConfig.builder()
                    .clientId("test-corp").clientSecret("test-secret")
                    .redirectUri("https://sso.example.com/callback").build()) {
                /** 将授权码兑换用户标识的请求定向到本地测试服务器。 */
                @Override
                protected String userInfoUrl(org.dromara.anduin.model.AuthToken token) {
                    return userUrl;
                }
            };
            assertEquals("test-corp/test-user", request.getUserInfo(
                    org.dromara.anduin.model.AuthToken.builder().accessToken("test-token").code("test-code").build()).getUuid());
            assertEquals("access_token=test-token&code=test-code", query.get().replaceAll("&$", ""));
        } finally {
            server.stop(0);
        }
    }
}
