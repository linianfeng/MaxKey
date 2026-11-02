# 旺盈集团统一认证平台服务器部署

部署主机为 `192.168.124.42`，目录为 `/opt/voion-sso`。正式入口为 `https://sso.voion.com`，TLS 在公司负载均衡器终止，转发至本机 HTTP 80 端口。

## 访问与负载均衡

| 用途 | 路径 | 本机目标 |
| --- | --- | --- |
| 员工入口 | `/` | Nginx 根路径静态前端 |
| 管理入口 | `/maxkey-mgt/` | Nginx 管理前端 |
| 认证接口 | `/sign/` | auth:9527 |
| 管理接口 | `/maxkey-mgt-api/` | admin:9526 |

负载均衡器应将 `sso.voion.com` 的完整路径转发到 `192.168.124.42:80`，保留路径及查询参数；不去除 `/sign/` 等前缀。根路径直接提供员工入口，旧 `/maxkey/` 临时重定向到根路径。本机 Nginx 向应用传递正式域名、HTTPS 协议和 443 外部端口，确保生成的回调不会暴露容器端口或降级为 HTTP。本机无需证书或 SSL 监听。

员工登录：`https://sso.voion.com/#/passport/login`。

旧员工链接 `https://sso.voion.com/maxkey/#/passport/login` 在兼容期内仍可访问。

Nginx 配置从 `nginx.conf.template` 生成。其他组织部署先用 `render_nginx.py --public-url https://<公开域名> --output nginx.conf` 生成配置，不能直接复用旺盈域名的生成示例。首次初始化可设置 `SSO_DEPLOY_ROOT` 和 `SSO_PUBLIC_URL`，由 `bootstrap.py` 同步生成机构域名与代理头。

管理登录：`https://sso.voion.com/maxkey-mgt/#/passport/login`。

员工门户中的“后台”通过内置 CAS 应用进入管理中心。首次部署会停用演示应用，但保留内置管理应用 `622076759805923328` 及其原有管理员组授权。普通用户不能通过该入口进入管理后台。

该应用的 `SERVICE`、`CALLBACKURL` 与 `maxkey.login.cas.service` 必须一致，均为 `${SSO_PUBLIC_URL}/maxkey-mgt/passport/trust/auth/`。此路径由管理前端 `public/passport/trust/auth/index.html` 承接，再将一次性票据转入 Angular 哈希路由；不能直接把带 `#` 的地址登记为 CAS 服务。管理端验票通过容器内网 `http://auth:9527/sign/authz/cas`，不会访问上游示例站点。

已有环境出现“后台”拒绝访问时，先检查内置应用状态、管理员组授权和实际回调；不要重跑 `bootstrap.py`。本次同类问题可在完整备份后定向修复：

```bash
cd /opt/voion-sso
./backup.sh
python3 admin_entry.py --public-url https://sso.voion.com --output repair-admin-entry.sql
# 审阅后执行；仅更新内置管理应用及 CAS 地址，不修改账号和用户组授权。
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --default-character-set=utf8mb4 -uroot maxkey' < repair-admin-entry.sql
```

同时发布上述静态回调页、更新 `config/application-deploy.properties` 的两项 `maxkey.login.cas.*`，并用模板重新生成 Nginx 配置。执行 `docker compose exec -T gateway nginx -t` 后 reload 网关，restart 管理服务以加载文件配置。若修改的是 Compose 环境变量则重建对应服务。重新登录员工门户以刷新会话中的应用权限，再点击“后台”验证直接进入管理中心；还需验证普通用户仍无管理应用授权。已有环境不要重新导入完整 `99-bootstrap.sql`。

## 首次交付

运行配置使用 `http,maxkey,deploy` 和 `http,maxkey-mgt,deploy` 三层 Spring profile。MySQL、认证服务、管理服务及 Nginx 由 Docker Compose 管理；仅 Nginx 发布 80 端口。容器使用 `unless-stopped` 重启策略，Docker 已启用开机启动。

管理员账号为 `admin`。初始随机密码只保存在部署主机的 `/opt/voion-sso/secrets/initial-admin.txt`，文件权限为 600，目录权限为 700。root 可在服务器上读取：

```bash
cat /opt/voion-sso/secrets/initial-admin.txt
```

数据库密码、JWT 和刷新签名密钥随机生成并保存在 `.env`，权限为 600。首次初始化脚本检测到 `.env` 即停止，避免重跑意外轮换凭据。不要把 `.env`、凭据、数据库快照或展开后的 Compose 配置提交到版本库。

当前已启用正式 ERP 来源 192.168.8.125 / ERPDATANEW，允许有效 ERP 账号首次登录后迁移；未导入本地试点身份数据。ERP 连接及桥接密钥由权限为 600 的 .env.erp 注入，ERP 服务端交付配置位于 secrets/erp-service-integration.json。员工与管理端均使用旺盈集团品牌；管理登录及机构中文编码修复见[管理端品牌修订](../../docs/voion-admin-login-branding.md)。

初始化 SQL 以 UTF-8 保存并显式声明 `SET NAMES utf8mb4`。手动导入也应指定 `mysql --default-character-set=utf8mb4`，避免客户端默认字符集把中文名称保存为乱码。

## 日常操作

以下命令在部署主机执行：

```bash
cd /opt/voion-sso
docker compose ps
docker compose logs --tail 100 auth admin gateway
docker compose config --quiet
```

重新启动应用与网关：

```bash
cd /opt/voion-sso
docker compose restart auth admin gateway
```

更新镜像或环境变量后用 `docker compose up -d` 重建相应服务；`restart` 不会重新加载环境变量。静态前端位于 `web` 根目录和 `web/maxkey-mgt`，旧 `web/maxkey` 目录在兼容期内保留；外部 Spring 配置位于 `config/application-deploy.properties`。持久数据库目录为 `data/mysql`，不得以删除数据目录的方式处理启动故障。根路径前端发布使用 `activate-root-frontend.py`，发布前必须执行 `backup.sh`。

## 备份与恢复

```bash
cd /opt/voion-sso
./backup.sh
```

脚本在 `backups/时间戳-进程号/` 下保存数据库事务快照、运行配置、密钥、镜像清单及完整静态目录，文件仅 root 可读。默认以脚本所在目录为部署目录，也可用第一个参数指定其他组织的目录。更新前执行一次并将备份复制到公司的备份存储；本机备份无法覆盖主机磁盘故障。

根路径发布与兼容、校验、回滚命令见 [根路径迁移方案](../../docs/voion-sso-root-path-migration.md)。更新认证端和网关使用 `docker compose up -d --no-deps --force-recreate auth gateway`，避免因网关依赖一并重建管理端。

恢复时确认所选备份时间，并使用同一备份中的运行配置、镜像和 `web.tar.gz` 静态资源。仅回滚入口时恢复该次发布的配置和静态目录，不覆盖身份库；完整灾难恢复才需要停服务并恢复数据库快照，完成后检查登录初始化与验证码接口。已有完成迁移的账号时不能切回不支持正式 ERP 来源的旧镜像或关闭 ERP 认证。

## 交付验证

2026-10-30 已验证本机 80 端口可访问员工及管理登录页，两个 `/login/get` 接口返回业务码 0，真实验证码为 120×40 且暖色配色符合配置。Nginx 配置检查通过，数据库健康，四个容器均正常运行。管理员密码已替换为 bcrypt，演示应用与其他演示账号未启用。

正式域名当前已可通过 HTTPS 访问。正式 ERP 已启用，带有效签名的内部 VERSION 请求返回 NOT_MANAGED（探测账号未迁移），无签名及重放请求均返回 401；两端登录初始化及验证码接口正常。真实用户首次迁移由本人通过登录页面完成。Windows 桌面 OIDC 应用尚待确定客户端回调后登记。
