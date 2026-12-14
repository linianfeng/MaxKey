package org.dromara.maxkey.authn.support.socialsignon;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.authn.erp.ErpFederatedLoginCredential;
import org.dromara.maxkey.authn.erp.ErpMigrationService;
import org.dromara.maxkey.authn.jwt.AuthJwt;
import org.dromara.maxkey.authn.jwt.AuthTokenService;
import org.dromara.maxkey.authn.provider.AbstractAuthenticationProvider;
import org.dromara.maxkey.authn.support.socialsignon.service.JdbcSocialsAssociateService;
import org.dromara.maxkey.authn.support.socialsignon.service.SocialSignOnProviderService;
import org.dromara.maxkey.authn.support.socialsignon.service.WecomErpAutoBindService;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.configuration.AuthJwkConfig;
import org.dromara.maxkey.entity.Institutions;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.entity.SocialsProvider;
import org.dromara.maxkey.web.WebConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 复现已有企业微信绑定但没有 ERP 托管登记的登录，覆盖真实回调和绑定解析分支。 */
class WecomBoundLoginTest {
    private final List<Map<String, Object>> rows = new ArrayList<>();
    private MockHttpServletRequest request;
    private SocialsProvider provider;
    private SocialSignOnEndpoint endpoint;
    private LoginCredential authenticated;

    /** 仅隔离腾讯 OAuth、数据库传输和令牌存储；不提供任何 ERP 服务或凭据。 */
    @BeforeEach
    void setUp() throws Exception {
        rows.add(Map.of("id", "binding-id", "userid", "platform-id", "username", "79237",
                "socialuserid", "79237", "instid", "1", "target_username", "79237",
                "target_instid", "1", "status", 1, "islocked", 1));
        var jdbc = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:unused")) {
            /** 返回平台已有绑定，任何 ERP 查询或写入都会因没有数据源而失败。 */
            @Override public List<Map<String, Object>> queryForList(String sql, Object... args) {
                assertTrue(sql.contains("mxk_socials_associate"));
                assertFalse(sql.contains("mxk_voion_migration"));
                assertArrayEquals(new Object[]{"1", "79237"}, args);
                return rows;
            }
        };
        var beans = new DefaultListableBeanFactory();
        var binding = new WecomErpAutoBindService(jdbc, beans.getBeanProvider(ErpMigrationService.class),
                true, "corp", "agent", "1");
        provider = new SocialsProvider();
        provider.setProvider("workweixin");
        provider.setProviderName("企业微信");
        provider.setClientId("corp");
        provider.setAgentId("agent");
        provider.setInstId("1");
        request = new MockHttpServletRequest();
        var institution = new Institutions();
        institution.setId("1");
        request.getSession().setAttribute(WebConstants.CURRENT_INST, institution);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        endpoint = new SocialSignOnEndpoint() {
            /** 提供腾讯服务端已核验的身份，不接受浏览器任意指定绑定目标。 */
            @Override protected SocialsAssociate authCallback(String inst, String name, String base) {
                var verified = new SocialsAssociate();
                verified.setProvider("workweixin");
                verified.setSocialUserId("79237");
                verified.setInstId("1");
                return verified;
            }
        };
        endpoint.applicationConfig = new ApplicationConfig();
        endpoint.socialSignOnProviderService = new SocialSignOnProviderService(jdbc) {
            /** 返回本次登录使用的固定企业配置。 */
            @Override public SocialsProvider get(String inst, String name) { return provider; }
        };
        endpoint.socialsAssociateService = new JdbcSocialsAssociateService(jdbc) {
            /** 资料刷新不影响本测试的身份解析断言。 */
            @Override public boolean update(SocialsAssociate association) { return true; }
        };
        endpoint.authenticationProvider = new AbstractAuthenticationProvider() {
            /** 标识受信身份验证替身。 */
            @Override public String getProviderName() { return "test-trusted"; }
            /** 测试不允许走本地密码认证。 */
            @Override public Authentication doAuthenticate(LoginCredential credential) { throw new AssertionError(); }
            /** 保存最终身份，验证按已有平台用户 ID 登录。 */
            @Override public Authentication authenticate(LoginCredential credential, boolean trusted) {
                assertTrue(trusted);
                authenticated = credential;
                return new UsernamePasswordAuthenticationToken(credential.getUsername(), "", List.of());
            }
        };
        var jwk = new AuthJwkConfig();
        jwk.setSecret("synthetic-test-key-".repeat(4));
        endpoint.authTokenService = new AuthTokenService(jwk, null, null, null) {
            /** 只返回本地断言使用的不可用测试令牌。 */
            @Override public AuthJwt genAuthJwt(Authentication authentication) {
                return new AuthJwt("test-ticket", "Bearer", "synthetic-token", "synthetic-refresh", 60, "false",
                        "platform-id", "79237", "79237", "Test Member", null, "1", "Test", 0, List.of());
            }
        };
        ReflectionTestUtils.setField(endpoint, "wecomErpAutoBindService", binding);
    }

    /** 清除浏览器请求上下文，避免影响其他认证测试。 */
    @AfterEach
    void clean() { RequestContextHolder.resetRequestAttributes(); }

    /** 79237 已有合法平台绑定时，即使没有 ERP 服务也必须成功登录。 */
    @Test
    void boundPlatformUserLogsInWithoutErp() {
        var result = endpoint.callback("workweixin", request);
        assertEquals(Message.SUCCESS, result.getCode());
        assertEquals("platform-id", result.getData().getId());
        var credential = assertInstanceOf(ErpFederatedLoginCredential.class, authenticated);
        assertEquals("platform-id", credential.getUserId());
        assertEquals("", credential.getPassword());
    }

    /** 未绑定成员在 ERP 服务不可用时失败关闭，不能回退到手机号认领账号。 */
    @Test
    void unboundMemberWithoutErpServiceFailsClosed() {
        rows.clear();
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        assertNull(authenticated);
    }

    /** 缺少平台绑定时只按服务端已核验的企微身份调用一次自动建档。 */
    @Test
    void missingBindingFallsBackToVerifiedErpIdentity() {
        var calls = new ArrayList<String>();
        var beans = new DefaultListableBeanFactory();
        var policy = new WecomErpAutoBindService(
                new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:unused")),
                beans.getBeanProvider(ErpMigrationService.class), true, "corp", "agent", "1") {
            /** 模拟平台尚无关联记录，确认仍会进入托管身份建立流程。 */
            @Override public SocialsAssociate resolveBoundIdentity(SocialsAssociate verified, SocialsProvider provider) {
                calls.add("resolve");
                return null;
            }

            /** 返回自动建立后的平台身份，不访问真实 ERP。 */
            @Override public SocialsAssociate bindVerified(SocialsAssociate verified, SocialsProvider provider) {
                calls.add("bind");
                var linked = new SocialsAssociate();
                linked.setId("binding-id");
                linked.setUserId("platform-id");
                linked.setUsername("79237");
                linked.setProvider("workweixin");
                linked.setSocialUserId("79237");
                linked.setInstId("1");
                return linked;
            }
        };
        var verified = new SocialsAssociate();
        verified.setProvider("workweixin");
        verified.setSocialUserId("79237");
        verified.setInstId("1");
        var linked = policy.resolveOrBindIdentity(verified, provider);
        assertEquals("platform-id", linked.getUserId());
        assertEquals(List.of("resolve", "bind"), calls);
    }

    /** 重复绑定、跨机构或停用账号仍然拒绝建立会话。 */
    @Test
    void invalidPlatformBindingIsRejected() {
        rows.add(rows.getFirst());
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        rows.removeLast();
        var invalid = new java.util.HashMap<>(rows.getFirst());
        invalid.put("target_instid", "other");
        rows.set(0, invalid);
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        invalid.put("target_instid", "1");
        invalid.put("status", 0);
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        invalid.put("status", 1);
        invalid.put("islocked", 0);
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        invalid.put("islocked", 1);
        invalid.put("target_username", "renamed-user");
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        assertNull(authenticated);
    }

    /** 已有绑定也不能接受另一个企业的 OAuth 配置。 */
    @Test
    void otherCorporationIsRejected() {
        provider.setClientId("other-corp");
        assertEquals(Message.ERROR, endpoint.callback("workweixin", request).getCode());
        assertNull(authenticated);
    }
}
