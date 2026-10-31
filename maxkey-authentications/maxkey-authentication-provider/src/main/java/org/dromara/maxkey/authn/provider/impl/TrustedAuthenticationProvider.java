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
 

package org.dromara.maxkey.authn.provider.impl;

import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.authn.erp.ErpFederatedLoginCredential;
import org.dromara.maxkey.authn.provider.AbstractAuthenticationProvider;
import org.dromara.maxkey.authn.realm.AbstractAuthenticationRealm;
import org.dromara.maxkey.authn.session.SessionManager;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

/**
 * Trusted Authentication provider.
 * @author Crystal.Sea
 *
 */
public class TrustedAuthenticationProvider extends AbstractAuthenticationProvider {
    private static final Logger _logger = LoggerFactory.getLogger(TrustedAuthenticationProvider.class);

    @Override
    public String getProviderName() {
        return "trusted" + PROVIDER_SUFFIX;
    }
    
    public TrustedAuthenticationProvider() {
        super();
    }

    public TrustedAuthenticationProvider(
            AbstractAuthenticationRealm authenticationRealm,
            ApplicationConfig applicationConfig,
            SessionManager sessionManager) {
        this.authenticationRealm = authenticationRealm;
        this.applicationConfig = applicationConfig;
        this.sessionManager = sessionManager;
    }

    /**
     * 创建受信会话；ERP 企业身份按稳定 ID 加载，避免普通登录的手机号或邮箱回退匹配到其他人。
     * @param loginCredential 已由服务端上游认证的凭证。
     * @return 已授权的在线会话。
     */
    @Override
    public Authentication doAuthenticate(LoginCredential loginCredential) {
        UserInfo loadeduserInfo;
        if (loginCredential instanceof ErpFederatedLoginCredential federated) {
            loadeduserInfo = authenticationRealm.getLoginService().findById(federated.getUserId());
            if (loadeduserInfo == null || !federated.getUsername().equalsIgnoreCase(loadeduserInfo.getUsername())
                    || !federated.getInstId().equals(loadeduserInfo.getInstId())) {
                throw new ErpAuthenticationException("IDENTITY_CONFLICT");
            }
            if (loadeduserInfo.getStatus() != 1) throw new ErpAuthenticationException("ACCOUNT_INACTIVE");
            if (loadeduserInfo.getIsLocked() != 1) throw new ErpAuthenticationException("ACCOUNT_LOCKED");
        } else {
            loadeduserInfo = loadUserInfo(loginCredential.getUsername(), "");
        }
        statusValid(loginCredential , loadeduserInfo);
        if (loadeduserInfo != null) {
            //Validate PasswordPolicy
            //authenticationRealm.getLoginService().passwordPolicyValid(loadeduserInfo);
            
            //apply PasswordSetType and resetBadPasswordCount
            //authenticationRealm.getLoginService().applyPasswordPolicy(loadeduserInfo);
            
            Authentication authentication = createOnlineTicket(loginCredential,loadeduserInfo);
            
            authenticationRealm.insertLoginHistory( loadeduserInfo, 
                                                    loginCredential.getAuthType(), 
                                                    loginCredential.getProvider(), 
                                                    loginCredential.getCode(), 
                                                    loginCredential.getMessage()
                                                );
            
            return authentication;
        }else {
            String i18nMessage = WebContext.getI18nValue("login.error.username");
            _logger.debug("login user {} not in this System . {}" , 
                            loginCredential.getUsername(),i18nMessage);
            throw new BadCredentialsException(WebContext.getI18nValue("login.error.username"));
        }
    }
  
}
