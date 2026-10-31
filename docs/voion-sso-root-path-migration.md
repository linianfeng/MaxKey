# 旺盈统一认证根路径部署方案

## 目标

员工统一认证入口使用 `https://sso.voion.com/`，浏览器内部路由为 `/#/passport/login`。认证 API、管理端和管理 API 继续使用独立路径：

| 用途 | 外部路径 |
| --- | --- |
| 员工登录 SPA | `/` |
| 认证 API | `/sign/` |
| 管理前端 | `/maxkey-mgt/` |
| 管理 API | `/maxkey-mgt-api/` |
| 企业微信认证文件 | `/WW_verify_P77djTLvdQ0jgxf9.txt` |

旧 `/maxkey` 和 `/maxkey/` 首页由网关临时重定向到根路径；旧目录中的哈希资源和回调页继续保留，避免已有标签页刷新失败。兼容规则保留旧路径中的查询参数，适用于企业微信和其他第三方回调返回地址。

## 关键配置

- Angular 生产构建使用 `--base-href /`，前端容器根目录直接包含 `index.html`。
- `maxkey.server.frontend.uri` 从 `SSO_FRONTEND_PATH` 读取，正式根路径部署时为空字符串。
- `maxkey.server.uri` 仍指向 `/sign`，不要把认证 API 改到根路径。
- `maxkey.server.mgt.uri` 仍指向 `/maxkey-mgt-api`。
- Nginx 的根 SPA 回退必须位于 API 路由之后的通用匹配中；`/sign/` 和管理 API 继续反向代理到各自服务。

## 发布流程

1. 在本地执行前端构建和测试，生成根路径归档。
2. 在服务器执行 `backup.sh`，备份数据库、密钥、配置、镜像和静态目录。
3. 将归档放入新的 `releases/<release>/` 目录，运行 `activate-root-frontend.py`。脚本先备份整个 `web` 目录，再复制根路径资源，最后原子替换 `index.html`；旧 `web/maxkey` 目录不会删除。
4. 上传并检查 `nginx.conf`、`compose.yml` 和 `application-deploy.properties`，执行 `docker compose config --quiet`。
5. 执行 `docker exec voion-sso-gateway-1 nginx -t`，通过后重建 `auth` 和 `gateway`，管理端无需重建。
6. 验证 `/`、`/maxkey/`、`/sign/login/get`、企业微信回调、管理端和注销流程。

发布记录、归档指纹和静态目录备份放在同一 release 目录中。回滚时恢复对应的 `web-before-root-path.tar.gz`、Nginx 配置和 `SSO_FRONTEND_PATH=/maxkey`，再重建认证端和网关；不要删除数据库目录。

## 其他组织部署

其他组织只需修改 `SSO_HOST`、`SSO_PUBLIC_URL` 和 `SSO_FRONTEND_PATH`。推荐将 `SSO_FRONTEND_PATH` 保持为空；若组织已有路径规划，可设置为 `/login` 等单一路径，并同步将 Angular 构建 `--base-href` 与 Nginx 静态前缀改成同一值。第三方回调地址必须使用服务端实际生成的地址登记，禁止开放任意回调。
