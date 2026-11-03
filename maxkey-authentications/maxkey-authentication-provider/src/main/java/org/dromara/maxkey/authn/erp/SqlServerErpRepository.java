package org.dromara.maxkey.authn.erp;

import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 访问已明确配置的 ERP 来源，认证读取业务账号，首次迁移只写独立登记表。 */
public final class SqlServerErpRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /**
     * 创建默认仅允许本地隔离数据库的 SQL Server 访问能力。
     * @param dataSource 本地隔离 SQL Server 数据源。
     */
    public SqlServerErpRepository(DataSource dataSource) {
        this(dataSource, "ERPDATANEW_LOCAL");
    }

    /**
     * 创建指定来源的访问能力，并核对实际数据库身份，不更换 MaxKey 主数据源。
     * @param dataSource 独立的 ERP SQL Server 数据源。
     * @param expectedDatabase 已批准的数据库名称，不能从查询结果推断。
     */
    public SqlServerErpRepository(DataSource dataSource, String expectedDatabase) {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(5);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        if (expectedDatabase == null || expectedDatabase.isBlank()
                || !expectedDatabase.equals(jdbc.queryForObject("SELECT DB_NAME()", String.class))) {
            throw new IllegalArgumentException("ERP database identity does not match the configured expected database");
        }
        // 启用前即核对正式登记表可读，避免直到真实用户首登时才发现缺少初始化结构。
        jdbc.queryForList("SELECT TOP (0) source_id,source_row_id,account_id,maxkey_user_id,user_name,operation_id,"
                + "migration_state,completed_at FROM dbo.voion_maxkey_migration");
    }

    /**
     * 查找精确用户名，只有未找到时才使用唯一工号；歧义必须失败。
     * @param name 用户输入的登录名称。
     * @return 来源账号或 null。
     */
    public Account find(String name) {
        List<Account> exact = query("user_name = ?", name);
        if (!exact.isEmpty()) return unique(exact);
        return unique(query("idno = ?", name));
    }

    /**
     * 为企业身份认证只查唯一登录名；工号、手机号和姓名不能作为自动绑定的回退条件。
     * @param username 已由可信身份提供者验证的成员账号。
     * @return 唯一的 ERP 登录账号，不存在时返回 null。
     */
    public Account findByUsername(String username) {
        return unique(query("user_name = ?", username));
    }

    /**
     * 按来源行检查当前有效性，防止账号停用或重建继承已迁移身份。
     * @param rowId 来源行标识。
     * @return 唯一的来源账号。
     */
    public Account findById(long rowId) { return unique(query("autokey = ?", rowId)); }

    /**
     * 核对 ERP 当前状态和仍有效的锁定，不借迁移解除旧锁。
     * @param account 来源账号。
     */
    public void checkActive(Account account) {
        if (account == null) throw new ErpAuthenticationException("ACCOUNT_NOT_FOUND");
        if (!"Y".equalsIgnoreCase(account.active()) || "Y".equalsIgnoreCase(account.deleted())) {
            throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
        }
        Integer locks = jdbc.queryForObject("SELECT COUNT(*) FROM dbo.sys_account_lockout "
                + "WHERE user_name=? AND is_locked=1 AND (unlock_time IS NULL OR unlock_time>GETDATE())",
                Integer.class, account.username());
        if (locks != null && locks > 0) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
    }

    /**
     * 在短事务中再次核对来源凭据，并幂等提交 ERP 迁移标记。
     * @param expected 认证时的来源快照。
     * @param sourceId 来源环境标识。
     * @param accountId 永久身份。
     * @param userId MaxKey 用户标识。
     * @param operationId 本次迁移的幂等标识。
     */
    public void complete(Account expected, String sourceId, String accountId, String userId, String operationId) {
        transactions.executeWithoutResult(status -> {
            // SQL 行锁覆盖最终凭据检查和标记写入，写保护触发器随后阻止旧密码写回。
            List<Account> locked = jdbc.query(select("WITH (UPDLOCK,HOLDLOCK)") + " WHERE autokey=?",
                    (rs, n) -> read(rs), expected.rowId());
            Account current = unique(locked);
            checkActive(current);
            List<String> existing = jdbc.queryForList("SELECT operation_id FROM dbo.voion_maxkey_migration "
                    + "WITH (UPDLOCK,HOLDLOCK) WHERE source_id=? AND source_row_id=?", String.class,
                    sourceId, expected.rowId());
            if (!existing.isEmpty()) {
                checkMapping(expected.rowId(), sourceId, accountId, userId, expected.username(), operationId);
                return;
            }
            if (!Objects.equals(expected.passwordHash(), current.passwordHash())
                    || !expected.username().equals(current.username())) {
                throw new ErpAuthenticationException("VERSION_CONFLICT");
            }
            jdbc.update("INSERT INTO dbo.voion_maxkey_migration "
                    + "(source_id,source_row_id,account_id,maxkey_user_id,user_name,operation_id,migration_state) "
                    + "VALUES (?,?,CONVERT(uniqueidentifier,?),?,?,CONVERT(uniqueidentifier,?),'COMPLETE')",
                    sourceId, expected.rowId(), accountId, userId, current.username(), operationId);
        });
    }

    /**
     * 校验两库稳定身份的完整对应关系；迁移登记丢失或被替换时拒绝认证。
     * @param rowId 永久来源行标识。
     * @param sourceId 已配置的来源环境。
     * @param accountId 永久身份 GUID。
     * @param userId MaxKey 用户 ID。
     * @param username 规范用户名。
     * @param operationId 首次迁移操作号。
     */
    public void checkMapping(long rowId, String sourceId, String accountId, String userId, String username, String operationId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM dbo.voion_maxkey_migration "
                + "WHERE source_id=? AND source_row_id=? AND account_id=CONVERT(uniqueidentifier,?) "
                + "AND maxkey_user_id=? AND user_name=? AND operation_id=CONVERT(uniqueidentifier,?) AND migration_state='COMPLETE'",
                Integer.class, sourceId, rowId, accountId, userId, username, operationId);
        if (count == null || count != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
    }

    /** 只拼接类内固定条件，所有输入通过 JDBC 参数传递。 */
    private List<Account> query(String predicate, Object value) {
        return jdbc.query(select("") + " WHERE " + predicate, (rs, n) -> read(rs), value);
    }

    /** 返回最小身份投影，避免读取与迁移无关的业务资料。 */
    private static String select(String lock) {
        return "SELECT autokey,user_name,idno,name_desc,valid,delmark,custflag,companyid,pwd,email,mobile,user_group "
                + "FROM dbo.pass_hd " + lock;
    }

    /** 从参数化查询构造来源账号，不生成包含密码的诊断文本。 */
    private static Account read(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Account(rs.getLong("autokey"), rs.getString("user_name").trim(), rs.getString("idno"),
                rs.getString("name_desc"), rs.getString("valid"), rs.getString("delmark"), rs.getString("custflag"),
                rs.getString("companyid"), rs.getString("pwd"), rs.getString("email"), rs.getString("mobile"),
                rs.getString("user_group"));
    }

    /** 多个候选或重复来源行一律拒绝，不猜测用户意图。 */
    private static Account unique(List<Account> accounts) {
        if (accounts.size() > 1) throw new ErpAuthenticationException("AMBIGUOUS_IDENTITY");
        return accounts.isEmpty() ? null : accounts.getFirst();
    }

    /**
     * ERP 认证所需的最小快照。
     * @param rowId 来源行标识。
     * @param username 规范用户名。
     * @param employeeNumber 工号。
     * @param displayName 显示名称。
     * @param active 启用标记。
     * @param deleted 删除标记。
     * @param external 外部用户标记。
     * @param company 公司。
     * @param passwordHash 来源验证哈希，仅用于本次验证及提交比较。
     * @param email 邮箱。
     * @param mobile 电话。
     * @param department 部门。
     */
    public record Account(long rowId, String username, String employeeNumber, String displayName, String active,
            String deleted, String external, String company, String passwordHash, String email, String mobile,
            String department) {
        /** 来源快照的诊断文本始终脱敏。 */
        @Override public String toString() { return "ErpAccount[credentials=redacted]"; }
    }
}
