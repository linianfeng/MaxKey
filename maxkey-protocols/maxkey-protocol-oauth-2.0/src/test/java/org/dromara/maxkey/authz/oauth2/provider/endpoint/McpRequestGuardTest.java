package org.dromara.maxkey.authz.oauth2.provider.endpoint;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.dromara.maxkey.entity.apps.oauth2.provider.client.BaseClientDetails;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 通过真实 Servlet Filter 验证参数折叠前的 MCP 输入约束。 */
class McpRequestGuardTest {
    /** 重复参数和非 TLS 请求不得进入后续认证或发码处理器。 */
    @Test void rejectsDuplicatesAndCleartextWithoutChangingLegacyClients() throws Exception {
        var client = new BaseClientDetails();
        client.setAdditionalInformation(Map.of("mcp_enabled", true));
        var filter = new McpRequestGuard((id, cached) -> client);
        var request = new MockHttpServletRequest("POST", "/authz/oauth/v20/token");
        request.setServletPath("/authz/oauth/v20/token");
        request.setSecure(true);
        request.setParameter("client_id", "mcp");
        request.setParameter("resource", "https://one.test", "https://two.test");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertEquals(400, response.getStatus());
        assertNull(chain.getRequest());
        request.setParameter("resource", "https://one.test");
        request.setSecure(false);
        response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertEquals(400, response.getStatus());
        client.setAdditionalInformation(Map.of());
        chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
    }
}
