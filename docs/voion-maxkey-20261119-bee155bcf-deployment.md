# MaxKey 20261119 本地容器构建与服务器发布记录

> **历史部署记录。** 本文的 `MAXKEY_MCP_ENABLED`、`maxkey.mcp.*` 和 MCP 专用 introspection 属于已撤销的过渡实现。自 2026-11-20 起 MaxKey 恢复通用 OAuth/OIDC，当前接入方式以 [mcp-integration.md](mcp-integration.md) 为准。

2026-11-19 将本地最新提交 `bee155bcf` 构建为容器镜像，并发布到 `192.168.124.42:/opt/voion-sso`。本次按“容器内编译、本地运行验证、导出镜像、服务器导入启动”的流程执行。

## 构建与产物

后端使用 `gradle:9.1-jdk21` 容器编译，JDK 为 21，Gradle 为 9.1，构建耗时约 2 分 10 秒。

| 服务 | JAR SHA256 | 运行镜像 |
|---|---|---|
| auth | `14fd36cd393a518c29be3c630f29e45877e7d60701e4ee10198baa1d165813da` | `voion-sso/auth:20261119-bee155bcf-container` |
| admin | `f3a304d182fb7713f03922eb40342472a38ff702dc3eb1d899fe81f54a698766` | `voion-sso/admin:20261119-bee155bcf-container` |

前端使用生产配置分别构建员工端和管理端，入口脚本为 `main-E5IZLUPM.js` 与 `main-VDDV2P2X.js`。运行镜像基于 `eclipse-temurin:21-jdk`，程序位于 `/app/application.jar`，外部配置通过 `SPRING_CONFIG_ADDITIONAL_LOCATION=file:/app/config/` 加载，堆参数与生产一致。

两镜像导出为 `images.tar.gz`，大小 581MB，SHA256 为 `1cd606f5d458d92293a99d26ef408b73955fed74827632d85f9e712a89a8c37e`。服务器导入后镜像内 JAR 哈希与本地一致。

## 发布内容

- Compose 将 auth/admin 镜像切换为上述两个导入镜像，并增加 `MAXKEY_MCP_ENABLED` 环境变量，默认 `false`。
- 外部配置增加 `maxkey.mcp.*` 三项，MCP 保持关闭，既有 SSO 入口不受影响。
- 网关配置增加 RFC 8414 发现地址、MCP introspection 固定代理和 `Forwarded` 头清理；配置检查通过后 reload。
- 员工端和管理端静态资源采用先同步哈希资源、再原子替换入口 HTML 的方式发布。
- 发布前备份位于 `/opt/voion-sso/backups/20261119-033250-4116336`，包含 MySQL、运行配置、密钥和前端归档。

## 验收结果

- 本地隔离库启动验证：auth/admin 均成功启动，两个登录初始化接口返回 `code=0`，OIDC 发现返回正常 issuer，启动日志无 ERROR。
- 公网 HTTP：`/`、`/maxkey-mgt/`、`/sign/login/get`、`/maxkey-mgt-api/login/get`、OIDC 发现和 RFC 8414 地址均返回 200。
- 容器：auth/admin 均为新镜像，重启次数为 0，MySQL 健康。
- 浏览器：管理员账号 `admin` 经验证码登录成功，仪表盘显示用户、组织、应用和访问统计；用户 `50125` 的状态显示为活动，编辑弹窗可见“用户状态=在职”“状态=活动”。弹窗仅打开检查，未提交修改。
- 员工端登录页和企微登录入口渲染正常。

## 回退

本次没有数据库结构变更。需要回退程序和静态资源时，在部署主机执行：

```bash
cd /opt/voion-sso
cp releases/20261119-bee155bcf/compose.before.yml compose.yml
cp releases/20261119-bee155bcf/application-deploy.before.properties config/application-deploy.properties
cp releases/20261119-bee155bcf/nginx.before.conf nginx.conf
docker compose up -d --no-deps --force-recreate auth admin
docker compose exec -T gateway nginx -s reload
```

如需同时恢复前端，解压 `releases/20261119-bee155bcf/web.before.tar.gz` 后按发布时的原子替换方式恢复。旧运行镜像 `20261109-wecom-erp-sync1` 与 `20261109-wecom-erp-sync1-quartz-credentials1` 仍保留在主机。
