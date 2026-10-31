"""验证根路径发布的备份边界、旧入口保护和跨组织配置。"""

import hashlib
import importlib.util
import io
import subprocess
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

SERVER = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("root_deployment_nginx", SERVER / "render_nginx.py")
renderer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(renderer)


class RootDeploymentTests(unittest.TestCase):
    """以隔离目录执行真实发布脚本，不连接任何生产服务。"""

    def setUp(self):
        """创建包含旧员工、管理端及组织域名校验文件的站点。"""
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.web = self.root / "web"
        self.web.mkdir()
        for name in ("maxkey/old.js", "maxkey-mgt/index.html", "WW_verify_test.txt"):
            item = self.web / name
            item.parent.mkdir(exist_ok=True)
            item.write_text("existing", encoding="utf-8")
        self.release = self.root / "release"
        self.archive = self.root / "frontend.tar.gz"

    def _package(self, members=None):
        """生成最小前端包，允许加入错误路径以验证发布拒绝行为。"""
        files = members if members is not None else {"index.html": '<base href="/">', "main-new.js": "new"}
        with tarfile.open(self.archive, "w:gz") as archive:
            for name, text in files.items():
                body = text.encode("utf-8")
                member = tarfile.TarInfo(name)
                member.size = len(body)
                archive.addfile(member, io.BytesIO(body))
        return hashlib.sha256(self.archive.read_bytes()).hexdigest()

    def _publish(self, fingerprint, release=None):
        """调用实际命令入口并捕获输出，不将临时内容写进仓库。"""
        return subprocess.run([
            sys.executable, "-B", str(SERVER / "activate-root-frontend.py"),
            "--archive", str(self.archive), "--sha256", fingerprint,
            "--release", str(release or self.release), "--web-root", str(self.web),
            "--source-commit", "synthetic-test",
        ], capture_output=True)

    def test_publish_preserves_existing_routes_and_recoverable_backup(self):
        """新入口发布成功后，旧入口、管理端及域名校验文件仍可恢复。"""
        fingerprint = self._package()
        result = self._publish(fingerprint)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.web / "main-new.js").read_text(), "new")
        for name in ("maxkey/old.js", "maxkey-mgt/index.html", "WW_verify_test.txt"):
            self.assertEqual((self.web / name).read_text(), "existing")
        backup = self.release / "web-before-root-path.tar.gz"
        with tarfile.open(backup) as archive:
            self.assertEqual(archive.extractfile("web/maxkey-mgt/index.html").read(), b"existing")
        backup_hash = hashlib.sha256(backup.read_bytes()).hexdigest()
        self.assertNotEqual(self._publish(fingerprint).returncode, 0)
        self.assertEqual(hashlib.sha256(backup.read_bytes()).hexdigest(), backup_hash)

    def test_invalid_archives_are_rejected_before_backup_or_live_writes(self):
        """错误前缀、目录穿越、管理端覆盖及指纹错误均须在写入前拒绝。"""
        cases = [
            ({"index.html": '<base href="/maxkey/">'}, None),
            ({"index.html": '<base href="/">', "../outside.txt": "unsafe"}, None),
            ({"index.html": '<base href="/">', "maxkey-mgt/index.html": "unsafe"}, None),
            ({"index.html": '<base href="/">', "WW_verify_test.txt": "unsafe"}, None),
            ({"index.html": '<base href="/">'}, "0" * 64),
        ]
        for files, incorrect in cases:
            with self.subTest(files=list(files), incorrect=incorrect is not None):
                fingerprint = self._package(files)
                self.assertNotEqual(self._publish(incorrect or fingerprint).returncode, 0)
                self.assertFalse(self.release.exists())
                self.assertFalse((self.web / "index.html").exists())
                self.assertEqual((self.web / "maxkey-mgt/index.html").read_text(), "existing")

    def test_release_inside_live_web_root_is_rejected(self):
        """拒绝把备份放入线上目录，防止递归打包和备份被公开访问。"""
        fingerprint = self._package()
        self.assertNotEqual(self._publish(fingerprint, self.web / "release").returncode, 0)
        self.assertFalse((self.web / "release").exists())

    def test_another_organization_renders_its_own_host_and_port(self):
        """另一个组织的域名和端口应完整写入代理头且保留 Nginx 变量。"""
        template = (SERVER / "nginx.conf.template").read_text(encoding="utf-8")
        generated = renderer.render_config(template, renderer.public_settings("https://login.example.test:8443"))
        self.assertIn("proxy_set_header Host login.example.test:8443;", generated)
        self.assertIn("proxy_set_header X-Forwarded-Port 8443;", generated)
        self.assertIn("$uri", generated)
        self.assertIn("$proxy_add_x_forwarded_for", generated)
        self.assertNotIn("sso.voion.com", generated)
        self.assertEqual(renderer.render_config(template, renderer.public_settings("https://sso.voion.com")),
                         (SERVER / "nginx.conf").read_text(encoding="utf-8"))

    def test_public_url_rejects_credentials_paths_and_configuration_injection(self):
        """公开入口不接受 URL 凭据、路径或可进入配置文件的控制字符。"""
        for url in ("https://user:pass@example.test", "https://example.test/path", "https://example.test:0",
                    "https://example.test?x=1", "https://example.test/;", "https://example.test\n"):
            with self.subTest(url=url), self.assertRaises(ValueError):
                renderer.public_settings(url)


if __name__ == "__main__":
    unittest.main()
