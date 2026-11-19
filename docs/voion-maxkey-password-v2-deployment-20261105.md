# MaxKey 密码流程 V2 平台侧发布记录

2026-11-05 已部署到 `192.168.124.42:/opt/voion-sso`。按用户最终指示，仅先发布 MaxKey 一端；ERP/WCF 配套与强制改密自动登录的端到端验收，待用户更新 `192.168.121.252` 后统一进行。

## 版本与运行包

代码提交：`930d89bbfba936a1e3657c4afc7b48d835dce3c8`。

| 服务 | 镜像 | 运行 JAR SHA256 |
|---|---|---|
| auth | voion-sso/auth:20261105-password-v2-930d89bbf | 7e613acdfd89ce918b260c17024d97a0ef474dd68fb4052030b2b5ae70c72dac |
| admin | voion-sso/admin:20261105-password-v2-930d89bbf | ae7355fe9bee4c91728d857991f74aefd657c086fd22ee51cef89b3ee2f0f4da |

两个容器均验证运行包哈希与本地已验证发布包一致，运行中，重启次数为 0。原网关仅测试配置并 reload，没有重建 MySQL 或修改前端文件。

## 备份与数据库

备份目录：`/opt/voion-sso/backups/20261105T034650Z-password-v2-930d89bbf`。

包含 MySQL 一致性逻辑备份、配置/密钥/前端归档、旧双镜像归档及容器版本清单。gzip 完整性已检查，备份文件均为 600，目录为 700；`manifest.json` 保存大小及 SHA256。不在报告中复制配置内容、密码或密钥。

仅执行 MaxKey 的 `mysql-password-workflow.v2.sql`：增加密码事件、历史基线两张表，以及迁移/操作表的七个增量字段。没有执行 ERP SQL Server DDL、来源登记、授权脚本或业务数据写入。`.env`、`.env.erp` 与应用外部配置逐文件比较均与备份一致，未轮换服务密钥。

## 平台验证

- 员工入口、管理入口、OIDC 发现文档、JWKS 和管理配置接口均为 HTTP 200。
- issuer 和 OIDC 端点保持正式 HTTPS 域名；JWKS 返回 RSA 公钥，未暴露私钥字段。
- 登录端及管理端的 HMAC 版本查询均返回 SUCCESS。
- 错误签名请求返回 401；50125 使用原文完整凭据验密返回 SUCCESS。
- 50125 的密码未修改，与发布前备份中的凭据一致；未生成改密事件。
- 浏览器 OIDC 检查已到达真实登录页。页面需要人工验证码，因此没有代解或关闭验证码，完整交互授权未标为通过。

详细脱敏结果见 [JSON 验收证据](evidence/voion-maxkey-password-v2-deployment-20261105.json)。

## 当前兼容状态

旧 ERP 桥接协议仍可用。没有开启 ERP 来源的 V2 切换，因此不会因本轮 MaxKey 单端发布要求所有旧客户端立即升级。正式 WCF `192.168.121.252` 当前元数据中尚无新版原生改密接口，已按用户要求留待其更新。

本次验证不代表 ERP 原生强制改密、ERP 业务 Token 自动签发或完整浏览器 OIDC 授权已经端到端验收；这些项目在后续联合发布时完成。

## 回退入口

`/opt/voion-sso/releases/20261105-password-v2-930d89bbf/rollback.py` 已完成语法和 dry-run 验证，未实际回退。

```bash
cd /opt/voion-sso
python3 releases/20261105-password-v2-930d89bbf/rollback.py
# 审阅 dry-run 的两项镜像后，确需回退时执行：
python3 releases/20261105-password-v2-930d89bbf/rollback.py --apply
```

脚本只将两个应用镜像回退至 `20261103-erp-oidc2`，不自动恢复数据库快照。数据库增量结构保持向后兼容；不要用旧数据库快照覆盖发布后产生的新身份或密码变更。旧镜像同时保存在备份归档中。
