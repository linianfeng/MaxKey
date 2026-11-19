package org.dromara.maxkey.authn.erp;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import org.dromara.maxkey.entity.PasswordState;
import org.dromara.maxkey.persistence.service.PasswordStateEvaluator;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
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
        return withFederatedAccount(instId, username, account -> {
            checkAttempts(account.username());
            return ensureFederatedIdentity(account, null);
        });
    }

    /**
     * 使用可信目录成员建档或更新资料，不建立登录会话、绑定或凭据。
     * @param instId 已校验的同步任务机构。
     * @param username 已批准企业的成员 UserId。
     * @param profile 同步白名单资料及历史目标用户 ID。
     * @return 同一 ERP 来源的稳定身份。
     */
    public FederatedIdentity synchronizeDirectoryMember(String instId, String username, DirectoryProfile profile) {
        Objects.requireNonNull(profile, "profile");
        return withFederatedAccount(instId, username, account -> {
            FederatedIdentity identity = ensureFederatedIdentity(account, profile.previousUserId());
            String departmentId = optionalField(profile.departmentId(), 45);
            String department = optionalField(profile.department(), 45);
            boolean hasDepartment = departmentId != null && department != null;
            // 工号以 ERP 为准，资料缺失时保留现值。登录状态、密码和授权归原身份管理。
            // 部门 ID 和名称来自同一企微组织映射，缺一时保留整对旧值。
            jdbc.update("UPDATE mxk_userinfo SET employeenumber=COALESCE(?,employeenumber),"
                    + "displayname=COALESCE(?,displayname),jobtitle=COALESCE(?,jobtitle),"
                    + "departmentid=COALESCE(?,departmentid),department=COALESCE(?,department) WHERE id=? AND instid=?",
                    optionalField(account.employeeNumber(), 45), optionalField(profile.displayName(), 45),
                    optionalField(profile.jobTitle(), 45), hasDepartment ? departmentId : null,
                    hasDepartment ? department : null, identity.userId(), instId);
            return identity;
        });
    }

    /**
     * 只读评估目录成员，供管理端对账使用。
     * @param instId 已校验的同步任务机构。
     * @param username 企业微信成员 UserId。
     * @param previousUserId 当前同步记录引用的本地用户 ID。
     * @return 建档或核对状态及已确认的托管用户 ID。
     */
    public DirectoryAssessment reconcileDirectoryMember(String instId, String username, String previousUserId) {
        try {
            var account = findFederatedAccount(instId, username);
            Mapping mapping = resolveFederatedMapping(account);
            checkDirectoryTarget(previousUserId, mapping);
            return mapping == null ? new DirectoryAssessment("READY_TO_PROVISION", null)
                    : new DirectoryAssessment("MANAGED", mapping.userId());
        } catch (ErpAuthenticationException ex) {
            if ("SERVICE_UNAVAILABLE".equals(ex.getCode())) throw ex;
            return new DirectoryAssessment(ex.getCode(), null);
        } catch (DataAccessException ex) {
            throw new ErpAuthenticationException("SERVICE_UNAVAILABLE");
        }
    }

    /** 在同一 ERP 来源锁下重读成员，并让建档和档案更新共用一个 MaxKey 事务。 */
    private FederatedIdentity withFederatedAccount(String instId, String username,
            Function<SqlServerErpRepository.Account, FederatedIdentity> action) {
        try {
            var candidate = findFederatedAccount(instId, username);
            return withLock("source:" + candidate.rowId(), () -> {
                var account = findFederatedAccount(instId, username);
                if (candidate.rowId() != account.rowId()) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                return transactions.execute(status -> action.apply(account));
            });
        } catch (DataAccessException ex) {
            throw new ErpAuthenticationException("SERVICE_UNAVAILABLE");
        }
    }

    /** 用成员 UserId 精确查询当前机构允许建档的内部 ERP 账号。 */
    private SqlServerErpRepository.Account findFederatedAccount(String instId, String username) {
        if (!settings.instId().equals(instId) || username == null || username.isBlank()) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        var account = source.findByUsername(username);
        checkFederatedSource(account);
        return account;
    }

    /** 目录和登录共用建档逻辑，目录写入不会设置默认密码。 */
    private FederatedIdentity ensureFederatedIdentity(SqlServerErpRepository.Account account, String previousUserId) {
        Mapping mapping = resolveFederatedMapping(account);
        checkDirectoryTarget(previousUserId, mapping);
        if (mapping != null) return new FederatedIdentity(mapping.userId(), mapping.username());

        String userId = UUID.randomUUID().toString();
        insertUser(account, userId, "", 1);
        jdbc.update("INSERT INTO mxk_voion_migration (source_id,source_row_id,account_id,user_id,username,"
                + "inst_id,operation_id,phase,credential_version) VALUES (?,?,?,?,?,?,?,'IDENTITY_ONLY',0)",
                settings.sourceId(), account.rowId(), UUID.randomUUID().toString(), userId,
                account.username(), settings.instId(), UUID.randomUUID().toString());
        return new FederatedIdentity(userId, account.username());
    }

    /** 核对稳定来源和本地映射，已有 ERP 登记时不得分配新 ID。 */
    private Mapping resolveFederatedMapping(SqlServerErpRepository.Account account) {
        Mapping mapping = bySource(account.rowId());
        if (mapping == null || "IDENTITY_ONLY".equals(mapping.phase())) {
            var registered = source.reservation(settings.sourceId(), account.rowId());
            if (registered != null) {
                throw new ErpAuthenticationException("PENDING".equals(registered.state())
                        ? "MIGRATION_PENDING" : "IDENTITY_RECOVERY_REQUIRED");
            }
        }
        Mapping named = byName(account.username());
        if (named != null && (mapping == null || !named.userId().equals(mapping.userId()))) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        if (mapping == null) {
            if (existsNative(account.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            return null;
        }
        if (!mapping.username().equalsIgnoreCase(account.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        if (!"IDENTITY_ONLY".equals(mapping.phase()) && !"COMPLETE".equals(mapping.phase())) {
            throw new ErpAuthenticationException("MIGRATION_PENDING");
        }
        if ("COMPLETE".equals(mapping.phase())) checkSourceMapping(mapping);
        checkFederatedUser(mapping, "IDENTITY_RECOVERY_REQUIRED");
        return mapping;
    }

    /** 历史同步关系不能静默改指另一个用户，也不能触发重新分配 ID。 */
    private void checkDirectoryTarget(String previousUserId, Mapping mapping) {
        if (previousUserId != null && (mapping == null || !previousUserId.equals(mapping.userId()))) {
            throw new ErpAuthenticationException("SYNC_TARGET_MISMATCH");
        }
    }

    /** 目录及企业认证仅开放有效且在批准范围内的内部 ERP 用户。 */
    private void checkFederatedSource(SqlServerErpRepository.Account account) {
        source.checkActive(account);
        // 正式 ERP 的历史内部账号 custflag 大多为空；空值和 N 都表示内部，其他标记不自动放行。
        String external = account.external() == null ? "" : account.external().trim();
        if ((!external.isEmpty() && !"N".equalsIgnoreCase(external)) || !settings.allowsUser(account.username())) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
    }

    /** 来源映射不能接管改名、跨机构或被停用、锁定的本地用户。 */
    private void checkFederatedUser(Mapping mapping) {
        checkFederatedUser(mapping, "IDENTITY_CONFLICT");
    }

    /** 对缺失目标区分待恢复身份，保留已有调用方的错误契约。 */
    private void checkFederatedUser(Mapping mapping, String missingUserCode) {
        List<Map<String,Object>> users = jdbc.queryForList("SELECT username,instid,createdby,status,islocked FROM mxk_userinfo WHERE id=?",
                mapping.userId());
        if (users.size() != 1) throw new ErpAuthenticationException(missingUserCode);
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
        if (!"COMPLETE".equals(mapping.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
        withLock("source:" + mapping.rowId(), () -> verifyCompleted(bySource(mapping.rowId()), password));
        Mapping completed = bySource(mapping.rowId());
        return new Result("SUCCESS", completed.userId(), completed.version(), completed.username());
    }

    /**
     * 由 ERP 登录入口执行已迁移账号验证或首次密码迁移。
     * <p>
     * 该动作只对明确存在于 ERP 来源库、且通过来源状态和密码校验的账号建立 MaxKey 身份。
     * 没有来源账号时返回 {@code ACCOUNT_NOT_FOUND}；桥接故障、身份歧义
     * 和凭据错误均返回明确失败，不能回退到旧 ERP 密码验证。
     * @param username 用户名或唯一工号。
     * @param password 用户当前输入密码，仅在本次请求生命周期内使用。
     * @param operationId 首次迁移幂等操作号，重试必须复用同一值。
     * @return 规范用户名、MaxKey 用户标识和凭据版本。
     */
    public Result authenticateOrMigrate(String username, String password, String operationId) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new ErpAuthenticationException("INVALID_CREDENTIALS");
        }
        if (operationId == null || !operationId.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")) {
            throw new ErpAuthenticationException("INVALID_REQUEST");
        }
        try {
            // 来源库的精确用户名/唯一工号解析优先，禁止同名重建账号继承旧来源行。
            SqlServerErpRepository.Account candidate = source.find(username);
            if (candidate == null) throw new ErpAuthenticationException("ACCOUNT_NOT_FOUND");
            source.checkActive(candidate);
            if (!settings.allowsUser(candidate.username())) throw new ErpAuthenticationException("NOT_ALLOWED");
            String digest = ErpServiceSignature.sign(settings.bridgeSecret(), "AUTHENTICATE_OR_MIGRATE\n"
                    + settings.sourceId() + "\n" + candidate.rowId() + "\n" + password);
            return withLock("operation:" + operationId, () -> withLock("source:" + candidate.rowId(), () -> {
                Mapping named = byName(candidate.username());
                Mapping mapped = bySource(candidate.rowId());
                if (named != null && (mapped == null || !named.userId().equals(mapped.userId()))) {
                    throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                }
                List<Map<String,Object>> prior = jdbc.queryForList(
                        "SELECT user_id,request_digest FROM mxk_voion_operation WHERE operation_id=?", operationId);
                if (!prior.isEmpty() && (mapped == null || !mapped.userId().equals(prior.getFirst().get("user_id"))
                        || !digest.equals(prior.getFirst().get("request_digest")))) {
                    throw new ErpAuthenticationException("OPERATION_CONFLICT");
                }
                // 即使重试已提交操作也重新验证最新凭据和状态，不能把旧成功结果当作登录证明。
                String userId = migrate(candidate.rowId(), password, mapped == null ? operationId : mapped.operationId());
                Mapping completed = bySource(candidate.rowId());
                if (prior.isEmpty()) {
                    jdbc.update("INSERT INTO mxk_voion_operation(operation_id,user_id,request_digest,result_code,credential_version) "
                            + "VALUES (?,?,?,'SUCCESS',?)", operationId, userId, digest, completed.version());
                }
                return new Result("SUCCESS", userId, completed.version(), completed.username(), completed.phase());
            }));
        } catch (ErpAuthenticationException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            throw new ErpAuthenticationException("SERVICE_UNAVAILABLE");
        }
    }

    /** 同一来源账号的并发首次登录在数据库会话级锁下恢复同一操作。 */
    private String migrate(long sourceRowId, String password) {
        return migrate(sourceRowId, password, null);
    }

    /**
     * 使用调用方操作号执行迁移；已有失败登记只能由同一操作号恢复，避免网络重试生成第二个身份。
     */
    private String migrate(long sourceRowId, String password, String requestedOperationId) {
        Mapping mapping = bySource(sourceRowId);
        if (mapping != null && "COMPLETE".equals(mapping.phase())) return verifyCompleted(mapping, password);
        SqlServerErpRepository.Account account = source.findById(sourceRowId);
        source.checkActive(account);
        if (mapping != null && !mapping.username().equalsIgnoreCase(account.username())) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        String operationId = requestedOperationId == null || requestedOperationId.isBlank()
                ? (mapping == null ? UUID.randomUUID().toString() : mapping.operationId()) : requestedOperationId;
        UUID.fromString(operationId);
        // 新的登录尝试可用当前来源密码继续已认领的迁移，但不改变原有永久身份及迁移操作号。
        if(mapping!=null)operationId=mapping.operationId();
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
        var baseline=workflowEnrolled()?source.passwordBaseline(account.username(),policy.getPasswordPolicy().getHistory()):java.util.List.<SqlServerErpRepository.PasswordBaseline>of();
        for(var entry:baseline)if(!ErpPasswordVerifier.supports(entry.hash()))throw new ErpAuthenticationException("PASSWORD_HISTORY_UNSUPPORTED");
        // 旧版 ERP 也可能已有完成登记，本地丢失时密码入口同样不能重新建档。
        var reservation = mapping == null ? source.reservation(settings.sourceId(), sourceRowId) : null;
        if (reservation != null && !"PENDING".equals(reservation.state())) {
            throw new ErpAuthenticationException("IDENTITY_RECOVERY_REQUIRED");
        }
        String hash = "{bcrypt}" + encoder.encode(password);
        Mapping prepared = mapping == null ? new Mapping(sourceRowId,reservation==null?UUID.randomUUID().toString():reservation.accountId(),
                reservation==null?UUID.randomUUID().toString():reservation.userId(), account.username(),reservation==null?operationId:reservation.operationId(), "PENDING_ERP", 1) : mapping;
        if(workflowEnrolled())source.reserve(account,settings.sourceId(),prepared.accountId(),prepared.userId(),prepared.operationId());
        transactions.executeWithoutResult(status -> {
            if (mapping == null) {
                insertUser(account, prepared.userId(), hash, 0);
                jdbc.update("INSERT INTO mxk_voion_migration (source_id,source_row_id,account_id,user_id,username,inst_id,"
                        + "operation_id,phase) VALUES (?,?,?,?,?,?,?,'PREPARING')", settings.sourceId(), sourceRowId,
                        prepared.accountId(), prepared.userId(), prepared.username(), settings.instId(), prepared.operationId());
            } else {
                // 回写失败后只能重新验证当前 ERP 密码，不能用残留的临时哈希放行。
                // 企业认证建立的身份复用原 ID，先冻结到密码迁移完成，避免两种认证并发读到半完成状态。
                int changed = jdbc.update("UPDATE mxk_userinfo SET password=?,decipherable='',status=0 "
                        + "WHERE id=? AND status=? AND instid=? AND username=? AND createdby='VOION_ERP' AND islocked=1",
                        hash, prepared.userId(), identityOnly ? 1 : 0, settings.instId(), prepared.username());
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
                if(workflowEnrolled()) {
                    jdbc.update("UPDATE mxk_userinfo SET passwordlastsettime=NULL,passwordsettype=1 WHERE id=?",prepared.userId());
                    // 只导入可验证的旧历史，按永久行号去重；人员更新时间不能推定为密码时间。
                    for(var entry:baseline) jdbc.update("INSERT IGNORE INTO mxk_voion_password_baseline(source_id,source_history_id,user_id,password_hash) VALUES(?,?,?,?)",settings.sourceId(),entry.historyId(),prepared.userId(),entry.hash());
                    jdbc.update("UPDATE mxk_voion_migration SET source_instance_id=? WHERE user_id=?",source.sourceIdentity()[1],prepared.userId());
                }
            });
        } catch (RuntimeException ex) {
            // 保留原身份和操作号；失败态仍不可登录，重试必须重新验证当前 ERP 凭据。
            jdbc.update("UPDATE mxk_voion_migration SET phase='FAILED' WHERE user_id=? AND phase<>'COMPLETE'", prepared.userId());
            throw ex;
        }
        clearAttempts(account.username());
        return prepared.userId();
    }

    /** 建立 ERP 托管身份，部门由企微目录确认后写入，ERP 部门编码不参与建档。 */
    private void insertUser(SqlServerErpRepository.Account account, String userId, String hash, int status) {
        jdbc.update("INSERT INTO mxk_userinfo (id,username,password,decipherable,displayname,employeenumber,"
                + "email,mobile,organization,departmentid,department,usertype,userstate,instid,status,islocked,authntype,"
                + "logincount,badpasswordcount,passwordsettype,passwordlastsettime,createdby) "
                + "VALUES (?,?,?,'',?,?,?,?,?,NULL,NULL,?,'RESIDENT',?,?,1,0,1,0,0,CURRENT_TIMESTAMP,'VOION_ERP')",
                userId, account.username(), hash, bounded(account.displayName(),45), bounded(account.employeeNumber(),45),
                validEmail(account.email()), validMobile(account.mobile()), bounded(account.company(),45),
                "Y".equalsIgnoreCase(account.external()) ? "External" : "Employee",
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
        if (mapping == null || !"COMPLETE".equals(mapping.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
        SqlServerErpRepository.Account current = source.findById(mapping.rowId());
        source.checkActive(current);
        if (!mapping.username().equals(current.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        checkSourceMapping(mapping);
        checkFederatedUser(mapping);
        checkAttempts(mapping.username());
        Map<String,Object> user = jdbc.queryForMap("SELECT password,status,islocked,passwordsettype FROM mxk_userinfo WHERE id=?",
                mapping.userId());
        if (((Number)user.get("status")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
        if (((Number)user.get("islocked")).intValue() != 1) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
        if (!encoder.matches(password, withoutPrefix((String)user.get("password")))) {
            failedAttempt(mapping.username());
            throw new ErpAuthenticationException("INVALID_CREDENTIALS");
        }
        if (!workflowEnrolled() && ((Number)user.get("passwordsettype")).intValue() != 0) throw new ErpAuthenticationException("CHANGE_REQUIRED");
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
        return changeInternal(username,oldPassword,newPassword,reset,operationId,expectedVersion,validatePolicy,reset?"RESET":"CHANGE");
    }

    /** 所有托管改密共用的事务，动作不能仅折叠成 reset 布尔值。 */
    private Result changeInternal(String username, String oldPassword, String newPassword, boolean reset,
            String operationId, long expectedVersion, boolean validatePolicy, String actionType) {
        UUID.fromString(operationId);
        Mapping mapping = byName(username);
        if (mapping == null) throw new ErpAuthenticationException("NOT_MANAGED");
        String requestDigest = fingerprint(actionType,username,expectedVersion,oldPassword,newPassword);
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
                    checkSourceMapping(fresh);
                    // 重置允许解除密码证明要求，但绝不能修改被移到其他机构或改名的身份。
                    Integer identity = jdbc.queryForObject("SELECT COUNT(*) FROM mxk_userinfo WHERE id=? AND username=? "
                            + "AND instid=? AND createdby='VOION_ERP'", Integer.class, fresh.userId(), fresh.username(), settings.instId());
                    if (identity == null || identity != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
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
                    int history=workflowEnrolled()?Math.max(0,policy.getPasswordPolicy().getHistory()):5;
                    List<String> recent = jdbc.queryForList("SELECT password_hash FROM mxk_voion_password_history "
                            + "WHERE user_id=? ORDER BY version DESC LIMIT ?", String.class, fresh.userId(), Math.max(0,history-1));
                    int remaining=Math.max(0,history-recent.size()-1);
                    if(workflowEnrolled() && remaining>0) recent.addAll(jdbc.queryForList("SELECT password_hash FROM mxk_voion_password_baseline WHERE user_id=? ORDER BY source_history_id DESC LIMIT ?",String.class,fresh.userId(),remaining));
                    recent.add(currentHash);
                    if (recent.stream().anyMatch(hash -> ErpPasswordVerifier.matches(newPassword, hash!=null && hash.startsWith("{bcrypt}")?hash.substring(8):hash))) {
                        throw new ErpAuthenticationException("PASSWORD_HISTORY");
                    }
                    jdbc.update("INSERT INTO mxk_voion_password_history(user_id,version,password_hash) VALUES (?,?,?)",
                            fresh.userId(), fresh.version(), currentHash);
                    String changedAt=jdbc.queryForObject("SELECT DATE_FORMAT(UTC_TIMESTAMP(3),'%Y-%m-%d %H:%i:%s.%f')",String.class);
                    jdbc.update("UPDATE mxk_userinfo SET password=?,decipherable='',passwordlastsettime=?,"
                            + "passwordsettype=?,badpasswordcount=0 WHERE id=?", "{bcrypt}" + encoder.encode(newPassword), changedAt,
                            workflowEnrolled() && "RESET".equals(actionType)?1:0, fresh.userId());
                    long nextVersion = fresh.version() + 1;
                    jdbc.update("UPDATE mxk_voion_migration SET credential_version=? WHERE user_id=?", nextVersion, fresh.userId());
                    jdbc.update("DELETE FROM mxk_voion_password_history WHERE user_id=? AND version<?", fresh.userId(), nextVersion-Math.max(1,history));
                    jdbc.update("INSERT INTO mxk_voion_operation(operation_id,user_id,request_digest,result_code,credential_version) "
                            + "VALUES (?,?,?,'SUCCESS',?)", operationId, fresh.userId(), requestDigest, nextVersion);
                    if(workflowEnrolled()) {
                        String[] sourceIdentity=source.sourceIdentity();
                        jdbc.update("UPDATE mxk_voion_migration SET password_changed_at=?,password_time_origin='MAXKEY_CHANGE',last_password_operation_id=?,source_instance_id=? WHERE user_id=?",changedAt,operationId,sourceIdentity[1],fresh.userId());
                        jdbc.update("UPDATE mxk_voion_operation SET password_changed_at=?,action_type=? WHERE operation_id=?",changedAt,actionType,operationId);
                        jdbc.update("INSERT INTO mxk_voion_password_event(event_id,operation_id,source_id,source_instance_id,source_row_id,account_id,user_id,username,credential_version,password_changed_at,password_time_origin,action_type) VALUES(?,?,?,?,?,?,?,?,?,?,'MAXKEY_CHANGE',?)",
                            UUID.randomUUID().toString(),operationId,settings.sourceId(),sourceIdentity[1],fresh.rowId(),fresh.accountId(),fresh.userId(),fresh.username(),nextVersion,changedAt,actionType);
                    }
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
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT o.result_code,o.user_id,o.credential_version "
                + "FROM mxk_voion_operation o JOIN mxk_voion_migration m ON m.user_id=o.user_id WHERE o.operation_id=? AND m.source_id=? AND m.inst_id=?", operationId,settings.sourceId(),settings.instId());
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

    /**
     * 在 OIDC 验证后查询映射及当前状态，不以此响应替代 OIDC 认证证明。
     * @param userId 已验证 sub 对应的 MaxKey ID。
     * @return 当前可用身份。
     */
    public Result checkIdentity(String userId) {
        Mapping mapped = mapping("inst_id=? AND user_id=?", settings.instId(), userId);
        if (mapped == null || !"COMPLETE".equals(mapped.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
        SqlServerErpRepository.Account account = source.findById(mapped.rowId());
        source.checkActive(account);
        if (!account.username().equals(mapped.username())) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        checkSourceMapping(mapped);
        checkFederatedUser(mapped);
        checkAttempts(mapped.username());
        return new Result("SUCCESS", mapped.userId(), mapped.version(), mapped.username());
    }

    /**
     * ERP 已授权的管理解锁，只修改 MaxKey 锁和失败计数，ERP 业务锁由 ERP 自行清除。
     * @param username 目标规范用户名。
     * @param operationId 重试复用的 UUID。
     * @return 已提交的幂等解锁结果。
     */
    public Result unlock(String username, String operationId) {
        UUID.fromString(operationId);
        Mapping mapped = byName(username);
        if (mapped == null || !"COMPLETE".equals(mapped.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
        String digest = ErpServiceSignature.sign(settings.resetSecret(), "UNLOCK\n" + mapped.userId());
        return withLock("source:" + mapped.rowId(), () -> transactions.execute(status -> {
            List<Map<String,Object>> prior = jdbc.queryForList("SELECT * FROM mxk_voion_operation WHERE operation_id=?", operationId);
            if (!prior.isEmpty()) {
                if (!mapped.userId().equals(prior.getFirst().get("user_id")) || !digest.equals(prior.getFirst().get("request_digest")))
                    throw new ErpAuthenticationException("OPERATION_CONFLICT");
                return new Result("SUCCESS", mapped.userId(), mapped.version());
            }
            checkSourceMapping(mapped);
            int changed = jdbc.update("UPDATE mxk_userinfo SET islocked=1,badpasswordcount=0 "
                    + "WHERE id=? AND instid=? AND username=? AND createdby='VOION_ERP'",
                    mapped.userId(), settings.instId(), mapped.username());
            if (changed != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            clearAttempts(mapped.username());
            jdbc.update("INSERT INTO mxk_voion_operation(operation_id,user_id,request_digest,result_code,credential_version) VALUES (?,?,?,'SUCCESS',?)",
                    operationId, mapped.userId(), digest, mapped.version());
            return new Result("SUCCESS", mapped.userId(), mapped.version());
        }));
    }

    /** 同名原生账号不得被首次 ERP 认证接管。 */
    private boolean existsNative(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mxk_userinfo WHERE username=?", Integer.class, name);
        return count != null && count > 0;
    }

    /** 两库登记的稳定身份必须一致，不能用同名账号或残留操作号替代。 */
    private void checkSourceMapping(Mapping mapping) {
        source.checkMapping(mapping.rowId(), settings.sourceId(), mapping.accountId(), mapping.userId(),
                mapping.username(), mapping.operationId());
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
        if (rows.size() > 1) throw new ErpAuthenticationException("AMBIGUOUS_IDENTITY");
        if (!rows.isEmpty()) {
            String actualSource = jdbc.queryForObject("SELECT source_id FROM mxk_voion_migration WHERE user_id=?", String.class, rows.getFirst().userId());
            if (!settings.sourceId().equals(actualSource)) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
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
    /** 未提供的资料不参与覆盖，已提供值沿用现有字段长度限制。 */
    private static String optionalField(String value, int length) {
        return value == null || value.isBlank() ? null : bounded(value, length);
    }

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

    /** 浏览器的受限改密策略与 ERP 使用同一 UTC 元数据；旧来源继续原策略。 */
    @Override public PasswordState passwordState(String userId) {
        if(!workflowEnrolled()) return null;
        Mapping mapping=mapping("user_id=? AND inst_id=?",userId,settings.instId());
        return mapping==null || !"COMPLETE".equals(mapping.phase())?null:workflowState(mapping.username()).passwordState();
    }

    /** 当前数据库是否已显式绑定本来源；旧来源保留兼容，V2 来源禁止旧协议绕过。 */
    public boolean workflowEnrolled() {
        String[] id=source.sourceIdentity();
        if(id!=null && !settings.sourceId().equals(id[0]))throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        return id!=null;
    }

    /** 在服务身份校验后绑定请求来源及完整永久身份，不能仅比较用户名。 */
    public void requireWorkflowIdentity(String sourceId,String instance,Long rowId,String accountId,String userId,String username,boolean complete) {
        String[] registered=source.sourceIdentity();
        if(registered==null || !settings.sourceId().equals(sourceId) || !sourceId.equals(registered[0])
                || instance==null || !registered[1].equalsIgnoreCase(instance)) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        if(username==null) {if(complete)throw new ErpAuthenticationException("INVALID_REQUEST");return;}
        SqlServerErpRepository.Account candidate=source.find(username);
        if(candidate==null || rowId==null || candidate.rowId()!=rowId) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        if(complete) {
            Mapping mapping=bySource(rowId);
            if(mapping==null || !mapping.accountId().equalsIgnoreCase(accountId==null?"":accountId)
                    || !mapping.userId().equals(userId)) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            checkSourceMapping(mapping);
        }
    }

    /** 首次迁移后再次在同一身份锁内证明当前密码和版本，不能拼接另一次改密的状态。 */
    public Result authenticateWorkflow(String username,String password,String operationId) {
        requirePasswordOnlyBridgeAllowed(username);
        Result migrated=authenticateOrMigrate(username,password,operationId);
        return verifyWorkflow(migrated.username(),password);
    }

    /** 仅限制没有第二因素证明的 ERP 桥；不改变已认证浏览器的原生改密能力。 */
    public void requirePasswordOnlyBridgeAllowed(String username) {
        Mapping mapping=byName(username);
        if(mapping!=null) {
            Integer factor=jdbc.queryForObject("SELECT authntype FROM mxk_userinfo WHERE id=?",Integer.class,mapping.userId());
            if(factor==null || factor!=0)throw new ErpAuthenticationException("MFA_UNSUPPORTED");
        }
    }

    /** 已完成密码证明后返回结构化限制；该结果尚未包含 ERP 业务会话。 */
    public Result verifyWorkflow(String username,String password) {
        Mapping mapping=byName(username);
        if(mapping==null || !"COMPLETE".equals(mapping.phase()))throw new ErpAuthenticationException("MIGRATION_PENDING");
        // 密码证明与返回版本必须在同一身份锁内，防止旧密码证明被拼上并发改密后的新版本。
        return withLock("source:"+mapping.rowId(),()->{requirePasswordOnlyBridgeAllowed(username);verifyCompleted(bySource(mapping.rowId()),password);requirePasswordOnlyBridgeAllowed(username);return workflowState(username);});
    }

    /** 当前状态查询仅供可信 ERP 服务显示和对账，不能作为用户登录证明。 */
    public Result workflowState(String username) {
        Mapping m=byName(username);
        if(m==null || !"COMPLETE".equals(m.phase())) throw new ErpAuthenticationException("MIGRATION_PENDING");
        checkSourceMapping(m);checkFederatedUser(m);source.checkActive(source.findById(m.rowId()));checkAttempts(m.username());
        Map<String,Object> row=jdbc.queryForMap("SELECT DATE_FORMAT(m.password_changed_at,'%Y-%m-%dT%H:%i:%s.%fZ') password_changed_at,m.password_time_origin,m.last_password_operation_id,u.passwordsettype,o.action_type FROM mxk_voion_migration m JOIN mxk_userinfo u ON u.id=m.user_id LEFT JOIN mxk_voion_operation o ON o.operation_id=m.last_password_operation_id WHERE m.user_id=?",m.userId());
        // 数据库直接格式化 UTC，避免驱动返回 LocalDateTime/Timestamp 及 JVM 时区差异。
        String timestamp=(String)row.get("password_changed_at");
        Instant changed=timestamp==null?null:Instant.parse(timestamp);
        Instant now=Instant.parse(jdbc.queryForObject("SELECT DATE_FORMAT(UTC_TIMESTAMP(3),'%Y-%m-%dT%H:%i:%s.%fZ')",String.class));
        boolean known=changed!=null && !"UNKNOWN".equals(row.get("password_time_origin"));
        PasswordState state=PasswordStateEvaluator.evaluate(policy.getPasswordPolicy().getExpiration(),changed,known,"RESET".equals(row.get("action_type")) && ((Number)row.get("passwordsettype")).intValue()!=0?2:((Number)row.get("passwordsettype")).intValue(),now);
        String[] origin=source.sourceIdentity();
        return new Result(state.requiresChange()?"CHANGE_REQUIRED":"SUCCESS",m.userId(),m.version(),m.username(),m.phase(),settings.sourceId(),origin[1],m.rowId(),m.accountId(),state,null,(String)row.get("last_password_operation_id"));
    }

    /** V2 普通改密仍验证旧密码；幂等历史结果必须由随后新密码验证重新授权登录。 */
    public Result changeWorkflow(String username,String oldPassword,String newPassword,String action,String operation,long version) {
        if(!"RESET".equals(action))requirePasswordOnlyBridgeAllowed(username);
        Result result=changeInternal(username,oldPassword,newPassword,!"CHANGE".equals(action),operation,version,true,action);
        return workflowOperation(username,operation).withCode(result.code());
    }

    /** 查询原操作的不可变回执；不读取当前密码，也不授予登录权限。 */
    public Result workflowOperation(String username,String operation) {
        Mapping mapping=byName(username);
        var rows=jdbc.queryForList("SELECT credential_version,DATE_FORMAT(password_changed_at,'%Y-%m-%dT%H:%i:%s.%fZ') changed_at FROM mxk_voion_password_event WHERE operation_id=? AND source_id=? AND user_id=?",operation,settings.sourceId(),mapping.userId());
        if(rows.isEmpty()) return new Result("OPERATION_NOT_FOUND",null,0);
        var row=rows.getFirst();
        var state=new PasswordState("NORMAL",Instant.parse((String)row.get("changed_at")),null,true);
        return new Result("SUCCESS",mapping.userId(),((Number)row.get("credential_version")).longValue(),mapping.username(),mapping.phase(),settings.sourceId(),source.sourceIdentity()[1],mapping.rowId(),mapping.accountId(),state,null,operation);
    }

    /** 管理与并发控制专用身份版本，不构成当前用户的密码证明。 */
    public Result workflowVersion(String username) {
        Mapping mapping=byName(username);
        if(mapping==null || !"COMPLETE".equals(mapping.phase()))return new Result("MIGRATION_PENDING",null,0);
        checkSourceMapping(mapping);
        return new Result("SUCCESS",mapping.userId(),mapping.version(),mapping.username(),mapping.phase(),settings.sourceId(),source.sourceIdentity()[1],mapping.rowId(),mapping.accountId(),null,null);
    }

    /** 返回权威密码周期元数据；没有密码证明与业务登录能力。 */
    public Result workflowPolicy() {
        var state=PasswordStateEvaluator.evaluate(policy.getPasswordPolicy().getExpiration(),null,false,0,Instant.now());
        return new Result("POLICY",null,0,null,null,settings.sourceId(),source.sourceIdentity()[1],null,null,state,null);
    }

    /** 按来源返回自包含事件；重复投递由 ERP inbox 去重。 */
    public Result passwordEvents() {
        List<Map<String,Object>> events=jdbc.queryForList("SELECT event_id,operation_id,source_id,source_instance_id,source_row_id,account_id,user_id,username,credential_version,DATE_FORMAT(password_changed_at,'%Y-%m-%dT%H:%i:%s.%fZ') password_changed_at,password_time_origin,action_type FROM mxk_voion_password_event WHERE source_id=? AND source_instance_id=? AND acknowledged_at IS NULL ORDER BY created_at,event_id LIMIT 100",settings.sourceId(),source.sourceIdentity()[1]);
        // 序列化为明确的 UTC 字符串，不能让浏览器或 JVM 默认时区解释 DATETIME。

        return new Result("EVENTS",null,0,null,null,settings.sourceId(),source.sourceIdentity()[1],null,null,null,events);
    }

    /** 只确认本来源事件；ERP 必须在本地提交后调用。 */
    public Result acknowledgeEvents(List<String> ids) {
        if(ids==null || ids.size()>100) throw new ErpAuthenticationException("INVALID_REQUEST");
        return transactions.execute(status->{
            for(String id:ids) {
                UUID.fromString(id);
                Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM mxk_voion_password_event WHERE source_id=? AND source_instance_id=? AND event_id=?",Integer.class,settings.sourceId(),source.sourceIdentity()[1],id);
                if(count==null || count!=1)throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                jdbc.update("UPDATE mxk_voion_password_event SET acknowledged_at=UTC_TIMESTAMP(3) WHERE source_id=? AND event_id=?",settings.sourceId(),id);
            }
            return new Result("ACKNOWLEDGED",null,0);
        });
    }

    /** 使用长度编码绑定密码字段，避免换行或空值造成不同请求具有相同摘要。 */
    private String fingerprint(String action,String username,long version,String oldPassword,String newPassword) {
        try {
            var bytes=new java.io.ByteArrayOutputStream();var out=new java.io.DataOutputStream(bytes);
            for(String part:new String[]{"VOION_PASSWORD_CHANGE_V2",settings.sourceId(),workflowEnrolled()?source.sourceIdentity()[1]:null,byName(username).accountId(),byName(username).userId(),action,username,Long.toString(version),oldPassword,newPassword}) {
                if(part==null) out.writeInt(-1);else {byte[] value=part.getBytes(StandardCharsets.UTF_8);out.writeInt(value.length);out.write(value);}
            }
            return ErpServiceSignature.sign(settings.bridgeSecret(),java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()));
        } catch(java.io.IOException ex) {throw new IllegalStateException(ex);}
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
     * 可信目录允许更新的员工资料。
     * @param displayName 显示名称。
     * @param jobTitle 职务。
     * @param departmentId 已同步的 MaxKey 部门 ID。
     * @param department 部门名称。
     * @param previousUserId 已存在的历史同步目标，首次同步为空。
     */
    public record DirectoryProfile(String displayName, String jobTitle, String departmentId, String department,
            String previousUserId) { }

    /**
     * 单个成员的只读身份核对结果。
     * @param code 建档就绪、已托管或需要处理的原因。
     * @param userId 已确认的托管用户 ID，无法确认时为空。
     */
    public record DirectoryAssessment(String code, String userId) { }

    /**
     * 内部认证协议结果。
     * @param code 稳定结果码。
     * @param userId 已验证的 MaxKey 用户标识。
     * @param credentialVersion 当前凭据版本。
     * @param username 规范用户名。
     * @param migrationState 当前迁移状态。
     * @param sourceId 永久 ERP 来源标识。
     * @param sourceInstanceId 来源数据库实例 GUID。
     * @param sourceRowId ERP 永久人员来源行。
     * @param accountId 永久账号 GUID。
     * @param passwordState 当前密码策略状态或操作回执。
     * @param events 本来源的元数据事件批次。
     * @param passwordOperationId 该凭据版本对应的真实改密操作号，不是本次登录号。
     */
    public record Result(String code, String userId, long credentialVersion, String username, String migrationState,
            String sourceId, String sourceInstanceId, Long sourceRowId, String accountId,
            PasswordState passwordState, List<Map<String,Object>> events, String passwordOperationId) {
        /** 保持非密码动作和旧调用兼容；缺少真实改密操作号不能形成 V2 正常登录证明。 */
        public Result(String code,String userId,long version,String username,String migrationState,String sourceId,
                String sourceInstanceId,Long sourceRowId,String accountId,PasswordState state,List<Map<String,Object>> events) {
            this(code,userId,version,username,migrationState,sourceId,sourceInstanceId,sourceRowId,accountId,state,events,null);
        }
        /** 保留旧调用的源代码兼容，不把缺省字段当作 V2 身份。 */
        public Result(String code,String userId,long version,String username,String migrationState) {
            this(code,userId,version,username,migrationState,null,null,null,null,null,null);
        }
        /** 仅改变协议结果码，保持已核实身份/状态快照。 */
        public Result withCode(String nextCode) {
            return new Result(nextCode,userId,credentialVersion,username,migrationState,sourceId,sourceInstanceId,sourceRowId,accountId,passwordState,events,passwordOperationId);
        }
        /** 构造已经完成验证的身份结果。 */
        public Result(String code, String userId, long credentialVersion, String username) {
            this(code, userId, credentialVersion, username, "SUCCESS".equals(code) ? "COMPLETE" : null);
        }
        /** 保持既有桥接动作的构造兼容；这些动作不需要重复返回规范用户名。 */
        public Result(String code, String userId, long credentialVersion) {
            this(code, userId, credentialVersion, null, null);
        }
    }
}
