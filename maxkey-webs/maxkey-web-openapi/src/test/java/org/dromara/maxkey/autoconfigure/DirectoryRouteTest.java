package org.dromara.maxkey.autoconfigure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.dromara.maxkey.authn.web.interceptor.PermissionInterceptor;
import org.dromara.maxkey.web.interceptor.RestApiPermissionAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;

/** 验证部署宿主只让两个目录端点使用其自身鉴权，其他 REST 仍受原拦截器保护。 */
class DirectoryRouteTest {
    /** 根据实际注册表断言路由，无需连接数据库或启动整个身份服务。 */
    @Test
    void onlyDirectoryEndpointsUseDedicatedAuthentication() {
        var configuration = new MaxKeyOpenApiMvcConfig();
        configuration.permissionInterceptor = new PermissionInterceptor();
        configuration.restApiPermissionAdapter = new RestApiPermissionAdapter();
        var registry = new InspectableRegistry();
        configuration.addInterceptors(registry);
        var api = registry.entries().stream().map(MappedInterceptor.class::cast)
            .filter(x -> x.getInterceptor() == configuration.restApiPermissionAdapter).findFirst().orElseThrow();
        assertFalse(matches(api, "/api/idm/Directory/Users/.search"));
        assertFalse(matches(api, "/api/idm/Directory/Organizations/.search"));
        assertTrue(matches(api, "/api/idm/Users/.search"));
        assertTrue(matches(api, "/api/idm/Directory/other"));
        assertTrue(matches(api, "/api/idm/scim/Users"));
    }

    /** 使用 Spring 的真实请求路径匹配规则。 */
    private static boolean matches(MappedInterceptor interceptor, String path) {
        var request = new MockHttpServletRequest("GET", path);
        ServletRequestPathUtils.parseAndCache(request);
        return interceptor.matches(request);
    }

    /** 仅为检查公开注册流程暴露父类的受保护结果。 */
    private static final class InspectableRegistry extends InterceptorRegistry {
        /** 返回实际生成的映射拦截器。 */
        List<Object> entries() {
            return getInterceptors();
        }
    }
}
