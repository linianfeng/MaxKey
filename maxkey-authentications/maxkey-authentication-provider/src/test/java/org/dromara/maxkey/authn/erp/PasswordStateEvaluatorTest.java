package org.dromara.maxkey.authn.erp;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** 用独立时刻验证周期边界，不依赖服务器本地日期。 */
class PasswordStateEvaluatorTest {
    /** 满 90 天即到期，未知年龄必须要求改密，停用周期不取消初始改密。 */
    @Test void expirationBoundaryAndUnknownAge() throws Exception {
        Class<?> type = null;
        try { type=Class.forName("org.dromara.maxkey.persistence.service.PasswordStateEvaluator"); }
        catch (ClassNotFoundException ignored) { }
        assertNotNull(type, "统一密码状态评估器尚未实现");
        var method=type.getMethod("evaluate",int.class,Instant.class,boolean.class,int.class,Instant.class);
        Instant changed=Instant.parse("2026-01-01T00:00:00Z");
        Instant expires=Instant.parse("2026-04-01T00:00:00Z");
        assertEquals("NORMAL",state(method.invoke(null,90,changed,true,0,expires.minusMillis(1))));
        assertEquals("EXPIRED",state(method.invoke(null,90,changed,true,0,expires)));
        assertEquals("TIME_UNKNOWN",state(method.invoke(null,90,null,false,0,expires)));
        assertEquals("INITIAL_CHANGE_REQUIRED",state(method.invoke(null,0,changed,true,1,expires)));
        assertEquals("NORMAL",state(method.invoke(null,0,changed,true,0,expires)));
    }
    /** 读取状态不依赖评估器的计算实现。 */
    private String state(Object result) throws Exception {
        return (String)result.getClass().getMethod("state").invoke(result);
    }
}
