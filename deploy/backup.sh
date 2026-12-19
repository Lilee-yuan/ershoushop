#!/usr/bin/env bash
# 阶段十一 · 每日备份：mysqldump（事务一致性快照）+ 上传图片目录打包，默认保留 7 天。
# 容器用法（docker-compose.prod.yml backup 服务已内置循环调用）：
#   DB_PASSWORD=... DB_HOST=mysql BACKUP_DIR=/backup UPLOAD_DIR=/uploads /bin/sh /scripts/backup.sh
# 本地隔离演练用法（Git Bash）：
#   DB_HOST=127.0.0.1 DB_PORT=13306 DB_USER=mall DB_PASSWORD=mall_local MYSQL_OPTS="--no-defaults" \
#   BACKUP_DIR=.local/backup UPLOAD_DIR=.local/uploads bash deploy/backup.sh
set -euo pipefail

DB_HOST="${DB_HOST:-mysql}"
DB_PORT="${DB_PORT:-3306}"
DB_USER="${DB_USER:-mall}"
DB_NAME="${DB_NAME:-secondhand_mall}"
: "${DB_PASSWORD:?DB_PASSWORD 必填}"
BACKUP_DIR="${BACKUP_DIR:-/backup}"
RETENTION_DAYS="${RETENTION_DAYS:-7}"
UPLOAD_DIR="${UPLOAD_DIR:-/uploads}"
MYSQL_OPTS="${MYSQL_OPTS:-}"

umask 077
mkdir -p "$BACKUP_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"

# 1) 数据库逻辑备份：--single-transaction 保证 InnoDB 一致性快照且不锁表；gzip 压缩；先写临时文件再改名，避免半成品被当成有效备份。
MYSQL_PWD="$DB_PASSWORD" mysqldump $MYSQL_OPTS -h "$DB_HOST" -P "$DB_PORT" -u "$DB_USER" \
  --single-transaction --no-tablespaces --triggers --hex-blob --default-character-set=utf8mb4 "$DB_NAME" \
  | gzip -9 > "$BACKUP_DIR/db-$STAMP.sql.gz.tmp"
mv "$BACKUP_DIR/db-$STAMP.sql.gz.tmp" "$BACKUP_DIR/db-$STAMP.sql.gz"

# 2) 上传图片（用户上传的实物图片/凭证等文件资产）打包。
if [ -d "$UPLOAD_DIR" ]; then
  tar -czf "$BACKUP_DIR/uploads-$STAMP.tar.gz.tmp" -C "$UPLOAD_DIR" .
  mv "$BACKUP_DIR/uploads-$STAMP.tar.gz.tmp" "$BACKUP_DIR/uploads-$STAMP.tar.gz"
  ( cd "$BACKUP_DIR" && sha256sum "db-$STAMP.sql.gz" "uploads-$STAMP.tar.gz" > "backup-$STAMP.sha256" )
else
  echo "[backup] WARN: 上传目录 $UPLOAD_DIR 不存在，仅备份数据库" >&2
  ( cd "$BACKUP_DIR" && sha256sum "db-$STAMP.sql.gz" > "backup-$STAMP.sha256" )
fi

# 3) 保留策略：删除超过 RETENTION_DAYS 天的备份与校验文件。
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'db-*.sql.gz' -mtime +"$RETENTION_DAYS" -delete
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'uploads-*.tar.gz' -mtime +"$RETENTION_DAYS" -delete
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'backup-*.sha256' -mtime +"$RETENTION_DAYS" -delete

DB_SIZE="$(du -h "$BACKUP_DIR/db-$STAMP.sql.gz" | cut -f1)"
echo "[$(date '+%F %T')] backup ok: db-$STAMP.sql.gz (${DB_SIZE}), retention=${RETENTION_DAYS}d, dir=${BACKUP_DIR}"
