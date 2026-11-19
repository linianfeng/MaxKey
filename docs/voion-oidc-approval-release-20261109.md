# MaxKey 授权续接发布与回滚

本机通过了 18 项 OAuth 后端测试、10 项前端测试和生产构建。浏览器联调使用本机测试库的 `50125`，由第二次真实 MaxKey 登录模拟企微回调后的会话切换。新会话自动完成授权，旧确认页显示失效，双标签页各自带回原 `state`，两次并发提交只签发一次授权码。真实企业微信扫码使用已登记回调的 `sso.voion.com`，安排在发布窗口内。

## 发布

1. 以正式运行版本为基线制作发布包。2026-11-09 核对的认证镜像为 `voion-sso/auth:20261109-wecom-erp-sync1`，容器内程序为 `/app/application.jar`。用本次构建产物中的下列三个条目覆盖正式基线 JAR 的同名条目，保留其他内容及嵌套 JAR 的 ZIP 存储方式。员工前端使用同版 `maxkey-web-ng/dist/browser`。两者一起在隔离环境复验。

   - `BOOT-INF/lib/maxkey-cache-4.2.0.jar`
   - `BOOT-INF/lib/maxkey-protocol-oauth-2.0-4.2.0.jar`
   - `BOOT-INF/classes/templates/views/authorize/oauth_access_confirmation.ftl`

   在构建机上将正式镜像中的 `/app/application.jar` 保存为 `baseline.jar`，将本机构建结果保存为 `built.jar`。在发布目录生成候选 JAR 并构建镜像。

   ```bash
   python3 - <<'PY'
   from zipfile import ZipFile

   entries = {
       "BOOT-INF/lib/maxkey-cache-4.2.0.jar",
       "BOOT-INF/lib/maxkey-protocol-oauth-2.0-4.2.0.jar",
       "BOOT-INF/classes/templates/views/authorize/oauth_access_confirmation.ftl",
   }
   with ZipFile("baseline.jar") as base, ZipFile("built.jar") as built:
       assert entries <= set(base.namelist()) and entries <= set(built.namelist())
       with ZipFile("application.jar", "x") as candidate:
           for entry in base.infolist():
               origin = built if entry.filename in entries else base
               candidate.writestr(entry, origin.read(entry.filename))
   with ZipFile("application.jar") as candidate:
       assert candidate.testzip() is None
       assert all(candidate.getinfo(name).compress_type == 0 for name in entries if name.endswith(".jar"))
   PY
   mkdir image-context
   cp application.jar image-context/
   docker build -t voion-sso/auth:20261109-oidc-approval1 -f - image-context <<'DOCKERFILE'
   FROM voion-sso/auth:20261109-wecom-erp-sync1
   COPY application.jar /app/application.jar
   DOCKERFILE
   ```

2. 在 `192.168.124.42` 的 `/opt/voion-sso` 下创建专属发布目录。备份 Compose、员工前端、当前镜像和现有运行数据。运行镜像若已更新，先以新镜像重新制作并验证发布包。

   ```bash
   set -euo pipefail
   cd /opt/voion-sso
   umask 077
   release=releases/20261109-oidc-approval
   mkdir "$release"
   old_image=$(docker inspect -f '{{.Config.Image}}' "$(docker compose ps -q auth)")
   test "$old_image" = voion-sso/auth:20261109-wecom-erp-sync1
   printf '%s\n' "$old_image" > "$release/auth-image.before"
   docker image inspect -f '{{.Id}}' "$old_image" > "$release/auth-image-id.before"
   cp -p compose.yml "$release/compose.before.yml"
   tar --exclude='./maxkey-mgt' -C web -czf "$release/employee-web.before.tar.gz" .
   ./backup.sh
   ```

3. 把已验证的候选镜像加载到主机，标签设为 `voion-sso/auth:20261109-oidc-approval1`。把员工静态包解压到 `$release/browser`，校验交付件的 SHA-256。先复制静态资源，再切换认证镜像，最后原子替换员工入口 HTML。管理端与数据库沿用当前服务配置。

   ```bash
   new_image=voion-sso/auth:20261109-oidc-approval1
   docker image inspect "$new_image" >/dev/null
   test -s "$release/browser/index.html"
   rsync -a --exclude='/index.html' --exclude='/maxkey-mgt/' "$release/browser/" web/
   sed "s|^    image: $old_image\$|    image: $new_image|" compose.yml > "$release/compose.next.yml"
   test "$(grep -Fxc "    image: $new_image" "$release/compose.next.yml")" -eq 1
   install -m 600 "$release/compose.next.yml" compose.yml.next
   mv compose.yml.next compose.yml
   docker compose config --quiet
   docker compose up -d --no-deps --no-build auth
   docker compose exec -T gateway nginx -t
   curl -fsS --retry 20 --retry-delay 2 --retry-all-errors --max-time 5 \
     'https://sso.voion.com/sign/authz/oauth/v20/.well-known/openid-configuration' >/dev/null
   install -m 644 "$release/browser/index.html" web/.employee-index.next
   mv web/.employee-index.next web/index.html
   curl -fsS 'https://sso.voion.com/' >/dev/null
   ```

   若认证服务重建后仍在启动，等 Discovery 返回成功后再切换 HTML。保留原带哈希的静态文件，供仍打开旧页面的浏览器加载。

## 回滚

在同一发布窗口内，从该次发布的备份恢复认证镜像和员工静态资源。此变更没有数据库迁移，回滚只恢复程序和静态资源。

```bash
set -euo pipefail
cd /opt/voion-sso
release=releases/20261109-oidc-approval
old_image=$(cat "$release/auth-image.before")
test "$(docker image inspect -f '{{.Id}}' "$old_image")" = "$(cat "$release/auth-image-id.before")"
restore=$(mktemp -d "$PWD/$release/restore.XXXXXXXX")
tar -xzf "$release/employee-web.before.tar.gz" -C "$restore"
test -s "$restore/index.html"
rsync -a --exclude='/index.html' --exclude='/maxkey-mgt/' "$restore/" web/
cp -p "$release/compose.before.yml" compose.yml.next
mv compose.yml.next compose.yml
docker compose config --quiet
docker compose up -d --no-deps --no-build auth
curl -fsS --retry 20 --retry-delay 2 --retry-all-errors --max-time 5 \
  'https://sso.voion.com/sign/authz/oauth/v20/.well-known/openid-configuration' >/dev/null
install -m 644 "$restore/index.html" web/.employee-index.next
mv web/.employee-index.next web/index.html
curl -fsS 'https://sso.voion.com/' >/dev/null
```

## 50125 现场验收

- 由 `50125` 持有人在发布窗口使用企业微信扫码。全程从同一个智能派车测试地址 `http://10.10.7.10:8091/login` 发起。先验证一次常规登录，再在待确认流程中扫码重登，确认新会话按 `auto` 策略完成授权并回到 Voion。
- 保留旧授权页，重登后刷新或再次提交。页面应显示「授权请求已失效，请返回应用重新发起登录」。检查两笔并行授权的回调参数各自匹配，重复提交同一票据最多成功一次。
- 用 MaxKey 网关及认证日志和 Voion 回调日志对照验收。记录扫码、授权提交、回调、会话建立的时间和结果。若新流程无法完成授权或两笔请求互相串用，执行上述回滚。
