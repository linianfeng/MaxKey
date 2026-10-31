package org.dromara.maxkey.authn.erp;

import org.springframework.security.core.AuthenticationException;

/** 可映射为旧 ERP 契约的结构化认证失败，不携带凭据或底层连接信息。 */
public final class ErpAuthenticationException extends AuthenticationException {
    private final String code;

    /**
     * 创建带稳定错误码的认证异常。
     * @param code 稳定的协议结果码。
     */
    public ErpAuthenticationException(String code) {
        super("ERP authentication: " + code);
        this.code = code;
    }

    /** @return 可审计的协议结果码。 */
    public String getCode() { return code; }
}
