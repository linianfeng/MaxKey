# ERP 正式认证配置

部署服务器：192.168.124.42，目录：/opt/voion-sso。入口：[旺盈统一认证](https://sso.voion.com/#/passport/login)。ERP 来源为 192.168.8.125 / ERPDATANEW，稳定来源标识为 voion-erp-prod-primary。旧 `/maxkey/` 入口在兼容期内保留跳转。

2026-10-30 已在认证端和管理端启用，镜像版本为 20261030-erp1。已验证正式库连接、HTTPS 登录初始化、验证码及 HMAC 有效签名、无签名拒绝和重放拒绝；尚未代用户执行真实首次登录迁移。

## 登录范围

服务器配置允许有效 ERP 账号首次通过统一认证页面登录。输入真实 ERP 密码并通过验证码后，程序创建 MaxKey 身份和 ERP 迁移登记；原生 MaxKey 账号保留原认证流程。停用、删除、锁定、空密码或存在工号歧义的账号不会自动放行。

已迁移账号后续由 MaxKey 校验密码，并继续检查 ERP 当前状态。普通验证失败或服务故障均不回退旧 ERP 密码。全量范围指允许符合条件的账号首次登录，不会批量导入用户或批量更新 ERP 密码。

## ERP 服务端凭据桥

接口为 POST https://sso.voion.com/sign/internal/voion/credentials，使用 HMAC-SHA256、120 秒时间窗及一次性 nonce。VERIFY 仅验证已迁移账号；未迁移账号不会由这个接口隐式创建。

实际配置和两类独立密钥保存在服务器 /opt/voion-sso/secrets/erp-service-integration.json，权限为 600。该文件包含 MaxKeyMigrationEnabled、MaxKeyCredentialEndpoint、MaxKeySourceId、MaxKeyBridgeSecret 和 MaxKeyResetSecret。root 可在服务器读取：

    cat /opt/voion-sso/secrets/erp-service-integration.json

普通密钥用于验证与普通改密；重置密钥只提供给完成操作者授权的 ERP 服务端。两类密钥均不能内嵌在 Windows 桌面程序。ERP 服务端仍需部署正式目标库校验和托管凭据路由，使已迁移账号的登录、改密及重置都走统一凭据服务。

## Windows 桌面 OIDC 接入

已确认后续采用 OpenID Connect / OAuth 2.0。桌面应用的回调地址和接入代码尚未提供，当前阶段先启用 ERP 迁移认证与服务桥，不登记任意回调地址。OIDC 客户端及其签名公钥、应用凭据在桌面接入时单独配置；上面的 HMAC 密钥不是 OIDC 客户端密钥或 token 验签证书。

## 运行与备份

ERP 运行变量由服务器 .env.erp 注入，包含正式库连接信息和桥接密钥；该文件不纳入版本管理。两个服务使用同一稳定来源和独立的 MySQL 主身份库。备份脚本已经包含 .env.erp 与 secrets，恢复时需要一并保留原密钥和迁移映射。

启用前已备份至 /opt/voion-sso/backups/20261030-113216。发生已完成迁移后，不能通过关闭 ERP 开关或删除登记恢复旧密码认证；应保留正式来源支持并核对原迁移操作。

启用后的配置、密钥及 MySQL 快照已保存至 /opt/voion-sso/backups/20261030-123327。
