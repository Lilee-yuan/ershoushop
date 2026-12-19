#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""阶段十一压测准备：读取 dev/perf-seed.sql 生成的压测会员/商品，签发本地 JWT 并登记 Redis 会话。
输出 .local/perf-bench.json 供 dev/bench.mjs 使用。仅用于本地开发库（dev 密钥与 dev 数据库口令）。
"""
import base64
import hashlib
import hmac
import json
import os
import shutil
import subprocess
import time
import uuid

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEV_SECRET = "dev-only-jwt-secret-shiguang-local-2026-not-for-prod"
MYSQL = shutil.which("mysql") or "mysql"
REDIS_CLI = None
for base, _dirs, files in os.walk(os.path.join(ROOT, ".local", "redis")):
    if "redis-cli.exe" in files:
        REDIS_CLI = os.path.join(base, "redis-cli.exe")
        break
if not REDIS_CLI:
    REDIS_CLI = shutil.which("redis-cli")
if not REDIS_CLI:
    raise SystemExit("未找到 redis-cli，请先准备 .local/redis 或安装 Redis 客户端")

MYSQL_PORT = os.environ.get("MYSQL_PORT", "13306")
REDIS_PORT = os.environ.get("REDIS_PORT", "16379")


def sql(query):
    out = subprocess.run(
        [MYSQL, "--no-defaults", "-h", "127.0.0.1", "-P", MYSQL_PORT, "-umall", "-pmall_local",
         "--default-character-set=utf8mb4", "-N", "-B", "secondhand_mall", "-e", query],
        capture_output=True, text=True, encoding="utf-8")
    if out.returncode != 0:
        raise SystemExit("mysql 查询失败: " + out.stderr)
    rows = []
    for line in out.stdout.strip().splitlines():
        if line:
            rows.append(line.split("\t"))
    return rows


def redis_set(key, value, ttl=86400):
    subprocess.run([REDIS_CLI, "-p", REDIS_PORT, "SET", key, value, "EX", str(ttl)],
                   capture_output=True, check=True)


def b64url(raw):
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def token(member_id):
    header = b64url(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    now = int(time.time())
    sid = "bench-%s-%s" % (member_id, uuid.uuid4().hex[:8])
    payload = b64url(json.dumps({
        "iss": "shiguang", "sub": str(member_id), "jti": sid, "role": "MEMBER",
        "version": 0, "iat": now, "exp": now + 7200,
    }, separators=(",", ":")).encode())
    signing = ("%s.%s" % (header, payload)).encode()
    sig = b64url(hmac.new(DEV_SECRET.encode(), signing, hashlib.sha256).digest())
    redis_set("mall:sid:" + sid, "MEMBER", 7200)
    return header + "." + payload + "." + sig


def main():
    order = sql("SELECT p.id, s.sku_id FROM product p JOIN book_sku s ON s.product_id=p.id "
                "WHERE p.product_code='BENCH-P11-ORDER'")
    if not order:
        raise SystemExit("缺少 BENCH-P11-ORDER，请先执行 dev/perf-seed.sql")
    order_pid, order_sku = order[0]

    members = sql("SELECT m.id, a.id FROM member m JOIN member_address a ON a.member_id=m.id "
                  "WHERE m.openid LIKE 'bench-%' AND m.openid<>'bench-history' ORDER BY m.id")
    if len(members) < 100:
        raise SystemExit("压测会员不足 100，请先执行 dev/perf-seed.sql")
    tokens = [{"memberId": mid, "addressId": addr, "token": token(mid)} for mid, addr in members]

    hist = sql("SELECT m.id, a.id FROM member m JOIN member_address a ON a.member_id=m.id "
               "WHERE m.openid='bench-history'")
    hist_mid, hist_addr = hist[0]
    cursor_rows = sql("SELECT id FROM order_master WHERE member_id=%s ORDER BY id DESC LIMIT 1 OFFSET 2000" % hist_mid)
    cursor = cursor_rows[0][0] if cursor_rows else None
    hist_token = token(hist_mid)

    sample = sql("SELECT id FROM product WHERE product_code='BENCH-P11-B0001'")
    detail_pid = sample[0][0]
    demo_detail = sql("SELECT id FROM product WHERE product_code='DEMO-P10-SLOW'")
    if demo_detail:
        detail_pid_demo = demo_detail[0][0]
    else:
        detail_pid_demo = detail_pid

    out = {
        "generatedAt": time.strftime("%Y-%m-%d %H:%M:%S"),
        "order": {"productId": int(order_pid), "skuId": int(order_sku)},
        "tokens": tokens,
        "history": {"memberId": hist_mid, "addressId": hist_addr, "token": hist_token,
                    "pagePath": "/api/order?page=1000&size=20",
                    "cursorPath": "/api/order?page=1&size=20&cursor=" + (cursor or "")},
        "detailPath": "/api/product/" + detail_pid,
        "detailHotPath": "/api/product/" + detail_pid_demo,
        "listPath": "/api/product/list?page=1&size=20",
        "searchPath": "/api/product/search?keyword=%E7%AE%97%E6%B3%95%E5%AF%BC%E8%AE%BA&page=1&size=20",
    }
    dest = os.path.join(ROOT, ".local", "perf-bench.json")
    with open(dest, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
    print("prepared", len(tokens), "member tokens ->", dest, "| orderProduct", order_pid, "sku", order_sku)


if __name__ == "__main__":
    main()
