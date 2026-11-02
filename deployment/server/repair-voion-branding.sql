-- 修复首次初始化时由客户端字符集导致的旺盈机构名称乱码。
-- 仅适用于旺盈正式机构；不修改域名、账号、权限、密码或第三方登录配置。
SET NAMES utf8mb4;
USE maxkey;

UPDATE mxk_institutions
SET NAME = '旺盈集团',
    FULLNAME = '旺盈集团',
    frontTitle = '旺盈集团统一身份认证',
    CONSOLETITLE = '旺盈集团身份管理',
    LOGO = './assets/voion/logo.png'
WHERE ID = '1' AND DOMAIN = 'sso.voion.com';

-- 首次初始化曾用错误的客户端字符集写入管理员显示名；按机构和账号限定修复，避免影响其他组织。
UPDATE mxk_userinfo
SET DISPLAYNAME = '集团管理员'
WHERE USERNAME = 'admin'
  AND INSTID = '1'
  AND EXISTS (
      SELECT 1 FROM mxk_institutions
      WHERE ID = '1' AND DOMAIN = 'sso.voion.com'
  );
