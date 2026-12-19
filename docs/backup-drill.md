# 备份与恢复演练（阶段十一）

> 结论：本地隔离环境演练 **通过（演示通过）**。覆盖数据库全库 + 上传图片目录；备份→校验→隔离库恢复→数据核对→清理全流程可重复执行。生产容器内备份由 `deploy/docker-compose.prod.yml` 的 `backup` 服务每日调用同一脚本；本次未在 Docker 守护进程内实跑（本机 Docker 守护进程未启动），脚本与 compose 配置已通过离线校验并已在宿主机 Git Bash 实跑验证。

## 1. 备份方案

- 脚本：`deploy/backup.sh`（bash，`set -euo pipefail`，`umask 077`）。
- 内容：
  1. 数据库：`mysqldump --single-transaction --no-tablespaces --triggers --hex-blob --default-character-set=utf8mb4 | gzip -9 > db-<STAMP>.sql.gz`（一致性快照，不锁表；`--no-tablespaces` 避免低权限账号 PROCESS 权限告警）；
  2. 上传目录：`tar -czf uploads-<STAMP>.tar.gz -C "$UPLOAD_DIR" .`（商品/回收图片一起打包）；
  3. 校验文件：`backup-<STAMP>.sha256`（含 db 与 uploads 两个文件的 SHA-256）；
  4. 清理：按 `RETENTION_DAYS`（默认 7 天）删除过期的 `db-*`、`uploads-*`、`backup-*.sha256`。
- 生产编排：`backup` 容器（`mysql:8.4` 镜像）挂载 `./backup.sh:/scripts/backup.sh:ro`、`db_backup` 卷到 `/backup`、`uploads` 卷只读；循环 `sh /scripts/backup.sh >> /backup/backup.log 2>&1; sleep 86400`。也可在宿主机手工触发：`docker compose -f deploy/docker-compose.prod.yml exec -T backup /bin/sh /scripts/backup.sh`。

## 2. 本地备份实测

命令（Git Bash，项目根目录）：

```bash
DB_HOST=127.0.0.1 DB_PORT=13306 DB_USER=mall DB_PASSWORD=mall_local \
MYSQL_OPTS="--no-defaults" BACKUP_DIR=.local/backup UPLOAD_DIR=.local/uploads \
RETENTION_DAYS=7 bash deploy/backup.sh
```

实测输出与产物：

```text
backup ok: db-20261216-174307.sql.gz (948K)
```

- `.local/backup/` 生成 `db-20261216-174307.sql.gz`（948K）、`uploads-20261216-174307.tar.gz`、`backup-20261216-174307.sha256`（随后复跑生成第二组 `-174328` 备份）；
- `sha256sum -c backup-20261216-174307.sha256` 校验 **OK**；
- 保留策略验证：预先放入 9 天前的假备份文件，执行 `backup.sh` 后被 `find -mtime +7 -delete` 清理，7 天内文件保留；
- 本地演练的上传目录 `.local/uploads` 预置 2 张测试图片。

## 3. 隔离环境恢复演练

为避免影响演练库，使用独立恢复库 `secondhand_mall_restore`（由 root 临时创建并授权给 `mall`，演练后删除），上传恢复到独立目录 `.local/uploads_restore`。

```bash
# 1) 创建隔离库（root 口令见 .local/db-root，不入库）
ROOTPW=$(cat .local/db-root)
mysql --no-defaults -h 127.0.0.1 -P13306 -uroot -p"$ROOTPW" \
  -e "CREATE DATABASE secondhand_mall_restore DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON secondhand_mall_restore.* TO 'mall'@'127.0.0.1'; FLUSH PRIVILEGES;"

# 2) 恢复（restore.sh 解压 db-*.sql.gz 管道灌入 mysql，并解包 uploads tar 到目标目录）
DB_HOST=127.0.0.1 DB_PORT=13306 DB_USER=mall DB_PASSWORD=mall_local MYSQL_OPTS="--no-defaults" \
DB_NAME=secondhand_mall_restore \
BACKUP_FILE=.local/backup/db-20261216-174307.sql.gz \
UPLOAD_ARCHIVE=.local/backup/uploads-20261216-174307.tar.gz \
UPLOAD_DIR=.local/uploads_restore bash deploy/restore.sh
```

### 3.1 恢复耗时

- 开始 17:43:15 → 完成 17:43:20，**约 5 秒**（本地机械/SSD 开发机，948K gzip → 全库表结构与数据 + 2 张图片）。
- 记为本地演练 RTO ≈ 5s（仅数据库+上传目录恢复；不含应用启动与缓存重建；生产数据量为本地演示/压测数据规模）。

### 3.2 数据一致性核对

| 核对项 | 源库（secondhand_mall） | 恢复库（secondhand_mall_restore） | 结果 |
|---|---|---|---|
| `product` | 2,029 | 2,029 | 一致 |
| `order_master` | 28,824 | 28,824 | 一致 |
| `price_change_log` | 5,009 | 5,009 | 一致 |
| `member` | 103 | 103 | 一致 |
| `ai_call_log` | 2,228 | 2,228 | 一致 |
| `price_factor_snapshot` | 68 | 68 | 一致 |
| 上传图片 | 2 个文件 | 2 个文件 | 逐文件 SHA-256 完全一致（`src 2 files == restored 2 files identical True`） |

> 注：上表为演练当时行数；后续压测/清理会改变源库行数，不影响恢复一致性结论。

### 3.3 演练清理

```sql
DROP DATABASE secondhand_mall_restore;
REVOKE ALL PRIVILEGES ON secondhand_mall_restore.* FROM 'mall'@'127.0.0.1';
FLUSH PRIVILEGES;
```

并删除 `.local/uploads_restore`；备份文件保留在 `.local/backup`（`.local/` 已被 `.gitignore` 忽略，不入库）。

## 4. RPO / RTO 与数据损失窗口

| 指标 | 本地演练结论 | 说明 |
|---|---|---|
| 覆盖范围 | 数据库全库 + 上传图片目录 | 不包含 Redis（缓存可重建；登录会话会失效需重新登录）、日志文件（`logs/` 需另按需归档） |
| RPO（恢复点目标） | **≤ 24 小时** | 生产 `backup` 容器每 24h 执行一次；若需更低 RPO 可缩短 `sleep 86400` 或增加 binlog 归档（当前未启用 binlog 增量恢复） |
| 数据损失窗口 | 最近一次成功备份之后至故障时刻的写入 | 订单/支付/库存变更需结合支付渠道对账、`logs/biz-events.log`（`order_status`、`stock_change`、`price_change`、`ai_call` 结构化事件）人工补录 |
| RTO（恢复时长） | 本地演练 ≈ **5 秒**（备份恢复） | 生产还需加上停写、容器重启、缓存清理与业务核对时间；按 10 分钟内完成初步恢复评估 |
| 保留周期 | 7 天 | `RETENTION_DAYS=7`，已实测过期文件清理 |
| 完整性校验 | SHA-256 + 行数核对 + 图片逐文件比对 | `backup-*.sha256` 随备份生成 |

## 5. 注意事项与已知限制

1. **演练为本地隔离实例（演示通过）**：未在生产 Docker 容器拓扑内实际执行 `backup`/`restore` 容器（本机 Docker 守护进程未启动，`docker compose config -q` 离线校验通过）；生产首次上线前应在预发环境按同一命令演练一次并记录实际耗时与磁盘占用。
2. `restore.sh` 默认假设目标库已存在（生产恢复前由运维创建空库或停写后覆盖）；生产恢复必须**先停写/下线 `api`**，避免恢复过程中产生新写入造成不一致。
3. 恢复后需清理商城缓存（`redis-cli -a "$REDIS_PASSWORD" FLUSHDB` 或仅删 `mall:cache:*`），并重启 `api` 以恢复连接池与失效事件补偿任务。
4. 当前未启用 MySQL binlog 增量备份与异地备份；生产建议开启 binlog 并将 `db_backup` 卷同步到对象存储/异机，演练异地恢复。
5. 上传目录备份使用 `tar -czf` 全量打包，图片量大时建议改用 `rsync`/对象存储版本化，并单独验证大文件恢复耗时。
