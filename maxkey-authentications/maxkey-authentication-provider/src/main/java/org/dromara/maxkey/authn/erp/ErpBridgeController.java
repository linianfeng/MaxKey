package org.dromara.maxkey.authn.erp;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** ERP 兼容服务使用的内部入口，不签发 OIDC 令牌或用户会话。 */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="maxkey.voion.erp.enabled", havingValue="true")
public final class ErpBridgeController {
    private final ErpMigrationService migration;
    private final ErpMigrationSettings settings;
    private final JdbcTemplate jdbc;
    private final boolean localHttp;
    private final ObjectMapper json = new ObjectMapper();

    /**
     * 创建内部接口。普通验证和管理重置使用不同服务密钥。
     * @param migration 统一托管凭据能力。
     * @param settings 试点及服务身份配置。
     * @param jdbc MaxKey 数据库，用于共享防重放记录。
     * @param localHttp 是否显式允许本地容器联调 HTTP。
     */
    public ErpBridgeController(ErpMigrationService migration, ErpMigrationSettings settings, JdbcTemplate jdbc,
            @org.springframework.beans.factory.annotation.Value("${maxkey.voion.erp.local-http:false}") boolean localHttp) {
        this.migration = migration;
        this.settings = settings;
        this.jdbc = jdbc;
        this.localHttp = localHttp;
    }

    /**
     * 处理经过服务身份认证的验证、改密和结果查询。
     * @param body 原始 JSON，用于校验完整请求签名。
     * @param request 当前请求。
     * @return 不含凭据的结构化结果。
     */
    @PostMapping(value="/internal/voion/credentials", produces="application/json")
    public ResponseEntity<ErpMigrationService.Result> credentials(@RequestBody String body, HttpServletRequest request) {
        try {
            if ((!request.isSecure() && !localHttp) || body.length() > 16384) return denied();
            BridgeRequest input = json.readValue(body, BridgeRequest.class);
            boolean reset = "RESET".equals(input.action()) || "TOKEN_CHANGE".equals(input.action()) || "UNLOCK".equals(input.action());
            String key = reset ? settings.resetSecret() : settings.bridgeSecret();
            String timestamp = request.getHeader("X-Voion-Time");
            String nonce = request.getHeader("X-Voion-Nonce");
            String signature = request.getHeader("X-Voion-Signature");
            if (timestamp == null || nonce == null || signature == null
                    || !nonce.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")) return denied();
            long time = Long.parseLong(timestamp);
            long now = Instant.now().getEpochSecond();
            // 使用区间比较，避免极端时间戳在相减/绝对值运算中溢出。
            if (time < now - 120 || time > now + 120) return denied();
            String expected = ErpServiceSignature.sign(key, timestamp + "\n" + nonce + "\n" + body);
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), signature.getBytes(StandardCharsets.US_ASCII))) {
                return denied();
            }
            // 在共享数据库中认领 nonce，多实例和进程重启都不能重放同一请求。
            jdbc.update("DELETE FROM mxk_voion_nonce WHERE created_at<DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 5 MINUTE)");
            if (jdbc.update("INSERT IGNORE INTO mxk_voion_nonce(nonce) VALUES (?)", nonce) != 1) return denied();
            if (("AUTHENTICATE_OR_MIGRATE".equals(input.action()) || "CHECK_IDENTITY".equals(input.action()))
                    && !settings.sourceId().equals(input.sourceId())) {
                return ResponseEntity.badRequest().body(new ErpMigrationService.Result("INVALID_REQUEST", null, 0));
            }
            ErpMigrationService.Result result = switch (input.action()) {
                case "VERIFY" -> migration.verify(input.username(), input.password());
                case "AUTHENTICATE_OR_MIGRATE" -> migration.authenticateOrMigrate(input.username(), input.password(), input.operationId());
                case "VERSION" -> migration.version(input.username());
                case "CHECK_IDENTITY" -> migration.checkIdentity(input.userId());
                case "UNLOCK" -> migration.unlock(input.username(), input.operationId());
                case "CHANGE", "RESET", "TOKEN_CHANGE" -> migration.change(input.username(), input.password(), input.newPassword(), reset,
                        input.operationId(), input.credentialVersion(), true);
                case "STATUS" -> migration.operation(input.operationId());
                default -> new ErpMigrationService.Result("INVALID_REQUEST", null, 0);
            };
            return ResponseEntity.ok(result);
        } catch (ErpAuthenticationException ex) {
            int status = "SERVICE_UNAVAILABLE".equals(ex.getCode()) ? 503 : 200;
            return ResponseEntity.status(status).body(new ErpMigrationService.Result(ex.getCode(), null, 0));
        } catch (DataAccessException ex) {
            return ResponseEntity.status(503).body(new ErpMigrationService.Result("SERVICE_UNAVAILABLE", null, 0));
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(new ErpMigrationService.Result("INVALID_REQUEST", null, 0));
        }
    }

    /** 未通过服务身份验证时不披露用户是否存在。 */
    private static ResponseEntity<ErpMigrationService.Result> denied() {
        return ResponseEntity.status(401).body(new ErpMigrationService.Result("SERVICE_UNAUTHORIZED", null, 0));
    }

    /**
     * 固定的内部协议；密码字段仅在处理当前请求时使用。
     * @param action AUTHENTICATE_OR_MIGRATE、VERIFY、VERSION、CHECK_IDENTITY、CHANGE、RESET、TOKEN_CHANGE、UNLOCK 或 STATUS。
     * @param sourceId ERP 来源环境标识，首次迁移动作必须与服务端配置一致。
     * @param userId 已验证 OIDC sub，仅 CHECK_IDENTITY 使用。
     * @param username 规范用户名。
     * @param password 当前密码。
     * @param newPassword 新密码。
     * @param operationId 改密幂等标识。
     * @param credentialVersion 调用方观察到的版本。
     */
    public record BridgeRequest(String action, String sourceId, String userId, String username, String password, String newPassword,
            String operationId, long credentialVersion) {
        /** 防止框架或调试输出泄漏请求中的密码。 */
        @Override public String toString() { return "BridgeRequest[credentials=redacted]"; }
    }
}
