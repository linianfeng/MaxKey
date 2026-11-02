"""为首次服务器部署生成独立凭据及数据库初始化配置，禁止覆盖已有环境。"""
import crypt
import os
import secrets
from pathlib import Path
from admin_entry import render_sql
from render_nginx import public_settings, write_config

root = Path(os.environ.get('SSO_DEPLOY_ROOT', '/opt/voion-sso'))
os.umask(0o077)
if (root / '.env').exists():
    raise SystemExit('Existing environment detected; refusing to replace credentials')
public = public_settings(os.environ.get('SSO_PUBLIC_URL', 'https://sso.voion.com'))
root.mkdir(parents=True, exist_ok=True)
admin_password = secrets.token_urlsafe(24) + 'aA9!'
admin_hash = '{bcrypt}' + crypt.crypt(admin_password, crypt.mksalt(crypt.METHOD_BLOWFISH, rounds=2**11))
disabled_hash = '{bcrypt}' + crypt.crypt(secrets.token_urlsafe(48), crypt.mksalt(crypt.METHOD_BLOWFISH, rounds=2**11))
values = {
    **public,
    'SSO_BASE_DOMAIN': public['SSO_HOST'].partition('.')[2] or public['SSO_HOST'],
    # 员工认证 SPA 默认部署在域名根路径；Nginx 仍兼容旧 /maxkey/ 链接。
    'SSO_FRONTEND_PATH': '',
    'SSO_DB_ROOT_PASSWORD': secrets.token_urlsafe(36),
    'SSO_DB_PASSWORD': secrets.token_urlsafe(36),
    'SSO_JWT_SECRET': secrets.token_urlsafe(96),
    'SSO_REFRESH_SECRET': secrets.token_urlsafe(96)
}
(root / '.env').write_text(''.join(f'{key}={value}\n' for key, value in values.items()))
(root / '.env.erp').write_text('ERP_ENABLED=false\n')
(root / 'secrets').mkdir(mode=0o700, exist_ok=True)
(root / 'secrets' / 'initial-admin.txt').write_text('Username: admin\nPassword: ' + admin_password + '\n')

# 清理上游演示账号入口并替换管理员初始密码；不导入本地 ERP 身份数据。
sql = f"""SET NAMES utf8mb4;
USE maxkey;
-- 初始化客户端字符集可能继承 latin1；显式声明 UTF-8，避免中文品牌与管理员名称二次编码。
-- 同时废弃演示密码，避免依赖不同版本对停用状态的解释。
UPDATE mxk_userinfo SET STATUS=0,PASSWORD='{disabled_hash}',DECIPHERABLE='',SHAREDSECRET='' WHERE USERNAME <> 'admin';
UPDATE mxk_userinfo SET PASSWORD='{admin_hash}',DECIPHERABLE='',STATUS=1,ISLOCKED=6,BADPASSWORDCOUNT=0,PASSWORDLASTSETTIME=NOW(),SHAREDSECRET='',EMAIL='',MOBILE='',WORKEMAIL='',DISPLAYNAME='集团管理员' WHERE USERNAME='admin';
UPDATE mxk_apps SET STATUS=0;
UPDATE mxk_socials_provider SET STATUS=0;
UPDATE mxk_institutions SET NAME='旺盈集团',FULLNAME='旺盈集团',DOMAIN='{public['SSO_HOST']}',CONSOLEDOMAIN='{public['SSO_HOST']}',frontTitle='旺盈集团统一身份认证',CONSOLETITLE='旺盈集团身份管理',LOGO='./assets/voion/logo.png' WHERE ID='1';
"""
# 演示应用全部停用后，只恢复内置管理应用；保留现有管理员组的专属授权。
sql += render_sql(public['SSO_PUBLIC_URL'])
(root / 'init').mkdir(mode=0o750, exist_ok=True)
(root / 'init' / '99-bootstrap.sql').write_text(sql, encoding='utf-8')
os.chmod(root / 'init' / '99-bootstrap.sql', 0o644)
(root / 'data').mkdir(mode=0o750, exist_ok=True)
write_config(Path(__file__).with_name('nginx.conf.template'), root / 'nginx.conf', public['SSO_PUBLIC_URL'])
print('Deployment credentials and administrator bootstrap created; secrets were not printed.')
