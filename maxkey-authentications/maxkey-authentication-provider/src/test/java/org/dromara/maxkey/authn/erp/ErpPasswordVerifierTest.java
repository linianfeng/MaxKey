package org.dromara.maxkey.authn.erp;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** 验证历史密码兼容，不使用任何实际用户凭据。 */
class ErpPasswordVerifierTest {
    /** 标准外部实现生成的向量必须被 ERP 兼容验证器接受。 */
    @Test
    void acceptsHistoricalPasswordsWithoutAcceptingTheHashAsPassword() {
        assertTrue(ErpPasswordVerifier.matches("MigrationTest42!", "db8063745934b5444f90734e91a78b91"));
        assertFalse(ErpPasswordVerifier.matches("db8063745934b5444f90734e91a78b91", "db8063745934b5444f90734e91a78b91"));
        assertFalse(ErpPasswordVerifier.matches("wrong", "unsupported"));
        assertTrue(ErpPasswordVerifier.matches("MigrationTest42!", "VeX5BaySKDZ7B7WQN4qU2xeTFc0="));
        assertTrue(ErpPasswordVerifier.matches("MigrationTest42!", "$2b$11$CluoriBRbq5xaT1A9Uz9lumGqnv1bJ/XkXXLQhXA..u2SRWeVhsSO"));
        assertFalse(ErpPasswordVerifier.matches("MigrationTest42! ", "VeX5BaySKDZ7B7WQN4qU2xeTFc0="));
    }
}
