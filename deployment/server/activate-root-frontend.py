"""安全激活部署在域名根路径的员工认证前端，并保留可恢复备份。"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import tarfile
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath


def sha256(path: Path) -> str:
    """计算归档指纹，避免把错误构建发布到正式入口。"""
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def validate_members(archive: tarfile.TarFile) -> None:
    """拒绝绝对路径、目录穿越和非普通文件。"""
    for member in archive.getmembers():
        name = PurePosixPath(member.name)
        if name.is_absolute() or ".." in name.parts or (not member.isfile() and not member.isdir()):
            raise RuntimeError(f"Unexpected frontend archive member: {member.name}")
        # 员工包不能覆盖管理端、认证接口或组织已有的域名认证文件。
        if name.parts and (name.parts[0] in {"maxkey", "maxkey-mgt", "sign", "maxkey-mgt-api"}
                           or name.parts[0].startswith("WW_verify_")):
            raise RuntimeError(f"Reserved deployment path: {member.name}")


def parse_args() -> argparse.Namespace:
    """读取服务器发布目录、静态根目录和来源提交。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", required=True, type=Path)
    parser.add_argument("--sha256", required=True, help="本地构建归档的 SHA-256 指纹")
    parser.add_argument("--release", required=True, type=Path)
    parser.add_argument("--web-root", default=Path("/opt/voion-sso/web"), type=Path)
    parser.add_argument("--source-commit", default="unknown")
    return parser.parse_args()


def main() -> None:
    """备份整个静态目录，复制根路径 SPA，最后原子替换 index.html。"""
    args = parse_args()
    archive = args.archive.resolve()
    release = args.release.resolve()
    web_root = args.web_root.resolve()
    if not archive.is_file() or not web_root.is_dir():
        raise SystemExit("Archive or web root does not exist")
    if release == web_root or web_root in release.parents:
        raise SystemExit("Release and backup must be outside the live web root")
    if sha256(archive) != args.sha256.lower():
        raise SystemExit("Frontend archive fingerprint mismatch")
    # 在写备份和线上文件前检查包格式与根路径，避免错误构建进入发布流程。
    with tarfile.open(archive, "r:gz") as stream:
        validate_members(stream)
        index_member = next((item for item in stream.getmembers()
                             if PurePosixPath(item.name).as_posix() == "index.html" and item.isfile()), None)
        if index_member is None:
            raise SystemExit("Frontend archive does not contain index.html")
        with stream.extractfile(index_member) as index_stream:
            index_html = index_stream.read().decode("utf-8")
        if not re.search(r'<base\s+href=[\"\']/[\"\']\s*/?>', index_html):
            raise SystemExit("Frontend must be built with base href /")
    release.mkdir(parents=True, exist_ok=True)
    backup = release / "web-before-root-path.tar.gz"
    staging = release / "frontend-root"
    if backup.exists() or staging.exists():
        raise SystemExit("Release already has a backup; refusing to publish twice")

    with tarfile.open(backup, "w:gz") as stream:
        stream.add(web_root, arcname="web")

    staging.mkdir()
    with tarfile.open(archive, "r:gz") as stream:
        validate_members(stream)
        stream.extractall(staging)
    index = staging / "index.html"
    if not index.is_file():
        raise SystemExit("Frontend archive does not contain index.html")

    # 旧 /maxkey 目录不删除，保证灰度期间旧标签页及回滚均有文件可用。
    for item in staging.iterdir():
        destination = web_root / item.name
        if item.name == "index.html":
            continue
        if item.is_dir():
            shutil.copytree(item, destination, dirs_exist_ok=True)
        else:
            shutil.copy2(item, destination)
    temporary_index = web_root / ".index-root-path.tmp"
    shutil.copy2(index, temporary_index)
    os.replace(temporary_index, web_root / "index.html")

    record = {
        "release": release.name,
        "source_commit": args.source_commit,
        "archive": str(archive),
        "archive_sha256": sha256(archive),
        "activated_at_utc": datetime.now(timezone.utc).isoformat(),
        "web_root": str(web_root),
        "backup": str(backup),
        "legacy_maxkey_preserved": (web_root / "maxkey").is_dir(),
    }
    (release / "activation.json").write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(record, ensure_ascii=False))


if __name__ == "__main__":
    main()
