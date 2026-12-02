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
 

package org.dromara.maxkey.persistence.service.impl;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.apache.commons.lang3.StringUtils;
import org.dromara.maxkey.entity.apps.Apps;
import org.dromara.maxkey.entity.apps.UserApps;
import org.dromara.maxkey.persistence.mapper.AppsMapper;
import org.dromara.maxkey.persistence.service.AppsService;
import org.dromara.mybatis.jpa.service.impl.JpaServiceImpl;
import org.springframework.stereotype.Repository;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

@Repository
public class AppsServiceImpl extends JpaServiceImpl<AppsMapper,Apps,String> implements AppsService{
    //maxkey-mgt
    public static final      String MGT_APP_ID         = "622076759805923328";
    
    public static final      String DETAIL_SUFFIX    =    "_detail";
    
    protected static final   Cache<String, Apps> detailsCacheStore = 
                                        Caffeine.newBuilder()
                                            .expireAfterWrite(30, TimeUnit.MINUTES)
                                            .build();
    
    @Override
    public boolean insertApp(Apps app) {
        return ((AppsMapper)super.getMapper()).insertApp(app)>0;
    };
    @Override
    public boolean updateApp(Apps app) {
        return ((AppsMapper)super.getMapper()).updateApp(app)>0;
    };
    
    @Override
    public boolean updateExtendAttr(Apps app) {
        return ((AppsMapper)super.getMapper()).updateExtendAttr(app)>0;
    }
    
    @Override
    public List<UserApps> queryMyApps(UserApps userApplications){
        return getMapper().queryMyApps(userApplications);
    }

    //cache for running
    @Override
    public void put(String appId, Apps appDetails) {
        detailsCacheStore.put(appId + DETAIL_SUFFIX, appDetails);
    }
    
    @Override
    public Apps get(String appId, boolean cached) {
        if(StringUtils.isNotBlank(appId) 
        		&& "maxkey_mgt".equalsIgnoreCase(appId) ) {
        	appId = MGT_APP_ID ;
        }
        Apps appDetails = null;
        if(cached) {
            appDetails = getCached(appId, this::get);
        }else {
            appDetails = this.get(appId);
        }
        return appDetails;
    }

    /**
     * 从统一缓存键读取应用详情；加载结果为空时保持空值并交由调用方失败关闭。
     *
     * @param appId 应用标识
     * @param loader 数据库加载器
     * @return 已登记应用；未登记时返回 {@code null}
     */
    static Apps getCached(String appId, Function<String, Apps> loader) {
        String cacheKey = appId + DETAIL_SUFFIX;
        Apps appDetails = detailsCacheStore.getIfPresent(cacheKey);
        if(appDetails == null) {
            appDetails = loader.apply(appId);
            // Caffeine 不接受 null。未登记应用必须继续走失败关闭流程，
            // 同时缓存键必须与读取键一致，避免应用更新后长期命中错误条目。
            if(appDetails != null) {
                detailsCacheStore.put(cacheKey, appDetails);
            }
        }
        return appDetails;
    }
    
}
