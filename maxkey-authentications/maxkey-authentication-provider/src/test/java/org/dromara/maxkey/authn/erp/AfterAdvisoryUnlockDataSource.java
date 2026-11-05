package org.dromara.maxkey.authn.erp;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
/** 在真实身份锁释放后调度一次真实改密，不替换密码验证或数据库事务。 */
final class AfterAdvisoryUnlockDataSource extends DelegatingDataSource {
    private final AtomicBoolean armed=new AtomicBoolean(true);
    private final Runnable afterUnlock;
    AfterAdvisoryUnlockDataSource(DataSource source,Runnable afterUnlock){super(source);this.afterUnlock=afterUnlock;}
    @Override public Connection getConnection() throws java.sql.SQLException {
        Connection connection=super.getConnection();
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
            try {
                Object result=method.invoke(connection,args);
                if("prepareStatement".equals(method.getName()) && args[0] instanceof String sql && sql.startsWith("SELECT RELEASE_LOCK")) {
                    PreparedStatement statement=(PreparedStatement)result;
                    return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(p,m,a)->{
                        try {Object value=m.invoke(statement,a);if("execute".equals(m.getName()) && armed.compareAndSet(true,false))afterUnlock.run();return value;}
                        catch(InvocationTargetException error){throw error.getCause();}
                    });
                }
                return result;
            }catch(InvocationTargetException error){throw error.getCause();}
        });
    }
}
