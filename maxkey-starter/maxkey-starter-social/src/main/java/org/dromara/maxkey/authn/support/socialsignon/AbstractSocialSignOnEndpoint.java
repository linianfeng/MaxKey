/*
 * Copyright [2020] [MaxKey of copyright http://www.maxkey.top]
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
 

/**
 * 
 */
package org.dromara.maxkey.authn.support.socialsignon;

import org.apache.commons.lang3.StringUtils;
import org.dromara.maxkey.authn.jwt.AuthTokenService;
import org.dromara.maxkey.authn.provider.AbstractAuthenticationProvider;
import org.dromara.maxkey.authn.support.socialsignon.service.SocialSignOnProviderService;
import org.dromara.maxkey.authn.support.socialsignon.service.SocialsAssociateService;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.entity.SocialsProvider;
import org.dromara.maxkey.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

import org.dromara.anduin.model.AuthCallback;
import org.dromara.anduin.model.AuthResponse;
import org.dromara.anduin.request.AuthRequest;

/**
 * @author Crystal.Sea
 *
 */
public class AbstractSocialSignOnEndpoint {
    static final  Logger _logger = LoggerFactory.getLogger(AbstractSocialSignOnEndpoint.class);
    
    protected String accountJsonString;
    
    @Autowired
    protected SocialSignOnProviderService socialSignOnProviderService;
    
    @Autowired
    protected SocialsAssociateService socialsAssociateService;
    
    @Autowired
    @Qualifier("authenticationProvider")
    AbstractAuthenticationProvider authenticationProvider ;
    
    @Autowired
    AuthTokenService authTokenService;
    
    @Autowired
    ApplicationConfig applicationConfig;
     
    /**
     * 为当前授权创建独立请求，避免单例控制器并发时复用其他企业或提供者的配置。
     * @param instId 机构标识。
     * @param provider 提供者标识。
     * @param baseUrl 前端回调根地址。
     * @return 本次请求的授权客户端，配置不存在时返回 null。
     */
    protected AuthRequest buildAuthRequest(String instId,String provider,String baseUrl){
          try {
            SocialsProvider socialSignOnProvider = socialSignOnProviderService.get(instId,provider);
            if(socialSignOnProvider != null){
                return socialSignOnProviderService.getAuthRequest(instId,provider,baseUrl);
            }
          }catch(Exception e) {
              _logger.debug("buildAuthRequest Exception ",e);
          }
        return null;
    }
        
    /**
     * 用当前提供者配置验证授权码和原有 state，仅将验证通过的成员标识交给账号解析。
     * @param instId 机构标识。
     * @param provider 提供者标识。
     * @param baseUrl 前端回调根地址。
     * @return 已验证的第三方身份，失败时返回 null。
     * @throws Exception 提供者配置或认证异常。
     */
    protected SocialsAssociate authCallback(String instId,String provider,String baseUrl) throws Exception {
    	SocialsAssociate socialsAssociate = null;
        AuthCallback authCallback=new AuthCallback();
        authCallback.setCode(WebContext.getRequest().getParameter("code"));
        authCallback.setAuth_code(WebContext.getRequest().getParameter("auth_code"));
        authCallback.setOauth_token(WebContext.getRequest().getParameter("oauthToken"));
        authCallback.setAuthorization_code(WebContext.getRequest().getParameter("authorization_code"));
        authCallback.setOauth_verifier(WebContext.getRequest().getParameter("oauthVerifier"));
        authCallback.setState(WebContext.getRequest().getParameter("state"));
        AuthRequest authRequest = buildAuthRequest(instId, provider, baseUrl);
        if (authRequest == null) return null;
        // 回调阶段不能重新生成 state；必须验证发起授权时已缓存的原值。
        AuthResponse<?> authResponse=authRequest.login(authCallback);
        String socialUserId = socialSignOnProviderService.getAccountId(provider, authResponse);
       if(StringUtils.isNotEmpty(socialUserId)) {
          socialsAssociate =new SocialsAssociate();
          socialsAssociate.setProvider(provider);
          socialsAssociate.setSocialUserId(socialUserId);
          socialsAssociate.setInstId(instId);
       }
        
       return socialsAssociate;
     }
      
}
