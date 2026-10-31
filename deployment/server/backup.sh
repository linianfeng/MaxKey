#!/usr/bin/env bash
# 在部署主机生成一致性数据库快照和运行配置，备份包含密钥，仅允许 root 读取。
set -euo pipefail
umask 077
# 默认使用脚本所在部署目录，其他组织可通过第一个参数指定目录。
deployment_root="${1:-$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)}"
cd -- "$deployment_root"
backup_dir="backups/$(date +%Y%m%d-%H%M%S)-$$"
mkdir -p backups
mkdir "$backup_dir"
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --routines --events --triggers --databases maxkey' | gzip > "$backup_dir/maxkey.sql.gz"
# ERP 桥接密钥和连接配置必须与身份库一同恢复，避免重建后生成不同密钥。
runtime_files=(.env secrets compose.yml nginx.conf config)
if [[ -f .env.erp ]]; then runtime_files+=(.env.erp); fi
tar -czf "$backup_dir/runtime-config.tar.gz" "${runtime_files[@]}"
docker compose images --format json > "$backup_dir/images.json"
# 同时备份员工、管理前端及域名校验文件，避免只恢复配置后静态版本不一致。
tar -czf "$backup_dir/web.tar.gz" web
printf 'Backup completed: %s/%s\n' "$PWD" "$backup_dir"
