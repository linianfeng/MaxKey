package org.dromara.maxkey.authn.support.socialsignon;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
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
import org.dromara.maxkey.entity.Synchronizers;
import org.dromara.maxkey.entity.cnf.CnfPasswordPolicy;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.persistence.service.PasswordPolicyValidatorService;
import org.dromara.maxkey.synchronizer.workweixin.WecomErpDirectoryService;
import org.dromara.maxkey.synchronizer.workweixin.WorkweixinUsersService;
import org.dromara.maxkey.synchronizer.workweixin.entity.WorkWeixinUsers;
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
    private static final String JOB = "9800123";
    private JdbcTemplate mysql;
    private JdbcTemplate erp;
    private WecomErpAutoBindService binding;
    private SocialsProvider provider;
    private ErpMigrationService migration;
    private WecomErpDirectoryService directory;
    private Synchronizers job;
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
        directory = new WecomErpDirectoryService(mysql, factory.getBeanProvider(ErpMigrationService.class), true, "1", "test-corp");
        job = new Synchronizers();
        job.setId(JOB);
        job.setName("Synthetic WeCom directory");
        job.setInstId("1");
        job.setPrincipal("test-corp");
        job.setService("workweixinSynchronizerService");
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
        mysql.update("DELETE FROM mxk_synchro_related WHERE syncId=?", JOB);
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

    /** 复现 50125：ERP 已迁移、本地映射丢失、同步账号已启用且工号为空。 */
    @Test
    void completedErpIdentityMissingLocallyRequiresRecovery() {
        erp.update("INSERT dbo.voion_maxkey_migration(source_id,source_row_id,account_id,maxkey_user_id,"
                + "user_name,operation_id,migration_state) VALUES (?,?,?,?,?,?,'COMPLETE')",
                "local-wecom-tests", ROW, UUID.randomUUID().toString(), "original-managed-id", NAME,
                UUID.randomUUID().toString());
        String imported = UUID.randomUUID().toString();
        mysql.update("INSERT INTO mxk_userinfo(id,username,password,decipherable,instid,status) VALUES (?,?,'','','1',1)",
                imported, NAME);
        mysql.update("INSERT INTO mxk_synchro_related(id,objectid,objecttype,syncId,originId,instId) VALUES (?,?,?,?,?,'1')",
                UUID.randomUUID().toString(), imported, UserInfo.CLASS_TYPE, JOB, NAME);
        try {
            var row = directory.reconcile(job, null, 10).rows().getFirst();
            assertEquals("IDENTITY_RECOVERY_REQUIRED", row.code());
            assertEquals(1, row.status());
            assertTrue(row.employeeNumberMissing());
            assertCode("IDENTITY_RECOVERY_REQUIRED", () -> directory.synchronize(job, NAME, profile("Synced Member")));
            assertCode("IDENTITY_RECOVERY_REQUIRED", () -> binding.bindVerified(verified(), provider));
            assertEquals(imported, mysql.queryForObject("SELECT id FROM mxk_userinfo WHERE username=?", String.class, NAME));
        } finally {
            mysql.update("DELETE FROM mxk_userinfo WHERE id=?", imported);
        }
        assertCode("IDENTITY_RECOVERY_REQUIRED", () -> binding.bindVerified(verified(), provider));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_migration WHERE username=?", Integer.class, NAME));
    }

    /** 重复同步复用身份，工号以 ERP 为准，绑定只由 OAuth 入口建立。 */
    @Test
    void repeatedDirectorySyncUpdatesOnlyManagedProfile() {
        var imported = profile("First Directory Name");
        imported.setEmployeeNumber("untrusted-directory-number");
        imported.setStatus(0);
        directory.synchronize(job, NAME, imported);
        String id = mysql.queryForObject("SELECT id FROM mxk_userinfo WHERE username=?", String.class, NAME);
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?", Integer.class, NAME));
        directory.synchronize(job, NAME, profile("Updated Directory Name"));
        directory.synchronize(job, NAME, profile(" "));
        assertEquals(id, binding.bindVerified(verified(), provider).getUserId());
        var user = mysql.queryForMap("SELECT id,displayname,employeenumber,status,password FROM mxk_userinfo WHERE username=?", NAME);
        assertEquals(id, user.get("id"));
        assertEquals("Updated Directory Name", user.get("displayname"));
        assertEquals("WE_TEST_EMP", user.get("employeenumber"));
        assertEquals(1, ((Number) user.get("status")).intValue());
        assertEquals("", user.get("password"));
        assertEquals("IDENTITY_ONLY", mysql.queryForObject("SELECT phase FROM mxk_voion_migration WHERE user_id=?", String.class, id));
        assertEquals(id, mysql.queryForObject("SELECT objectid FROM mxk_synchro_related WHERE syncId=?", String.class, JOB));
        var report = directory.reconcile(job, null, 1);
        assertEquals("MANAGED", report.rows().getFirst().code());
        assertEquals(id, report.rows().getFirst().managedUserId());
        assertFalse(report.rows().getFirst().employeeNumberMissing());
        assertNull(report.nextCursor());
        mysql.update("INSERT INTO mxk_socials_associate(id,userid,username,provider,socialuserid,instid) "
                + "VALUES (?,'stale-target',?,'workweixin',?,'1')", UUID.randomUUID().toString(), NAME, NAME);
        assertEquals("SOCIAL_BINDING_CONFLICT", directory.reconcile(job, null, 1).rows().getFirst().code());
        assertEquals(2, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?",
                Integer.class, NAME));
    }

    /** 同步和并发 OAuth 回调首次处理同一成员时只建立一个身份、关系和绑定。 */
    @Test
    void concurrentDirectorySyncAndCallbacksShareIdentity() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var syncs = new ArrayList<java.util.concurrent.Future<?>>();
            var logins = new ArrayList<java.util.concurrent.Future<SocialsAssociate>>();
            for (int i = 0; i < 2; i++) {
                syncs.add(executor.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    directory.synchronize(job, NAME, profile("Directory Name"));
                    return null;
                }));
                logins.add(executor.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return binding.bindVerified(verified(), provider);
                }));
            }
            start.countDown();
            for (var sync : syncs) sync.get(30, TimeUnit.SECONDS);
            var first = logins.getFirst().get(30, TimeUnit.SECONDS);
            var second = logins.getLast().get(30, TimeUnit.SECONDS);
            assertEquals(first.getUserId(), second.getUserId());
            assertEquals(first.getId(), second.getId());
            assertEquals(first.getUserId(), mysql.queryForObject("SELECT id FROM mxk_userinfo WHERE username=?", String.class, NAME));
            assertEquals(first.getUserId(), mysql.queryForObject("SELECT objectid FROM mxk_synchro_related WHERE syncId=?", String.class, JOB));
        }
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?", Integer.class, NAME));
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_migration WHERE username=?", Integer.class, NAME));
    }

    /** 普通任务的状态无需字段映射，工号资料与用户名独立。 */
    @Test
    void directoryStatusDoesNotDependOnFieldMapping() {
        var users = new WorkweixinUsersService(directory);
        users.setSynchronizer(job);
        var member = new WorkWeixinUsers();
        member.setUserid(NAME);
        member.setAlias("test-number");
        var fieldMap = java.util.Map.of("username", "userid", "employeeNumber", "alias");
        for (var status : java.util.Map.of(1, 1, 2, 4, 4, 2, 5, 4, 99, 2).entrySet()) {
            member.setStatus(status.getKey());
            var user = users.buildUserInfoByFiledMap(member, fieldMap);
            assertEquals(status.getValue(), user.getStatus());
            assertEquals(NAME, user.getUsername());
            assertEquals("test-number", user.getEmployeeNumber());
            assertEquals(status.getKey() == 5 ? "WITHDRAWN" : "RESIDENT", user.getUserState());
        }
        member.setStatus(null);
        assertEquals(2, users.buildUserInfoByFiledMap(member, fieldMap).getStatus());
    }

    /** 构造最小目录资料，使用已转换的本地部门。 */
    private static UserInfo profile(String displayName) {
        var profile = new UserInfo();
        profile.setDisplayName(displayName);
        profile.setDepartmentId("test-local-dept");
        profile.setDepartment("Test Department");
        return profile;
    }

    /** 已有关联不能绕过 ERP 停用检查。 */
    @Test
    void existingAssociationStillChecksSourceStatus() {
        binding.bindVerified(verified(), provider);
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> binding.bindVerified(verified(), provider));
    }

    /** 已绑定用户直接受信登录，ERP 停用不再限制平台企业微信认证。 */
    @Test
    void callbackAuthenticatesDirectlyWithoutBindingPrompt() throws Exception {
        binding.bindVerified(verified(), provider);
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        var endpoint = endpoint();
        var result = endpoint.callback("workweixin", request);
        assertEquals(0, result.getCode());
        assertEquals(NAME, result.getData().getUsername());
        assertNotNull(result.getData().getId());
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
    }

    /** 首次回调自动建立 ERP 身份和企微绑定，不再返回手机号关联提示。 */
    @Test
    void firstCallbackAutoBindsWithoutBindingPrompt() throws Exception {
        var endpoint = endpoint();
        var result = endpoint.callback("workweixin", request);
        assertEquals(0, result.getCode());
        assertEquals(NAME, result.getData().getUsername());
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_socials_associate WHERE socialuserid=?", Integer.class, NAME));
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
    }

    /** ERP 无对应账号时失败关闭；原手工改绑入口仍不能覆盖托管关联。 */
    @Test
    void callbackRejectsUnknownIdentityAndManualRebinding() throws Exception {
        var endpoint = endpoint();
        erp.update("DELETE FROM dbo.pass_hd WHERE autokey=?", ROW);
        assertEquals(org.dromara.maxkey.entity.Message.ERROR, endpoint.callback("workweixin", request).getCode());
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
