package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.dromara.maxkey.authn.SignPrincipal;
import org.dromara.maxkey.authn.web.AuthorizationUtils;
import org.dromara.maxkey.authz.oauth2.provider.approval.InMemoryApprovalStore;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.approval.endpoint.OAuth20AccessConfirmationEndpoint;
import org.dromara.maxkey.authz.oauth2.provider.approval.endpoint.OAuth20ApprovalTransactions;
import org.dromara.maxkey.authz.oauth2.provider.request.DefaultOAuth2RequestFactory;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.apps.Apps;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.persistence.cache.InMemoryMomentaryService;
import org.dromara.maxkey.persistence.service.AppsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.support.SimpleSessionStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.UriComponentsBuilder;

/** 通过真实授权端点验证模拟的 50125 企微会话切换。 */
class OAuth20ApprovalFlowTest {
    private static final String CLIENT = "voion-test";
    private static final String CALLBACK = "http://localhost:8091/api/v1/auth/callback";
    private static final String AUTHORIZE = "/sign/authz/oauth/v20/authorize";
    private static final String CHALLENGE = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ";
    private final MockHttpSession browser = new MockHttpSession();
    private final OAuth20ApprovalTransactions transactions =
            new OAuth20ApprovalTransactions(new InMemoryMomentaryService());
    private final AuthorizationEndpoint authorize = new AuthorizationEndpoint();
    private final OAuth20AccessConfirmationEndpoint confirm = new OAuth20AccessConfirmationEndpoint();

    /** 装配生产端点，只替代应用配置和浏览器会话。 */
    @BeforeEach
    void configure() {
        var client = new BaseClientDetails();
        client.setClientId(CLIENT);
        client.setRegisteredRedirectUri(Set.of(CALLBACK));
        client.setAuthorizedGrantTypes(Set.of("authorization_code"));
        client.setScope(Set.of("openid", "profile"));
        client.setApprovalPrompt("auto");
        var app = new Apps();
        app.setId(CLIENT);
        app.setAppName("智能派车测试");
        var apps = (AppsService) Proxy.newProxyInstance(AppsService.class.getClassLoader(),
                new Class<?>[]{AppsService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("get")) return app;
                    throw new UnsupportedOperationException(method.getName());
                });
        var config = new ApplicationConfig();
        config.setFrontendUri("http://localhost:18080");
        authorize.appsService = apps;
        authorize.setClientDetailsService((id, cached) -> client);
        authorize.setOAuth2RequestFactory(new DefaultOAuth2RequestFactory((id, cached) -> client));
        ReflectionTestUtils.setField(authorize, "approvalTransactions", transactions);
        ReflectionTestUtils.setField(confirm, "approvalTransactions", transactions);
        ReflectionTestUtils.setField(confirm, "clientDetailsService",
                (ClientDetailsService) (id, cached) -> client);
        ReflectionTestUtils.setField(confirm, "approvalStore", new InMemoryApprovalStore());
        ReflectionTestUtils.setField(confirm, "appsService", apps);
        ReflectionTestUtils.setField(confirm, "applicationConfig", config);
    }

    /** 清理测试线程上的请求绑定。 */
    @AfterEach
    void reset() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** 新会话拒绝旧票据，经续接重新校验并生成新票据，保留原回调状态。 */
    @Test
    void resumesAfterWecomRelogin() {
        var oldUser = user("50125", "before-wecom");
        var newUser = user("50125", "after-wecom");
        var original = requestParameters("initial-state");
        String oldTicket = start(oldUser, original);

        var currentRequest = authenticatedRequest(browser);
        assertEquals(Message.FAIL, confirm.getAccess(oldTicket, newUser, currentRequest).getCode());
        assertEquals(OAuth20ApprovalTransactions.EXPIRED_MESSAGE,
                submit(oldTicket, newUser, browser).getMessage());
        assertEquals(Message.FAIL,
                confirm.resume(oldTicket, user("50126", "other-user"), currentRequest).getCode());
        assertEquals(Message.FAIL, confirm.resume(oldTicket, newUser,
                authenticatedRequest(new MockHttpSession())).getCode());

        var resumed = confirm.resume(oldTicket, newUser, currentRequest);
        assertEquals(Message.SUCCESS, resumed.getCode());
        assertEquals(Message.FAIL, confirm.resume(oldTicket, newUser, currentRequest).getCode());
        var carried = UriComponentsBuilder.fromUriString(resumed.getData()).build().getQueryParams();
        assertEquals("initial-state", carried.getFirst("state"));
        assertEquals(CHALLENGE, carried.getFirst("code_challenge"));
        assertEquals("test-nonce", carried.getFirst("nonce"));

        String newTicket = start(newUser, carried.toSingleValueMap());
        assertNotEquals(oldTicket, newTicket);
        assertEquals("auto", confirm.getAccess(newTicket, newUser, authenticatedRequest(browser))
                .getData().get("approval_prompt"));
        assertTrue(submit(newTicket, newUser, browser).getData().contains("state=initial-state"));
        assertEquals(Message.FAIL, submit(newTicket, newUser, browser).getCode());
    }

    /** 并行标签页各自使用自己的 state，重复提交最多签发一个授权码。 */
    @Test
    void isolatesTabsAndConsumesConcurrentSubmissionOnce() throws Exception {
        var user = user("50125", "browser-session");
        String first = start(user, requestParameters("tab-one"));
        String second = start(user, requestParameters("tab-two"));
        assertNotEquals(first, second);
        assertTrue(submit(second, user, browser).getData().contains("state=tab-two"));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(1);
            var a = executor.submit(() -> { ready.await(); return submit(first, user, browser); });
            var b = executor.submit(() -> { ready.await(); return submit(first, user, browser); });
            ready.countDown();
            var results = java.util.List.of(a.get(), b.get());
            assertEquals(1, results.stream().filter(result -> result.getCode() == Message.SUCCESS).count());
            assertEquals(1, results.stream().filter(result -> result.getCode() == Message.FAIL).count());
            assertTrue(results.stream().anyMatch(result ->
                    result.getData() != null && result.getData().contains("state=tab-one")));
        }
        assertNull(transactions.get(first, user, browser.getId()));
    }

    private String start(UserInfo user, Map<String, String> params) {
        var request = authenticatedRequest(browser);
        request.setRequestURI(AUTHORIZE);
        var url = UriComponentsBuilder.fromPath(AUTHORIZE);
        params.forEach((name, value) -> url.queryParam(name, value));
        request.setQueryString(url.build().getQuery());
        authorize.authorize(new HashMap<>(), params, user, request, new SimpleSessionStatus());
        return (String) request.getAttribute(OAuth20ApprovalTransactions.REQUEST_ATTRIBUTE);
    }

    private Message<String> submit(String ticket, UserInfo user, MockHttpSession session) {
        return authorize.authorizeApproveOrDeny(Map.of("oauth_approval", ticket, "user_oauth_approval", "true"),
                user, authenticatedRequest(session));
    }

    private static MockHttpServletRequest authenticatedRequest(MockHttpSession session) {
        var request = new MockHttpServletRequest();
        request.setSession(session);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        var principal = new SignPrincipal(new User("50125", "", Set.of()));
        AuthorizationUtils.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, Set.of()));
        return request;
    }

    private static UserInfo user(String id, String session) {
        var user = new UserInfo();
        user.setId(id);
        user.setUsername(id);
        user.setInstId("test-inst");
        user.setSessionId(session);
        return user;
    }

    private static Map<String, String> requestParameters(String state) {
        return Map.of("client_id", CLIENT, "redirect_uri", CALLBACK, "response_type", "code",
                "scope", "openid profile", "state", state, "nonce", "test-nonce",
                "code_challenge", CHALLENGE, "code_challenge_method", "S256");
    }
}
