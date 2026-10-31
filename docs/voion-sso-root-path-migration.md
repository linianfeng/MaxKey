# 旺盈统一认证根路径部署方案

## 目标

员工统一认证入口使用 `https://sso.voion.com/`，浏览器内部路由为 `/#/passport/login`。认证 API、管理端和管理 API 继续使用独立路径：

| 用途 | 外部路径 |
| --- | --- |
| 员工登录 SPA | `/` |
| 认证 API | `/sign/` |
| 管理前端 | `/maxkey-mgt/` |
| 管理 API | `/maxkey-mgt-api/` |
| 企业微信认证文件 | `/WW_verify_<组织校验标识>.txt` |

旧 `/maxkey` 和 `/maxkey/` 首页由网关临时重定向到根路径；旧目录中的哈希资源和回调页继续保留，避免已有标签页刷新失败。兼容规则保留旧路径中的查询参数，适用于企业微信和其他第三方回调返回地址。

## 关键配置

- Angular 生产构建使用 `--base-href /`，前端容器根目录直接包含 `index.html`。
- `maxkey.server.frontend.uri` 从 `SSO_FRONTEND_PATH` 读取，正式根路径部署时为空字符串。
- 后端发行配置也采用相同默认值，普通启动脚本不会再自动回到旧 `/maxkey` 路径。
- `maxkey.server.uri` 仍指向 `/sign`，不要把认证 API 改到根路径。
- `maxkey.server.mgt.uri` 仍指向 `/maxkey-mgt-api`。
- Nginx 按路径优先级匹配 `/sign/` 和管理 API，通用 SPA 回退使用 `location /`，不能覆盖这些接口。
- `nginx.conf.template` 为网关配置来源，`nginx.conf` 是旺盈公开地址的生成示例。`render_nginx.py` 按公开地址生成固定代理头，保留 `$uri` 等 Nginx 变量。

## 发布流程

1. 在本地执行前端构建和测试，生成根路径归档，记录归档的 SHA-256。
2. 在服务器执行 `backup.sh`，备份数据库、密钥、配置、镜像和静态目录。
3. 将归档放入新的 `releases/<release>/` 目录，运行下方激活命令。脚本先核对指纹、根路径 base 和归档成员，再备份整个 `web` 目录、复制资源、原子替换 `index.html`；管理端、域名校验文件和旧 `web/maxkey` 目录不会删除或覆盖。
4. 上传 `nginx.conf.template` 和 `render_nginx.py`，按组织公开地址生成 `nginx.conf`；同步 `compose.yml` 和 `application-deploy.properties`，执行 `docker compose config --quiet`。
5. 执行 `docker compose exec -T gateway nginx -t`，通过后执行 `docker compose up -d --no-deps --force-recreate auth gateway`。使用 `--no-deps` 避免网关依赖导致管理服务被一并重建；MySQL 和管理端不需要重建。
6. 验证 `/`、`/maxkey/`、`/sign/login/get`、企业微信回调、管理端和注销流程。

`--force-recreate` 确保绑定挂载中的配置变更也重新加载；仅更新文件内容不会触发 Compose 配置哈希变化。

发布记录、归档指纹和静态目录备份放在同一 release 目录中。回滚时恢复对应的 `web-before-root-path.tar.gz`、Nginx 配置和 `SSO_FRONTEND_PATH=/maxkey`，再重建认证端和网关；不要删除数据库目录。

```bash
python3 render_nginx.py --public-url https://sso.voion.com --output nginx.conf
python3 activate-root-frontend.py \
  --archive releases/<release>/frontend-root.tar.gz \
  --sha256 <本地归档的SHA-256> \
  --release releases/<release> \
  --web-root /opt/voion-sso/web \
  --source-commit <Git提交号>
```

本地先在 `maxkey-web-frontend/maxkey-web-ng` 执行 `npm run build:prod`，再将 `dist/browser` 的内容打包为上述归档。容器部署先构建本仓库的 `voion-sso/frontend:local`，不复用仍按 `/maxkey/` 打包的上游前端镜像。

回滚需要同时恢复发布前的配置快照及 `.env` 中的前端路径；若配置恢复为旧版、未使用 `SSO_FRONTEND_PATH`，则沿用旧版 `/maxkey` 默认值。保留当前身份库，避免数据库快照覆盖上线后的真实用户操作。

## 其他组织部署

首次部署可通过环境变量指定 `SSO_DEPLOY_ROOT` 和 `SSO_PUBLIC_URL` 再运行 `bootstrap.py`。脚本将同一个公开地址写入 `.env`、机构域名和生成的 Nginx 代理头；已存在 `.env` 时拒绝重新初始化凭据。当前初始化脚本需要支持 `crypt` 的 Linux Python 版本，生产主机的现有 Python 满足要求。

本套发布脚本采用根路径布局，`SSO_FRONTEND_PATH` 保持为空。自定义 `/login` 等前缀需要配套调整前端构建与网关，不能只改该环境变量。域名校验文件使用各组织自己的文件名；企业微信认证文件规则支持 `WW_verify_*.txt`，文件缺失返回 404。

第三方回调地址以服务端实际生成的地址为准。根路径模式的企业微信回调为 `https://<公开域名>/passport/callback/workweixin`，同域授权仍由企业微信确认。下游 OIDC/SAML 应用的回调地址位于业务系统内，本次只移动员工前端，不改变 `/sign/` 下的协议接口、现有 Issuer 或应用登记。

Linux 部署目录的文本换行符通过 `.gitattributes` 固定为 LF，`backup.sh` 在 Git 中保留可执行权限。首次复制文件时仍须检查部署目录权限和挂载位置。

## 验证

运行 `python -B -m unittest discover -s deployment/server/tests -p test_root_deployment.py -v` 验证发布备份、重复执行保护、指纹错误、错误 base、目录穿越、管理端覆盖保护和跨组织代理头。前端登录回归使用 `npm run test:unit -- --include src/app/routes/passport/login/login.component.spec.ts`，生产构建使用 `npm run build:prod`。

全量前端测试目前存在历史主题测试的两个失效 import，无法通过编译；本次定向登录回归和生产构建通过，未将全量测试记为通过。

发布后运行 `python3 verify_root_deployment.py --url http://127.0.0.1 --public-url https://sso.voion.com --wecom --verification-file WW_verify_P77djTLvdQ0jgxf9.txt --output releases/<release>/verification.json`。其他组织替换公开地址和本组织校验文件名；未配置企业微信时省略相关参数。该工具不携带浏览器会话，不输出 OAuth state，并将 302 原始状态、查询参数保留、静态资源、管理端、认证接口及企业微信回调纳入检查。

## 2026-10-31 发布结果

正式入口已切换到 `https://sso.voion.com/#/passport/login`，旧登录书签会进入同一根路径页面。新企业微信回调为 `https://sso.voion.com/passport/callback/workweixin`，官方登录面板正常加载。

5 项部署脚本测试、8 项登录组件测试、生产构建、隔离 Nginx 容器路由验证及正式 HTTPS 的 15 项检查通过。最终配置更新只重建认证端和网关；管理端与 MySQL 保持原容器，认证启动后的 ERROR 计数为 0。证据见 [检查记录](evidence/voion-sso-root-path-20261031.json)。

迁移前备份为 `/opt/voion-sso/backups/20261031-125024`。随后按新版脚本生成的数据库、配置、密钥和完整静态目录备份为 `/opt/voion-sso/backups/20261031-131319-768182`。初始旧静态目录另保存在 `releases/20261031-root-path1/web-before-root-path.tar.gz`，最终配置及验证记录保存在 `releases/20261031-root-path2/`。
