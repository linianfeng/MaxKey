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
    private static final long ROW = 900_000_001L;
    private static final String PASSWORD = "SyntheticOld42!";
    private static final String NEXT = "SyntheticNew43!";
    private JdbcTemplate mysql;
    private JdbcTemplate erp;
    private ErpMigrationService migration;
    private ErpMigrationSettings settings;

    /** 用同一服务实现连接隔离库，配置接入点只提供密码策略。 */
    @BeforeEach
    void setUp() {
        DisposableErpFixtureGuard.requireEnvironment();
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
        mysql.update("DELETE FROM mxk_voion_password_event WHERE source_id='local-erp-tests'");
        mysql.update("DELETE FROM mxk_voion_password_baseline WHERE source_id='local-erp-tests'");
        erp.update("DELETE FROM dbo.voion_maxkey_source WHERE source_id='local-erp-tests'");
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
        erp.update("UPDATE dbo.pass_hd SET user_group='ERP_DEPT' WHERE autokey=?", ROW);
        String id = migration.authenticate(NAME, PASSWORD).orElseThrow();
        assertEquals("SUCCESS", migration.verify(NAME, PASSWORD).code());
        assertEquals("COMPLETE", erp.queryForObject("SELECT migration_state FROM dbo.voion_maxkey_migration WHERE source_row_id=?", String.class, ROW));
        assertEquals("", mysql.queryForObject("SELECT decipherable FROM mxk_userinfo WHERE id=?", String.class, id));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_group_member WHERE memberid=?", Integer.class, id));
        assertDepartment(id, null, null);
    }

    /** ERP 内部动作首次验证即完成迁移，重复使用操作号不会生成第二个身份。 */
    @Test
    void authenticateOrMigrateIsIdempotentAcrossFirstLoginRetry() {
        String operation = UUID.randomUUID().toString();
        var first = migration.authenticateOrMigrate(NAME, PASSWORD, operation);
        var retry = migration.authenticateOrMigrate(NAME, PASSWORD, operation);
        assertEquals("SUCCESS", first.code());
        assertEquals(NAME, first.username());
        assertEquals(first.userId(), retry.userId());
        assertEquals(1, mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_migration WHERE source_id=? AND source_row_id=?",
                Integer.class, settings.sourceId(), ROW));
        assertEquals(1, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_id=? AND source_row_id=?",
                Integer.class, settings.sourceId(), ROW));
    }

    /** 未知 ERP 账号和错误密码都明确拒绝，调用方不得回退旧认证域。 */
    @Test
    void authenticateOrMigrateSeparatesUnmanagedFromAuthenticationFailure() {
        assertCode("ACCOUNT_NOT_FOUND", () -> migration.authenticateOrMigrate("UNKNOWN_USER", PASSWORD,
                UUID.randomUUID().toString()));
        assertCode("INVALID_CREDENTIALS", () -> migration.authenticateOrMigrate(NAME, "incorrect",
                UUID.randomUUID().toString()));
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?",
                Integer.class, ROW));
    }

    /** 任一稳定映射字段被替换时，密码验证与 OIDC 状态核对都必须失败。 */
    @Test
    void changedSourceRegistryCannotInheritIdentity() {
        var identity = migration.authenticateOrMigrate(NAME, PASSWORD, UUID.randomUUID().toString());
        erp.update("UPDATE dbo.voion_maxkey_migration SET account_id=NEWID() WHERE source_row_id=?", ROW);
        assertCode("IDENTITY_CONFLICT", () -> migration.verify(NAME, PASSWORD));
        assertCode("IDENTITY_CONFLICT", () -> migration.checkIdentity(identity.userId()));
    }

    /** 解锁动作具有独立授权语义，重复操作不能再次清除后续新产生的锁。 */
    @Test
    void unlockIsIdempotentAndDoesNotOverrideSourceDisablement() {
        var identity = migration.authenticateOrMigrate(NAME, PASSWORD, UUID.randomUUID().toString());
        mysql.update("UPDATE mxk_userinfo SET islocked=2 WHERE id=?", identity.userId());
        assertCode("ACCOUNT_LOCKED", () -> migration.verify(NAME, PASSWORD));
        String operation = UUID.randomUUID().toString();
        assertEquals("SUCCESS", migration.unlock(NAME, operation).code());
        assertEquals("SUCCESS", migration.verify(NAME, PASSWORD).code());
        mysql.update("UPDATE mxk_userinfo SET islocked=2 WHERE id=?", identity.userId());
        assertEquals("SUCCESS", migration.unlock(NAME, operation).code());
        assertCode("ACCOUNT_LOCKED", () -> migration.verify(NAME, PASSWORD));
        migration.unlock(NAME, UUID.randomUUID().toString());
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> migration.checkIdentity(identity.userId()));
    }

    /** 使用实际 .NET Framework 客户端发 HTTP 请求，验证 JSON、HMAC 和数据库迁移契约。 */
    @Test
    @EnabledIfEnvironmentVariable(named="VOION_DOTNET_TEST_EXE", matches=".+")
    void dotNetClientUsesRealSignedBridge() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var controller = new ErpBridgeController(migration, settings, mysql, true);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        server.createContext("/sign/internal/voion/credentials", exchange -> {
            try (exchange) {
                var request = new MockHttpServletRequest();
                exchange.getRequestHeaders().forEach((key, values) -> request.addHeader(key, values.getFirst()));
                String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                var response = controller.credentials(body, request);
                byte[] bytes = json.writeValueAsBytes(response.getBody());
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.getStatusCode().value(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        Process process = null;
        try {
            var builder = new ProcessBuilder(System.getenv("VOION_DOTNET_TEST_EXE"), "--bridge").redirectErrorStream(true);
            builder.environment().put("VOION_TEST_BRIDGE_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/sign/internal/voion/credentials");
            builder.environment().put("VOION_TEST_BRIDGE_SECRET", settings.bridgeSecret());
            builder.environment().put("VOION_TEST_RESET_SECRET", settings.resetSecret());
            process = builder.start();
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "Cross-language client timeout");
            String report = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), report);
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            server.stop(0);
        }
    }

    /** VERIFY 对仅建立身份的账号不得隐式开户或迁移密码。 */
    @Test
    void verifyNeverCompletesPendingMigration() {
        migration.authenticateFederated("1", NAME);
        assertCode("MIGRATION_PENDING", () -> migration.verify(NAME, PASSWORD));
        assertEquals("NOT_MANAGED", migration.version(NAME).code());
        assertEquals("SUCCESS", migration.authenticateOrMigrate(NAME, PASSWORD, UUID.randomUUID().toString()).code());
    }

    /** 旧认证成功操作在改密后不能作为新的登录证明。 */
    @Test
    void retryOfOldLoginRechecksCurrentPasswordAndSourceStatus() {
        String operation = UUID.randomUUID().toString();
        var first = migration.authenticateOrMigrate("TEST_EMP", PASSWORD, operation);
        assertEquals(NAME, first.username());
        migration.change(NAME, PASSWORD, NEXT, false, UUID.randomUUID().toString(), 1, true);
        assertCode("INVALID_CREDENTIALS", () -> migration.authenticateOrMigrate(NAME, PASSWORD, operation));
        assertEquals("SUCCESS", migration.authenticateOrMigrate(NAME, NEXT, UUID.randomUUID().toString()).code());
        erp.update("UPDATE dbo.pass_hd SET valid='N' WHERE autokey=?", ROW);
        assertCode("ACCOUNT_INACTIVE", () -> migration.authenticateOrMigrate(NAME, NEXT, UUID.randomUUID().toString()));
    }

    /** 使用内部动作并发迁移时，操作记录和两库身份收敛。 */
    @Test
    void concurrentBridgeLoginsHaveOneIdentity() throws Exception {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0;i<4;i++) futures.add(executor.submit(() ->
                    migration.authenticateOrMigrate(NAME, PASSWORD, UUID.randomUUID().toString()).userId()));
            Set<String> ids = new java.util.HashSet<>();
            for (var future : futures) ids.add(future.get(30, TimeUnit.SECONDS));
            assertEquals(1, ids.size());
        }
    }

    /** 经过签名的桥接动作仍要求正确来源、操作号和白名单。 */
    @Test
    void bridgeMigrationChecksSourceAndRejectsReplay() {
        ErpBridgeController controller = new ErpBridgeController(migration, settings, mysql, true);
        String body = "{\"action\":\"AUTHENTICATE_OR_MIGRATE\",\"sourceId\":\"" + settings.sourceId()
                + "\",\"username\":\"" + NAME + "\",\"password\":\"" + PASSWORD
                + "\",\"operationId\":\"" + UUID.randomUUID() + "\"}";
        var request = signedRequest(body);
        assertEquals("SUCCESS", controller.credentials(body, request).getBody().code());
        assertEquals(401, controller.credentials(body, request).getStatusCode().value());
        String wrongSource = body.replace(settings.sourceId(), "another-source");
        assertEquals("INVALID_REQUEST", controller.credentials(wrongSource, signedRequest(wrongSource)).getBody().code());
    }

    /** 从固定合成内容生成内部服务请求；每次请求使用新的 nonce。 */
    private MockHttpServletRequest signedRequest(String body) {
        var request = new MockHttpServletRequest();
        String time = Long.toString(java.time.Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        request.addHeader("X-Voion-Time", time);
        request.addHeader("X-Voion-Nonce", nonce);
        request.addHeader("X-Voion-Signature", ErpServiceSignature.sign(settings.bridgeSecret(), time + "\n" + nonce + "\n" + body));
        return request;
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
        erp.update("UPDATE dbo.pass_hd SET user_group='ERP_DEPT' WHERE autokey=?", ROW);
        var first = migration.authenticateFederated("1", NAME);
        assertEquals(first, migration.authenticateFederated("1", NAME));
        assertEquals("IDENTITY_ONLY", mysql.queryForObject("SELECT phase FROM mxk_voion_migration WHERE user_id=?",
                String.class, first.userId()));
        assertEquals("", mysql.queryForObject("SELECT password FROM mxk_userinfo WHERE id=?", String.class, first.userId()));
        assertEquals("NOT_MANAGED", migration.version(NAME).code());
        assertEquals(0, erp.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration WHERE source_row_id=?", Integer.class, ROW));
        assertEquals(0, mysql.queryForObject("SELECT COUNT(*) FROM mxk_group_member WHERE memberid=?", Integer.class, first.userId()));
        assertDepartment(first.userId(), null, null);
        // 企业认证不应使旧 ERP 的密码修改触发器提前阻断。
        assertEquals(1, erp.update("UPDATE dbo.pass_hd SET pwd=? WHERE autokey=?", new BCryptPasswordEncoder(4).encode(NEXT), ROW));
    }

    /** 企微以完整组织映射更新部门；ERP 首次迁移及后续登录保留已同步部门。 */
    @Test
    void directoryOwnsDepartmentAcrossErpLoginAndBinding() {
        erp.update("UPDATE dbo.pass_hd SET user_group='ERP_DEPT' WHERE autokey=?", ROW);
        var profile = new ErpMigrationService.DirectoryProfile(null, null, "local-org-a", "Directory A", null);
        String id = migration.synchronizeDirectoryMember("1", NAME, profile).userId();
        assertDepartment(id, "local-org-a", "Directory A");
        migration.synchronizeDirectoryMember("1", NAME,
                new ErpMigrationService.DirectoryProfile(null, null, "partial-org", " ", id));
        migration.synchronizeDirectoryMember("1", NAME,
                new ErpMigrationService.DirectoryProfile(null, null, null, "Partial Name", id));
        assertDepartment(id, "local-org-a", "Directory A");

        assertEquals(id, migration.authenticateFederated("1", NAME).userId());
        assertEquals(id, migration.authenticate(NAME, PASSWORD).orElseThrow());
        assertEquals(id, migration.authenticate(NAME, PASSWORD).orElseThrow());
        assertDepartment(id, "local-org-a", "Directory A");
        migration.synchronizeDirectoryMember("1", NAME,
                new ErpMigrationService.DirectoryProfile(null, null, "local-org-b", "Directory B", id));
        assertEquals(id, migration.authenticateFederated("1", NAME).userId());
        assertDepartment(id, "local-org-b", "Directory B");
    }

    /** 核对同一个用户上的部门 ID 与部门名称。 */
    private void assertDepartment(String userId, String id, String name) {
        var row = mysql.queryForMap("SELECT departmentid,department FROM mxk_userinfo WHERE id=?", userId);
        assertEquals(id, row.get("departmentid"));
        assertEquals(name, row.get("department"));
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

    /** V2 未知年龄必须改密，真正改密一次后普通验密和重试都不增加历史。 */
    @Test void v2PasswordChangeIsAtomicAndIdempotent() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        assertEquals("CHANGE_REQUIRED",migration.verifyWorkflow(NAME,PASSWORD).code());
        assertNull(migration.workflowState(NAME).passwordState().passwordChangedAtUtc());
        String op=UUID.randomUUID().toString();
        var first=migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1);
        assertEquals("SUCCESS",first.code());assertEquals(2,first.credentialVersion());
        var json=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().valueToTree(first);
        assertTrue(json.path("passwordState").path("passwordChangedAtUtc").isTextual(),"跨语言协议强制使用 ISO UTC 字符串");
        var retry=migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1);
        assertEquals(2,retry.credentialVersion());
        assertEquals(1,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_event WHERE operation_id=?",Integer.class,op));
        assertEquals(1,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_history WHERE user_id=?",Integer.class,id));
        var verified=migration.verifyWorkflow(NAME,NEXT);
        assertEquals("SUCCESS",verified.code());
        assertEquals(first.passwordState().passwordChangedAtUtc(),verified.passwordState().passwordChangedAtUtc());
        assertCode("INVALID_CREDENTIALS",()->migration.verifyWorkflow(NAME,PASSWORD));
        assertCode("OPERATION_CONFLICT",()->migration.changeWorkflow(NAME,PASSWORD,"DifferentNew44!","CHANGE",op,1));
        assertEquals(2,migration.version(NAME).credentialVersion());
        mysql.update("UPDATE mxk_voion_migration SET password_changed_at=DATE_SUB(UTC_TIMESTAMP(),INTERVAL 91 DAY) WHERE user_id=?",id);
        assertEquals("CHANGE_REQUIRED",migration.verifyWorkflow(NAME,NEXT).code());
    }

    /** V2 来源要求完整实例和账号匹配，签名正确也不能串库或绕回 V1。 */
    @Test void v2RejectsWrongSourceAndLegacyProtocol() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        var identity=migration.workflowState(NAME);
        assertCode("IDENTITY_CONFLICT",()->migration.requireWorkflowIdentity(settings.sourceId(),UUID.randomUUID().toString(),ROW,identity.accountId(),id,NAME,true));
        assertCode("IDENTITY_CONFLICT",()->migration.requireWorkflowIdentity(settings.sourceId(),identity.sourceInstanceId(),ROW+1,identity.accountId(),id,NAME,true));
        migration.requireWorkflowIdentity(settings.sourceId(),identity.sourceInstanceId(),ROW,identity.accountId(),id,NAME,true);
        var controller=new ErpBridgeController(migration,settings,mysql,true);
        String body="{\"action\":\"VERIFY\",\"username\":\""+NAME+"\",\"password\":\""+PASSWORD+"\"}";
        assertEquals("UPGRADE_REQUIRED",controller.credentials(body,signedRequest(body)).getBody().code());
        var wrongSettings=new ErpMigrationSettings("wrong-source","1",java.util.Set.of(NAME),settings.bridgeSecret(),settings.resetSecret());
        var wrong=new ErpMigrationService(mysql.getDataSource(),new SqlServerErpRepository(erp.getDataSource()),wrongSettings,new TestPolicy());
        assertCode("IDENTITY_CONFLICT",()->wrong.workflowEnrolled());
    }

    /** 数据库拒绝事件插入时，密码、时间、历史、版本与操作一起回滚。 */
    @Test void v2RollsBackPasswordWhenOutboxCannotCommit() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        String op=UUID.randomUUID().toString();
        mysql.execute("CREATE TRIGGER fixture_event_failure BEFORE INSERT ON mxk_voion_password_event FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='SYNTHETIC_FAILURE'");
        try {
            assertCode("SERVICE_UNAVAILABLE",()->migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1));
            assertEquals(1,migration.workflowVersion(NAME).credentialVersion());
            assertNull(migration.workflowState(NAME).passwordState().passwordChangedAtUtc());
            assertEquals(0,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_history WHERE user_id=?",Integer.class,id));
            assertEquals("OPERATION_NOT_FOUND",migration.workflowOperation(NAME,op).code());
            assertEquals("CHANGE_REQUIRED",migration.verifyWorkflow(NAME,PASSWORD).code());
        } finally {mysql.execute("DROP TRIGGER fixture_event_failure");}
        assertEquals(2,migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1).credentialVersion());
    }

    /** 同号并发只改变一次；不同请求不能共享同一幂等号。 */
    @Test void v2ConcurrentMutationAndUtcReceipt() throws Exception {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        migration.authenticate(NAME,PASSWORD);
        String op=UUID.randomUUID().toString();
        var start=java.time.Instant.now();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1));
            var second=pool.submit(()->migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",op,1));
            assertEquals(2,first.get().credentialVersion());assertEquals(2,second.get().credentialVersion());
        }
        var at=migration.workflowOperation(NAME,op).passwordState().passwordChangedAtUtc();
        assertTrue(!at.isBefore(start.minusSeconds(1)) && !at.isAfter(java.time.Instant.now().plusSeconds(1)),"密码时间必须是 UTC 当前时刻");
        assertEquals(1,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_event WHERE operation_id=?",Integer.class,op));
        assertEquals(1,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_operation WHERE operation_id=?",Integer.class,op));
    }

    /** 历史密码按来源行幂等导入，不用人员更新时间伪造密码年龄。 */
    @Test void v2ImportsErpHistoryBaseline() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        erp.execute("CREATE TABLE dbo.sys_password_history(id int PRIMARY KEY,user_name varchar(100),password_hash varchar(100),created_date datetime2)");
        try {
            erp.update("INSERT dbo.sys_password_history VALUES(77,?,?,GETDATE())",NAME,org.apache.commons.codec.digest.DigestUtils.md5Hex("SyntheticHistoric99!"));
            String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
            assertEquals(1,mysql.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_baseline WHERE user_id=?",Integer.class,id));
            assertCode("PASSWORD_HISTORY",()->migration.changeWorkflow(NAME,PASSWORD,"SyntheticHistoric99!","CHANGE",UUID.randomUUID().toString(),1));
            assertNull(migration.workflowState(NAME).passwordState().passwordChangedAtUtc());
        } finally {erp.execute("DROP TABLE dbo.sys_password_history");}
    }

    /** 未知历史格式必须明确阻止迁移，不能悄悄丢掉密码复用限制。 */
    @Test void v2RejectsUnsupportedHistoryBaseline() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        erp.execute("CREATE TABLE dbo.sys_password_history(id int PRIMARY KEY,user_name varchar(100),password_hash varchar(100),created_date datetime2)");
        try {
            erp.update("INSERT dbo.sys_password_history VALUES(78,?,'UNSUPPORTED_FIXTURE_FORMAT',GETDATE())",NAME);
            assertCode("PASSWORD_HISTORY_UNSUPPORTED",()->migration.authenticate(NAME,PASSWORD));
            assertEquals("NOT_MANAGED",migration.version(NAME).code());
        }finally{erp.execute("DROP TABLE dbo.sys_password_history");}
    }

    /** 密码证明不能代替已开启的第二因素；浏览器的策略读取仍保留。 */
    @Test void v2RefusesUnsupportedSecondFactorBeforePasswordMutation() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        mysql.update("UPDATE mxk_userinfo SET authntype=2 WHERE id=?",id);
        assertCode("MFA_UNSUPPORTED",()->migration.verifyWorkflow(NAME,PASSWORD));
        assertCode("MFA_UNSUPPORTED",()->migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",UUID.randomUUID().toString(),1));
        assertNotNull(migration.passwordState(id));
        assertEquals(1,migration.workflowVersion(NAME).credentialVersion());
        // 已完成 MFA 的浏览器仍可调用原生改密；禁止的只是密码一个因素的桥接入口。
        var change=new org.dromara.maxkey.entity.ChangePassword();change.setUserId(id);change.setUsername(NAME);change.setOldPassword(PASSWORD);change.setPassword(NEXT);change.setConfirmPassword(NEXT);
        assertTrue(migration.changePassword(change,true,true));
        assertEquals("SUCCESS",migration.workflowState(NAME).code());
        assertCode("MFA_UNSUPPORTED",()->migration.verifyWorkflow(NAME,NEXT));
    }

    /** 精确在首次证明和状态快照之间插入真实并发改密，旧密码不能取得新版本会话证明。 */
    @Test void v2MigrationCannotAttachNewVersionToOldPasswordProof() throws Exception {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        var scheduledSource=new AfterAdvisoryUnlockDataSource(mysql.getDataSource(),()->migration.changeWorkflow(NAME,PASSWORD,NEXT,"CHANGE",UUID.randomUUID().toString(),1));
        var scheduled=new ErpMigrationService(scheduledSource,new SqlServerErpRepository(erp.getDataSource()),settings,new TestPolicy());
        var sourceId=new SqlServerErpRepository(erp.getDataSource()).sourceIdentity()[1];
        String body=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(new ErpBridgeController.BridgeRequest("AUTHENTICATE_OR_MIGRATE",settings.sourceId(),null,NAME,PASSWORD,null,UUID.randomUUID().toString(),0,2,sourceId,ROW,null,null));
        var controller=new ErpBridgeController(scheduled,settings,mysql,true);
        assertEquals("INVALID_CREDENTIALS",controller.credentials(body,signedRequest(body)).getBody().code());
    }

    /** 目标库准备事务失败时，来源保留托管意图；重新登录恢复同一永久身份。 */
    @Test void v2PendingSourceSurvivesTargetFailure() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        mysql.execute("CREATE TRIGGER fixture_prepare_failure BEFORE INSERT ON mxk_voion_migration FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='SYNTHETIC_PREPARE_FAILURE'");
        try {
            assertCode("SERVICE_UNAVAILABLE",()->migration.authenticateOrMigrate(NAME,PASSWORD,UUID.randomUUID().toString()));
            assertEquals("PENDING",erp.queryForObject("SELECT migration_state FROM dbo.voion_maxkey_migration WHERE user_name=?",String.class,NAME));
            assertThrows(org.springframework.dao.DataAccessException.class,()->erp.update("UPDATE dbo.pass_hd SET pwd='SYNTHETIC_LOCAL_OVERWRITE' WHERE user_name=?",NAME));
        } finally {mysql.execute("DROP TRIGGER fixture_prepare_failure");}
        String account=erp.queryForObject("SELECT CONVERT(varchar(36),account_id) FROM dbo.voion_maxkey_migration WHERE user_name=?",String.class,NAME);
        assertEquals("SUCCESS",migration.authenticateOrMigrate(NAME,PASSWORD,UUID.randomUUID().toString()).code());
        assertEquals(account.toLowerCase(),migration.workflowState(NAME).accountId().toLowerCase());
    }

    /** 所有原生写入口共享事件；重置保留强制修改原因，禁止仅凭旧回执登录。 */
    @Test void v2NativeChangeResetAndForeignAck() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        String id=migration.authenticate(NAME,PASSWORD).orElseThrow();
        var change=new org.dromara.maxkey.entity.ChangePassword();change.setUserId(id);change.setUsername(NAME);change.setOldPassword(PASSWORD);change.setPassword(NEXT);change.setConfirmPassword(NEXT);
        assertTrue(migration.changePassword(change,true,true));
        assertEquals("SUCCESS",migration.verifyWorkflow(NAME,NEXT).code());
        change.setPassword("SyntheticAdmin44!");assertTrue(migration.changePassword(change,false,true));
        assertEquals("RESET_CHANGE_REQUIRED",migration.verifyWorkflow(NAME,"SyntheticAdmin44!").passwordState().state());
        assertEquals(2,migration.passwordEvents().events().size());
        assertCode("IDENTITY_CONFLICT",()->migration.acknowledgeEvents(java.util.List.of(UUID.randomUUID().toString())));
    }

    /** 请求字段含换行也不能使两个不同改密请求产生同一指纹。 */
    @Test void v2PasswordFieldBoundariesCannotCollide() {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        erp.update("UPDATE dbo.pass_hd SET pwd=? WHERE user_name=?",new BCryptPasswordEncoder(4).encode("abc\nx"),NAME);
        migration.authenticate(NAME,"abc\nx");String op=UUID.randomUUID().toString();
        assertEquals("SUCCESS",migration.changeWorkflow(NAME,"abc\nx","SyntheticNext44!","CHANGE",op,1).code());
        assertCode("OPERATION_CONFLICT",()->migration.changeWorkflow(NAME,"abc","x\nSyntheticNext44!","CHANGE",op,1));
        assertCode("OPERATION_CONFLICT",()->migration.changeWorkflow(NAME,"abc\nx","SyntheticNext44!","RESET",op,1));
    }

    /** 独立 SQL 库不含任何迁移表，默认关闭不能破坏原账号认证路由。 */
    @Test @EnabledIfEnvironmentVariable(named="VOION_DOTNET_TEST_EXE",matches=".+")
    void dotNetUninstalledRegistryRemainsLegacy() throws Exception {
        var builder=new ProcessBuilder(System.getenv("VOION_DOTNET_TEST_EXE"),"--legacy-registry").redirectErrorStream(true);
        builder.environment().put("VOION_DISPOSABLE_SQL_CONNECTION",System.getenv("VOION_LEGACY_SQL_CONNECTION"));
        var process=builder.start();assertTrue(process.waitFor(30,TimeUnit.SECONDS));
        String report=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),report);
    }

    /** 真实 .NET/WCF 编排调用签名 Java 桥并提交 SQL 业务会话。 */
    @Test
    @EnabledIfEnvironmentVariable(named="VOION_DOTNET_TEST_EXE", matches=".+")
    void dotNetNativePasswordWorkflow() throws Exception {
        erp.execute("EXEC dbo.voion_maxkey_enroll_source N'local-erp-tests'");
        migration.authenticate(NAME,PASSWORD);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var controller=new ErpBridgeController(migration,settings,mysql,true);
        var json=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var dropChange=new java.util.concurrent.atomic.AtomicBoolean(true);
        var dropAck=new java.util.concurrent.atomic.AtomicInteger(2);
        var versionFourReads=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/sign/internal/voion/credentials",exchange->{
            try(exchange) {
                var request=new MockHttpServletRequest();exchange.getRequestHeaders().forEach((k,v)->request.addHeader(k,v.getFirst()));
                String body=new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                String action=json.readTree(body).path("action").asText();
                if("ACK_PASSWORD_EVENTS".equals(action) && dropAck.getAndDecrement()>0)return; // 本地已提交，远程尚未 ACK。
                if ("PASSWORD_EVENTS".equals(action)
                        && mysql.queryForObject("SELECT MAX(credential_version) FROM mxk_voion_password_event",Long.class)==4
                        && versionFourReads.incrementAndGet()==2) {
                    // 真实 outbox 中放入超过一批的坏身份事件，验证不会阻塞后续正常撤销。
                    for(int i=0;i<101;i++)mysql.update("INSERT mxk_voion_password_event(event_id,operation_id,source_id,source_instance_id,source_row_id,account_id,user_id,username,credential_version,password_changed_at,password_time_origin,action_type,created_at) SELECT ?,?,source_id,source_instance_id,-1,account_id,user_id,username,credential_version,password_changed_at,password_time_origin,action_type,'2000-01-01' FROM mxk_voion_password_event WHERE credential_version=4 LIMIT 1",UUID.randomUUID().toString(),UUID.randomUUID().toString());
                }
                var result=controller.credentials(body,request);
                if("CHANGE".equals(action) && result.getBody()!=null && "SUCCESS".equals(result.getBody().code()) && dropChange.compareAndSet(true,false))return; // 已改密后丢失响应。
                byte[] content=json.writeValueAsBytes(result.getBody());
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(result.getStatusCode().value(),content.length);exchange.getResponseBody().write(content);
            }
        });
        server.start();Process process=null;
        try {
            var builder=new ProcessBuilder(System.getenv("VOION_DOTNET_TEST_EXE"),"--workflow").redirectErrorStream(true);
            builder.environment().put("VOION_TEST_BRIDGE_ENDPOINT","http://127.0.0.1:"+server.getAddress().getPort()+"/sign/internal/voion/credentials");
            builder.environment().put("VOION_TEST_BRIDGE_SECRET",settings.bridgeSecret());builder.environment().put("VOION_TEST_RESET_SECRET",settings.resetSecret());
            process=builder.start();
            final Process child=process;
            var reportFuture=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}});
            assertTrue(process.waitFor(180,TimeUnit.SECONDS),"WCF workflow timeout");
            String report=reportFuture.get(10,TimeUnit.SECONDS);
            assertEquals(0,process.exitValue(),report);
        } finally {if(process!=null && process.isAlive())process.destroyForcibly();server.stop(0);}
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
            result.setExpiration(90);
            result.setHistory(5);
            return result;
        }
        /** 提供确定性的外部策略配置，不替代密码历史验证。 */
        @Override public boolean validator(ChangePassword change) { return change.getPassword().length()>=8; }
        /** 本测试不使用随机密码生成功能。 */
        @Override public String generateRandomPassword() { throw new UnsupportedOperationException(); }
    }
}
