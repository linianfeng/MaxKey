package org.dromara.maxkey.authn.erp;

import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.constants.ConstsLoginType;

/** 由服务端核验第三方绑定后创建的受信凭证；保留历史类名，以稳定 ID 避免手机号碰撞。 */
public final class ErpFederatedLoginCredential extends LoginCredential {
    private static final long serialVersionUID = 1L;
    private final String userId;

    /**
     * 创建已完成企业认证及平台绑定核验的登录凭证，不接受用户输入密码。
     * @param userId 已核验的稳定 MaxKey 用户标识。
     * @param username 平台绑定用户的规范登录名。
     * @param instId 已核验的机构。
     */
    public ErpFederatedLoginCredential(String userId, String username, String instId) {
        super(username, "", ConstsLoginType.SOCIALSIGNON);
        this.userId = userId;
        setInstId(instId);
    }

    /** @return 已通过服务端来源校验的用户标识。 */
    public String getUserId() { return userId; }
}
