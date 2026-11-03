package org.dromara.maxkey.authz.oauth2.provider.client;

import java.util.Map;
import java.util.Set;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidClientException;
import org.dromara.maxkey.authz.oauth2.common.exceptions.InvalidGrantException;
import org.dromara.maxkey.authz.oauth2.common.exceptions.RedirectMismatchException;
import org.dromara.maxkey.authz.oauth2.provider.OAuth2Request;
import org.dromara.maxkey.entity.apps.oauth2.provider.ClientDetails;

/** 显式登记的公共客户端策略；PKCE 开关本身不代表可以跳过机密客户端密钥。 */
public final class PublicPkceClient {
    /** 仅提供协议检查，不创建实例。 */
    private PublicPkceClient() { }

    /**
     * 判断管理员是否显式登记了不使用客户端密钥的认证方式。
     * @param client 持久化客户端配置，不接受请求参数覆盖。
     * @return additional_information 中明确设置 none 时为 true。
     */
    public static boolean isPublic(ClientDetails client) {
        return client.getAdditionalInformation() != null
                && "none".equals(client.getAdditionalInformation().get("token_endpoint_auth_method"));
    }

    /**
     * 校验公共客户端换码前提；授权码及 verifier 的绑定仍由 TokenGranter 校验。
     * @param client 管理员登记的客户端。
     * @param parameters 本次 Token 请求参数。
     */
    public static void validateTokenRequest(ClientDetails client, Map<String, String> parameters) {
        validateRegistration(client);
        if (!"authorization_code".equals(parameters.get("grant_type"))
                || parameters.get("code") == null
                || parameters.get("code_verifier") == null
                || !parameters.get("code_verifier").matches("[A-Za-z0-9._~-]{43,128}")) {
            throw new InvalidGrantException("Public clients require an authorization code and S256 PKCE.");
        }
        validateRedirect(client, parameters.get("redirect_uri"));
    }

    /**
     * 仅接受完整登记的回调地址，禁止端口、子路径或查询串的前缀匹配。
     * @param client 已登记的公共客户端。
     * @param redirect 本次请求回调地址。
     */
    public static void validateRedirect(ClientDetails client, String redirect) {
        validateRegistration(client);
        if (redirect == null || client.getRegisteredRedirectUri() == null
                || !client.getRegisteredRedirectUri().contains(redirect)) {
            throw new RedirectMismatchException("Public client redirect_uri must exactly match registration.");
        }
    }

    /**
     * 换码时复查授权阶段保存的回调与 S256，阻止 plain 降级和跨回调交换。
     * @param client 已登记的公共客户端。
     * @param saved 授权码绑定的原始授权请求。
     * @param parameters 本次 Token 请求参数。
     */
    public static void validateCodeBinding(ClientDetails client, OAuth2Request saved, Map<String, String> parameters) {
        validateTokenRequest(client, parameters);
        if (!"S256".equals(saved.getCodeChallengeMethod())
                || saved.getCodeChallenge() == null || !saved.getCodeChallenge().matches("[A-Za-z0-9_-]{43}")
                || !parameters.get("redirect_uri").equals(saved.getRedirectUri())
                || !client.getClientId().equals(saved.getClientId())) {
            throw new InvalidGrantException("Public authorization code binding is invalid.");
        }
    }

    /** 公共客户端仅支持授权码和 PKCE，不继承既有密码、刷新或客户端凭据授权。 */
    private static void validateRegistration(ClientDetails client) {
        if (!isPublic(client) || !"YES".equalsIgnoreCase(client.getPkce())
                || !Set.of("authorization_code").equals(client.getAuthorizedGrantTypes())) {
            throw new InvalidClientException("Public clients must register authorization_code only and require PKCE.");
        }
    }
}
