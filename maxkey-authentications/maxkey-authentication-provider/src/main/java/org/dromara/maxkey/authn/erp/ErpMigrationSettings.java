package org.dromara.maxkey.authn.erp;

import java.util.Locale;
import java.util.Set;

/**
 * ERP 认证配置；凭据只能由外部配置注入。
 * @param sourceId 来源环境及数据库的稳定标识。
 * @param instId MaxKey 所属机构。
 * @param allowedUsers 允许首次迁移的规范用户名，星号表示全部有效来源账号。
 * @param bridgeSecret 普通 ERP 服务调用密钥。
 * @param resetSecret 管理重置专用调用密钥。
 */
public record ErpMigrationSettings(String sourceId, String instId, Set<String> allowedUsers,
        String bridgeSecret, String resetSecret) {
    /** 校验配置并复制白名单，避免运行中被修改。 */
    public ErpMigrationSettings {
        if (sourceId == null || sourceId.isBlank() || instId == null || instId.isBlank()
                || bridgeSecret == null || bridgeSecret.length() < 32
                || resetSecret == null || resetSecret.length() < 32 || bridgeSecret.equals(resetSecret)) {
            throw new IllegalArgumentException("ERP migration identity and two distinct service keys are required");
        }
        allowedUsers = Set.copyOf(allowedUsers);
    }

    /**
     * 按统一大小写规则检查迁移范围；全量开放也继续执行来源状态和密码校验。
     * @param username ERP 返回的真实用户名。
     * @return 是否允许该用户名首次迁移。
     */
    public boolean allowsUser(String username) {
        return username != null && !username.isBlank()
                && (allowedUsers.contains("*") || allowedUsers.contains(username.trim().toUpperCase(Locale.ROOT)));
    }

    /** 配置对象的诊断文本必须隐藏服务密钥。 */
    @Override public String toString() { return "ErpMigrationSettings[credentials=redacted]"; }
}
