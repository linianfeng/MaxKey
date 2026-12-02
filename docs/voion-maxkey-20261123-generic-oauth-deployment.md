# MaxKey 20261123 通用 OAuth/OIDC 容器构建与服务器发布记录

> 本次发布把本地工作区中“撤销 MCP 专用端点、恢复通用 OAuth/OIDC”的改动构建为容器镜像，并按“本地容器编译、本地隔离库验证、导出镜像、服务器导入启动”的流程发布到 `192.168.124.42:/opt/voion-sso`。

## 发布来源

| 项目 | 值 |
|---|---|
| 分支 | `voion-sso` |
| 基础提交 | `bee155bcf8f5018b48848f11080495ab7edd9a12`（2026-11-19 11:20:31 +0800） |
| 工作区状态 | 基于上述提交的未提交改动，47 个文件，+1006/-827（忽略换行差异） |
| 主要改动 | 撤销 MCP 专用发现与 introspection 端点；恢复 RFC 7662 通用令牌检查；员工登录页、企业微信回调、管理端用户列表调整 |
| 数据库结构 | 无变更 |

## 构建产物

后端使用 `gradle:9.1-jdk21` 容器编译，JDK 21，Gradle 9.1。

```bash
docker run --rm \
  -e GRADLE_USER_HOME=/gradle-home \
  -v maxkey-gradle-home:/gradle-home \
  -v /mnt/d/Lee/Project/VoionNext/MaxKey:/workspace \
  -w /workspace gradle:9.1-jdk21 \
  gradle :maxkey-protocols:maxkey-protocol-oauth-2.0:test \
    --tests "*IntrospectionEndpointTest" \
    --tests "*OAuth20ApprovalFlowTest" \
    :maxkey-webs:maxkey-web-maxkey:bootJar \
    :maxkey-webs:maxkey-web-mgt:bootJar \
    --no-daemon --console=plain
```

测试结果：`IntrospectionEndpointTest` 4 项、`OAuth20ApprovalFlowTest` 2 项，失败与错误均为 0。

| 服务 | JAR 大小 | JAR SHA256 | 服务器运行镜像 |
|---|---:|---|---|
| auth | 207,425,914 | `6ab183e587bc2e7aab4d5b3d9bcfaf39c03be75d0e2138bd647706c5838fe51d` | `voion-sso/auth:20261123-generic-oauth` |
| admin | 207,297,139 | `26124f3b65a83370d5faec12c3a05387858f8cf1263b83cc3766971b7121721a` | `voion-sso/admin:20261123-generic-oauth` |

前端使用生产配置构建：

| 前端 | 入口脚本 | 归档 SHA256 |
|---|---|---|
| 员工端 | `main-E66E5H6T.js` | `ee733f106c664a8b5344d9228972680f564a254336705474b2c1908df89117d7` |
| 管理端 | `main-W7DKJ6ZO.js` | `80a6b530d1184cbfb77f5d59e03e9fb2337c2c029ea85c6946494c51d321edda` |

两个运行镜像导出为 581MB 的 `images.tar.gz`，SHA256 为
`3396a7127edaef85dceaa884da844112d6e37fc70393ce8137d7048798ab5302`。
服务器导入后镜像 ID 为 auth `e9caf8450f83…`、admin `0bdacfed98b1…`；容器内
`/app/application.jar` 哈希与本地产物完全一致。

## 本地隔离库验证

使用本地 `voionpd_default` 网络和隔离库 `maxkey_verify_20261119a` 启动两个新镜像，
未新建容器网络，也未改动服务器数据库。

- auth/admin 均在约 50 秒内进入可服务状态，重启次数为 0。
- `/sign/login/get` 与 `/maxkey-mgt-api/login/get` 返回 `code=0`。
- `/sign/authz/oauth/v20/.well-known/openid-configuration` 返回 200。
- 本地 HTTP 验证环境通过配置覆盖
  `maxkey.oauth.authorization-server.issuer=https://localhost:19527/sign/maxkey`，
  满足新代码对 HTTPS issuer 的约束；生产环境由 `SSO_PUBLIC_URL` 直接推导。
- 启动日志无 `ERROR`/`Exception`。

## 服务器发布

| 项目 | 路径 |
|---|---|
| 发布目录 | `/opt/voion-sso/releases/20261123-generic-oauth` |
| 发布前备份 | `/opt/voion-sso/backups/20261123-004533-2781199` |
| 旧 Compose | `releases/20261123-generic-oauth/compose.before.yml` |
| 旧配置 | `releases/20261123-generic-oauth/application-deploy.before.properties` |
| 旧网关配置 | `releases/20261123-generic-oauth/nginx.before.conf` |
| 旧首页 | `releases/20261123-generic-oauth/index.before.html`、`mgt-index.before.html` |

本次配置调整：

- Compose 将 auth/admin 切换为 `20261123-generic-oauth`，并移除已废弃的
  `MAXKEY_MCP_ENABLED`。
- 外部配置删除已废弃的 `maxkey.mcp.*`，显式声明
  `maxkey.oauth.authorization-server.issuer=https://sso.voion.com/sign/maxkey`。
- 网关把固定 introspection 代理从
  `/sign/authz/oauth/v20/mcp/introspect` 调整为
  `/sign/authz/oauth/v20/introspect`。
- 前端先同步带哈希的静态资源，再原子替换两个 `index.html`。

滚动重建 auth 与 admin 后各约 10 秒即可服务；`nginx -t` 通过后 reload 网关。

## 验收结果

公网 HTTP：

| 地址 | 结果 |
|---|---|
| `https://sso.voion.com/` | 200，入口脚本 `main-E66E5H6T.js` |
| `https://sso.voion.com/maxkey-mgt/` | 200，入口脚本 `main-W7DKJ6ZO.js` |
| `https://sso.voion.com/sign/login/get` | 200，`code=0` |
| `https://sso.voion.com/maxkey-mgt-api/login/get` | 200，`code=0` |
| `https://sso.voion.com/sign/authz/oauth/v20/.well-known/openid-configuration` | 200，issuer 正确 |
| `POST /sign/authz/oauth/v20/introspect`（无凭据） | 401，`WWW-Authenticate: Basic realm="oauth2/introspect"` |
| 两个新入口脚本 | 200 |

容器：

- auth/admin 均为 `20261123-generic-oauth`，重启次数 0。
- MySQL 继续健康运行，未执行迁移。
- 发布后 auth/admin 日志无 `ERROR`/`Exception`；网关仅在滚动窗口内出现一次旧
  auth 地址的连接拒绝，reload 后未再出现。

浏览器：

- 员工端 `https://sso.voion.com/#/passport/login` 登录页渲染正常，账号登录、
  企业微信登录、验证码与语言切换均可见。
- 管理端 `https://sso.voion.com/maxkey-mgt/#/passport/login` 登录页渲染正常，
  账号密码已带入，验证码刷新控件可用。
- 管理后台登录后的仪表盘与用户管理页面需处理验证码；按 Computer Use 策略，
  代填验证码前需单独确认。

## 回退

本次没有数据库迁移。回退程序与静态入口：

```bash
cd /opt/voion-sso
cp releases/20261123-generic-oauth/compose.before.yml compose.yml
cp releases/20261123-generic-oauth/application-deploy.before.properties config/application-deploy.properties
cp releases/20261123-generic-oauth/nginx.before.conf nginx.conf
docker compose up -d --no-deps --force-recreate auth admin
docker compose exec -T gateway nginx -t
docker compose exec -T gateway nginx -s reload
cp releases/20261123-generic-oauth/index.before.html web/index.html
cp releases/20261123-generic-oauth/mgt-index.before.html web/maxkey-mgt/index.html
```

如需恢复完整前端目录，可解压备份
`/opt/voion-sso/backups/20261123-004533-2781199/web.tar.gz`。旧镜像
`20261119-bee155bcf-container` 仍保留在服务器，可直接回退。
