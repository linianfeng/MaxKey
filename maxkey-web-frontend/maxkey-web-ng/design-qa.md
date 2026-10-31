# 旺盈集团「01 品牌橙」登录页实施验证

final result: passed

## 目标与实现

用户确认采用 HTML 提案中的 01「品牌橙 · 集团门户」。本次修改员工统一认证前端 `maxkey-web-ng` 的认证布局和登录组件，沿用 Angular、NG-ZORRO、LESS 与现有认证服务。管理控制台 `maxkey-web-mgt-ng` 不在本轮改动范围。

- 选定参考：`../../docs/ui/voion-login/reference.png`。
- 浏览器实际截图：`../../docs/ui/voion-login/desktop.png`、`../../docs/ui/voion-login/mobile.png`。
- 整页并排比较：`../../docs/ui/voion-login/comparison.png`。
- 表单区域比较：`../../docs/ui/voion-login/form-comparison.png`。
- 实际预览：`http://localhost:8527/#/passport/login`，前端为本地生产构建产物，认证 API 代理到现有本机 MaxKey 后端。

桌面参考与实现均为 1280 × 720 CSS px / 1280 × 720 图像 px，density 1。对比图片直接并排放置原始截图，无拉伸或缩放；表单比较以相同坐标 `(740,80)-(1170,680)` 裁切。手机检查为 390 × 844，纵向滚动显示后续入口，无横向溢出。结束后恢复默认浏览器视口。

## 有意保留的功能差异

静态确认稿没有展示 Passkey 和第三方供应商；实际后端启用了 Passkey、企业微信、钉钉、Microsoft、Facebook。实现保留这些真实入口，故表单整体比确认稿高并向上居中，控件的核心顺序及品牌构图一致。验证码使用服务端真实图片；语言区域使用原有语言菜单。以上属于兼容已有认证功能的预期差异。

验证码是否显示仍由 `captchaType` 控制；扫码仍调用原有 SDK 及后端流程；密码提交、重定向和多因素认证逻辑没有重写。租户的自定义标识及标题优先于集团默认品牌。

## 五项视觉检查

1. 字体：集团布局使用 Microsoft YaHei / PingFang SC / Arial；登录控件沿用 Ant Design。中文标题、字段标签与辅助文案的层级对应确认稿，英文文案未裁切。
2. 布局：左右分栏、页头标识、完整制造主题横幅和底部品牌签名与参考一致。1280 × 720 下，账号及钉钉扫码两种状态均完整显示，scrollWidth=1280、scrollHeight=720。手机切为单栏，完整保留登录表单及后续认证入口。
3. 颜色：品牌橙 `#ed4b18` 用于主按钮、选项卡、焦点和链接；左侧采用原始橙色横幅及对应底色；未修改其他业务页面的全局主题变量。
4. 图像：集团标识、MES 横幅均为原始本地素材，保持比例；账号页图片全部加载成功。控件图标由现有 Ant Design 库提供，动态显隐图标显式注册。
5. 文案：欢迎标题、统一认证说明及集团品牌文案对应 01 方案。新增文案已补充简体、繁体和英文资源；按用户后续要求移除页面中的上游提供商署名及链接。

## 发现、修复与复查

- [P2，已修复] `header-i18n` 原组件宿主有弹性布局工具类，直接使用时语言菜单靠近标题。增加局部容器后，菜单已位于页头右侧。
- [P2，已修复] 新版 NG-ZORRO 输入容器自身携带 affix class，原选择器错误地查找其子容器，导致圆角和内边距未生效。修正复合选择器后，表单局部截图已对应确认稿。
- [P2，已修复] 默认相邻按钮规则给 Passkey 按钮添加左边距。局部移除后与主登录按钮对齐。
- [P2，已修复] 启用额外认证入口时，短屏页尾超出首屏；扫码 SDK 的固定 iframe 高度也造成纵向溢出。收紧短屏间距、供应商图标和 iframe 高度后，复查账号及扫码状态均为 1280 × 720，无页面溢出，二维码及底部提示完整可见。
- [P2，已修复] 手机隐藏语言文字时，图标也继承零字号。单独设置图标字号后，手机截图中地球及下拉图标可见。
- 最终整页及字段局部比较无剩余 P0/P1/P2 视觉问题。

## 实际验证

- `npm run build`：生产构建通过，组件样式未超过预算。
- 受影响的两个 LESS 文件：Stylelint 通过。
- 认证布局 TS、图标注册 TS、两个 HTML 模板：ESLint 通过。
- 登录组件 TS：对照 Git HEAD 执行同配置 ESLint，既有 24 项错误，本次为 22 项，无新增诊断；原有返回类型、SDK 类型忽略等问题未扩展处理。因此不宣称完整 ESLint 通过。
- 空表单提交：三个必填控件显示错误，不进行真实账号认证。
- 密码显隐：按钮名称、aria-pressed 和输入类型同步切换。
- 验证码刷新：实际后端返回新图片。
- 扫码：钉钉 SDK 实际生成二维码并展示提示，可切回账号模式；未扫描二维码或完成外部身份认证。
- 找回密码：进入原有子路由并返回登录正常。
- 语言：实际切换英文、检查布局，再恢复简体中文。
- Passkey 与第三方供应商：按真实后端配置显示；未操作凭据、注册通行密钥或完成第三方登录。
- 最终浏览器日志无 error；检查新增方法、属性和复杂兼容规则均有中文说明。

## 验收边界

本次完成前端源码及本地构建预览。未发布到正式环境；未使用真实账号执行完整登录、账号恢复或 MFA。当前验证不能替代这些业务流程的端到端验收。

## 后续调整：移除登录页提供商展示

- 按用户要求移除 `Powered by MaxKey`、提供商主页链接及许可悬浮提示，删除对应模板常量，底部仅保留“统一身份认证”。
- 应用名称和页面描述改为集团品牌，实际浏览器标题为“登录 - 旺盈集团”；停用原项目 favicon。
- 原始源码版权注释、LICENSE 和 NOTICE 文件保留。
- 生产构建、受影响样式及模板检查通过。浏览器检查正文未包含 `MaxKey` 或 `Powered by`，提供商链接数量为零，description 与 favicon 设置符合调整要求。
- 最新截图：`../../docs/ui/voion-login/provider-removed.png`。前述整页及字段对比图记录 01 方案最初落地状态，底部署名移除为后续明确批准的差异。

## 后续调整：验证码配色

- 修改共享验证码模块的 `kaptcha.properties`：背景 `#FFF8F3`、文字 `#7E3A23`、干扰线 `#B87655`。
- 切换为遵循字体颜色配置的 `DefaultWordRenderer`，保留 `UniqueTextCreator`、四位数字、120 × 40 尺寸、`Ripple` 扭曲和 `LightNoise` 干扰机制。
- `:maxkey-starter:maxkey-starter-captcha:jar` 打包通过；用已打包配置和实际 Java 渲染器生成四张样图，确认背景及文字颜色出现在输出像素中，尺寸及字符生成规则符合预期。
- 样张：`../../docs/ui/voion-login/captcha/captcha-palette.png`。此图由实际验证码生成器输出，不是前端模拟图。
- 配置阶段完成源码及模块打包验证；用户随后明确要求更新运行服务，部署验证如下。

## 验证码运行服务更新

- 已更新本机 Docker 服务 `maxkey`、`maxkey-mgt`，依次重建容器并等待启动完成，重新加载本机 Nginx 上游连接。
- 基于原运行镜像制作更新镜像，逐项校验应用 JAR：仅验证码模块内的 `kaptcha.properties` 内容发生变化，Java 类文件及其他应用资源保持一致。
- 员工端运行镜像：`maxkey-local:voion-sso`，image ID `8d2eeff1d8f91584778c9cb0a5210e503e0c43fe085f3381d73754b85b74aa34`。
- 管理端运行镜像：`maxkey-mgt-local:voion-sso`，image ID `b22b396ff122bc45ad4e2e098eed483240229d87b36c037f4b749f5940c0b588`。
- 原运行镜像保留为 `maxkey-local:captcha-backup-20261029`、`maxkey-mgt-local:captcha-backup-20261029`；如需回滚，将对应备份重新标记为 `voion-sso` 并按原 Compose 文件重新创建相应服务。
- 真实接口 `http://localhost:18080/sign/captcha` 及 `http://localhost:18080/maxkey-mgt-api/captcha` 均通过配色像素与尺寸检查；分别经各自 `login/get` 获取有效初始化状态后请求，不输出状态令牌或验证码答案。
- 接口图片证据：`../../docs/ui/voion-login/captcha/live-employee.png`、`../../docs/ui/voion-login/captcha/live-management.png`。
- 登录页实际显示证据：`../../docs/ui/voion-login/captcha/deployed-login.png`，本地预览 `http://localhost:8527/#/passport/login` 已连接更新后的后端。
- 本次运行环境更新仅涉及上述本机验证码后端服务，不代表已发布到集团外部域名。
