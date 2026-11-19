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
 

package org.dromara.maxkey.authz.oauth2.provider.approval.endpoint;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.dromara.maxkey.authn.annotation.CurrentUser;
import org.dromara.maxkey.authn.web.AuthorizationUtils;
import org.dromara.maxkey.authz.oauth2.common.OAuth2Constants;
import org.dromara.maxkey.authz.oauth2.provider.AuthorizationRequest;
import org.dromara.maxkey.authz.oauth2.provider.ClientDetailsService;
import org.dromara.maxkey.authz.oauth2.provider.approval.Approval;
import org.dromara.maxkey.authz.oauth2.provider.approval.ApprovalStore;
import org.dromara.maxkey.authz.oauth2.provider.approval.Approval.ApprovalStatus;
import org.dromara.maxkey.configuration.ApplicationConfig;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.apps.Apps;
import org.dromara.maxkey.entity.apps.oauth2.provider.ClientDetails;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.persistence.service.AppsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Controller for retrieving the model for and displaying the confirmation page
 * for access to a protected resource.
 *
 * @author Ryan Heaton
 */
@Controller
public class OAuth20AccessConfirmationEndpoint {
     
    @Autowired
    protected AppsService appsService;
    
    @Autowired
    @Qualifier("oauth20JdbcClientDetailsService")
    private ClientDetailsService clientDetailsService;

    @Autowired
    @Qualifier("oauth20ApprovalStore")
    private ApprovalStore approvalStore;

    @Autowired 
    protected ApplicationConfig applicationConfig;
    
    @Autowired
    private OAuth20ApprovalTransactions approvalTransactions;

    /** 将服务端刚创建的授权事务交给确认页面。 */
    @RequestMapping(OAuth2Constants.ENDPOINT.ENDPOINT_APPROVAL_CONFIRM)
    public ModelAndView getAccessConfirmation(
            @RequestAttribute(name = OAuth20ApprovalTransactions.REQUEST_ATTRIBUTE, required = false) String ticket,
            @CurrentUser UserInfo currentUser, HttpServletRequest request) {
        Map<String, Object> model = new HashMap<>();
        AuthorizationRequest pending = approvalTransactions.get(ticket, currentUser, request.getSession().getId());
        if (pending != null) {
            model.put("oauth_approval", ticket);
            model.put("clientId", pending.getClientId());
            model.put("authorizeApproveUri", applicationConfig.getFrontendUri() + "/#/authz/oauth2approve");
        }
        return new ModelAndView("authorize/oauth_access_confirmation", "model", model);
    }

    /** 加载当前事务的确认信息，旧页面得到明确的失效结果。 */
    @RequestMapping(OAuth2Constants.ENDPOINT.ENDPOINT_APPROVAL_CONFIRM + "/get/{oauth_approval}")
    @ResponseBody
    public Message<Map<String, Object>> getAccess(@PathVariable("oauth_approval") String ticket,
            @CurrentUser UserInfo currentUser, HttpServletRequest request) {
        AuthorizationRequest pending = approvalTransactions.get(ticket, currentUser, request.getSession().getId());
        if (pending == null) {
            return new Message<>(Message.FAIL, OAuth20ApprovalTransactions.EXPIRED_MESSAGE);
        }

        ClientDetails client = clientDetailsService.loadClientByClientId(pending.getClientId(), true);
        Apps app = appsService.get(client.getClientId(), true);
        app.transIconBase64();

        Map<String, Object> model = new HashMap<>();
        model.put("clientId", pending.getClientId());
        model.put("appName", app.getAppName());
        model.put("iconBase64", app.getIconBase64());
        model.put("oauth_version", "oauth 2.0");
        model.put(OAuth2Constants.PARAMETER.APPROVAL_PROMPT, client.getApprovalPrompt());
        Map<String, String> scopes = new LinkedHashMap<>();
        for (String scope : pending.getScope()) {
            scopes.put(OAuth2Constants.PARAMETER.SCOPE_PREFIX + scope, "false");
        }
        String principal = AuthorizationUtils.getPrincipal().getUsername();
        for (Approval approval : approvalStore.getApprovals(principal, client.getClientId())) {
            if (pending.getScope().contains(approval.getScope())) {
                scopes.put(OAuth2Constants.PARAMETER.SCOPE_PREFIX + approval.getScope(),
                        approval.getStatus() == ApprovalStatus.APPROVED ? "true" : "false");
            }
        }
        model.put("scopes", scopes);
        return new Message<>(model);
    }

    /** 企微重登后取得一次性续接地址，由新的会话重新执行应用权限检查。 */
    @PostMapping(OAuth2Constants.ENDPOINT.ENDPOINT_APPROVAL_CONFIRM + "/resume")
    @ResponseBody
    public Message<String> resume(@RequestParam("oauth_approval") String ticket,
            @CurrentUser UserInfo currentUser, HttpServletRequest request) {
        String url = approvalTransactions.resume(ticket, currentUser, request.getSession().getId());
        return url == null ? new Message<>(Message.FAIL, OAuth20ApprovalTransactions.EXPIRED_MESSAGE)
                : new Message<>(url);
    }

    /**
     * handleError.
     * @param model Map
     * @return
     * throws Exception
     */
    @RequestMapping(OAuth2Constants.ENDPOINT.ENDPOINT_ERROR)
    public String handleError(Map<String, Object> model) throws Exception {
        // We can add more stuff to the model here for JSP rendering. If the client was
        // a machine then
        // the JSON will already have been rendered.
        model.put("message", "There was a problem with the OAuth2 protocol");
        return "oauth_error";
    }
}
