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
 

package org.dromara.maxkey.autoconfigure;

import org.dromara.maxkey.authn.support.socialsignon.service.JdbcSocialsAssociateService;
import org.dromara.maxkey.authn.support.socialsignon.service.SocialSignOnProviderService;
import org.dromara.maxkey.authn.support.socialsignon.service.WecomErpAutoBindService;
import org.dromara.maxkey.authn.erp.ErpMigrationService;
import org.dromara.maxkey.authn.support.socialsignon.token.RedisTokenStore;
import org.dromara.maxkey.entity.SocialsProvider;
import org.dromara.maxkey.persistence.redis.RedisConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.jdbc.core.JdbcTemplate;

@AutoConfiguration
@ComponentScan(basePackages = {
        "org.maxkey.authn.support.socialsignon"
})
public class SocialSignOnAutoConfiguration{
    private static final  Logger _logger = LoggerFactory.getLogger(SocialSignOnAutoConfiguration.class);
    
    @Bean(name = "socialSignOnProviderService")
    @ConditionalOnClass(SocialsProvider.class)
    SocialSignOnProviderService socialSignOnProviderService(
            @Value("${maxkey.server.persistence}") int persistence,
            JdbcTemplate jdbcTemplate,
            RedisConnectionFactory redisConnFactory) {
        SocialSignOnProviderService socialSignOnProviderService = new SocialSignOnProviderService(jdbcTemplate);
        //load default Social Providers from database
        socialSignOnProviderService.loadSocials("1");

        RedisTokenStore redisTokenStore = new RedisTokenStore();
        socialSignOnProviderService.setRedisTokenStore(redisTokenStore);

        _logger.debug("SocialSignOnProviderService inited.");
        return socialSignOnProviderService;
    }
    
    /**
     * 注册账号关联持久化入口，统一约束旧登录绑定和账号配置页面的改绑请求。
     * @param jdbcTemplate 主身份库。
     * @param wecomAutoBindEnabled 企业微信自动关联开关。
     * @return 第三方账号关联服务。
     */
    @Bean(name = "socialsAssociateService")
    JdbcSocialsAssociateService socialsAssociateService(JdbcTemplate jdbcTemplate,
            @Value("${maxkey.voion.erp.wecom-autobind.enabled:false}") boolean wecomAutoBindEnabled) {
        JdbcSocialsAssociateService socialsAssociateService = new JdbcSocialsAssociateService(jdbcTemplate, wecomAutoBindEnabled);
        _logger.debug("JdbcSocialsAssociateService inited.");
        return socialsAssociateService;
    }

    /**
     * 显式注册企业微信到 ERP 的自动关联入口，防止组件扫描路径变化导致策略未生效。
     * @param jdbcTemplate 主身份库。
     * @param migration ERP 托管身份服务。
     * @param enabled 自动关联开关。
     * @param corpId 允许的企业 ID。
     * @param agentId 允许的应用 ID。
     * @param instId 允许的机构 ID。
     * @return 企业微信自动关联策略。
     */
    @Bean
    WecomErpAutoBindService wecomErpAutoBindService(JdbcTemplate jdbcTemplate, ObjectProvider<ErpMigrationService> migration,
            @Value("${maxkey.voion.erp.wecom-autobind.enabled:false}") boolean enabled,
            @Value("${maxkey.voion.erp.wecom-autobind.corp-id:}") String corpId,
            @Value("${maxkey.voion.erp.wecom-autobind.agent-id:}") String agentId,
            @Value("${maxkey.voion.erp.inst-id:1}") String instId) {
        return new WecomErpAutoBindService(jdbcTemplate, migration, enabled, corpId, agentId, instId);
    }
   
}
