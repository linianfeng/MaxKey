"""离线核对两库导出，不连接数据库、不读取密码、不修改迁移登记。"""

import argparse
import csv
import json
from pathlib import Path

FIELDS = {"source_id", "source_row_id", "account_id", "user_id", "username", "operation_id", "phase"}


def read_export(path: Path, source_id: str):
    """校验列名、环境和来源行唯一性，拒绝混入试点或其他环境的数据。"""
    rows = {}
    with path.open(encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if not FIELDS.issubset(set(reader.fieldnames or [])):
            raise ValueError("导出缺少必需列")
        for row in reader:
            if row["source_id"] != source_id:
                raise ValueError("导出包含非指定来源环境")
            key = (row["source_id"], int(row["source_row_id"]))
            if key in rows:
                raise ValueError("来源行重复")
            rows[key] = row
    return rows


def compare(erp, maxkey):
    """比较永久 GUID、用户 ID、用户名、操作号及状态，报告缺失和未收敛身份。"""
    issues = []
    for key in sorted(erp.keys() | maxkey.keys()):
        left, right = erp.get(key), maxkey.get(key)
        if left is None or right is None:
            issues.append({"source_row_id": key[1], "issue": "MISSING_ERP" if left is None else "MISSING_MAXKEY"})
            continue
        mismatched = []
        for field in ("account_id", "user_id", "username", "operation_id"):
            a, b = left[field], right[field]
            if field in ("account_id", "operation_id"):
                a, b = a.lower(), b.lower()
            if not a or a != b:
                mismatched.append(field)
        if mismatched:
            issues.append({"source_row_id": key[1], "issue": "IDENTITY_CONFLICT", "fields": mismatched})
        if left["phase"] != "COMPLETE" or right["phase"] != "COMPLETE":
            issues.append({"source_row_id": key[1], "issue": "MIGRATION_PENDING"})
    return issues


def main():
    """输出不含凭据的 JSON 报告；差异或输入错误以非零退出码阻止扩大批次。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--erp", type=Path, required=True)
    parser.add_argument("--maxkey", type=Path, required=True)
    parser.add_argument("--source-id", required=True)
    args = parser.parse_args()
    try:
        erp = read_export(args.erp, args.source_id)
        maxkey = read_export(args.maxkey, args.source_id)
        issues = compare(erp, maxkey)
        print(json.dumps({"erp_count": len(erp), "maxkey_count": len(maxkey), "issues": issues}, ensure_ascii=False))
        return 1 if issues else 0
    except (ValueError, OSError):
        print(json.dumps({"error": "INVALID_EXPORT", "message": "请核对来源环境、列名、重复行及文件访问权限"}, ensure_ascii=False))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
