#!/usr/bin/env bash
# 阶段十一 · 备份恢复脚本：把 backup.sh 产出的数据库压缩包与上传目录压缩包恢复到指定库/目录。
# 用法：
#   DB_HOST=127.0.0.1 DB_PORT=13306 DB_USER=root DB_PASSWORD=... DB_NAME=secondhand_mall_restore \
#   BACKUP_FILE=.local/backup/db-YYYYmmdd-HHMMSS.sql.gz UPLOAD_ARCHIVE=.local/backup/uploads-YYYYmmdd-HHMMSS.tar.gz \
#   UPLOAD_DIR=.local/uploads_restore MYSQL_OPTS="--no-defaults" bash deploy/restore.sh
# 容器用法：
#   DB_PASSWORD=... BACKUP_FILE=/backup/db-xxx.sql.gz UPLOAD_ARCHIVE=/backup/uploads-xxx.tar.gz UPLOAD_DIR=/uploads bash /scripts/restore.sh
set -euo pipefail

DB_HOST="${DB_HOST:-mysql}"
DB_PORT="${DB_PORT:-3306}"
DB_USER="${DB_USER:-mall}"
DB_NAME="${DB_NAME:-secondhand_mall}"
: "${DB_PASSWORD:?DB_PASSWORD 必填}"
: "${BACKUP_FILE:?BACKUP_FILE 必填（指向 db-YYYYmmdd-HHMMSS.sql.gz）}"
MYSQL_OPTS="${MYSQL_OPTS:-}"
UPLOAD_ARCHIVE="${UPLOAD_ARCHIVE:-}"
UPLOAD_DIR="${UPLOAD_DIR:-/uploads}"

[ -f "$BACKUP_FILE" ] || { echo "备份文件不存在: $BACKUP_FILE" >&2; exit 1; }

echo "[restore] $(date '+%F %T') 开始恢复 $BACKUP_FILE -> $DB_HOST:$DB_PORT/$DB_NAME"
gunzip -c "$BACKUP_FILE" | MYSQL_PWD="$DB_PASSWORD" mysql $MYSQL_OPTS -h "$DB_HOST" -P "$DB_PORT" -u "$DB_USER" \
  --default-character-set=utf8mb4 "$DB_NAME"

if [ -n "$UPLOAD_ARCHIVE" ] && [ -f "$UPLOAD_ARCHIVE" ]; then
  mkdir -p "$UPLOAD_DIR"
  tar -xzf "$UPLOAD_ARCHIVE" -C "$UPLOAD_DIR"
  echo "[restore] 上传目录已恢复: $UPLOAD_ARCHIVE -> $UPLOAD_DIR"
fi
echo "[restore] $(date '+%F %T') 恢复完成"
