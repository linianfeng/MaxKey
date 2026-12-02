# MaxKey 20261130 目录 API 与容器发布记录

2026-11-30 将本地 `voion-sso` 分支（`0f6b17cbc` 及工作区改动）构建为容器镜像，
发布到 `192.168.124.42:/opt/voion-sso`。

## 发布来源

| 项目 | 值 |
|---|---|
| 分支 | `voion-sso` |
| 提交 | `0f6b17cbc78626c101588967a440117e21d672e6` |
| 提交说明 | `feat(directory): 新增机构隔离的只读用户与组织目录接口` |
| 工作区 | 基于上述提交的未提交改动，47 个文件 |
| 新增服务 | `openapi`（`maxkey-web-openapi`，端口 9525，上下文 `/maxkey-openapi`） |
| 数据库结构 | 无变更 |

## 构建与测试

后端使用 `gradle:9.1-jdk21` 容器编译，测试结果：

| 测试 | 数量 | 结果 |
|---|---:|---|
| `DirectoryContractTest` | 3 | 全部通过 |
| `DirectoryRouteTest` | 1 | 通过 |
| `IntrospectionEndpointTest` | 4 | 全部通过 |
| `OAuth20ApprovalFlowTest` | 2 | 全部通过 |

前端使用生产配置重新构建，入口仍为员工端 `main-E66E5H6T.js`、管理端
`main-W7DJK6ZO.js`。

## 镜像

| 服务 | 镜像 | JAR SHA256 | 服务器镜像 ID |
|---|---|---|---|
| auth | `voion-sso/auth:20261130-0f6b17cbc-container` | `6fa52ac1d4ad682cfa12c104536c57ea3ed549be8d0c05faaf27b25b79c3d8d5` | `31c27d9f068bc0bf673604b8548c6550dad459274bcb45e95236ff6857cc463e` |
| admin | `voion-sso/admin:20261130-0f6b17cbc-container` | `579e8092ff8c6b543c55102f9c42d501859dff9cd17d3a9e07a8e6a542efeee3` | `47b4a9dd1abb4b275f2daf527f41352b839ffad656d97eaad5deef15a3b5d1a7` |
| openapi | `voion-sso/openapi:20261130-0f6b17cbc-r2` | `e3e14c228bc69717873619f7cdac7f027bef8d97e8fb8ed7b8ee53446b76e9e3` | `f57d43a4ac43d80855e34bd17307b2a8c243a7e50f1eeba29b5e2f3e10151684` |

产物校验：

| 文件 | SHA256 |
|---|---|
| `maxkey-images-20261130.tar.gz` | `2259afccdfec8c90e03458037359dd5623d40cc64070b32433c13df4b25fdb53` |
| `openapi-r2-20261130.tar.gz` | `8f9d611fd267f19452b7e4c720c188bf7ff6147706c1e28c874ca548fd79c1d5` |
| `ng-20261130.tar.gz` | `b5b1d37b99479cba319045af869c8695801c24a0cffe08074b4d51cecbffbd5e` |
| `mgt-20261130.tar.gz` | `5547a21b59d09ed8447ec65dd5c4cc03f926c25ab5ccc96322ab7c0ad467d91a` |

## openapi HTTP 状态修复

首次发布发现 `DirectoryController` 抛出的 `ResponseStatusException` 被全局异常
处理器包装为 HTTP 200，而接口文档要求缺凭据 401、凭据错误 403。已在控制器内
增加专用异常处理，仅影响目录入口：

- 无 Basic 凭据：HTTP 401，`DIRECTORY_CREDENTIAL_REQUIRED`
- 凭据错误：HTTP 403，`DIRECTORY_ACCESS_DENIED`

auth/admin 的全局异常行为未改动。openapi 以 `r2` 镜像重新发布。

## 服务器发布

| 项目 | 路径 |
|---|---|
| 发布目录 | `/opt/voion-sso/releases/20261130-0f6b17cbc` |
| 发布前完整备份 | `/opt/voion-sso/backups/20261130-091423-4033585` |
| 旧 Compose | `releases/20261130-0f6b17cbc/compose.before.yml` |
| 旧网关配置 | `releases/20261130-0f6b17cbc/nginx.before.conf` |
| 旧首页 | `index.before.html`、`mgt-index.before.html` |

Compose 变更：

- auth/admin 切换到 `20261130-0f6b17cbc-container`。
- 新增 `openapi` 服务，使用 `http,maxkey-openapi,deploy` 配置，`ERP_ENABLED=false`。
- gateway 依赖增加 `openapi`。

网关只发布两个目录端点，不暴露 OpenAPI 宿主的其他历史 REST 接口：

- `/maxkey-openapi/api/idm/Directory/Users/.search`
- `/maxkey-openapi/api/idm/Directory/Organizations/.search`

注意：`nginx.conf` 是单文件 bind mount，直接 `install`/`mv` 替换会改变 inode，
容器仍读取旧文件。发布时需要重建 gateway 容器，或原地覆盖同一 inode。

## 验收结果

公网 HTTP：

| 地址 | 结果 |
|---|---|
| `/`、`/maxkey-mgt/` | 200，入口脚本正确 |
| `/sign/login/get`、`/maxkey-mgt-api/login/get` | 200，`code=0` |
| OIDC discovery | 200 |
| `/maxkey-openapi/.../Users/.search`（无凭据） | 401，JSON `DIRECTORY_CREDENTIAL_REQUIRED` |
| `/maxkey-openapi/.../Organizations/.search`（无凭据） | 401，JSON `DIRECTORY_CREDENTIAL_REQUIRED` |
| 目录端点（错误 Basic） | 403，JSON `DIRECTORY_ACCESS_DENIED` |

容器：

- auth/admin/openapi/gateway 均 running，重启次数 0。
- 容器内 JAR 哈希与本地产物一致。
- auth/admin/openapi 发布后日志无 ERROR/Exception。
- MySQL 健康，用户状态保持 `status=0` 183 个、`status=1` 8043 个。

## 回退

程序回退：

```bash
cd /opt/voion-sso
docker compose rm -sf openapi
cp releases/20261130-0f6b17cbc/compose.before.yml compose.yml
cat releases/20261130-0f6b17cbc/nginx.before.conf > nginx.conf
docker compose up -d --no-deps --force-recreate gateway auth admin
```

前端回退：

```bash
cd /opt/voion-sso
cp releases/20261130-0f6b17cbc/index.before.html web/index.html
cp releases/20261130-0f6b17cbc/mgt-index.before.html web/maxkey-mgt/index.html
```

完整前端目录可从
`/opt/voion-sso/backups/20261130-091423-4033585/web.tar.gz` 恢复。
