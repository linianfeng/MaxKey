package org.dromara.maxkey.authn.erp;
/** 数据库测试在任何连接/清理之前核对本轮宿主登记的回环地址。 */
final class DisposableErpFixtureGuard {
    private DisposableErpFixtureGuard() { }
    /** 不允许缺失配置时回退到旧试点端口，更不能运行远端清理。 */
    static void requireEnvironment() {
        String sql=System.getenv("VOION_TEST_SQL_URL"), mysql=System.getenv("VOION_TEST_MYSQL_URL");
        String owner=System.getenv("VOION_PASSWORD_FIXTURE_OWNER");
        validate(sql,mysql,owner,System.getenv("VOION_DISPOSABLE_SQL_URL"),System.getenv("VOION_DISPOSABLE_MYSQL_URL"));
    }
    /** 纯校验先于 DataSource 构造；测试可以证明拒绝发生在首次连接之前。 */
    static void validate(String sql,String mysql,String owner,String registeredSql,String registeredMysql) {
        if(owner==null || !owner.matches("[a-f0-9]{32}") || sql==null || mysql==null
                || !sql.equals(registeredSql) || !mysql.equals(registeredMysql)
                || !sql.matches(java.util.regex.Pattern.quote("jdbc:sqlserver://127.0.0.1:")+"[0-9]+"+java.util.regex.Pattern.quote(";databaseName=ERPDATANEW_LOCAL;encrypt=true;trustServerCertificate=true"))
                || !mysql.matches(java.util.regex.Pattern.quote("jdbc:mysql://127.0.0.1:")+"[0-9]+"+java.util.regex.Pattern.quote("/maxkey?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true")))
            throw new IllegalStateException("拒绝非本轮隔离数据库；尚未执行清理或写入。");
    }
}
