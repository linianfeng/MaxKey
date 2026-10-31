package org.dromara.maxkey.authn.erp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.List;
import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.authn.provider.impl.TrustedAuthenticationProvider;
import org.dromara.maxkey.authn.realm.AbstractAuthenticationRealm;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.persistence.service.LoginService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

/** 验证受信会话按已核验 ID 加载身份，不能回退到用户名、手机号或邮箱的混合查询。 */
class ErpFederatedLoginCredentialTest {
    /** 同名手机号不会改变已核验的目标身份。 */
    @Test
    void trustedLoginLoadsVerifiedUserIdOnly() {
        UserInfo user = user();
        Authentication result = provider(user).doAuthenticate(new ErpFederatedLoginCredential("verified-id", "50001", "1"));
        assertSame(user, result.getPrincipal());
    }

    /** 用户在创建会话前被改名或迁到其他机构时，不能继续使用旧的企业认证结果。 */
    @Test
    void trustedLoginRejectsRenamedOrMovedTarget() {
        UserInfo user = user();
        user.setUsername("other-name");
        assertCode("IDENTITY_CONFLICT", user);
        user.setUsername("50001");
        user.setInstId("other");
        assertCode("IDENTITY_CONFLICT", user);
    }

    /** 创建受信会话前再次执行目标停用和锁定检查。 */
    @Test
    void trustedLoginRejectsInactiveAndLockedTargets() {
        UserInfo user = user();
        user.setStatus(0);
        assertCode("ACCOUNT_INACTIVE", user);
        user.setStatus(1);
        user.setIsLocked(0);
        assertCode("ACCOUNT_LOCKED", user);
    }

    /** 构造与绑定结果一致的普通员工身份，不授予任何管理权限。 */
    private UserInfo user() {
        UserInfo user = new UserInfo();
        user.setId("verified-id");
        user.setUsername("50001");
        user.setInstId("1");
        user.setStatus(1);
        user.setIsLocked(1);
        return user;
    }

    /** 仅隔离会话存储和日志输出，使用真实受信认证分支检查身份边界。 */
    private TrustedAuthenticationProvider provider(UserInfo user) {
        LoginService login = (LoginService) Proxy.newProxyInstance(LoginService.class.getClassLoader(),
                new Class<?>[]{LoginService.class}, (proxy, method, args) -> {
                    if ("findById".equals(method.getName())) {
                        assertEquals("verified-id", args[0]);
                        return user;
                    }
                    throw new AssertionError("Unexpected identity lookup: " + method.getName());
                });
        var realm = new AbstractAuthenticationRealm() {
            /** 本测试不接受任何密码验证路径。 */
            @Override public boolean passwordMatches(UserInfo account, String password) { throw new AssertionError(); }
            /** 在线日志不影响身份选择，测试中无需写入数据库。 */
            @Override public boolean insertLoginHistory(UserInfo account, String type, String source, String code, String message) {
                return true;
            }
        };
        ReflectionTestUtils.setField(realm, "loginService", login);
        return new TrustedAuthenticationProvider(realm, new ApplicationConfig(), null) {
            /** 保留最终选择的用户，避免测试依赖会话管理器或浏览器请求。 */
            @Override public UsernamePasswordAuthenticationToken createOnlineTicket(LoginCredential credential, UserInfo account) {
                return new UsernamePasswordAuthenticationToken(account, "", List.of());
            }
        };
    }

    /** 检查结构化拒绝原因，不依赖日志或国际化提示。 */
    private void assertCode(String code, UserInfo user) {
        assertEquals(code, assertThrows(ErpAuthenticationException.class,
                () -> provider(user).doAuthenticate(new ErpFederatedLoginCredential("verified-id", "50001", "1"))).getCode());
    }
}
