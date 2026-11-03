# ERP 无感迁移及 OIDC 实现

2026-11-03 更新。完整配置、接口契约、发布步骤、测试范围和未完成的生产验收见 [ERP 实现说明](D:/Lee/Project/Voion/VoionCore/docs/maxkey-implementation.md)。实际 MaxKey 测试应用、服务器发布及账号 `50125` 的真实登录证据见 [联调记录](D:/Lee/Project/Voion/VoionCore/docs/maxkey-live-integration-20261103.md)。

MaxKey 本次改动：

- 内部桥新增 `AUTHENTICATE_OR_MIGRATE`，保留 VERIFY 只验已完成用户；首次迁移重试复用操作号，所有新认证重验当前密码。
- 新增 `CHECK_IDENTITY` 与特权 `UNLOCK`；核对来源状态、MaxKey 机构/用户名/启用/锁定及双边永久身份登记。
- OIDC ID Token 遵守客户端 subject 配置，解决 `subject=userId` 时与 UserInfo 不一致的问题。ERP Web/桌面应用分别使用独立 client_id 和发现文档，配置 RS256、userId subject 和 NORMAL UserInfo。
- 新增只读两库导出与 CSV 对账、SQL Server 运行角色、数据库过程和 SQL Agent 密码写入者盘点脚本。

ERP 相应增加自动首迁移路由、失败关闭、特权改密/解锁权限核对、OIDC Web/桌面 API、系统浏览器回环适配器、客户端会话初始化入口和旧 OAuth 收口开关。生产开关默认关闭。后续已创建独立真实 OIDC 测试应用 `1314779860157120512`，只向专用组内测试用户授权，未修改用户密码。

隔离测试使用独立临时 MySQL schema、临时 SQL Server 容器和合成账号；authentication-provider 37 项及 CSV 对账 3 项通过，.NET OIDC 协议与跨语言 HTTP/HMAC 联调通过。本次 OIDC 模块扩展到 16 项并全部通过，覆盖公共客户端 PKCE、精确回调、发现缓存、Jackson 3 Token 输出、UserInfo 登录名及稳定 subject。服务器认证和管理镜像已更新为 `20261103-erp-oidc2`，账号 `50125` 的真实浏览器 + 本地共用 .NET 客户端登录通过。完整 ERP 业务权限/公司切换、产品界面接线和全局注销仍需对应环境验收。
