# MaxKey 企业微信首登自动关联修复发布（2026-12-14）

2026-12-14 将企业微信首次登录不再强制手机号关联的修复发布到
`192.168.124.42:/opt/voion-sso`。本次只替换认证服务，管理端、OpenAPI、网关和
数据库结构不变。

## 发布来源

| 项目 | 值 |
|---|---|
| 分支 | `voion-sso` |
| 提交 | `7fe54b0ca` |
| 提交说明 | `fix(sso): 修复企业微信首登被要求绑定手机号` |
| JAR SHA-256 | `188db7ad7e55cdcb34f4b0537252b86a9da6ae42eb48e36e9d477e21c2eb44e7` |
| 认证镜像 | `voion-sso/auth:20261214-wecom-autobind1` |
| 基础镜像 | `voion-sso/auth:20261202-wecom-platform-login` |

新镜像基于线上原认证镜像，仅替换 `/app/application.jar`，避免带入工作区中其他
未提交改动。镜像内 JAR 和上传产物 SHA-256 一致。

## 行为修复

企业微信回调先复用平台已有绑定：已开通员工在 ERP 暂时不可用时仍可登录。没有
绑定时，再使用服务端 OAuth 已核验的企微 `UserId` 精确匹配 ERP
`pass_hd.user_name`，自动建立 ERP 托管身份和 `mxk_socials_associate` 关联。
不再进入手机号短信关联流程；ERP 无对应账号、账号停用/锁定或身份冲突时失败关闭。

## 用户核对

发布前对用户 `133625` 执行只读核对：

- ERP 中存在 1 个账号，有效、未删除、内部账号，无当前有效锁定。
- MaxKey 中已有该账号的 `VOION_ERP` 身份，迁移状态为 `IDENTITY_ONLY`。
- 发布前没有企业微信关联记录，符合自动关联条件。

真实企业微信登录仍需用户本人重新授权一次；授权成功后将自动建立关联，不再显示
“关联集团账号”手机号弹窗。

## 备份与发布产物

| 项目 | 路径 |
|---|---|
| 发布前完整备份 | `/opt/voion-sso/backups/20261214-022454-1551912` |
| 发布目录 | `/opt/voion-sso/releases/20261214-wecom-autobind1` |
| 旧 Compose | `releases/20261214-wecom-autobind1/compose.before.yml` |
| 新 Compose | `releases/20261214-wecom-autobind1/compose.after.yml` |
| 旧镜像信息 | `releases/20261214-wecom-autobind1/auth-image.before.json` |
| 新镜像信息 | `releases/20261214-wecom-autobind1/auth-image.after.json` |
| 发布验证 | `releases/20261214-wecom-autobind1/verification.txt` |

## 验收

- `auth` 容器运行新镜像，状态 `running`。
- 本机 `/sign/login/get` 返回 `code=0`。
- 本机企业微信授权地址接口返回 `code=0`。
- 新容器启动后 ERROR/Exception 计数为 0。
- 公网 `https://sso.voion.com/`、`/sign/login/get`、`/maxkey-mgt/` 和 OIDC
  发现地址均返回 HTTP 200；登录接口 `code=0`，OIDC issuer 正确。

## 回退

本次没有数据库迁移。需要回退时在部署主机执行：

```bash
cd /opt/voion-sso
cp releases/20261214-wecom-autobind1/compose.before.yml compose.yml
docker compose up -d --no-deps --force-recreate auth
docker compose exec -T gateway nginx -s reload
```

旧镜像 `voion-sso/auth:20261202-wecom-platform-login` 保留在主机。回退后企业微信
首登将恢复为“仅接受已有平台绑定”的行为。
