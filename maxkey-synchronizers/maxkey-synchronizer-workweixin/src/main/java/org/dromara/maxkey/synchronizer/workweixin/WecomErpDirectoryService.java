package org.dromara.maxkey.synchronizer.workweixin;

import java.util.List;
import java.util.UUID;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.authn.erp.ErpMigrationService;
import org.dromara.maxkey.entity.Synchronizers;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 将已批准的企业微信目录任务接入 ERP 托管身份，管理同步关系和只读对账。 */
@Service
public class WecomErpDirectoryService {
    private static final String SERVICE = "workweixinSynchronizerService";
    private static final String PAUSED_SERVICE = "workweixinPausedForErpReconciliation";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectProvider<ErpMigrationService> migration;
    private final boolean enabled;
    private final String instId;
    private final String corpId;

    /**
     * 使用与登录端相同的 ERP 机构和企业范围。
     * @param jdbc MaxKey 主身份库。
     * @param migration 当前实例的 ERP 托管服务。
     * @param enabled 企业微信 ERP 自动关联开关。
     * @param instId 已批准的 ERP 机构。
     * @param corpId 已批准的企业微信企业。
     */
    public WecomErpDirectoryService(JdbcTemplate jdbc, ObjectProvider<ErpMigrationService> migration,
            @Value("${maxkey.voion.erp.wecom-autobind.enabled:false}") boolean enabled,
            @Value("${maxkey.voion.erp.inst-id:1}") String instId,
            @Value("${maxkey.voion.erp.wecom-autobind.corp-id:}") String corpId) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        this.migration = migration;
        this.enabled = enabled;
        this.instId = instId;
        this.corpId = corpId;
    }

    /**
     * 判断任务是否走 ERP 托管流程。同一机构的错误企业配置会拒绝运行，避免回退创建普通用户。
     * @param job 已从管理端或调度器读取的同步任务。
     * @return 该任务是否必须使用 ERP 托管建档。
     */
    public boolean manages(Synchronizers job) {
        if (!enabled || !instId.equals(job.getInstId())) return false;
        if (!SERVICE.equals(job.getService())) throw new ErpAuthenticationException("NOT_ALLOWED");
        requireErp(job);
        return true;
    }

    /**
     * 建档或更新已核验的 ERP 用户并记录来源关系。此入口不建立企微登录绑定。
     * @param job 从可信配置读取的企微任务。
     * @param wecomUserId 该任务从成员接口取得的 UserId。
     * @param profile 本次成员的资料，只有 ERP 白名单字段会写入。
     */
    public void synchronize(Synchronizers job, String wecomUserId, UserInfo profile) {
        if (!SERVICE.equals(job.getService())) throw new ErpAuthenticationException("NOT_ALLOWED");
        var identities = requireErp(job);
        String previous = previousTarget(job, wecomUserId);
        var identity = identities.synchronizeDirectoryMember(instId, wecomUserId,
                new ErpMigrationService.DirectoryProfile(profile.getDisplayName(), profile.getJobTitle(),
                        profile.getDepartmentId(), profile.getDepartment(), previous));
        // 建档已提交后再写关系。同一用户行锁串行化重复同步，失败可重试而无需再分配身份。
        transactions.executeWithoutResult(tx -> {
            jdbc.queryForObject("SELECT id FROM mxk_userinfo WHERE id=? AND instid=? AND username=? "
                    + "AND createdby='VOION_ERP' FOR UPDATE", String.class, identity.userId(), instId, identity.username());
            String current = previousTarget(job, wecomUserId);
            if (current == null) {
                jdbc.update("INSERT INTO mxk_synchro_related(id,objectid,objectname,objectDisplayName,objecttype,"
                        + "syncId,syncName,originId,originId2,originname,instId) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        UUID.randomUUID().toString(), identity.userId(), identity.username(), profile.getDisplayName(),
                        UserInfo.CLASS_TYPE, job.getId(), job.getName(), wecomUserId, wecomUserId,
                        profile.getDisplayName(), instId);
            } else if (current.equals(identity.userId())) {
                jdbc.update("UPDATE mxk_synchro_related SET synctime=CURRENT_TIMESTAMP, objectDisplayName="
                        + "COALESCE(NULLIF(?,''),objectDisplayName) WHERE instId=? AND syncId=? AND objecttype=? AND originId=?",
                        profile.getDisplayName(), instId, job.getId(), UserInfo.CLASS_TYPE, wecomUserId);
            } else {
                throw new ErpAuthenticationException("SYNC_TARGET_MISMATCH");
            }
        });
    }

    /**
     * 分页核对已有的用户同步关系。暂停的任务可读，对账不请求企微或写入两库。
     * @param job 当前管理机构的同步任务。
     * @param afterId 上一页返回的游标，首页为空。
     * @param limit 单页上限，允许 1 到 100 条。
     * @return 当前页诊断和下一页游标。
     */
    public ReconciliationPage reconcile(Synchronizers job, String afterId, int limit) {
        if (job == null || (!SERVICE.equals(job.getService()) && !PAUSED_SERVICE.equals(job.getService()))) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("limit");
        var identities = requireErp(job);
        var rows = jdbc.query("SELECT r.id,r.originId,r.objectid,u.status,"
                + "NULLIF(TRIM(u.employeenumber),'') IS NULL AS missing_number,"
                + "EXISTS(SELECT 1 FROM mxk_synchro_related other WHERE other.instId=r.instId AND other.syncId=r.syncId "
                + "AND other.objecttype=r.objecttype AND other.originId=r.originId AND other.id<>r.id) AS duplicate_origin "
                + "FROM mxk_synchro_related r "
                + "LEFT JOIN mxk_userinfo u ON u.id=r.objectid AND u.instid=r.instid "
                + "WHERE r.instid=? AND r.syncId=? AND r.objecttype=? AND r.id>? ORDER BY r.id LIMIT ?",
                (rs, index) -> new SyncTarget(rs.getString("id"), rs.getString("originId"), rs.getString("objectid"),
                        rs.getObject("status", Integer.class), rs.getBoolean("missing_number"), rs.getBoolean("duplicate_origin")),
                instId, job.getId(), UserInfo.CLASS_TYPE, afterId == null ? "" : afterId, limit + 1);
        List<SyncTarget> page = rows.subList(0, Math.min(rows.size(), limit));
        List<ReconciliationRow> results = page.stream().map(row -> {
            var result = row.duplicateOrigin() || row.userId() == null || row.userId().isBlank()
                    ? new ErpMigrationService.DirectoryAssessment("SYNC_TARGET_MISMATCH", null)
                    : identities.reconcileDirectoryMember(instId, row.wecomUserId(), row.userId());
            String code = result.code();
            if ("MANAGED".equals(code) && hasBindingConflict(row.wecomUserId(), result.userId())) {
                code = "SOCIAL_BINDING_CONFLICT";
            }
            return new ReconciliationRow(row.wecomUserId(), row.userId(), row.status(), row.employeeNumberMissing(),
                    code, result.userId());
        }).toList();
        return new ReconciliationPage(results, rows.size() > limit ? page.getLast().id() : null);
    }

    /** 确保目录只在与认证端一致的企业和机构范围内建档或读取对账。 */
    private ErpMigrationService requireErp(Synchronizers job) {
        if (!enabled || !instId.equals(job.getInstId()) || corpId.isBlank() || !corpId.equals(job.getPrincipal())) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        var service = migration.getIfAvailable();
        if (service == null) throw new ErpAuthenticationException("SERVICE_UNAVAILABLE");
        return service;
    }

    /** 使用任务和来源成员固定匹配，重复或不完整的历史记录必须核对。 */
    private String previousTarget(Synchronizers job, String wecomUserId) {
        var targets = jdbc.queryForList("SELECT objectid FROM mxk_synchro_related WHERE instId=? AND syncId=? "
                + "AND objecttype=? AND originId=?", String.class, instId, job.getId(), UserInfo.CLASS_TYPE, wecomUserId);
        if (targets.isEmpty()) return null;
        if (targets.size() != 1 || targets.getFirst() == null || targets.getFirst().isBlank()) {
            throw new ErpAuthenticationException("SYNC_TARGET_MISMATCH");
        }
        return targets.getFirst();
    }

    /** 沿用登录的双向绑定匹配规则。尚未授权、没有绑定的托管用户可以正常首次登录。 */
    private boolean hasBindingConflict(String wecomUserId, String userId) {
        var matches = jdbc.queryForList("SELECT a.userid,a.username,a.socialuserid,u.username AS target_name "
                + "FROM mxk_socials_associate a JOIN mxk_userinfo u ON u.id=? AND u.instid=a.instid "
                + "WHERE a.instid=? AND a.provider='workweixin' AND (a.socialuserid=? OR a.userid=?) LIMIT 2",
                userId, instId, wecomUserId, userId);
        if (matches.isEmpty()) return false;
        var match = matches.getFirst();
        return matches.size() > 1 || !userId.equals(match.get("userid"))
                || !wecomUserId.equalsIgnoreCase((String) match.get("socialuserid"))
                || !((String) match.get("target_name")).equalsIgnoreCase((String) match.get("username"));
    }

    /** 本地同步目标的只读快照。 */
    private record SyncTarget(String id, String wecomUserId, String userId, Integer status, boolean employeeNumberMissing,
            boolean duplicateOrigin) { }

    /**
     * 单条存量用户对账结果。
     * @param wecomUserId 企业微信来源成员 ID。
     * @param syncUserId 同步记录指向的用户 ID。
     * @param status 当前 MaxKey 用户状态，目标缺失时为空。
     * @param employeeNumberMissing 当前用户是否缺少工号。
     * @param code ERP 身份核对结果。
     * @param managedUserId 已核验的 ERP 托管用户 ID。
     */
    public record ReconciliationRow(String wecomUserId, String syncUserId, Integer status,
            boolean employeeNumberMissing, String code, String managedUserId) { }

    /**
     * 存量用户对账分页。
     * @param rows 本页诊断结果。
     * @param nextCursor 下一页起点，末页为空。
     */
    public record ReconciliationPage(List<ReconciliationRow> rows, String nextCursor) { }
}
