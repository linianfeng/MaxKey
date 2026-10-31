package org.dromara.maxkey.authn.erp;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.dromara.maxkey.persistence.service.PasswordPolicyValidatorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 显式挂载 VOION ERP 认证入口，默认关闭，目标主机与数据库必须匹配外部配置。 */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="maxkey.voion.erp.enabled", havingValue="true")
public class ErpMigrationConfiguration {
    /**
     * 构造 ERP 认证配置；所有真实密钥通过外部配置注入。
     * @param sourceId 来源环境标识。
     * @param instId MaxKey 机构。
     * @param allowedUsers 逗号分隔的迁移账号，星号表示开放当前来源的全部有效账号。
     * @param bridgeSecret 验证及普通改密服务密钥。
     * @param resetSecret 重置专用服务密钥。
     * @return 经校验的配置。
     */
    @Bean
    ErpMigrationSettings erpMigrationSettings(@Value("${maxkey.voion.erp.source-id}") String sourceId,
            @Value("${maxkey.voion.erp.inst-id:1}") String instId,
            @Value("${maxkey.voion.erp.allowed-users:50125}") String allowedUsers,
            @Value("${maxkey.voion.erp.bridge-secret}") String bridgeSecret,
            @Value("${maxkey.voion.erp.reset-secret}") String resetSecret) {
        Set<String> users = Arrays.stream(allowedUsers.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toUpperCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        return new ErpMigrationSettings(sourceId, instId, users, bridgeSecret, resetSecret);
    }

    /**
     * 创建 ERP 数据源；该数据源不注册为 Bean，避免替换 Boot 的 MySQL 主数据源。
     * @param url SQL Server JDBC 地址。
     * @param username SQL 运行账号。
     * @param password SQL 运行密码。
     * @param expectedHost 明确批准的来源主机，未配置时仍限制为本地试点容器。
     * @param expectedDatabase 明确批准的来源数据库。
     * @return ERP 访问能力。
     */
    @Bean
    SqlServerErpRepository sqlServerErpRepository(@Value("${maxkey.voion.erp.jdbc-url}") String url,
            @Value("${maxkey.voion.erp.username}") String username, @Value("${maxkey.voion.erp.password}") String password,
            @Value("${maxkey.voion.erp.expected-host:voion-erp-sql}") String expectedHost,
            @Value("${maxkey.voion.erp.expected-database:ERPDATANEW_LOCAL}") String expectedDatabase) {
        // 生产接入仍保留主机白名单，并在建立连接后核对实际库名，避免只靠修改 URL 误连。
        if (expectedHost.isBlank() || expectedDatabase.isBlank()
                || !url.matches("(?i)^jdbc:sqlserver://" + Pattern.quote(expectedHost) + "(:[0-9]+)?;.*")) {
            throw new IllegalArgumentException("ERP JDBC host does not match the configured expected host");
        }
        DriverManagerDataSource source = new DriverManagerDataSource();
        source.setDriverClassName("com.microsoft.sqlserver.jdbc.SQLServerDriver");
        source.setUrl(url);
        source.setUsername(username);
        source.setPassword(password);
        return new SqlServerErpRepository(source, expectedDatabase);
    }

    /**
     * 为普通登录与内部接口提供同一个托管凭据实现。
     * @param dataSource MaxKey 主数据源。
     * @param source ERP 来源访问。
     * @param settings ERP 认证配置。
     * @param policy 既有 MaxKey 密码策略。
     * @return 托管凭据能力。
     */
    @Bean
    ErpMigrationService erpMigrationService(DataSource dataSource, SqlServerErpRepository source,
            ErpMigrationSettings settings, PasswordPolicyValidatorService policy) {
        return new ErpMigrationService(dataSource, source, settings, policy);
    }

}
