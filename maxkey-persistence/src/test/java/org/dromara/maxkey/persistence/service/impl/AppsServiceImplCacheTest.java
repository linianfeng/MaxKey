/*
 * Copyright [2026] [MaxKey of copyright http://www.maxkey.top]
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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.dromara.maxkey.entity.apps.Apps;
import org.junit.jupiter.api.Test;

/**
 * 验证应用详情缓存不会写入 null，并始终使用读取时相同的缓存键。
 */
class AppsServiceImplCacheTest {

    /**
     * 未登记的 OAuth 客户端必须返回空结果而不是在 Caffeine.put 时抛空指针。
     */
    @Test
    void missingApplicationIsReturnedWithoutPopulatingCache() {
        String appId = "missing-app-" + System.nanoTime();

        assertNull(AppsServiceImpl.getCached(appId, ignored -> null));
        assertNull(AppsServiceImpl.detailsCacheStore.getIfPresent(appId + AppsServiceImpl.DETAIL_SUFFIX));
    }

    /**
     * 已登记应用必须缓存到带后缀的读取键，后续调用才能命中同一详情。
     */
    @Test
    void registeredApplicationIsCachedUnderReadKey() {
        String appId = "registered-app-" + System.nanoTime();
        Apps application = new Apps();
        application.setId(appId);

        assertSame(application, AppsServiceImpl.getCached(appId, ignored -> application));
        assertSame(
                application,
                AppsServiceImpl.detailsCacheStore.getIfPresent(appId + AppsServiceImpl.DETAIL_SUFFIX));
    }
}
