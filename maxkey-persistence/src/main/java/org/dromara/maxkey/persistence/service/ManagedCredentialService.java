package org.dromara.maxkey.persistence.service;

import org.dromara.maxkey.entity.ChangePassword;

/** 托管凭据的可选扩展，使所有既有改密入口共享同一写入规则。 */
public interface ManagedCredentialService {
    /**
     * 识别是否属于托管账号。
     * @param userId MaxKey 用户标识，可为空。
     * @param username 规范用户名，可为空。
     * @return 属于托管账号时返回 true。
     */
    boolean manages(String userId, String username);

    /**
     * 返回本身份的统一密码限制；不支持或旧来源返回空，由入口继续原策略。
     * @param userId 当前已证明的用户标识。
     * @return 不含密码的限制状态。
     */
    default org.dromara.maxkey.entity.PasswordState passwordState(String userId) { return null; }

    /**
     * 写入托管账号密码；调用方仍负责原入口的会话和操作权限验证。
     * @param change 已授权的密码操作。
     * @param requireOldPassword 是否还需要验证旧密码。
     * @param validatePolicy 是否执行改密策略。
     * @return 操作完成时返回 true。
     */
    boolean changePassword(ChangePassword change, boolean requireOldPassword, boolean validatePolicy);
}
