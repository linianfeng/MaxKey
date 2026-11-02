"""生成内置管理应用的定向修复 SQL，沿用管理员组的现有授权。"""

import argparse
from pathlib import Path

from render_nginx import public_settings


def render_sql(public_url: str) -> str:
    """按已验证的公开域名配置 CAS 回调，不创建账号或扩大应用授权。"""
    public = public_settings(public_url)['SSO_PUBLIC_URL']
    callback = public + '/maxkey-mgt/passport/trust/auth/'
    # 固定内置应用及机构，避免启用演示应用；身份和管理员组授权继续由原有链路校验。
    # CAS 2.0 服务名必须与管理端验票配置完全一致；无哈希回调页负责进入 Angular 路由。
    return f"""SET NAMES utf8mb4;
USE maxkey;
START TRANSACTION;
UPDATE mxk_apps SET STATUS=1,APPNAME='旺盈集团身份管理',LOGINURL='{public}/maxkey-mgt/'
 WHERE ID='622076759805923328' AND INSTID='1' AND PROTOCOL='CAS';
UPDATE mxk_apps_cas_details SET SERVICE='{callback}',CALLBACKURL='{callback}'
 WHERE ID='622076759805923328' AND INSTID='1';
COMMIT;
"""


def main() -> None:
    """生成可审阅的修复文件，数据库执行由部署人员明确完成。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--public-url', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        sql = render_sql(args.public_url)
    except ValueError as error:
        parser.error(str(error))
    args.output.write_text(sql, encoding='utf-8', newline='\n')
    print(f'Management application SQL generated: {args.output}')


if __name__ == '__main__':
    main()
