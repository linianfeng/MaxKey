package org.dromara.maxkey.web.apis.identity.rest.directory;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import org.dromara.maxkey.crypto.password.PasswordReciprocal;
import org.dromara.maxkey.entity.apps.Apps;
import org.dromara.maxkey.persistence.service.AppsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

/** 用真实 SQL 验证分页、机构隔离和批量任职；不连接部署数据库。 */
class DirectoryContractTest {
    private DirectoryReader reader;
    private DirectoryController controller;
    private Apps app;
    private final AtomicInteger statements = new AtomicInteger();

    /** 每个用例建立独立内存库，其他机构数据用于验证边界。 */
    @BeforeEach
    void setup() {
        var source = new CountingDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", statements);
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("create table mxk_organizations(id varchar(50),instid varchar(50),parentid varchar(50),orgcode varchar(50),orgname varchar(100),sortindex bigint,status smallint)");
        jdbc.execute("create table mxk_userinfo(id varchar(50),instid varchar(50),username varchar(50),displayname varchar(100),mobile varchar(50),email varchar(100),employeenumber varchar(50),status smallint,userstate varchar(30),modifieddate timestamp,departmentid varchar(50),password varchar(100))");
        jdbc.execute("create table mxk_userinfo_adjunct(userid varchar(50),departmentid varchar(50),instid varchar(50))");
        for (int i = 0; i < 5; i++) {
            jdbc.update("insert into mxk_organizations values(?,?,?,?,?,?,?)", "o" + i, "a", "root", "C" + i, "部门" + i, i, 1);
            jdbc.update("insert into mxk_userinfo(id,instid,username,displayname,status,departmentid,password) values(?,?,?,?,?,?,?)", "u" + i, "a", "user" + i, "人员" + i, 1, "o0", "never-return");
            jdbc.update("insert into mxk_userinfo_adjunct values(?,?,?)", "u" + i, "o1", "a");
            jdbc.update("insert into mxk_userinfo_adjunct values(?,?,?)", "u" + i, "secret-foreign", "b");
        }
        jdbc.update("insert into mxk_userinfo(id,instid,username,status,departmentid) values('foreign','b','foreign',1,'foreign-org')");
        reader = new DirectoryReader(source);
        app = new Apps();
        app.setId("app");
        app.setInstId("a");
        app.setStatus(1);
        app.setOpenapiRight("read");
        app.setSecret(PasswordReciprocal.getInstance().encode("secret:with:colon"));
        var apps = (AppsService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { AppsService.class },
            (proxy, method, args) -> {
                if (!method.getName().equals("get") || args.length != 2) throw new UnsupportedOperationException();
                assertEquals(false, args[1]);
                return "app".equals(args[0]) ? app : null;
            });
        controller = new DirectoryController(apps, reader);
        statements.set(0);
    }

    /** 最后一页不丢人，空机构不能读取其他机构记录。 */
    @Test
    void pagesAndInstitutionIsolation() {
        var first = reader.organizations("a", 1, 2);
        assertEquals(5, first.records());
        assertEquals(3, first.totalPage());
        assertEquals("o0", first.rows().get(0).id());
        assertEquals(1, reader.organizations("a", 3, 2).rows().size());
        assertTrue(reader.users("missing", 1, 200).rows().isEmpty());
        assertEquals(0, reader.users("missing", 1, 200).totalPage());
    }

    /** 任职一次批量读取，源密码和其他机构兼职均不能泄露。 */
    @Test
    void membershipsAreBatchedAndWhitelisted() throws Exception {
        var page = reader.users("a", 1, 200);
        assertEquals(3, statements.get());
        assertEquals(5, page.rows().size());
        for (var user : page.rows()) {
            assertEquals(2, user.organizations().size());
            assertTrue(user.organizations().contains(new DirectoryMembership("o0", true)));
            assertTrue(user.organizations().contains(new DirectoryMembership("o1", false)));
        }
        var json = new ObjectMapper().writeValueAsString(page);
        assertFalse(json.contains("password"));
        assertFalse(json.contains("never-return"));
        assertFalse(json.contains("secret-foreign"));
    }

    /** 独立只读应用、机构和秘密均须匹配；非法认证不落入 500。 */
    @Test
    void applicationBoundary() {
        var request = request("app:secret:with:colon");
        assertEquals(0, controller.users(request, "a", 1, 2).getCode());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.users(request, "b", 1, 2)).getStatusCode().value());
        app.setOpenapiRight("write");
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.users(request, "a", 1, 2)).getStatusCode().value());
        app.setOpenapiRight("read");
        app.setStatus(0);
        assertThrows(ResponseStatusException.class, () -> controller.users(request, "a", 1, 2));
        assertEquals(401, assertThrows(ResponseStatusException.class, () -> controller.users(request("invalid"), "a", 1, 2)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> controller.users(request, "a", 0, 200)).getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> controller.users(request, "a", 1, 501));
    }

    /** 构造不含管理会话的 Basic 请求。 */
    private static MockHttpServletRequest request(String credential) {
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic " + Base64.getEncoder().encodeToString(credential.getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    /** 记录 JDBC 请求数量，防止目录查询回退成逐用户查询。 */
    private static final class CountingDataSource extends DriverManagerDataSource {
        private final AtomicInteger count;
        /** 使用本测试独享的数据源。 */
        CountingDataSource(String url, AtomicInteger count) {
            super(url, "sa", "");
            this.count = count;
        }
        /** 仅代理 prepareStatement，其他方法委派给 H2 真实连接。 */
        @Override public Connection getConnection() throws SQLException {
            Connection real = super.getConnection();
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) count.incrementAndGet();
                try { return method.invoke(real, args); }
                catch (java.lang.reflect.InvocationTargetException exception) { throw exception.getCause(); }
            });
        }
    }
}
