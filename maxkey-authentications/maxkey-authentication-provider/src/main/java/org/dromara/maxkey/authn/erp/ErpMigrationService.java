package org.dromara.maxkey.authn.erp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.dromara.maxkey.entity.ChangePassword;
import org.dromara.maxkey.persistence.service.ManagedCredentialService;
import org.dromara.maxkey.persistence.service.PasswordPolicyValidatorService;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 负责 ERP 身份建立、首次密码认证、两库迁移补偿及迁移后的唯一凭据写入。
 * 企业认证只建立身份；密码迁移必须单独验证 ERP 凭据并完成来源登记。
 */
public final class ErpMigrationService implements ManagedCredentialService {
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final SqlServerErpRepository source;
    private final ErpMigrationSettings settings;
    private final PasswordPolicyValidatorService policy;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(11);

    /**
     * 创建可从普通登录和内部 ERP 接口复用的迁移能力。
     * @param dataSource MaxKey 主数据源。
     * @param source 本地 ERP 数据库访问。
     * @param settings 试点配置。
     * @param policy MaxKey 现有密码策略。
     */
    public ErpMigrationService(DataSource dataSource, SqlServerErpRepository source,
            ErpMigrationSettings settings, PasswordPolicyValidatorService policy) {
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
        this.jdbc.setQueryTimeout(5);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.source = source;
        this.settings = settings;
        this.policy = policy;
    }

    /**
     * 验证或首次迁移账号。空结果表示原生 MaxKey 账号，应交回原认证流程。
     * @param name 用户名或唯一工号。
     * @param password 本次输入密码。
     * @return 完成认证的 MaxKey 用户标识。
     */
    public Optional<String> authenticate(String name, String password) {
        if (name == null || name.isBlank() || password == null || password.isEmpty()) {
            throw new ErpAuthenticationException("INVALID_CREDENTIALS");
        }
        try {
            Mapping mapping = byName(name);
            if (mapping != null) return Optional.of(authenticateMapped(mapping, password));
            // 原生账号只走原验证器，绝不使用同名 ERP 账号接管它。
            if (existsNative(name)) return Optional.empty();
            SqlServerErpRepository.Account account = source.find(name);
            if (account == null || !settings.allowsUser(account.username())) return Optional.empty();
            return Optional.of(withLock("source:" + account.rowId(), () -> migrate(account.rowId(), password)));
        } catch (ErpAuthenticationException ex) { throw ex; }
        catch (DataAccessException ex) { throw new ErpAuthenticationException("SERVICE_UNAVAILABLE"); }
    }

    /**
     * 将已通过可信企业认证的登录名解析为 ERP 托管身份，不验证或迁移 ERP 密码。
     * 调用方必须先完成企业微信授权码、state 和指定企业配置校验，不能直接使用浏览器提交的用户名。
     * @param instId 本次认证所属机构。
     * @param username 企业微信接口确认的 UserId。
     * @return 可供受信登录使用的稳定用户标识和规范用户名。
     */
    public FederatedIdentity authenticateFederated(String instId, String username) {
        if (!settings.instId().equals(instId) || username == null || username.isBlank()) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        try {
            SqlServerErpRepository.Account candidate = source.findByUsername(username);
            checkFederatedSource(candidate);
            return withLock("source:" + candidate.rowId(), () -> {
                // 获取同一来源行的锁后重新读取，拒绝授权期间改名、删除或同名重建的账号。
                SqlServerErpRepository.Account account = source.findByUsername(username);
                checkFederatedSource(account);
                if (candidate.rowId() != account.rowId()) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                Mapping mapping = bySource(account.rowId());
                Mapping named = byName(account.username());
                if (named != null && (mapping == null || !named.userId().equals(mapping.userId()))) {
                    throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                }
                if (mapping == null) {
                    if (existsNative(account.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                    String userId = UUID.randomUUID().toString();
                    transactions.executeWithoutResult(status -> {
                        // 空哈希不提供本地密码登录能力；不能把企业认证误记成密码迁移完成。
                        insertUser(account, userId, "", 1);
                        jdbc.update("INSERT INTO mxk_voion_migration (source_id,source_row_id,account_id,user_id,username,"
                                + "inst_id,operation_id,phase,credential_version) VALUES (?,?,?,?,?,?,?,'IDENTITY_ONLY',0)",
                                settings.sourceId(), account.rowId(), UUID.randomUUID().toString(), userId,
                                account.username(), settings.instId(), UUID.randomUUID().toString());
                    });
                    return new FederatedIdentity(userId, account.username());
                }
                if (!mapping.username().equalsIgnoreCase(account.username())) {
                    throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                }
                if (!"IDENTITY_ONLY".equals(mapping.phase()) && !"COMPLETE".equals(mapping.phase())) {
                    throw new ErpAuthenticationException("MIGRATION_PENDING");
                }
                checkFederatedUser(mapping);
                return new FederatedIdentity(mapping.userId(), mapping.username());
            });
        } catch (ErpAuthenticationException ex) { throw ex; }
        catch (DataAccessException ex) { throw new ErpAuthenticationException("SERVICE_UNAVAILABLE"); }
    }

    /** 企业认证仅开放有效的内部 ERP 用户，并继续执行共享账号锁定策略。 */
    private void checkFederatedSource(SqlServerErpRepository.Account account) {
        source.checkActive(account);
        // 正式 ERP 的历史内部账号 custflag 大多为空；空值和 N 都表示内部，其他标记不自动放行。
        String external = account.external() == null ? "" : account.external().trim();
        if ((!external.isEmpty() && !"N".equalsIgnoreCase(external)) || !settings.allowsUser(account.username())) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        checkAttempts(account.username());
    }

    /** 来源映射不能接管改名、跨机构或被停用、锁定的本地用户。 */
    private void checkFederatedUser(Mapping mapping) {
        List<Map<String,Object>> users = jdbc.queryForList("SELECT username,instid,createdby,status,islocked FROM mxk_userinfo WHERE id=?",
                mapping.userId());
        if (users.size() != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        Map<String,Object> user = users.getFirst();
        if (!mapping.username().equalsIgnoreCase((String)user.get("username"))
                || !settings.instId().equals(user.get("instid")) || !"VOION_ERP".equals(user.get("createdby"))) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        if (((Number)user.get("status")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
        if (((Number)user.get("islocked")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
    }

    /**
     * 供内部接口验证已迁移账号；从未迁移的账号不会被该接口隐式创建。
     * @param username 规范用户名。
     * @param password 本次输入密码。
     * @return 结构化结果。
     */
    public Result verify(String username, String password) {
        Mapping mapping = byName(username);
        if (mapping == null) return new Result("NOT_MANAGED", null, 0);
        authenticateMapped(mapping, password);
        Mapping completed = bySource(mapping.rowId());
        return new Result("SUCCESS", completed.userId(), completed.version());
    }

    /** 同一来源账号的并发首次登录在数据库会话级锁下恢复同一操作。 */
    private String migrate(long sourceRowId, String password) {
        Mapping mapping = bySource(sourceRowId);
        if (mapping != null && "COMPLETE".equals(mapping.phase())) return verifyCompleted(mapping, password);
        SqlServerErpRepository.Account account = source.findById(sourceRowId);
        source.checkActive(account);
        if (mapping != null && !mapping.username().equalsIgnoreCase(account.username())) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        boolean identityOnly = mapping != null && "IDENTITY_ONLY".equals(mapping.phase());
        if (identityOnly) checkFederatedUser(mapping);
        checkAttempts(account.username());
        if (!settings.allowsUser(account.username())) throw new ErpAuthenticationException("NOT_ALLOWED");
        if (!ErpPasswordVerifier.matches(password, account.passwordHash())) {
            failedAttempt(account.username());
            throw new ErpAuthenticationException("INVALID_CREDENTIALS");
        }
        if (mapping == null && existsNative(account.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        // BCrypt 只接受最多 72 个 UTF-8 字节，不能静默截断长历史密码后迁移。
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw new ErpAuthenticationException("PASSWORD_POLICY");
        String hash = "{bcrypt}" + encoder.encode(password);
        Mapping prepared = mapping == null ? new Mapping(sourceRowId, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), account.username(), UUID.randomUUID().toString(), "PENDING_ERP", 1) : mapping;
        transactions.executeWithoutResult(status -> {
            if (mapping == null) {
                insertUser(account, prepared.userId(), hash, 0);
                jdbc.update("INSERT INTO mxk_voion_migration (source_id,source_row_id,account_id,user_id,username,inst_id,"
                        + "operation_id,phase) VALUES (?,?,?,?,?,?,?,'PREPARING')", settings.sourceId(), sourceRowId,
                        prepared.accountId(), prepared.userId(), prepared.username(), settings.instId(), prepared.operationId());
            } else {
                // 回写失败后只能重新验证当前 ERP 密码，不能用残留的临时哈希放行。
                // 企业认证建立的身份复用原 ID，先冻结到密码迁移完成，避免两种认证并发读到半完成状态。
                int changed = jdbc.update("UPDATE mxk_userinfo SET password=?,decipherable='',status=0 WHERE id=? AND status=?",
                        hash, prepared.userId(), identityOnly ? 1 : 0);
                if (changed != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            }
        });
        try {
            jdbc.update("UPDATE mxk_voion_migration SET phase='PENDING_ERP' WHERE user_id=?", prepared.userId());
            source.complete(account, settings.sourceId(), prepared.accountId(), prepared.userId(), prepared.operationId());
            transactions.executeWithoutResult(status -> {
                jdbc.update("UPDATE mxk_voion_migration SET phase='COMPLETE',credential_version=1,completed_at=CURRENT_TIMESTAMP WHERE user_id=?",
                        prepared.userId());
                jdbc.update("UPDATE mxk_userinfo SET status=1 WHERE id=?", prepared.userId());
            });
        } catch (RuntimeException ex) {
            // 保留原身份和操作号；失败态仍不可登录，重试必须重新验证当前 ERP 凭据。
            jdbc.update("UPDATE mxk_voion_migration SET phase='FAILED' WHERE user_id=? AND phase<>'COMPLETE'", prepared.userId());
            throw ex;
        }
        clearAttempts(account.username());
        return prepared.userId();
    }

    /** 以普通员工身份建立目标用户，不复制权限，不保存可恢复密码。 */
    private void insertUser(SqlServerErpRepository.Account account, String userId, String hash, int status) {
        jdbc.update("INSERT INTO mxk_userinfo (id,username,password,decipherable,displayname,employeenumber,"
                + "email,mobile,organization,department,usertype,userstate,instid,status,islocked,authntype,"
                + "logincount,badpasswordcount,passwordsettype,passwordlastsettime,createdby) "
                + "VALUES (?,?,?,'',?,?,?,?,?,?,?,'RESIDENT',?,?,1,0,1,0,0,CURRENT_TIMESTAMP,'VOION_ERP')",
                userId, account.username(), hash, bounded(account.displayName(),45), bounded(account.employeeNumber(),45),
                validEmail(account.email()), validMobile(account.mobile()), bounded(account.company(),45),
                bounded(account.department(),45), "Y".equalsIgnoreCase(account.external()) ? "External" : "Employee",
                settings.instId(), status);
    }

    /** 已完成映射绝不进入 ERP 密码验证；待完成映射只能继续原迁移操作。 */
    private String authenticateMapped(Mapping mapping, String password) {
        return withLock("source:" + mapping.rowId(), () -> {
            Mapping fresh = bySource(mapping.rowId());
            return "COMPLETE".equals(fresh.phase()) ? verifyCompleted(fresh, password) : migrate(fresh.rowId(), password);
        });
    }

    /** 每次使用最新账号状态及最新哈希，避免改密后被进程缓存接受旧密码。 */
    private String verifyCompleted(Mapping mapping, String password) {
        source.checkActive(source.findById(mapping.rowId()));
        checkAttempts(mapping.username());
        Map<String,Object> user = jdbc.queryForMap("SELECT password,status,islocked,passwordsettype FROM mxk_userinfo WHERE id=?",
                mapping.userId());
        if (((Number)user.get("status")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
        if (((Number)user.get("islocked")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
        if (!encoder.matches(password, withoutPrefix((String)user.get("password")))) {
            failedAttempt(mapping.username());
            throw new ErpAuthenticationException("INVALID_CREDENTIALS");
        }
        if (((Number)user.get("passwordsettype")).intValue() != 0) throw new ErpAuthenticationException("CHANGE_REQUIRED");
        clearAttempts(mapping.username());
        return mapping.userId();
    }

    /**
     * 检查当前机构中是否存在托管身份，包含尚未完成的映射。
     * @param userId MaxKey 用户标识。
     * @param username 规范用户名。
     * @return 托管时返回 true。
     */
    @Override public boolean manages(String userId, String username) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mxk_voion_migration WHERE inst_id=? "
                + "AND (user_id=? OR username=?)", Integer.class, settings.instId(), userId, username);
        return count != null && count > 0;
    }

    /**
     * 接管已有 MaxKey 用户端、管理端及找回密码入口的凭据写入。
     * @param change 已通过入口授权的改密请求。
     * @param requireOldPassword 是否验证旧密码。
     * @param validatePolicy 是否校验密码策略。
     * @return 成功写入时返回 true。
     */
    @Override public boolean changePassword(ChangePassword change, boolean requireOldPassword, boolean validatePolicy) {
        Mapping mapping = change.getUsername() != null ? byName(change.getUsername())
                : mapping("inst_id=? AND user_id=?", settings.instId(), change.getUserId());
        if (mapping == null || (change.getUserId() != null && !change.getUserId().equals(mapping.userId()))) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        if (requireOldPassword && !java.util.Objects.equals(change.getPassword(), change.getConfirmPassword())) {
            throw new ErpAuthenticationException("PASSWORD_POLICY");
        }
        change(mapping.username(), change.getOldPassword(), change.getPassword(), !requireOldPassword,
                UUID.randomUUID().toString(), mapping.version(), validatePolicy);
        return true;
    }

    /**
     * 幂等修改托管凭据；事务同时写入密码、历史、版本与操作结果。
     * @param username 规范用户名。
     * @param oldPassword 旧密码，自助修改时必须提供。
     * @param newPassword 新密码。
     * @param reset 调用方是否已获得重置授权。
     * @param operationId 客户端重试复用的操作标识。
     * @param expectedVersion 调用方观察到的凭据版本。
     * @param validatePolicy 是否校验现有 MaxKey 策略。
     * @return 已提交的结果，重复请求返回原结果。
     */
    public Result change(String username, String oldPassword, String newPassword, boolean reset,
            String operationId, long expectedVersion, boolean validatePolicy) {
        UUID.fromString(operationId);
        Mapping mapping = byName(username);
        if (mapping == null) throw new ErpAuthenticationException("NOT_MANAGED");
        String requestDigest = ErpServiceSignature.sign(settings.bridgeSecret(), username + "\n" + reset + "\n"
                + expectedVersion + "\n" + oldPassword + "\n" + newPassword);
        return withLock("source:" + mapping.rowId(), () -> {
            try {
                return transactions.execute(status -> {
                    List<Map<String,Object>> prior = jdbc.queryForList("SELECT * FROM mxk_voion_operation WHERE operation_id=?", operationId);
                    if (!prior.isEmpty()) {
                        Map<String,Object> operation = prior.getFirst();
                        if (!mapping.userId().equals(operation.get("user_id")) || !requestDigest.equals(operation.get("request_digest"))) {
                            throw new ErpAuthenticationException("OPERATION_CONFLICT");
                        }
                        return new Result((String)operation.get("result_code"), mapping.userId(),
                                ((Number)operation.get("credential_version")).longValue());
                    }
                    Mapping fresh = bySource(mapping.rowId());
                    if (!"COMPLETE".equals(fresh.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
                    if (expectedVersion != fresh.version()) throw new ErpAuthenticationException("VERSION_CONFLICT");
                    source.checkActive(source.findById(fresh.rowId()));
                    Map<String,Object> user = jdbc.queryForMap("SELECT password,status,islocked FROM mxk_userinfo WHERE id=?", fresh.userId());
                    if (((Number)user.get("status")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
                    if (!reset) {
                        checkAttempts(fresh.username());
                        if (((Number)user.get("islocked")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
                    }
                    String currentHash = (String)user.get("password");
                    if (!reset && (oldPassword == null || !encoder.matches(oldPassword, withoutPrefix(currentHash)))) {
                        throw new ErpAuthenticationException("INVALID_CREDENTIALS");
                    }
                    if (newPassword == null || newPassword.isBlank()
                            || newPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
                        throw new ErpAuthenticationException("PASSWORD_POLICY");
                    }
                    ChangePassword candidate = new ChangePassword();
                    candidate.setUsername(username);
                    candidate.setPassword(newPassword);
                    if (validatePolicy && !policy.validator(candidate)) throw new ErpAuthenticationException("PASSWORD_POLICY");
                    List<String> recent = jdbc.queryForList("SELECT password_hash FROM mxk_voion_password_history "
                            + "WHERE user_id=? ORDER BY version DESC LIMIT 4", String.class, fresh.userId());
                    recent.add(currentHash);
                    if (recent.stream().anyMatch(hash -> encoder.matches(newPassword, withoutPrefix(hash)))) {
                        throw new ErpAuthenticationException("PASSWORD_HISTORY");
                    }
                    jdbc.update("INSERT INTO mxk_voion_password_history(user_id,version,password_hash) VALUES (?,?,?)",
                            fresh.userId(), fresh.version(), currentHash);
                    jdbc.update("UPDATE mxk_userinfo SET password=?,decipherable='',passwordlastsettime=CURRENT_TIMESTAMP,"
                            + "passwordsettype=0,badpasswordcount=0 WHERE id=?", "{bcrypt}" + encoder.encode(newPassword), fresh.userId());
                    long nextVersion = fresh.version() + 1;
                    jdbc.update("UPDATE mxk_voion_migration SET credential_version=? WHERE user_id=?", nextVersion, fresh.userId());
                    jdbc.update("DELETE FROM mxk_voion_password_history WHERE user_id=? AND version<?", fresh.userId(), nextVersion-4);
                    jdbc.update("INSERT INTO mxk_voion_operation(operation_id,user_id,request_digest,result_code,credential_version) "
                            + "VALUES (?,?,?,'SUCCESS',?)", operationId, fresh.userId(), requestDigest, nextVersion);
                    clearAttempts(username);
                    return new Result("SUCCESS", fresh.userId(), nextVersion);
                });
            } catch (ErpAuthenticationException ex) {
                // 错误旧密码必须在改密事务回滚后单独计数，避免调用改密接口绕过锁定。
                if (!reset && "INVALID_CREDENTIALS".equals(ex.getCode())) failedAttempt(mapping.username());
                throw ex;
            }
        });
    }

    /**
     * 查询已提交的改密操作；结果不含密码资料。
     * @param operationId 请求的幂等标识。
     * @return 操作结果，不存在时为 OPERATION_NOT_FOUND。
     */
    public Result operation(String operationId) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT result_code,user_id,credential_version "
                + "FROM mxk_voion_operation WHERE operation_id=?", operationId);
        if (rows.isEmpty()) return new Result("OPERATION_NOT_FOUND", null, 0);
        Map<String,Object> row = rows.getFirst();
        return new Result((String)row.get("result_code"), (String)row.get("user_id"),
                ((Number)row.get("credential_version")).longValue());
    }

    /**
     * 向已认证 ERP 服务返回乐观并发版本，不构成用户认证证明。
     * @param username 规范用户名。
     * @return 托管身份与版本。
     */
    public Result version(String username) {
        Mapping mapping = byName(username);
        if (mapping == null || "IDENTITY_ONLY".equals(mapping.phase())) return new Result("NOT_MANAGED", null, 0);
        if (!"COMPLETE".equals(mapping.phase())) return new Result("MIGRATION_PENDING", null, 0);
        return new Result("SUCCESS", mapping.userId(), mapping.version());
    }

    /** 同名原生账号不得被首次 ERP 认证接管。 */
    private boolean existsNative(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mxk_userinfo WHERE username=?", Integer.class, name);
        return count != null && count > 0;
    }

    /** 通过规范用户名查询当前机构的迁移状态。 */
    private Mapping byName(String name) {
        return mapping("inst_id=? AND username=?", settings.instId(), name);
    }

    /** 通过稳定来源行查询迁移状态，支持工号登录与并发恢复。 */
    private Mapping bySource(long rowId) {
        return mapping("source_id=? AND source_row_id=? AND inst_id=?", settings.sourceId(), rowId, settings.instId());
    }

    /** 查询条件仅来自固定调用点。 */
    private Mapping mapping(String predicate, Object... args) {
        List<Mapping> rows = jdbc.query("SELECT * FROM mxk_voion_migration WHERE " + predicate,
                (rs,n) -> new Mapping(rs.getLong("source_row_id"),rs.getString("account_id"),rs.getString("user_id"),
                        rs.getString("username"),rs.getString("operation_id"),rs.getString("phase"),rs.getLong("credential_version")), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 多实例使用 MySQL 会话锁串行化同账号操作，不跨数据库保持事务。 */
    private <T> T withLock(String key, Supplier<T> action) {
        String lockName = "voion:" + sha256(settings.sourceId() + ":" + key).substring(0,48);
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?,5)")) {
                statement.setString(1, lockName);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next() || result.getInt(1) != 1) throw new ErpAuthenticationException("MIGRATION_BUSY");
                }
            }
            try { return action.get(); }
            finally {
                try (PreparedStatement release = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                    release.setString(1, lockName);
                    release.execute();
                }
            }
        } catch (ErpAuthenticationException ex) { throw ex; }
        catch (Exception ex) { throw new ErpAuthenticationException("SERVICE_UNAVAILABLE"); }
    }

    /** 未建用户也需要失败计数；错误尝试不会触发用户创建或 ERP 迁移回写。 */
    private void failedAttempt(String name) {
        jdbc.update("INSERT INTO mxk_voion_attempt(username,inst_id,failures,last_failure) VALUES (?,?,1,CURRENT_TIMESTAMP) "
                + "ON DUPLICATE KEY UPDATE failures=IF(last_failure<TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP),1,failures+1),"
                + "last_failure=CURRENT_TIMESTAMP", name, settings.instId(), -Math.max(1,policy.getPasswordPolicy().getDuration())*60);
    }

    /** 复用 MaxKey 配置的锁定阈值与时长，在认证前阻止继续猜测。 */
    private void checkAttempts(String name) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT failures,TIMESTAMPDIFF(SECOND,last_failure,CURRENT_TIMESTAMP) AS age "
                + "FROM mxk_voion_attempt WHERE inst_id=? AND username=?", settings.instId(), name);
        if (!rows.isEmpty() && ((Number)rows.getFirst().get("failures")).intValue() >= policy.getPasswordPolicy().getAttempts()
                && ((Number)rows.getFirst().get("age")).longValue() < policy.getPasswordPolicy().getDuration()*60L) {
            throw new ErpAuthenticationException("ACCOUNT_LOCKED");
        }
    }

    /** 认证成功或改密成功才清除当前身份的失败计数。 */
    private void clearAttempts(String name) {
        jdbc.update("DELETE FROM mxk_voion_attempt WHERE inst_id=? AND username=?", settings.instId(), name);
    }

    /** 对具有显式长度限制的展示字段裁剪，身份字段绝不截断。 */
    private static String bounded(String value, int length) {
        return value == null ? null : value.substring(0, Math.min(value.length(), length));
    }

    /** 过滤空白、占位值和超长邮箱，避免截断后形成另一个联系地址。 */
    private static String validEmail(String value) {
        if (value == null) return null;
        String email = value.trim();
        return email.length() <= 45 && email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") ? email : null;
    }

    /** 只复制合理长度的电话号码格式，不把非电话号码的旧备注同步为联系方式。 */
    private static String validMobile(String value) {
        if (value == null) return null;
        String mobile = value.trim();
        return mobile.matches("\\+?[0-9][0-9 ()-]{5,29}") ? mobile : null;
    }

    /** 去除 DelegatingPasswordEncoder 标记后交给 BCrypt；不解释未知算法。 */
    private static String withoutPrefix(String hash) {
        return hash != null && hash.startsWith("{bcrypt}") ? hash.substring(8) : "";
    }

    /** 用于非凭据锁标识的确定性摘要。 */
    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    /** 迁移过程内部投影，不含密码资料。 */
    private record Mapping(long rowId, String accountId, String userId, String username, String operationId,
            String phase, long version) { }

    /**
     * 已核对来源和本地状态的企业登录身份，不携带密码或访问令牌。
     * @param userId ERP 来源行对应的稳定 MaxKey 用户标识。
     * @param username ERP 规范登录名。
     */
    public record FederatedIdentity(String userId, String username) { }

    /**
     * 内部认证协议结果。
     * @param code 稳定结果码。
     * @param userId 已验证的 MaxKey 用户标识。
     * @param credentialVersion 当前凭据版本。
     */
    public record Result(String code, String userId, long credentialVersion) { }
}
