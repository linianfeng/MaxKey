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
 

/**
 * 
 */
package org.dromara.maxkey.authn.support.socialsignon;

import org.apache.commons.lang3.StringUtils;
import org.dromara.anduin.request.AuthMaxkeyRequest;
import org.dromara.anduin.request.AuthRequest;
import org.dromara.anduin.request.AuthWeChatEnterpriseWebRequestCost;
import org.dromara.maxkey.authn.LoginCredential;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.authn.erp.ErpFederatedLoginCredential;
import org.dromara.maxkey.authn.support.socialsignon.service.WecomErpAutoBindService;
import org.dromara.maxkey.authn.annotation.CurrentUser;
import org.dromara.maxkey.authn.jwt.AuthJwt;
import org.dromara.maxkey.constants.ConstsLoginType;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.SocialsAssociate;
import org.dromara.maxkey.entity.SocialsProvider;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.id.uuid.UUID;
import org.dromara.maxkey.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Map;
import java.util.Locale;

/**
 * @author Crystal.Sea
 *
 */
@RestController
@RequestMapping(value = "/logon/oauth20")
public class SocialSignOnEndpoint  extends AbstractSocialSignOnEndpoint{
    static final  Logger _logger = LoggerFactory.getLogger(SocialSignOnEndpoint.class);

    @Autowired
    private WecomErpAutoBindService wecomErpAutoBindService;

    /**
     * 创建第三方登录授权地址，并生成本次跳转使用的不透明状态值。
     * @param request 当前请求
     * @param provider 已配置的第三方提供者
     * @return 第三方授权地址
     */
    @GetMapping("/authorize/{provider}")
    public Message<Object> authorize( HttpServletRequest request,@PathVariable String provider) {
        _logger.trace("SocialSignOn provider : {}" , provider);
        String instId = WebContext.getInst().getId();
        String originURL =WebContext.getContextPath(request,false);
        // JWT 签名可能包含连续连字符，被通用 XSS 过滤器误判；使用不透明随机状态值。
        AuthRequest authRequest = buildAuthRequest(
                instId,
                provider,
                originURL + applicationConfig.getFrontendUri());
        String state = UUID.generate().toString();
        String authorizationUrl;
        if (authRequest instanceof AuthWeChatEnterpriseWebRequestCost wecom
                && !isWecomClient(request)) {
            // 普通浏览器不能打开 open.weixin.qq.com 的客户端专用授权页，改走 PC 网页登录。
            authorizationUrl = wecom.authorizeBrowser(state);
        } else {
            // 企业微信客户端内仍使用工作台免扫码授权，避免改变已有工作台体验。
            authorizationUrl = authRequest.authorize(state);
        }

        _logger.trace("authorize SocialSignOn : {}" , authorizationUrl);
        return new Message<Object>(authorizationUrl);
    }

    /**
     * 判断当前请求是否来自企业微信内置浏览器；普通浏览器不能读取桌面企业微信的登录态。
     * @param request 当前授权请求。
     * @return 企业微信客户端内置浏览器返回 true。
     */
    private boolean isWecomClient(HttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent == null) return false;
        String normalized = userAgent.toLowerCase(Locale.ROOT);
        return normalized.contains("wxwork") || normalized.contains("wecom");
    }

    @GetMapping("/scanqrcode/{provider}")
    public Message<SocialsProvider> scanQRCode(HttpServletRequest request,@PathVariable String provider) {
        String instId = WebContext.getInst().getId();
        String originURL =WebContext.getContextPath(request,false);
        AuthRequest authRequest = 
                buildAuthRequest(
                        instId,
                        provider,
                        originURL + applicationConfig.getFrontendUri());
        SocialsProvider scanQrProvider = null;
        if(authRequest != null ) {
            String state = UUID.generate().toString();
            //String state = authTokenService.genRandomJwt();
            authRequest.authorize(state);
            
            SocialsProvider socialSignOnProvider = socialSignOnProviderService.get(instId,provider);
            scanQrProvider = new SocialsProvider(socialSignOnProvider);
            scanQrProvider.setState(state);
            scanQrProvider.setRedirectUri(
                    socialSignOnProviderService.getRedirectUri(
                            originURL + applicationConfig.getFrontendUri(), provider));
            //缓存state票据在缓存或者是redis中五分钟过期
            if (provider.equalsIgnoreCase(AuthMaxkeyRequest.KEY)) {
                socialSignOnProviderService.setToken(state);
            }
        }else {
             _logger.error("build authRequest fail .");
        }
        
        return new Message<>(scanQrProvider);
    }

    /**
     * 为非托管提供者关联当前登录账号；企业微信托管身份必须通过自动关联入口核验。
     * @param provider 第三方提供者。
     * @param userInfo 当前已登录用户。
     * @param request 第三方回调请求。
     * @return 手工关联结果。
     */
    @GetMapping("/bind/{provider}")
    public Message<AuthJwt> bind(@PathVariable String provider,
                                  @CurrentUser UserInfo userInfo,
                                  HttpServletRequest request) {
        if (wecomErpAutoBindService.applies(provider)) {
            return new Message<>(Message.ERROR, "请由统一认证平台管理员完成企业微信账号绑定后重新登录");
        }
         //auth call back may exception 
        try {
            String originURL = WebContext.getContextPath(request,false);
            SocialsAssociate socialsAssociate = 
                    this.authCallback(userInfo.getInstId(),provider,originURL + applicationConfig.getFrontendUri());
            if(socialsAssociate != null) {
	            socialsAssociate.setSocialUserInfo(accountJsonString);
	            socialsAssociate.setUserId(userInfo.getId());
	            socialsAssociate.setUsername(userInfo.getUsername());
	            socialsAssociate.setInstId(userInfo.getInstId());
	            _logger.debug("Social Bind : {}",socialsAssociate);
	            this.socialsAssociateService.associate(socialsAssociate);
	            return new Message<>();
            }
        }catch(Exception e) {
            _logger.error("callback Exception  ",e);
        }
        return new Message<>(Message.ERROR);
    }

    /**
     * 处理第三方授权回调；取得有效用户标识后才查询本地账号关联。
     * @param provider 第三方提供者
     * @param request 包含授权码及状态值的请求
     * @return 登录令牌、账号绑定提示或认证失败信息
     */
    @GetMapping("/callback/{provider}")
    public Message<AuthJwt> callback(@PathVariable String provider,HttpServletRequest request) {
         //auth call back may exception 
        try {
            String originURL =WebContext.getContextPath(request,false);
            String instId = WebContext.getInst().getId();
            SocialsAssociate socialsAssociate = 
                    this.authCallback(instId,provider,originURL + applicationConfig.getFrontendUri());

            // 第三方认证失败时没有用户标识，不能继续查询关联关系并触发空指针异常。
            if (socialsAssociate == null) {
                return new Message<>(Message.ERROR, "第三方认证失败，请重新发起登录或联系管理员");
            }

            SocialsProvider socialSignOnProvider = socialSignOnProviderService.get(instId,provider);
            // 已有绑定直接登录；首次登录按已验证的企微 UserId 自动建立 ERP 身份，避免落入手机号关联流程。
            SocialsAssociate socialssssociate1 = wecomErpAutoBindService.applies(provider)
                    ? wecomErpAutoBindService.resolveOrBindIdentity(socialsAssociate, socialSignOnProvider)
                    : this.socialsAssociateService.get(socialsAssociate);
        
            _logger.debug("Loaded SocialSignOn Socials Associate : {}",socialssssociate1);
        
            if (null == socialssssociate1) {
                //如果存在第三方ID并且在数据库无法找到映射关系，则进行绑定逻辑
                if (StringUtils.isNotEmpty(socialsAssociate.getSocialUserId())) {
                    //返回message为第三方用户标识
                    return new Message<>(Message.PROMPT,socialsAssociate.getSocialUserId());
                }
            }

            socialsAssociate = socialssssociate1;
            if(socialsAssociate != null) {
                _logger.debug("Social Sign On from {} mapping to user {}",
                        socialsAssociate.getProvider(),socialsAssociate.getUsername());
                LoginCredential loginCredential = wecomErpAutoBindService.applies(provider)
                        ? new ErpFederatedLoginCredential(socialsAssociate.getUserId(), socialsAssociate.getUsername(), instId)
                        : new LoginCredential(socialsAssociate.getUsername(), "", ConstsLoginType.SOCIALSIGNON);
                loginCredential.setProvider(socialSignOnProvider.getProviderName());
                
                Authentication  authentication = authenticationProvider.authenticate(loginCredential,true);
                socialsAssociate.setSocialUserInfo(accountJsonString);
            
                this.socialsAssociateService.update(socialsAssociate);
                return new Message<>(authTokenService.genAuthJwt(authentication));
            }else {
                
            }
        } catch (ErpAuthenticationException e) {
            _logger.warn("WeCom platform sign-on rejected: {}", e.getCode());
            return new Message<>(Message.ERROR, autoBindError(e.getCode()));
        } catch(Exception e) {
             _logger.error("callback Exception  ",e);
             
        }
        return new Message<>(Message.ERROR);
    }

    /** 用可操作的中文提示反馈自动关联失败，不向浏览器暴露连接信息或凭据。 */
    private String autoBindError(String code) {
        return switch (code) {
            case "ACCOUNT_NOT_FOUND" -> "企业微信账号未匹配到 ERP 登录名，请联系管理员核对账号";
            case "ACCOUNT_INACTIVE" -> "集团账号已停用，请联系管理员";
            case "ACCOUNT_LOCKED" -> "集团账号已锁定，请解锁后重试";
            case "NOT_ALLOWED" -> "该企业微信身份不在允许的集团内部账号范围内";
            case "IDENTITY_CONFLICT", "AMBIGUOUS_IDENTITY" -> "账号关联存在冲突，请联系管理员处理";
            case "IDENTITY_RECOVERY_REQUIRED" -> "账号身份待恢复，请联系管理员处理";
            case "MIGRATION_PENDING", "MIGRATION_BUSY" -> "账号正在处理密码迁移，请稍后重试或联系管理员";
            default -> "集团账号服务暂时不可用，请稍后重试";
        };
    }


    /**
     * 提供给第三方应用关联用户接口
     * @return
     */
    @PostMapping("/workweixin/qr/auth/login")
    public Message<AuthJwt> qrAuthLogin(
            @RequestParam Map<String, String> param,
            HttpServletRequest request) {

        try {
            if (null == param){
                return new Message<>(Message.ERROR);
            }
            String token = param.get("token");
            String username = param.get("username");
            //判断token是否合法
            String redisusername = this.socialSignOnProviderService.getToken(token);
            if (StringUtils.isNotEmpty(redisusername)){
                //设置token和用户绑定
                boolean flag = this.socialSignOnProviderService.bindtoken(token,username);
                if (flag) {
                    return new Message<>();
                }
            } else {
                return new Message<>(Message.WARNING,"Invalid token");
            }
        }catch(Exception e) {
            _logger.error("qrAuthLogin Exception  ",e);
        }
        return new Message<>(Message.ERROR);
    }


    /**
     * maxkey 监听扫码回调
     * @param provider
     * @param state
     * @param request
     * @return
     */
    @PostMapping("/qrcallback/{provider}/{state}")
    public Message<AuthJwt> qrcallback(@PathVariable String provider,@PathVariable String state,
                                        HttpServletRequest request) {
        try {
            //判断只有maxkey扫码
            if (!provider.equalsIgnoreCase(AuthMaxkeyRequest.KEY)) {
                return new Message<>(Message.ERROR);
            }

            String loginName = socialSignOnProviderService.getToken(state);
            if (StringUtils.isEmpty(loginName)) {
                //二维码过期
                return new Message<>(Message.PROMPT);
            }
            if("-1".equalsIgnoreCase(loginName)){
                //暂无用户扫码
                return new Message<>(Message.WARNING);
            }
            String instId = WebContext.getInst().getId();

            SocialsAssociate socialsAssociate = new SocialsAssociate();
            socialsAssociate.setProvider(provider);
            socialsAssociate.setSocialUserId(loginName);
            socialsAssociate.setInstId(instId);


            socialsAssociate = this.socialsAssociateService.get(socialsAssociate);

            _logger.debug("qrcallback Loaded SocialSignOn Socials Associate : {}",socialsAssociate);

            if(null == socialsAssociate) {
                return new Message<>(Message.ERROR);
            }

            LoginCredential loginCredential =new LoginCredential(
                    socialsAssociate.getUsername(),"",ConstsLoginType.SOCIALSIGNON);
            SocialsProvider socialSignOnProvider = socialSignOnProviderService.get(instId,provider);
            loginCredential.setProvider(socialSignOnProvider.getProviderName());

            Authentication  authentication = authenticationProvider.authenticate(loginCredential,true);
            socialsAssociate.setSocialUserInfo(accountJsonString);

            this.socialsAssociateService.update(socialsAssociate);
            return new Message<>(authTokenService.genAuthJwt(authentication));
        }catch(Exception e) {
            _logger.error("qrcallback Exception  ",e);
            return new Message<>(Message.ERROR);
        }
    }
}
