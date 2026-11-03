"""通过 CLI 和真实 CSV 验证对账会阻止身份冲突及环境混用。"""

import csv
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class ReconciliationTest(unittest.TestCase):
    """只使用合成身份，不接触数据库。"""

    def run_report(self, field=None, value=None):
        """生成两份导出并通过公开命令入口执行。"""
        row = dict(source_id="test-source", source_row_id="1", account_id="stable-guid",
                   user_id="maxkey-id", username="synthetic", operation_id="operation-guid", phase="COMPLETE")
        with tempfile.TemporaryDirectory() as directory:
            paths = [Path(directory) / "erp.csv", Path(directory) / "maxkey.csv"]
            for index, path in enumerate(paths):
                copied = row.copy()
                if index == 1 and field:
                    copied[field] = value
                with path.open("w", encoding="utf-8-sig", newline="") as handle:
                    writer = csv.DictWriter(handle, fieldnames=list(row))
                    writer.writeheader()
                    writer.writerow(copied)
            result = subprocess.run([sys.executable, str(Path(__file__).resolve().parents[1] / "reconcile_migrations.py"),
                                     "--erp", str(paths[0]), "--maxkey", str(paths[1]), "--source-id", "test-source"],
                                    capture_output=True, text=True, encoding="utf-8")
            return result.returncode, json.loads(result.stdout)

    def test_equal_exports_pass(self):
        """完整一致的稳定身份允许继续发布。"""
        code, report = self.run_report()
        self.assertEqual(0, code)
        self.assertEqual([], report["issues"])

    def test_replaced_guid_blocks_batch(self):
        """同名同来源行仍不能掩盖永久身份被替换。"""
        code, report = self.run_report("account_id", "replacement-guid")
        self.assertEqual(1, code)
        self.assertEqual(["account_id"], report["issues"][0]["fields"])

    def test_pilot_export_is_rejected(self):
        """试点数据不能与指定的发布来源混用。"""
        code, report = self.run_report("source_id", "local-erp-pilot")
        self.assertEqual(2, code)
        self.assertEqual("INVALID_EXPORT", report["error"])


if __name__ == "__main__":
    unittest.main()
