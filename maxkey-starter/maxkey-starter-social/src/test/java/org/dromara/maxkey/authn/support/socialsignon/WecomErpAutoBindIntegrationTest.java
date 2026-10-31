package org.dromara.maxkey.authn.support.socialsignon;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.authn.erp.ErpFederatedLoginCredential;
import org.dromara.maxkey.authn.erp.ErpMigrationService;
import org.dromara.maxkey.authn.erp.ErpMigrationSettings;
import org.dromara.maxkey.authn.erp.SqlServerErpRepository;
import org.dromara.maxkey.authn.jwt.AuthJwt;
import org.dromara.maxkey.authn.jwt.AuthTokenService;
import org.dromara.maxkey.authn.provider.AbstractAuthenticationProvider;
import org.dromara.maxkey.authn.support.socialsignon.service.JdbcSocialsAssociateService;
import org.dromara.maxkey.authn.support.socialsignon.service.SocialSignOnProviderService;
import org.dromara.maxkey.authn.support.socialsignon.service.WecomErpAutoBindService;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.configuration.AuthJwkConfig;
import org.dromara.maxkey.entity.ChangePassword;
import org.dromara.maxkey.entity.Institutions;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.entity.SocialsProvider;
import org.dromara.maxkey.entity.cnf.CnfPasswordPolicy;
import org.dromara.maxkey.persistence.service.PasswordPolicyValidatorService;
import org.dromara.maxkey.web.WebConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 真实两库验收自动关联和回调路由；只替换已验证的 OAuth 边界及最终令牌生成。 */
@EnabledIfEnvironmentVariable(named="VOION_ERP_INTEGRATION", matches="true")
class WecomErpAutoBindIntegrationTest {
    private static final String NAME = "WE_JIT_TEST_USER";
    private static final long ROW = 9_000_100_001L;
    private JdbcTemplate mysql;
    private JdbcTemplate erp;
    private WecomErpAutoBindService binding;
    private SocialsProvider provider;
    private ErpMigrationService migration;
    private MockHttpServletRequest request;

    /** 使用专用来源及测试账号连接隔离数据库，不请求腾讯或正式系统。 */
    @BeforeEach
    void setUp() {
        var primary = new DriverManagerDataSource(System.getenv("VOION_TEST_MYSQL_URL"), "root", "maxkey");
        var source = new DriverManagerDataSource(System.getenv("VOION_TEST_SQL_URL"), "sa", System.getenv("VOION_TEST_SQL_PASSWORD"));
        mysql = new JdbcTemplate(primary);
        erp = new JdbcTemplate(source);
        clean();
        erp.update("INSERT INTO dbo.pass_hd(autokey,user_name,idno,name_desc,valid,delmark,custflag,companyid,pwd) "
                + "VALUES (?,?,'WE_TEST_EMP','Synthetic Member','Y','N','N','TEST','unused')", ROW, NAME);
        var settings = new ErpMigrationSettings("local-wecom-tests", "1", Set.of(NAME), "test-service-".repeat(4), "test-reset-".repeat(4));
        migration = new ErpMigrationService(primary, new SqlServerErpRepository(source), settings, new TestPolicy());
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("migration", migration);
        binding = new WecomErpAutoBindService(mysql, factory.getBeanProvider(ErpMigrationService.class), true, "test-corp", "test-agent", "1");
        provider = new SocialsProvider();
        provider.setInstId("1");
        provider.setProvider("workweixin");
        provider.setClientId("test-corp");
        provider.setAgentId("test-agent");
        provider.setProviderName("企业微信");
        request = new MockHttpServletRequest();
        var institution = new Institutions();
        institution.setId("1");
        request.getSession().setAttribute(WebConstants.CURRENT_INST, institution);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    /** 清理本测试来源及账号，保留其他来源的用户与第三方关联。 */
    @AfterEach
    void clean() {
        RequestContextHolder.resetRequestAttributes();
        if (erp == null) return;
        erp.update("DELETE FROM dbo.voion_maxkey_migration WHERE source_id='local-wecom-tests'");
        erp.update("DELETE FROM dbo.pass_hd WHERE autokey=?", ROW);
        mysql.update("DELETE FROM mxk_socials_associate WHERE socialuserid=?", NAME);
        for (String id : mysql.queryForList("SELECT user_id FROM mxk_voion_migration WHERE source_id='local-wecom-tests'", String.class)) {
            mysql.update("DELETE FROM mxk_socials_associate WHERE userid=?", id);
            mysql.update("DELETE FROM mxk_userinfo WHERE id=?", id);
        }
        mysql.update("DELETE FROM mxk_voion_migration WHERE source_id='local-wecom-tests'");
        mysql.update("DELETE FROM mxk_voion_attempt WHERE username=?", NAME);
    }

    /** 首次和重复授权均自动关联同一身份，ERP 密码迁移登记始终为空。 */
    @Test
    void firstAndRepeatLoginAutomaticallyBindOneIdentity() {
        var first = binding.bindVerified(verified(), provider);
        var second = binding.bindVerified(verified(), provider);
        assertEquals(first.getId(), second.getId());
        assertEquals(first.getUserId(), second.getUserId());
        assertEquals(NAME, second.getUsername());
        assertEquals("VOION_ERP_WECOM:test-corp", second.getExAttribute());
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?", Integer.class, NAME));
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
    }

    /** 同一用户的并发首次扫码只产生一条关联及一个用户。 */
    @Test
    void concurrentFirstCallbacksHaveOneBinding() throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0;i<4;i++) futures.add(executor.submit(() -> binding.bindVerified(verified(), provider).getId()));
            Set<String> ids = new java.util.HashSet<>();
            for (var future : futures) ids.add(future.get(30, TimeUnit.SECONDS));
            assertEquals(1, ids.size());
        }
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?", Integer.class, NAME));
    }

    /** 不同企业、应用或机构的身份不能触发 ERP 用户创建。 */
    @Test
    void rejectsUnapprovedCorporationApplicationAndInstitution() {
        provider.setClientId("other-corp");
        assertCode("NOT_ALLOWED", () -> binding.bindVerified(verified(), provider));
        provider.setClientId("test-corp");
        provider.setAgentId("other-agent");
        assertCode("NOT_ALLOWED", () -> binding.bindVerified(verified(), provider));
        provider.setAgentId("test-agent");
        var other = verified();
        other.setInstId("other");
        assertCode("NOT_ALLOWED", () -> binding.bindVerified(other, provider));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_userinfo WHERE username=?", Integer.class, NAME));
    }

    /** 旧手工关联指向别人的账号时拒绝登录，不能静默覆盖关联。 */
    @Test
    void rejectsConflictingManualAssociation() {
        mysql.update("INSERT INTO mxk_socials_associate(id,userid,username,provider,socialuserid,instid) "
                + "VALUES (?,'unrelated-user','unrelated-name','workweixin',?,'1')", UUID.randomUUID().toString(), NAME);
        assertCode("IDENTITY_CONFLICT", () -> binding.bindVerified(verified(), provider));
        assertEquals("unrelated-user", mysql.queryForObject("SELECT userid FROM mxk_socials_associate WHERE socialuserid=?", String.class, NAME));
    }

    /** 已有关联不能绕过 ERP 停用检查。 */
    @Test
    void existingAssociationStillChecksSourceStatus() {
        binding.bindVerified(verified(), provider);
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> binding.bindVerified(verified(), provider));
    }

    /** 成功回调直接进入受信登录，不返回首次关联提示码，也不要求 ERP 密码。 */
    @Test
    void callbackAuthenticatesDirectlyWithoutBindingPrompt() throws Exception {
        var endpoint = endpoint();
        var result = endpoint.callback("workweixin", request);
        assertEquals(0, result.getCode());
        assertEquals(NAME, result.getData().getUsername());
        assertNotNull(result.getData().getId());
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
    }

    /** 无匹配账号时显示错误，不回退到手工绑定；手工绑定接口也拒绝改绑企业身份。 */
    @Test
    void callbackRejectsUnknownIdentityAndManualRebinding() throws Exception {
        var endpoint = endpoint();
        erp.update("DELETE FROM dbo.pass_hd WHERE autokey=?", ROW);
        assertEquals(1, endpoint.callback("workweixin", request).getCode());
        assertEquals(1, endpoint.bind("workweixin", null, request).getCode());
    }

    /** 旧登录绑定入口不能通过客户端提供的成员号覆盖托管关联。 */
    @Test
    void legacyManualBindingCannotOverwriteManagedAssociation() {
        var linked = binding.bindVerified(verified(), provider);
        var attempt = verified();
        attempt.setUserId("unrelated-user");
        attempt.setUsername("unrelated-name");
        assertCode("NOT_ALLOWED", () -> new JdbcSocialsAssociateService(mysql, true).associate(attempt));
        assertEquals(linked.getUserId(), mysql.queryForObject("SELECT userid FROM mxk_socials_associate WHERE socialuserid=?", String.class, NAME));
    }

    /** 构造已验证的企业身份，仅作为服务端 OAuth 边界的测试输入。 */
    private SocialsAssociate verified() {
        var identity = new SocialsAssociate();
        identity.setProvider("workweixin");
        identity.setInstId("1");
        identity.setSocialUserId(NAME);
        return identity;
    }

    /** 保持真实回调分支、持久化和 ERP 校验，只隔离网络授权及最终令牌输出。 */
    private SocialSignOnEndpoint endpoint() throws Exception {
        var endpoint = new SocialSignOnEndpoint() {
            /** 模拟腾讯已验证完成的返回身份，不绕过自动关联规则。 */
            @Override protected SocialsAssociate authCallback(String inst, String name, String base) { return verified(); }
        };
        endpoint.applicationConfig = new ApplicationConfig();
        endpoint.socialsAssociateService = new JdbcSocialsAssociateService(mysql);
        endpoint.socialSignOnProviderService = new SocialSignOnProviderService(mysql) {
            /** 提供隔离测试的固定企业配置。 */
            @Override public SocialsProvider get(String inst, String name) { return provider; }
        };
        endpoint.authenticationProvider = new AbstractAuthenticationProvider() {
            /** 此测试入口只处理受信登录。 */
            @Override public String getProviderName() { return "test-trusted"; }
            /** 不提供普通密码认证替身。 */
            @Override public Authentication doAuthenticate(LoginCredential credential) { throw new UnsupportedOperationException(); }
            /** 确认控制器没有要求 ERP 密码，并保留规范用户名。 */
            @Override public Authentication authenticate(LoginCredential credential, boolean trusted) {
                assertTrue(trusted);
                assertEquals("", credential.getPassword());
                assertInstanceOf(ErpFederatedLoginCredential.class, credential);
                return new UsernamePasswordAuthenticationToken(credential.getUsername(), "", List.of());
            }
        };
        var jwk = new AuthJwkConfig();
        jwk.setSecret("synthetic-test-key-".repeat(4));
        endpoint.authTokenService = new AuthTokenService(jwk, null, null, null) {
            /** 返回不可用于任何真实系统的测试令牌，验证正常登录响应分支。 */
            @Override public AuthJwt genAuthJwt(Authentication authentication) {
                String id = mysql.queryForObject("SELECT user_id FROM mxk_voion_migration WHERE username=?", String.class, NAME);
                return new AuthJwt("test-ticket", "Bearer", "synthetic-token", "synthetic-refresh", 60, "false",
                        id, NAME, NAME, "Synthetic Member", null, "1", "Test", 0, List.of());
            }
        };
        ReflectionTestUtils.setField(endpoint, "wecomErpAutoBindService", binding);
        return endpoint;
    }

    /** 只比较结构化错误码，避免日志文案影响断言。 */
    private static void assertCode(String expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(ErpAuthenticationException.class, action).getCode());
    }

    /** 提供隔离测试所需的密码策略配置，业务服务和数据库均使用真实实现。 */
    private static final class TestPolicy implements PasswordPolicyValidatorService {
        /** 保持与密码集成测试一致的错误尝试上限。 */
        @Override public CnfPasswordPolicy getPasswordPolicy() {
            var policy = new CnfPasswordPolicy();
            policy.setAttempts(5);
            policy.setDuration(30);
            return policy;
        }
        /** 本测试只覆盖企业认证，不改写密码策略。 */
        @Override public boolean validator(ChangePassword change) { return true; }
        /** 本测试不生成任何用户密码。 */
        @Override public String generateRandomPassword() { throw new UnsupportedOperationException(); }
    }
}
