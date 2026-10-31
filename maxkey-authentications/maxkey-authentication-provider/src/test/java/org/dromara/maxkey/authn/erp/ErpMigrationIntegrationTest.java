package org.dromara.maxkey.authn.erp;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.dromara.maxkey.entity.ChangePassword;
import org.dromara.maxkey.entity.cnf.CnfPasswordPolicy;
import org.dromara.maxkey.persistence.service.PasswordPolicyValidatorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 通过真实 MySQL、SQL Server 和公开认证入口验收；只操作专用测试账号。 */
@EnabledIfEnvironmentVariable(named="VOION_ERP_INTEGRATION", matches="true")
class ErpMigrationIntegrationTest {
    private static final String NAME = "JIT_TEST_USER";
    private static final long ROW = 9_000_000_001L;
    private static final String PASSWORD = "SyntheticOld42!";
    private static final String NEXT = "SyntheticNew43!";
    private JdbcTemplate mysql;
    private JdbcTemplate erp;
    private ErpMigrationService migration;
    private ErpMigrationSettings settings;

    /** 用同一服务实现连接隔离库，配置接入点只提供密码策略。 */
    @BeforeEach
    void setUp() {
        DriverManagerDataSource primary = new DriverManagerDataSource(System.getenv("VOION_TEST_MYSQL_URL"), "root", "maxkey");
        DriverManagerDataSource source = new DriverManagerDataSource(
                System.getenv().getOrDefault("VOION_TEST_SQL_URL",
                        "jdbc:sqlserver://127.0.0.1:11433;databaseName=ERPDATANEW_LOCAL;encrypt=true;trustServerCertificate=true"),
                "sa", System.getenv("VOION_TEST_SQL_PASSWORD"));
        mysql = new JdbcTemplate(primary);
        erp = new JdbcTemplate(source);
        settings = new ErpMigrationSettings("local-erp-tests", "1", Set.of(NAME), "test-service-".repeat(4), "test-reset-".repeat(4));
        migration = new ErpMigrationService(primary, new SqlServerErpRepository(source), settings, new TestPolicy());
        clean();
        erp.update("INSERT INTO dbo.pass_hd(autokey,user_name,idno,name_desc,valid,delmark,custflag,companyid,pwd) "
                + "VALUES (?,?,'TEST_EMP','Synthetic User','Y','N','N','TEST',?)", ROW, NAME,
                new BCryptPasswordEncoder(4).encode(PASSWORD));
    }

    /** 只清理为本套测试分配的账号和状态，保留试点账号及原生用户。 */
    @AfterEach
    void clean() {
        if (erp == null) return;
        erp.execute("DROP TRIGGER IF EXISTS dbo.tr_voion_test_fail_marker");
        erp.update("DELETE FROM dbo.voion_maxkey_migration WHERE source_id='local-erp-tests'");
        erp.update("DELETE FROM dbo.sys_account_lockout WHERE user_name=?", NAME);
        erp.update("DELETE FROM dbo.pass_hd WHERE autokey BETWEEN ? AND ?", ROW, ROW+10);
        for (String id : mysql.queryForList("SELECT user_id FROM mxk_voion_migration WHERE source_id='local-erp-tests'", String.class)) {
            mysql.update("DELETE FROM mxk_voion_operation WHERE user_id=?", id);
            mysql.update("DELETE FROM mxk_voion_password_history WHERE user_id=?", id);
            mysql.update("DELETE FROM mxk_userinfo WHERE id=?", id);
        }
        mysql.update("DELETE FROM mxk_voion_migration WHERE source_id='local-erp-tests'");
        mysql.update("DELETE FROM mxk_userinfo WHERE username=?", NAME);
        mysql.update("DELETE FROM mxk_voion_attempt WHERE username=?", NAME);
    }

    /** 错误密码不得产生目标账号或 ERP 完成标记。 */
    @Test
    void wrongPasswordDoesNotProvisionAnything() {
        assertCode("INVALID_CREDENTIALS", () -> migration.authenticate(NAME, "incorrect"));
        assertEquals("NOT_MANAGED", migration.version(NAME).code());
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
    }

    /** 首次认证同时产生可登录的目标身份和明确的来源迁移标记。 */
    @Test
    void firstLoginMigratesWithoutGrantingAdministratorOrRecoverablePassword() {
        String id = migration.authenticate(NAME, PASSWORD).orElseThrow();
        assertEquals("SUCCESS", migration.verify(NAME, PASSWORD).code());
        assertEquals("COMPLETE", erp.queryForObject("SELECT migration_state FROM dbo.voion_maxkey_migration WHERE source_row_id=?", String.class, ROW));
        assertEquals("", mysql.queryForObject("SELECT decipherable FROM mxk_userinfo WHERE id=?", String.class, id));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_group_member WHERE memberid=?", Integer.class, id));
    }

    /** 同账号的并发首次登录必须收敛到同一永久身份。 */
    @Test
    void concurrentFirstLoginsHaveOneIdentity() throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0;i<4;i++) futures.add(executor.submit(() -> migration.authenticate(NAME, PASSWORD).orElseThrow()));
            Set<String> ids = new java.util.HashSet<>();
            for (var future : futures) ids.add(future.get(20, TimeUnit.SECONDS));
            assertEquals(1, ids.size());
        }
    }

    /** 来源回写故障留下不可登录的待完成用户，重试复用原操作。 */
    @Test
    void failedMarkerWriteRecoversWithoutDuplicateIdentity() {
        erp.execute("CREATE OR ALTER TRIGGER dbo.tr_voion_test_fail_marker ON dbo.voion_maxkey_migration "
                + "AFTER INSERT AS BEGIN IF EXISTS(SELECT 1 FROM inserted WHERE source_id='local-erp-tests') "
                + "THROW 51020,'Synthetic marker failure',1; END");
        assertCode("SERVICE_UNAVAILABLE", () -> migration.authenticate(NAME, PASSWORD));
        assertEquals("MIGRATION_PENDING", migration.version(NAME).code());
        String prepared = mysql.queryForObject("SELECT user_id FROM mxk_voion_migration WHERE username=?", String.class, NAME);
        assertEquals(0, mysql.queryForObject("SELECT status FROM mxk_userinfo WHERE id=?", Integer.class, prepared));
        assertEquals("FAILED", mysql.queryForObject("SELECT phase FROM mxk_voion_migration WHERE username=?", String.class, NAME));
        erp.execute("DROP TRIGGER dbo.tr_voion_test_fail_marker");
        erp.update("UPDATE dbo.pass_hd SET pwd=? WHERE autokey=?",new BCryptPasswordEncoder(4).encode(NEXT),ROW);
        assertCode("INVALID_CREDENTIALS", () -> migration.authenticate(NAME,PASSWORD));
        assertEquals(prepared, migration.authenticate(NAME, NEXT).orElseThrow());
        assertEquals("SUCCESS", migration.verify(NAME, NEXT).code());
    }

    /** 改密只作用于 MaxKey；旧 ERP 密码仍存在也绝不作为回退依据。 */
    @Test
    void changeIsIdempotentAndNeverFallsBackToErpPassword() {
        migration.authenticate(NAME, PASSWORD);
        String original = erp.queryForObject("SELECT pwd FROM dbo.pass_hd WHERE autokey=?", String.class, ROW);
        String operation = UUID.randomUUID().toString();
        assertEquals(2, migration.change(NAME,PASSWORD,NEXT,false,operation,1,true).credentialVersion());
        assertEquals(2, migration.change(NAME,PASSWORD,NEXT,false,operation,1,true).credentialVersion());
        assertCode("OPERATION_CONFLICT", () -> migration.change(NAME,PASSWORD,"ChangedPayload44!",false,operation,1,true));
        assertEquals("SUCCESS", migration.verify(NAME,NEXT).code());
        assertCode("INVALID_CREDENTIALS", () -> migration.verify(NAME,PASSWORD));
        assertEquals(original, erp.queryForObject("SELECT pwd FROM dbo.pass_hd WHERE autokey=?", String.class, ROW));
        assertCode("PASSWORD_HISTORY", () -> migration.change(NAME,NEXT,PASSWORD,false,UUID.randomUUID().toString(),2,true));
    }

    /** 直接调用改密入口也必须计数并执行同一锁定策略，不能绕过登录限制。 */
    @Test
    void wrongOldPasswordChangesShareAuthenticationLockout() {
        migration.authenticate(NAME,PASSWORD);
        for (int i=0;i<5;i++) {
            assertCode("INVALID_CREDENTIALS", () -> migration.change(NAME,"incorrect",NEXT,false,
                    UUID.randomUUID().toString(),1,true));
        }
        assertCode("ACCOUNT_LOCKED", () -> migration.verify(NAME,PASSWORD));
        assertCode("ACCOUNT_LOCKED", () -> migration.change(NAME,PASSWORD,NEXT,false,
                UUID.randomUUID().toString(),1,true));
    }

    /** MaxKey 的停用、锁定与必须改密标记同样约束托管接口。 */
    @Test
    void targetAccountRestrictionsAreEnforced() {
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        mysql.update("UPDATE mxk_userinfo SET status=0 WHERE id=?",id);
        assertCode("ACCOUNT_INACTIVE", () -> migration.verify(NAME,PASSWORD));
        assertCode("ACCOUNT_INACTIVE", () -> migration.change(NAME,PASSWORD,NEXT,false,
                UUID.randomUUID().toString(),1,true));
        mysql.update("UPDATE mxk_userinfo SET status=1,islocked=0 WHERE id=?",id);
        assertCode("ACCOUNT_LOCKED", () -> migration.verify(NAME,PASSWORD));
        mysql.update("UPDATE mxk_userinfo SET islocked=1,passwordsettype=1 WHERE id=?",id);
        assertCode("CHANGE_REQUIRED", () -> migration.verify(NAME,PASSWORD));
    }

    /** 停用和旧系统锁定即使已有目标身份仍然阻止新的认证。 */
    @Test
    void disabledAndLockedSourceAccountsCannotAuthenticate() {
        migration.authenticate(NAME,PASSWORD);
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> migration.verify(NAME,PASSWORD));
        erp.update("UPDATE dbo.pass_hd SET valid='Y' WHERE autokey=?", ROW);
        erp.update("INSERT INTO dbo.sys_account_lockout(user_name,is_locked) VALUES (?,1)", NAME);
        assertCode("ACCOUNT_LOCKED", () -> migration.verify(NAME,PASSWORD));
    }

    /** 工号歧义不猜测身份，且精确用户名仍然可以使用。 */
    @Test
    void ambiguousEmployeeNumberIsRejected() {
        erp.update("INSERT INTO dbo.pass_hd(autokey,user_name,idno,valid,delmark,companyid) "
                + "VALUES (?,'JIT_TEST_OTHER','TEST_EMP','Y','N','TEST')", ROW+1);
        assertCode("AMBIGUOUS_IDENTITY", () -> migration.authenticate("TEST_EMP",PASSWORD));
        assertTrue(migration.authenticate(NAME,PASSWORD).isPresent());
    }

    /** 企业认证首次只建立普通身份，不写 ERP 完成标记，也不提供本地密码。 */
    @Test
    void federatedLoginCreatesOnlyIdentityAndReusesIt() {
        var first = migration.authenticateFederated("1", NAME);
        assertEquals(first, migration.authenticateFederated("1", NAME));
        assertEquals("IDENTITY_ONLY", mysql.queryForObject("SELECT phase FROM mxk_voion_migration WHERE user_id=?",
                String.class, first.userId()));
        assertEquals("", mysql.queryForObject("SELECT password FROM mxk_userinfo WHERE id=?", String.class, first.userId()));
        assertEquals("NOT_MANAGED", migration.version(NAME).code());
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_group_member WHERE memberid=?", Integer.class, first.userId()));
        // 企业认证不应使旧 ERP 的密码修改触发器提前阻断。
        assertEquals(1, erp.update("UPDATE dbo.pass_hd SET pwd=? WHERE autokey=?", new BCryptPasswordEncoder(4).encode(NEXT), ROW));
    }

    /** 企业认证与首次密码认证并发时仍复用同一个用户，并且只在密码验证后写完成标记。 */
    @Test
    void federatedAndPasswordLoginsConvergeOnOneIdentity() throws Exception {
        String id = migration.authenticateFederated("1", NAME).userId();
        assertCode("INVALID_CREDENTIALS", () -> migration.authenticate(NAME, "incorrect"));
        try (var executor = Executors.newFixedThreadPool(4)) {
            var password = executor.submit(() -> migration.authenticate(NAME, PASSWORD).orElseThrow());
            var social = executor.submit(() -> migration.authenticateFederated("1", NAME).userId());
            assertEquals(id, password.get(30, TimeUnit.SECONDS));
            assertEquals(id, social.get(30, TimeUnit.SECONDS));
        }
        assertEquals("SUCCESS", migration.verify(NAME, PASSWORD).code());
        assertEquals(1, migration.version(NAME).credentialVersion());
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_userinfo WHERE username=?", Integer.class, NAME));
        assertEquals("COMPLETE", erp.queryForObject("SELECT migration_state FROM dbo.voion_maxkey_migration WHERE source_row_id=?", String.class, ROW));
    }

    /** 同一成员的并发首次企业认证只能创建一个目标身份。 */
    @Test
    void concurrentFederatedLoginsHaveOneIdentity() throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0;i<4;i++) futures.add(executor.submit(() -> migration.authenticateFederated("1", NAME).userId()));
            Set<String> ids = new java.util.HashSet<>();
            for (var future : futures) ids.add(future.get(30, TimeUnit.SECONDS));
            assertEquals(1, ids.size());
        }
    }

    /** 自动关联只查登录名，不使用看似唯一的工号回退，也不接受跨机构身份。 */
    @Test
    void federatedLoginRejectsEmployeeNumberFallbackAndOtherInstitutions() {
        assertCode("ACCOUNT_NOT_FOUND", () -> migration.authenticateFederated("1", "TEST_EMP"));
        assertCode("NOT_ALLOWED", () -> migration.authenticateFederated("other", NAME));
        assertEquals("NOT_MANAGED", migration.version(NAME).code());
    }

    /** 账号已有关联也必须再次执行来源停用、删除、锁定与内部用户检查。 */
    @Test
    void federatedLoginRechecksSourceRestrictions() {
        String id = migration.authenticateFederated("1", NAME).userId();
        // 正式库的绝大多数历史内部用户未填写 custflag，不能误判为外部账号。
        erp.update("UPDATE dbo.pass_hd SET custflag=NULL WHERE autokey=?", ROW);
        assertEquals(id, migration.authenticateFederated("1", NAME).userId());
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> migration.authenticateFederated("1", NAME));
        erp.update("UPDATE dbo.pass_hd SET valid='Y',delmark='Y' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> migration.authenticateFederated("1", NAME));
        erp.update("UPDATE dbo.pass_hd SET delmark='N',custflag='Y' WHERE autokey=?", ROW);
        assertCode("NOT_ALLOWED", () -> migration.authenticateFederated("1", NAME));
        erp.update("UPDATE dbo.pass_hd SET custflag='N' WHERE autokey=?", ROW);
        erp.update("INSERT INTO dbo.sys_account_lockout(user_name,is_locked) VALUES (?,1)", NAME);
        assertCode("ACCOUNT_LOCKED", () -> migration.authenticateFederated("1", NAME));
    }

    /** MaxKey 停用和锁定以及密码尝试锁定不能通过企业登录绕过。 */
    @Test
    void federatedLoginRechecksTargetRestrictions() {
        String id = migration.authenticateFederated("1", NAME).userId();
        mysql.update("UPDATE mxk_userinfo SET status=0 WHERE id=?", id);
        assertCode("ACCOUNT_INACTIVE", () -> migration.authenticateFederated("1", NAME));
        mysql.update("UPDATE mxk_userinfo SET status=1,islocked=0 WHERE id=?", id);
        assertCode("ACCOUNT_LOCKED", () -> migration.authenticateFederated("1", NAME));
        mysql.update("UPDATE mxk_userinfo SET islocked=1 WHERE id=?", id);
        for (int i=0;i<5;i++) assertCode("INVALID_CREDENTIALS", () -> migration.authenticate(NAME, "incorrect"));
        assertCode("ACCOUNT_LOCKED", () -> migration.authenticateFederated("1", NAME));
    }

    /** 同名原生账号即使属于管理员，也不能被企业认证自动接管。 */
    @Test
    void federatedLoginRejectsNativeAccountCollision() {
        mysql.update("INSERT INTO mxk_userinfo(id,username,password,decipherable,instid) VALUES (?,?,?,'','1')",
                UUID.randomUUID().toString(), NAME, "native-test-only");
        assertCode("IDENTITY_CONFLICT", () -> migration.authenticateFederated("1", NAME));
    }

    /** 同名重建的 ERP 行和被改名的目标用户均不得继承原有关联。 */
    @Test
    void federatedLoginRejectsRecreatedSourceAndRenamedTarget() {
        String id = migration.authenticateFederated("1", NAME).userId();
        mysql.update("UPDATE mxk_userinfo SET username=? WHERE id=?", NAME + "_renamed", id);
        assertCode("IDENTITY_CONFLICT", () -> migration.authenticateFederated("1", NAME));
        mysql.update("UPDATE mxk_userinfo SET username=? WHERE id=?", NAME, id);
        erp.update("UPDATE dbo.pass_hd SET user_name='JIT_TEST_OLD' WHERE autokey=?", ROW);
        erp.update("INSERT INTO dbo.pass_hd(autokey,user_name,valid,delmark,custflag,companyid) VALUES (?,?,'Y','N','N','TEST')",
                ROW+1, NAME);
        assertCode("IDENTITY_CONFLICT", () -> migration.authenticateFederated("1", NAME));
    }

    /** 企业身份的密码迁移失败时保持失败关闭，恢复时仍复用原用户 ID。 */
    @Test
    void federatedIdentitySurvivesPasswordMigrationRetryWithoutDuplicate() {
        String id = migration.authenticateFederated("1", NAME).userId();
        erp.execute("CREATE OR ALTER TRIGGER dbo.tr_voion_test_fail_marker ON dbo.voion_maxkey_migration "
                + "AFTER INSERT AS BEGIN IF EXISTS(SELECT 1 FROM inserted WHERE source_id='local-erp-tests') "
                + "THROW 51020,'Synthetic marker failure',1; END");
        assertCode("SERVICE_UNAVAILABLE", () -> migration.authenticate(NAME, PASSWORD));
        assertCode("MIGRATION_PENDING", () -> migration.authenticateFederated("1", NAME));
        erp.execute("DROP TRIGGER dbo.tr_voion_test_fail_marker");
        assertEquals(id, migration.authenticate(NAME, PASSWORD).orElseThrow());
        assertEquals(id, migration.authenticateFederated("1", NAME).userId());
    }

    /** 同名原生用户交回原认证流程，不能被 ERP 密码接管。 */
    @Test
    void nativeNameCollisionDoesNotTakeOverAccount() {
        mysql.update("INSERT INTO mxk_userinfo(id,username,password,decipherable,instid) VALUES (?,?,?,'','1')",
                UUID.randomUUID().toString(), NAME, "{bcrypt}"+new BCryptPasswordEncoder(4).encode("NativeOnly42!"));
        assertTrue(migration.authenticate(NAME,PASSWORD).isEmpty());
        assertEquals("NOT_MANAGED",migration.version(NAME).code());
    }

    /** 数据库保护阻止迁移后的旧程序覆盖密码。 */
    @Test
    void legacyDatabasePasswordWriteIsRejected() {
        migration.authenticate(NAME,PASSWORD);
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> erp.update("UPDATE dbo.pass_hd SET pwd='synthetic-overwrite' WHERE autokey=?", ROW));
        assertEquals("SUCCESS",migration.verify(NAME,PASSWORD).code());
    }

    /** 内部接口在多实例共享数据库下拒绝未签名、篡改和重放请求。 */
    @Test
    void serviceAuthenticationRejectsUnsignedTamperedAndReplayedRequests() {
        ErpBridgeController controller = new ErpBridgeController(migration, settings, mysql, true);
        String body = "{\"action\":\"VERSION\",\"username\":\""+NAME+"\"}";
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertEquals(401,controller.credentials(body,request).getStatusCode().value());
        String time=Long.toString(java.time.Instant.now().getEpochSecond());
        String nonce=UUID.randomUUID().toString();
        request.addHeader("X-Voion-Time",time);
        request.addHeader("X-Voion-Nonce",nonce);
        request.addHeader("X-Voion-Signature",ErpServiceSignature.sign(settings.bridgeSecret(),time+"\n"+nonce+"\n"+body));
        assertEquals(401,controller.credentials(body+" ",request).getStatusCode().value());
        assertEquals(200,controller.credentials(body,request).getStatusCode().value());
        assertEquals(401,controller.credentials(body,request).getStatusCode().value());
    }

    /** 断言结构化结果，避免异常消息变更导致脆弱测试。 */
    private static void assertCode(String expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected,assertThrows(ErpAuthenticationException.class,action).getCode());
    }

    /** 可替换的策略配置边界，数据库、迁移及编码器均使用真实实现。 */
    private static final class TestPolicy implements PasswordPolicyValidatorService {
        /** 返回测试环境锁定策略。 */
        @Override public CnfPasswordPolicy getPasswordPolicy() {
            CnfPasswordPolicy result=new CnfPasswordPolicy();
            result.setAttempts(5);
            result.setDuration(30);
            return result;
        }
        /** 提供确定性的外部策略配置，不替代密码历史验证。 */
        @Override public boolean validator(ChangePassword change) { return change.getPassword().length()>=8; }
        /** 本测试不使用随机密码生成功能。 */
        @Override public String generateRandomPassword() { throw new UnsupportedOperationException(); }
    }
}
