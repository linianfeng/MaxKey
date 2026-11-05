package org.dromara.maxkey.authn.erp;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** 不建立网络连接，证明非本轮数据库在创建数据源和清理之前被拒绝。 */
class DisposableErpFixtureGuardTest {
    @Test void rejectsWrongOwnerRemoteAddressAndProductionCatalog() {
        String owner="a".repeat(32);
        String sql="jdbc:sqlserver://127.0.0.1:19322;databaseName=ERPDATANEW_LOCAL;encrypt=true;trustServerCertificate=true";
        String mysql="jdbc:mysql://127.0.0.1:19323/maxkey?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true";
        assertDoesNotThrow(()->DisposableErpFixtureGuard.validate(sql,mysql,owner,sql,mysql));
        assertThrows(IllegalStateException.class,()->DisposableErpFixtureGuard.validate(sql,mysql,null,sql,mysql));
        assertThrows(IllegalStateException.class,()->DisposableErpFixtureGuard.validate(sql.replace("127.0.0.1","192.0.2.1"),mysql,owner,sql,mysql));
        String production=sql.replace("ERPDATANEW_LOCAL","ERPDATANEW");
        assertThrows(IllegalStateException.class,()->DisposableErpFixtureGuard.validate(production,mysql,owner,production,mysql));
        String remote=mysql.replace("127.0.0.1","192.0.2.2");
        assertThrows(IllegalStateException.class,()->DisposableErpFixtureGuard.validate(sql,remote,owner,sql,remote));
        String override=mysql+"&socksProxyHost=remote";
        assertThrows(IllegalStateException.class,()->DisposableErpFixtureGuard.validate(sql,override,owner,sql,override));
    }
}
