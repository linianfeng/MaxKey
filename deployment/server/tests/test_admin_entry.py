"""在无网络、无生产数据的 MySQL 容器中验证首次部署后的后台应用授权。"""
import contextlib
import io
import os
import runpy
import subprocess
import sys
import tempfile
import time
import types
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

SERVER = Path(__file__).resolve().parents[1]
APP_ID = '622076759805923328'


class AdminEntryDeploymentTests(unittest.TestCase):
    """通过实际初始化 SQL 和授权查询检查管理员可访问且普通用户不可访问。"""

    @classmethod
    def setUpClass(cls):
        """启动独立 MySQL，不发布端口，不挂载宿主目录。"""
        cls.container = 'voion-admin-entry-test-' + uuid.uuid4().hex[:10]
        subprocess.run(['docker', 'run', '-d', '--name', cls.container, '--network', 'none',
                        '--memory', '768m', '-e', 'MYSQL_ALLOW_EMPTY_PASSWORD=yes',
                        'mysql:8.4.2', '--character-set-server=utf8mb4'],
                       check=True, stdout=subprocess.DEVNULL)
        cls.addClassCleanup(subprocess.run, ['docker', 'rm', '-f', cls.container],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(60):
            # 初始化临时 mysqld 也会响应 ping；须等初始化结束及正式进程启动。
            logs = subprocess.check_output(['docker', 'logs', cls.container], stderr=subprocess.STDOUT)
            ready = subprocess.run(['docker', 'exec', cls.container, 'mysqladmin', 'ping', '-uroot'],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if b'MySQL init process done. Ready for start up.' in logs and ready.returncode == 0:
                return
            time.sleep(1)
        raise RuntimeError('Isolated MySQL did not become ready')

    def sql(self, statement):
        """仅在本测试创建的容器内执行 SQL。"""
        return subprocess.check_output(['docker', 'exec', '-i', self.container, 'mysql',
                                        '--default-character-set=utf8mb4', '-uroot', '-N'],
                                       input=statement.encode('utf-8')).decode('utf-8').strip()

    def setUp(self):
        """创建上游初始化所需的最小表及管理员专属应用授权。"""
        self.sql("""
DROP DATABASE IF EXISTS maxkey;
CREATE DATABASE maxkey CHARACTER SET utf8mb4;
USE maxkey;
CREATE TABLE mxk_userinfo (ID varchar(45), USERNAME varchar(45), STATUS int, PASSWORD text,
 DECIPHERABLE text, SHAREDSECRET text, ISLOCKED int, BADPASSWORDCOUNT int,
 PASSWORDLASTSETTIME datetime, EMAIL text, MOBILE text, WORKEMAIL text, DISPLAYNAME text, INSTID varchar(45));
INSERT INTO mxk_userinfo (ID,USERNAME,STATUS,INSTID) VALUES ('admin-id','admin',1,'1'),('employee-id','employee',1,'1');
CREATE TABLE mxk_apps (ID varchar(45) PRIMARY KEY, APPNAME text, PROTOCOL varchar(30),
 STATUS int, LOGINURL text, INSTID varchar(45));
INSERT INTO mxk_apps VALUES ('622076759805923328','Original management','CAS',1,'http://mgt.maxkey.top/maxkey-mgt','1'),
 ('demo-app','Demo','CAS',1,'http://example.invalid','1');
CREATE TABLE mxk_apps_cas_details (ID varchar(45) PRIMARY KEY, SERVICE text, CALLBACKURL text, INSTID varchar(45));
INSERT INTO mxk_apps_cas_details VALUES ('622076759805923328','http://mgt.maxkey.top/maxkey-mgt/passport/trust/auth',
 'http://mgt.maxkey.top/maxkey-mgt/passport/trust/auth','1');
CREATE TABLE mxk_groups (ID varchar(45) PRIMARY KEY);
INSERT INTO mxk_groups VALUES ('ROLE_ADMINISTRATORS'),('ROLE_ALL_USER');
CREATE TABLE mxk_access (APPID varchar(45), GROUPID varchar(45));
INSERT INTO mxk_access VALUES ('622076759805923328','ROLE_ADMINISTRATORS'),('demo-app','ROLE_ALL_USER');
CREATE TABLE mxk_socials_provider (STATUS int);
CREATE TABLE mxk_institutions (ID varchar(45), NAME text, FULLNAME text, DOMAIN text,
 CONSOLEDOMAIN text, frontTitle text, CONSOLETITLE text, LOGO text);
INSERT INTO mxk_institutions (ID) VALUES ('1');
""")

    def bootstrap_sql(self, public_url):
        """运行真实初始化入口，密码算法替身仅用于兼容 Windows 测试宿主。"""
        fake_crypt = types.SimpleNamespace(crypt=lambda *_: 'test-hash', mksalt=lambda *_, **__: 'test-salt',
                                          METHOD_BLOWFISH=object())
        with tempfile.TemporaryDirectory() as directory:
            with patch.dict(os.environ, {'SSO_DEPLOY_ROOT': directory, 'SSO_PUBLIC_URL': public_url}), \
                 patch.dict(sys.modules, {'crypt': fake_crypt}), \
                 patch.object(sys, 'path', [str(SERVER), *sys.path]), \
                 contextlib.redirect_stdout(io.StringIO()):
                runpy.run_path(str(SERVER / 'bootstrap.py'), run_name='__main__')
            return (Path(directory) / 'init/99-bootstrap.sql').read_text('utf-8')

    def authorized(self, groups):
        """使用登录服务相同的应用状态与用户组查询，避免只检查 SQL 文本。"""
        values = ','.join("'" + group + "'" for group in groups)
        result = self.sql("USE maxkey; SELECT DISTINCT app.id FROM mxk_apps app,mxk_access gp,mxk_groups g "
                          "WHERE app.id=gp.appid AND app.status=1 AND gp.groupid=g.id "
                          f"AND g.id IN ({values});")
        return set(result.splitlines()) if result else set()

    def test_first_deployment_keeps_management_for_administrators_only(self):
        """禁用演示应用后，管理后台仍仅对管理员组开放。"""
        self.sql(self.bootstrap_sql('https://sso.voion.com'))
        self.assertEqual(self.authorized(['ROLE_ADMINISTRATORS', 'ROLE_ALL_USER']), {APP_ID})
        self.assertEqual(self.authorized(['ROLE_ALL_USER']), set())
        self.assertEqual(self.sql("USE maxkey; SELECT STATUS FROM mxk_apps WHERE ID='demo-app';"), '0')
        self.assertEqual(self.sql("USE maxkey; SELECT DISPLAYNAME FROM mxk_userinfo WHERE USERNAME='admin';"), '集团管理员')

    def test_another_organization_uses_its_own_cas_callback(self):
        """自定义域名及端口写入注册的 CAS 服务和浏览器回调。"""
        self.sql(self.bootstrap_sql('https://login.example.test:8443'))
        expected = 'https://login.example.test:8443/maxkey-mgt/passport/trust/auth/'
        result = self.sql(f"USE maxkey; SELECT SERVICE,CALLBACKURL FROM mxk_apps_cas_details WHERE ID='{APP_ID}';")
        self.assertEqual(result, expected + '\t' + expected)

    def test_existing_deployment_repair_preserves_other_apps_and_grants(self):
        """已有环境的定向修复可重复执行，不停用真实应用或给普通用户授权。"""
        with patch.object(sys, 'path', [str(SERVER), *sys.path]):
            from admin_entry import render_sql
        repair = render_sql('https://sso.voion.com')
        self.sql(repair)
        self.sql(repair)
        self.assertEqual(self.authorized(['ROLE_ADMINISTRATORS', 'ROLE_ALL_USER']), {APP_ID, 'demo-app'})
        self.assertEqual(self.authorized(['ROLE_ALL_USER']), {'demo-app'})
        self.assertEqual(self.sql('USE maxkey; SELECT COUNT(*) FROM mxk_access;'), '2')

    def test_branding_repair_restores_admin_display_name(self):
        """品牌修复脚本可在机构域名保护条件下恢复管理员显示名。"""
        self.sql(self.bootstrap_sql('https://sso.voion.com'))
        self.sql("USE maxkey; UPDATE mxk_userinfo SET DISPLAYNAME='broken' WHERE USERNAME='admin';")
        self.sql((SERVER / 'repair-voion-branding.sql').read_text(encoding='utf-8'))
        self.assertEqual(self.sql("USE maxkey; SELECT DISPLAYNAME FROM mxk_userinfo WHERE USERNAME='admin';"), '集团管理员')


if __name__ == '__main__':
    unittest.main()
