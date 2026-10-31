/*
 * Copyright [2022] [MaxKey of copyright http://www.maxkey.top]
 * 
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *     http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
 

//
// Source code recreated from a .class file by IntelliJ IDEA
// (powered by FernFlower decompiler)
//

package org.dromara.anduin.request;

import org.dromara.anduin.config.AuthConfig;
import org.dromara.anduin.config.AuthDefaultSource;
import org.dromara.anduin.cache.AuthStateCache;
import org.dromara.anduin.enums.AuthResponseStatus;
import org.dromara.anduin.enums.AuthUserGender;
import org.dromara.anduin.enums.scope.AuthWeChatEnterpriseWebScope;
import org.dromara.anduin.exception.AuthException;
import org.dromara.anduin.http.UnifiedHttpClient;
import org.dromara.anduin.http.UrlBuilder;
import org.dromara.anduin.model.AuthToken;
import org.dromara.anduin.model.AuthUser;
import org.dromara.anduin.utils.AuthScopeUtils;
import tools.jackson.databind.JsonNode;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AuthWeChatEnterpriseWebRequestCost extends AbstractAuthWeChatEnterpriseRequest {
    static final  Logger _logger = LoggerFactory.getLogger(AuthWeChatEnterpriseWebRequestCost.class);
    static final String USER_URL = "https://qyapi.weixin.qq.com/cgi-bin/user/get";
    /** 企业微信官方 PC 网页登录入口；客户端内网页授权仍使用原有地址。 */
    private static final String WEB_SSO_URL = "https://login.work.weixin.qq.com/wwlogin/sso/login";
    
    public AuthWeChatEnterpriseWebRequestCost(AuthConfig config) {
        super(config, AuthDefaultSource.WECHAT_ENTERPRISE_WEB);
    }

    public AuthWeChatEnterpriseWebRequestCost(AuthConfig config, AuthStateCache authStateCache) {
        super(config, AuthDefaultSource.WECHAT_ENTERPRISE_WEB, authStateCache);
    }

    /**
     * 使用完整令牌地址发起请求，兼容 Anduin 2.2.0 的查询分隔符处理缺陷。
     *
     * @param code 授权码；企业微信令牌接口只使用企业凭证
     * @return 企业微信的令牌响应
     */
    @Override
    protected String doGetAuthorizationCode(String code) {
        // 适配器会给不以 ? 或 & 结尾的 URL 追加 ?，使 corpsecret 多一个字符。
        return UnifiedHttpClient.getAdapter().get(accessTokenUrl(code) + "&").getBody();
    }

    /**
     * 保持用户信息请求中的授权码原值，避免 HTTP 适配器污染末尾参数。
     *
     * @param authToken 企业微信令牌及本次授权码
     * @return 企业微信的用户标识响应
     */
    @Override
    protected String doGetUserInfo(AuthToken authToken) {
        return UnifiedHttpClient.getAdapter().get(userInfoUrl(authToken) + "&").getBody();
    }

    @Override
    public String authorize(String state) {
        return UrlBuilder.fromBaseUrl(this.source.authorize()).queryParam("appid", this.config.getClientId()).queryParam("redirect_uri", this.config.getRedirectUri()).queryParam("response_type", "code").queryParam("scope", this.getScopes(",", false, AuthScopeUtils.getDefaultScopes(AuthWeChatEnterpriseWebScope.values()))).queryParam("state", this.getRealState(state).concat("#wechat_redirect")).build();
    }

    /**
     * 构造普通浏览器使用的企业微信网页登录地址，避免把客户端专用网页授权地址发给浏览器。
     * @param state 本次登录的不透明状态值。
     * @return 企业微信 PC 网页登录地址。
     */
    public String authorizeBrowser(String state) {
        if (StringUtils.isBlank(this.config.getAgentId())) {
            throw new IllegalStateException("WeCom browser login requires agent id");
        }
        return UrlBuilder.fromBaseUrl(WEB_SSO_URL)
                .queryParam("login_type", "CorpApp")
                .queryParam("appid", this.config.getClientId())
                .queryParam("agentid", this.config.getAgentId())
                .queryParam("redirect_uri", this.config.getRedirectUri())
                .queryParam("state", this.getRealState(state))
                // redirect_uri 是嵌套 URL，必须由 UrlBuilder 编码后再交给企业微信。
                .build(true);
    }

    /**
     * 使用已验证的成员标识建立第三方身份，允许应用权限隐藏可选资料。
     * @param authToken 企业访问令牌和本次授权码
     * @return 已验证的企业微信成员身份
     */
    @Override
    public AuthUser getUserInfo(AuthToken authToken) {
        String response = this.doGetUserInfo(authToken);
        JsonNode object = this.checkResponse(response);
        if (!object.has("UserId") && !object.has("userid")) {
            throw new AuthException(AuthResponseStatus.UNIDENTIFIED_PLATFORM, this.source);
        } else {
            String userId = object.path("UserId").asString("");
            if (StringUtils.isEmpty(userId)) {
                userId = object.path("userid").asString("");
                if (StringUtils.isEmpty(userId)) {
                    //如果还是空，则异常
                    throw new AuthException(AuthResponseStatus.UNIDENTIFIED_PLATFORM, this.source);
                }
            }
            _logger.debug("get userid:{}",userId);
            //根据userid判断是否是上下游的企业微信扫码，下游企业微信扫码返回userid是企业id/用户id,无法获取用户详情会报错400058
            if (userId.indexOf("/") == -1) {
                try {
                    String userDetailResponse = this.getUserDetail(authToken.getAccessToken(), userId);
                    JsonNode userDetail = this.checkResponse(userDetailResponse);
                    // 姓名以外的资料可能因应用权限或成员设置不返回，不能影响身份认证。
                    return AuthUser.builder()
                            .rawUserInfo(userDetail)
                            .username(userDetail.path("name").asString(""))
                            .nickname(userDetail.path("alias").asString(""))
                            .avatar(userDetail.path("avatar").asString(""))
                            .location(userDetail.path("address").asString(""))
                            .email(userDetail.path("email").asString(""))
                            .uuid(userId)
                            .gender(AuthUserGender.getWechatRealGender(userDetail.path("gender").asString("")))
                            .token(authToken)
                            .source(this.source.toString())
                            .build();
                }catch (Exception e){
                    _logger.error("get userDetail error:{}",e.getMessage());
                }
            }
            return AuthUser.builder().uuid(userId).build();
        }
    }

    /**
     * 获取成员可见资料，资料权限不足时由调用方保留已验证的用户标识。
     * @param accessToken 企业微信应用访问令牌
     * @param userId 已通过授权码核验的成员标识
     * @return 腾讯返回的成员资料
     */
    protected String getUserDetail(String accessToken, String userId) {
        String userDetailUrl = UrlBuilder.fromBaseUrl(USER_URL).queryParam("access_token", accessToken).queryParam("userid", userId).build();
        // 与令牌和授权码接口一致，保护末尾 userid 不被适配器追加问号。
        return UnifiedHttpClient.getAdapter().get(userDetailUrl + "&").getBody();
    }

    private JsonNode checkResponse(String response) {
    	JsonNode object = toNode(response);
        if (object.has("errcode") && object.get("errcode").asInt() != 0) {
            throw new AuthException(object.get("errmsg").asString(), this.source);
        } else {
            return object;
        }
    }
}
