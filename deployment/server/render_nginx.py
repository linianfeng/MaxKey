"""按组织的公开入口生成 Nginx 配置，保留 Nginx 自身变量。"""

import argparse
import re
from pathlib import Path
from urllib.parse import urlsplit


def public_settings(public_url: str) -> dict[str, str]:
    """验证公开入口并提取固定代理头，拒绝路径、凭据及配置注入。"""
    parsed = urlsplit(public_url)
    if (parsed.scheme not in {"http", "https"} or not parsed.hostname
            or parsed.username is not None or parsed.password is not None
            or parsed.path not in {"", "/"} or parsed.query or parsed.fragment):
        raise ValueError("Public URL must contain only http(s), hostname and optional port")
    host = parsed.hostname.encode("idna").decode("ascii").lower()
    if not re.fullmatch(r"[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?", host):
        raise ValueError("Public hostname contains unsupported characters")
    if any(character.isspace() or ord(character) < 32 for character in public_url):
        raise ValueError("Public URL cannot contain whitespace or control characters")
    default_port = 443 if parsed.scheme == "https" else 80
    port = parsed.port if parsed.port is not None else default_port
    if not 1 <= port <= 65535:
        raise ValueError("Public port must be between 1 and 65535")
    authority = host if port == default_port else f"{host}:{port}"
    return {
        "SSO_HOST": host,
        "SSO_PUBLIC_URL": f"{parsed.scheme}://{authority}",
        "SSO_PUBLIC_AUTHORITY": authority,
        "SSO_PUBLIC_SCHEME": parsed.scheme,
        "SSO_PUBLIC_PORT": str(port),
    }


def render_config(template: str, settings: dict[str, str]) -> str:
    """只替换显式公开入口占位符，避免替换 $uri 等 Nginx 变量。"""
    for key, value in settings.items():
        template = template.replace("${" + key + "}", value)
    if re.search(r"\$\{SSO_[A-Z_]+\}", template):
        raise ValueError("Nginx template contains unresolved SSO placeholders")
    return template


def write_config(template: Path, output: Path, public_url: str) -> None:
    """生成配置并原位写入，以便已运行容器的文件绑定挂载读取新版配置。"""
    config = render_config(template.read_text(encoding="utf-8"), public_settings(public_url))
    output.write_text(config, encoding="utf-8", newline="\n")


def main() -> None:
    """提供与首次部署脚本共用的公开入口渲染命令。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--public-url", required=True)
    parser.add_argument("--template", type=Path, default=Path(__file__).with_name("nginx.conf.template"))
    parser.add_argument("--output", type=Path, default=Path("nginx.conf"))
    args = parser.parse_args()
    try:
        write_config(args.template, args.output, args.public_url)
    except ValueError as error:
        parser.error(str(error))
    print(f"Nginx configuration generated: {args.output}")


if __name__ == "__main__":
    main()
