"""通过只读 HTTP 请求检查根路径部署、旧入口兼容及认证接口。"""

import argparse
import json
import re
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from render_nginx import public_settings


class NoRedirect(HTTPRedirectHandler):
    """保留原始 302 响应，用于检查旧入口是否正确跳转并保留参数。"""

    def redirect_request(self, request, response, code, message, headers, new_url):
        """不跟随跳转，避免将最终的 200 误记为原始入口状态。"""
        return None


def main() -> None:
    """验证发布结果并只输出公开地址、状态及布尔检查，不输出凭据或 OAuth state。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True, help="本机 HTTP 或正式 HTTPS 地址")
    parser.add_argument("--public-url", required=True, help="组织登记的正式公开地址")
    parser.add_argument("--wecom", action="store_true")
    parser.add_argument("--verification-file", help="本组织的 WW_verify_*.txt 文件名")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    settings = public_settings(args.public_url)
    opener = build_opener(NoRedirect)
    checks = {}

    def get(path):
        """发送不携带账号或浏览器会话的 GET 请求，并保留错误状态。"""
        request = Request(args.url.rstrip("/") + path, headers={"Host": settings["SSO_PUBLIC_AUTHORITY"]})
        try:
            response = opener.open(request, timeout=20)
        except HTTPError as error:
            response = error
        with response:
            return response.status, response.headers, response.read()

    status, headers, body = get("/")
    html = body.decode("utf-8", errors="replace")
    checks["root_status_200"] = status == 200
    checks["root_base_href"] = bool(re.search(r'<base\s+href=[\"\']/[\"\']', html))
    checks["root_no_store"] = "no-store" in headers.get("Cache-Control", "")
    main_match = re.search(r'src="(main-[^"/]+\.js)"', html)
    if main_match:
        status, headers, _ = get("/" + main_match.group(1))
        checks["root_javascript"] = status == 200 and "javascript" in headers.get("Content-Type", "")
    else:
        checks["root_javascript"] = False
    for path in ("/maxkey", "/maxkey/"):
        status, headers, _ = get(path + "?compatibility=probe")
        target = urlsplit(headers.get("Location", ""))
        checks["legacy_redirect:" + path] = status == 302 and target.path == "/" and target.query == "compatibility=probe"
    for path in ("/passport/callback/workweixin", "/maxkey/passport/callback/workweixin", "/maxkey-mgt/"):
        status, _, _ = get(path)
        checks["page:" + path] = status == 200
    status, _, body = get("/maxkey/index.html")
    old_main = re.search(r'src="(main-[^"/]+\.js)"', body.decode("utf-8", errors="replace"))
    if status == 200 and old_main:
        status, headers, _ = get("/maxkey/" + old_main.group(1))
        checks["legacy_javascript"] = status == 200 and "javascript" in headers.get("Content-Type", "")
    for path in ("/sign/login/get", "/maxkey-mgt-api/login/get"):
        status, _, body = get(path)
        checks["api:" + path] = status == 200 and json.loads(body).get("code") == 0
    if args.wecom:
        status, _, body = get("/sign/logon/oauth20/scanqrcode/workweixin?_allow_anonymous=true")
        payload = json.loads(body)
        callback = (payload.get("data") or {}).get("redirectUri")
        checks["wecom_callback"] = (status == 200 and payload.get("code") == 0
                                    and callback == settings["SSO_PUBLIC_URL"] + "/passport/callback/workweixin")
    if args.verification_file:
        if not re.fullmatch(r"WW_verify_[A-Za-z0-9_-]+\.txt", args.verification_file):
            parser.error("Verification file must be a WW_verify_*.txt filename")
        status, headers, body = get("/" + args.verification_file)
        checks["wecom_domain_file"] = status == 200 and "text/plain" in headers.get("Content-Type", "") and bool(body)
    status, _, _ = get("/WW_verify_missing_deployment_probe.txt")
    checks["missing_verification_file_404"] = status == 404
    record = {"checked_at_utc": datetime.now(timezone.utc).isoformat(),
              "public_url": settings["SSO_PUBLIC_URL"], "passed": all(checks.values()), "checks": checks}
    if args.output:
        args.output.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(record, ensure_ascii=False, indent=2))
    raise SystemExit(0 if record["passed"] else 1)


if __name__ == "__main__":
    main()
