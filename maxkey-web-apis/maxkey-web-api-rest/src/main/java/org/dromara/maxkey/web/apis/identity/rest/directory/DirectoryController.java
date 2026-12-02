package org.dromara.maxkey.web.apis.identity.rest.directory;

import jakarta.servlet.http.HttpServletRequest;
import org.dromara.maxkey.crypto.password.PasswordReciprocal;
import org.dromara.maxkey.entity.Message;
import org.dromara.maxkey.entity.apps.Apps;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.dromara.maxkey.persistence.service.AppsService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 通用只读目录入口；不继承管理端会话，也不接受跨机构查询。 */
@RestController
@RequestMapping("/api/idm/Directory")
public class DirectoryController {
    private final AppsService apps;
    private final DirectoryReader reader;

    /** 注入应用凭据服务和目录查询服务。 */
    public DirectoryController(AppsService apps, DirectoryReader reader) {
        this.apps = apps;
        this.reader = reader;
    }

    /** 查询来源机构的完整组织页，包含停用状态供消费者审核。 */
    @GetMapping("/Organizations/.search")
    public Message<DirectoryPage<DirectoryOrganization>> organizations(HttpServletRequest request,
            @RequestParam String instId, @RequestParam(defaultValue = "1") int pageNumber,
            @RequestParam(defaultValue = "200") int pageSize) {
        authorize(request, instId, pageNumber, pageSize);
        return Message.ok(reader.organizations(instId, pageNumber, pageSize));
    }

    /** 查询用户及完整主兼职页；空组织列表与字段缺失具有不同语义。 */
    @GetMapping("/Users/.search")
    public Message<DirectoryPage<DirectoryUser>> users(HttpServletRequest request,
            @RequestParam String instId, @RequestParam(defaultValue = "1") int pageNumber,
            @RequestParam(defaultValue = "200") int pageSize) {
        authorize(request, instId, pageNumber, pageSize);
        return Message.ok(reader.users(instId, pageNumber, pageSize));
    }

    /**
     * 保持目录接口的 HTTP 状态契约，避免全局异常处理器把 400/401/403 统一包装成 200。
     *
     * @param exception 目录鉴权或参数校验抛出的状态异常
     * @return 与异常状态码一致的 HTTP 响应
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Message<String>> directoryStatus(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return ResponseEntity.status(exception.getStatusCode())
                .body(new Message<>(status, exception.getReason()));
    }

    /** 即使上层拦截器允许旧 API，也必须再次检查本入口的只读应用和机构边界。 */
    private void authorize(HttpServletRequest request, String instId, int page, int size) {
        if (page < 1 || size < 1 || size > 500 || instId == null || instId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DIRECTORY_QUERY_INVALID");
        }
        String authorization = request.getHeader("Authorization");
        String[] credential;
        try {
            if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
                throw new IllegalArgumentException();
            }
            credential = new String(Base64.getDecoder().decode(authorization.substring(6).trim()), StandardCharsets.UTF_8).split(":", 2);
            if (credential.length != 2 || credential[0].isBlank() || credential[1].isEmpty()) throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "DIRECTORY_CREDENTIAL_REQUIRED");
        }
        // 直接读取应用，撤销只读权限或禁用后不能继续使用缓存中的授权。
        Apps app = apps.get(credential[0], false);
        if (app == null || app.getStatus() != 1 || !"read".equalsIgnoreCase(app.getOpenapiRight())
                || !instId.equals(app.getInstId())
                || !PasswordReciprocal.getInstance().matches(credential[1], app.getSecret())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "DIRECTORY_ACCESS_DENIED");
        }
    }
}
