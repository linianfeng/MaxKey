package org.dromara.maxkey.authn.erp;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 验证正式迁移范围及默认目标保护，不连接真实 ERP。 */
class ErpMigrationSettingsTest {
    /** 白名单比较兼容 ERP 现有的小写用户名，但不放行其他账号。 */
    @Test
    void allowlistMatchesCaseInsensitively() {
        ErpMigrationSettings settings = new ErpMigrationSettings("test", "1", Set.of("SUPPLIER.A"),
                "normal-key-".repeat(4), "reset-key-".repeat(4));
        assertTrue(settings.allowsUser("supplier.a"));
        assertFalse(settings.allowsUser("other"));
    }

    /** 明确配置星号时支持全量迁移，空账号仍不放行。 */
    @Test
    void wildcardAllowsNamedAccountsOnly() {
        ErpMigrationSettings settings = new ErpMigrationSettings("test", "1", Set.of("*"),
                "normal-key-".repeat(4), "reset-key-".repeat(4));
        assertTrue(settings.allowsUser("50125"));
        assertTrue(settings.allowsUser("supplier.a"));
        assertFalse(settings.allowsUser(null));
        assertFalse(settings.allowsUser(" "));
    }

    /** 连接 URL 与批准主机不一致时，在任何 SQL 连接发生前拒绝。 */
    @Test
    void unexpectedHostIsRejectedBeforeConnecting() {
        assertThrows(IllegalArgumentException.class, () -> new ErpMigrationConfiguration().sqlServerErpRepository(
                "jdbc:sqlserver://unapproved:1433;databaseName=ERPDATANEW", "test", "test",
                "192.168.8.125", "ERPDATANEW"));
    }
}
