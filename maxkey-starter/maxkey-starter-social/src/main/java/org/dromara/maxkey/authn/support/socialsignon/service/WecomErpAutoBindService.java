package org.dromara.maxkey.authn.support.socialsignon.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.authn.erp.ErpMigrationService;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.entity.SocialsProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 企业微信自动关联入口，只接受已完成服务端 OAuth 校验的指定企业成员身份。 */
public class WecomErpAutoBindService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectProvider<ErpMigrationService> migration;
    private final boolean enabled;
    private final String corpId;
    private final String agentId;
    private final String instId;

    /**
     * 创建自动关联能力；开关默认关闭，启用时必须明确绑定企业、应用和机构。
     * @param jdbc MaxKey 主身份库。
     * @param migration ERP 托管身份能力，关闭 ERP 集成时可以不存在。
     * @param enabled 是否开放企业微信自动关联。
     * @param corpId 明确批准的企业 ID。
     * @param agentId 明确批准的自建应用 ID。
     * @param instId 明确批准的机构。
     */
    public WecomErpAutoBindService(JdbcTemplate jdbc, ObjectProvider<ErpMigrationService> migration,
            boolean enabled, String corpId, String agentId, String instId) {
        if (enabled && (corpId.isBlank() || agentId.isBlank() || instId.isBlank())) {
            throw new IllegalArgumentException("WeCom auto binding requires an explicit corporation, application and institution");
        }
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        this.migration = migration;
        this.enabled = enabled;
        this.corpId = corpId;
        this.agentId = agentId;
        this.instId = instId;
    }

    /**
     * 判断该提供者是否由 ERP 自动关联策略管理。
     * @param provider 登录提供者标识。
     * @return 已启用且属于企业微信时为 true。
     */
    public boolean applies(String provider) {
        return enabled && "workweixin".equalsIgnoreCase(provider);
    }

    /**
     * 按平台已有企业微信绑定解析登录身份，不查询或建立 ERP 托管关系。
     * 企业微信认证与 ERP 凭据迁移属于不同流程；应用授权仍由原有授权入口处理。
     * @param verified 服务端 OAuth 校验得到的企业微信身份。
     * @param provider 本次授权使用的企业、应用和机构配置。
     * @return 唯一有效的平台绑定；尚未绑定时返回 null，由原流程提示完成平台绑定。
     */
    public SocialsAssociate resolveBoundIdentity(SocialsAssociate verified, SocialsProvider provider) {
        validateProvider(verified, provider);
        if (verified.getSocialUserId() == null || verified.getSocialUserId().isBlank()) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
        List<Map<String, Object>> bindings = jdbc.queryForList(
                "SELECT s.id,s.userid,s.username,s.socialuserid,s.instid,s.exattribute,"
                + "u.username AS target_username,u.instid AS target_instid,u.status,u.islocked "
                + "FROM mxk_socials_associate s LEFT JOIN mxk_userinfo u ON u.id=s.userid "
                + "WHERE s.instid=? AND s.provider='workweixin' AND s.socialuserid=?",
                instId, verified.getSocialUserId());
        if (bindings.isEmpty()) return null;
        if (bindings.size() != 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        Map<String, Object> binding = bindings.getFirst();
        String username = (String) binding.get("target_username");
        // 只信任持久化绑定的目标 ID，不用成员号、手机号或邮箱重新匹配另一个账号。
        if (username == null || !instId.equals(binding.get("target_instid"))
                || !username.equalsIgnoreCase((String) binding.get("username"))) {
            throw new ErpAuthenticationException("IDENTITY_CONFLICT");
        }
        if (((Number) binding.get("status")).intValue() != 1) {
            throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
        }
        if (((Number) binding.get("islocked")).intValue() != 1) {
            throw new ErpAuthenticationException("ACCOUNT_LOCKED");
        }
        verified.setId((String) binding.get("id"));
        verified.setUserId((String) binding.get("userid"));
        verified.setUsername(username);
        verified.setExAttribute((String) binding.get("exattribute"));
        return verified;
    }

    /**
     * 优先复用平台已有绑定，首次登录缺少绑定时再自动建立 ERP 托管身份。
     * 先查绑定可避免 ERP 暂时不可用时影响已开通的用户；自动建档只使用服务端 OAuth 已核验的成员 UserId。
     * @param verified 服务端 OAuth 校验得到的企业微信身份。
     * @param provider 本次授权使用的企业、应用和机构配置。
     * @return 已有或新建的唯一企业微信关联。
     */
    public SocialsAssociate resolveOrBindIdentity(SocialsAssociate verified, SocialsProvider provider) {
        SocialsAssociate bound = resolveBoundIdentity(verified, provider);
        return bound != null ? bound : bindVerified(verified, provider);
    }

    /** 校验已批准的 OAuth 企业、应用及机构，登录与遗留 ERP 建档共用此来源边界。 */
    private void validateProvider(SocialsAssociate verified, SocialsProvider provider) {
        if (verified == null || !applies(verified.getProvider()) || provider == null
                || !instId.equals(verified.getInstId()) || !instId.equals(provider.getInstId())
                || !"workweixin".equalsIgnoreCase(provider.getProvider())
                || !corpId.equals(provider.getClientId()) || !agentId.equals(provider.getAgentId())) {
            throw new ErpAuthenticationException("NOT_ALLOWED");
        }
    }

    /**
     * 自动建立或复用唯一 ERP 身份与第三方关联；已有手工关联也必须重新核对来源状态。
     * @param verified 服务端 OAuth 回调验证得到的身份，不得由客户端绑定参数构造。
     * @param provider 本次 OAuth 使用的服务端提供者配置。
     * @return 唯一且已持久化的账号关联。
     */
    public SocialsAssociate bindVerified(SocialsAssociate verified, SocialsProvider provider) {
        validateProvider(verified, provider);
        ErpMigrationService identities = migration.getIfAvailable();
        if (identities == null) throw new ErpAuthenticationException("SERVICE_UNAVAILABLE");
        ErpMigrationService.FederatedIdentity identity = identities.authenticateFederated(instId, verified.getSocialUserId());
        return transactions.execute(status -> {
            // 同一用户行的事务锁串行化首次关联；两个不同 UserId 也不能抢占同一个目标身份。
            jdbc.queryForObject("SELECT id FROM mxk_userinfo WHERE id=? AND instid=? FOR UPDATE", String.class,
                    identity.userId(), instId);
            List<Map<String,Object>> existing = jdbc.queryForList("SELECT id,userid,username,socialuserid FROM mxk_socials_associate "
                    + "WHERE instid=? AND provider='workweixin' AND (socialuserid=? OR userid=?) FOR UPDATE",
                    instId, verified.getSocialUserId(), identity.userId());
            if (existing.size() > 1) throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            String id;
            String provenance = "VOION_ERP_WECOM:" + corpId;
            if (existing.isEmpty()) {
                id = UUID.randomUUID().toString();
                jdbc.update("INSERT INTO mxk_socials_associate(id,userid,username,provider,socialuserid,exattribute,instid) "
                        + "VALUES (?,?,?,'workweixin',?,?,?)", id, identity.userId(), identity.username(),
                        verified.getSocialUserId(), provenance, instId);
            } else {
                Map<String,Object> row = existing.getFirst();
                // 不覆盖指向其他账号的旧关联，避免把管理员或其他员工的身份合并进来。
                if (!identity.userId().equals(row.get("userid"))
                        || !identity.username().equalsIgnoreCase((String)row.get("username"))
                        || !verified.getSocialUserId().equalsIgnoreCase((String)row.get("socialuserid"))) {
                    throw new ErpAuthenticationException("IDENTITY_CONFLICT");
                }
                id = (String)row.get("id");
                jdbc.update("UPDATE mxk_socials_associate SET exattribute=?,updateddate=CURRENT_TIMESTAMP WHERE id=?",
                        provenance, id);
            }
            verified.setId(id);
            verified.setUserId(identity.userId());
            verified.setUsername(identity.username());
            verified.setExAttribute(provenance);
            return verified;
        });
    }
}
