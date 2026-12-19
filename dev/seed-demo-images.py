#!/usr/bin/env python3
"""本地演示环境：上传演示商品图并绑定到示例商品（仅用于本地/演示库，不是生产迁移）。

用法：
  python dev/seed-demo-images.py [图片目录，默认 .local/demo-images/out]

前置条件：
  - 本地后端已启动（默认 http://127.0.0.1:18081，local profile + WX_MOCK=true，可用 {"code":"local"} 登录）；
  - 本机 PATH 中有 mysql 客户端，可连接本地演示库。

可用环境变量覆盖默认值：
  MALL_API          后端地址（仅允许本机，避免误改预发/生产数据）
  MALL_DB_HOST / MALL_DB_PORT / MALL_DB_USER / MALL_DB_PASSWORD / MALL_DB_NAME
  MALL_REDIS_HOST / MALL_REDIS_PORT（用于清理商品缓存，可选）
"""
import json
import os
import socket
import subprocess
import sys
import urllib.parse
import urllib.request
import uuid

API = os.environ.get("MALL_API", "http://127.0.0.1:18081").rstrip("/")
IMG_DIR = sys.argv[1] if len(sys.argv) > 1 else ".local/demo-images/out"
DB_HOST = os.environ.get("MALL_DB_HOST", "127.0.0.1")
DB_PORT = os.environ.get("MALL_DB_PORT", "13306")
DB_USER = os.environ.get("MALL_DB_USER", "mall")
DB_PASSWORD = os.environ.get("MALL_DB_PASSWORD", "mall_local")
DB_NAME = os.environ.get("MALL_DB_NAME", "secondhand_mall")
REDIS_HOST = os.environ.get("MALL_REDIS_HOST", "127.0.0.1")
REDIS_PORT = int(os.environ.get("MALL_REDIS_PORT", "16379"))

# 示例商品编码 -> 演示图文件名（不含扩展名）。按 product_code 绑定，重建演示库/新增商品后都能重复执行。
ASSIGN_BY_CODE = {
    # 图书 · 小说/散文
    "demo-9787000000001": "book-seaside", "demo-9787000000018": "book-literary",
    "demo-9787000000025": "book-vintage", "demo-9787000000032": "book-seaside",
    "demo-9787000000049": "book-literary", "demo-9787000000056": "book-vintage",
    "demo-9787000000063": "book-seaside", "demo-9787000000070": "book-literary",
    # 图书 · 文学/历史/童书/教材教辅
    "demo-9787000001008": "book-literary", "demo-9787000001015": "book-seaside",
    "demo-9787000001022": "book-vintage", "demo-9787000001039": "book-seaside",
    "demo-9787000001046": "book-literary", "demo-9787000001053": "book-vintage",
    "demo-9787000001060": "book-seaside", "demo-9787000001077": "book-literary",
    # 服装 · 上衣/外套
    "demo-C00": "shirt-white", "demo-C01": "knit-green", "demo-C02": "tee-stripe",
    "demo-C03": "coat-navy", "demo-C04": "coats-rack", "demo-C05": "coats-rack",
    # 服装 · 裤装/裙装/鞋靴/包袋配饰
    "demo-C06": "pants-khaki", "demo-C07": "pants-khaki", "demo-C08": "dress-floral",
    "demo-C09": "dress-floral", "demo-C10": "shoes-loafers", "demo-C11": "shoes-loafers",
    "demo-C12": "bag-canvas", "demo-C13": "bag-canvas",
}


def ensure_local():
    host = urllib.parse.urlparse(API).hostname or ""
    if host not in ("127.0.0.1", "localhost"):
        sys.exit(f"拒绝执行：MALL_API={API} 不是本机地址，演示图脚本仅用于本地演示库")


def http_json(url, body=None, headers=None, method=None):
    data = None
    hdrs = dict(headers or {})
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=15) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
    if payload.get("code") != 0:
        raise RuntimeError(f"{url} -> {payload}")
    return payload["data"]


def login():
    data = http_json(API + "/api/auth/login", {"code": "local"})
    return data["token"]


def upload(token, path):
    boundary = "----mall" + uuid.uuid4().hex
    name = os.path.basename(path)
    ctype = "image/jpeg" if name.lower().endswith(".jpg") else "image/png"
    with open(path, "rb") as f:
        content = f.read()
    chunks = [
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n"
        f"Content-Type: {ctype}\r\n\r\n".encode("utf-8"),
        content,
        f"\r\n--{boundary}--\r\n".encode("utf-8"),
    ]
    req = urllib.request.Request(
        API + "/api/file/upload", data=b"".join(chunks), method="POST",
        headers={"Authorization": "Bearer " + token, "Content-Type": "multipart/form-data; boundary=" + boundary},
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
    if payload.get("code") != 0:
        raise RuntimeError(f"upload {name} -> {payload}")
    return payload["data"]["url"]


def mysql_exec(sql):
    env = dict(os.environ)
    env["MYSQL_PWD"] = DB_PASSWORD
    cmd = ["mysql", "--no-defaults", "-h", DB_HOST, "-P", str(DB_PORT), "-u", DB_USER,
           "--default-character-set=utf8mb4", DB_NAME, "-e", sql]
    res = subprocess.run(cmd, env=env, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"mysql 执行失败: {res.stderr.strip()}")
    return res.stdout


def redis_delete_cache():
    """清理商品读缓存（mall:cache:*，保留版本号键），使新图片立即生效。"""
    try:
        sock = socket.create_connection((REDIS_HOST, REDIS_PORT), timeout=3)
    except OSError:
        print("未连接 Redis，跳过缓存清理（缓存 TTL 到期后自动生效）")
        return
    f = sock.makefile("rb")

    def send(*args):
        parts = [f"*{len(args)}\r\n".encode()]
        for a in args:
            b = str(a).encode()
            parts.append(f"${len(b)}\r\n".encode() + b + b"\r\n")
        sock.sendall(b"".join(parts))

    def read():
        line = f.readline().decode(errors="replace").rstrip("\r\n")
        if not line:
            return None
        kind, rest = line[0], line[1:]
        if kind == "+":
            return rest
        if kind == "-":
            raise RuntimeError(rest)
        if kind == ":":
            return int(rest)
        if kind == "$":
            n = int(rest)
            if n == -1:
                return None
            data = f.read(n)
            f.read(2)
            return data.decode(errors="replace")
        if kind == "*":
            return [read() for _ in range(int(rest))]
        raise RuntimeError(line)

    keys = []
    try:
        cursor = "0"
        while True:
            send("SCAN", cursor, "MATCH", "mall:cache:*", "COUNT", "500")
            reply = read()
            cursor = reply[0]
            for key in reply[1]:
                if not key.startswith("mall:cache:ver:"):
                    keys.append(key)
            if cursor == "0":
                break
        for key in sorted(set(keys)):
            send("DEL", key)
            read()
    finally:
        try:
            sock.close()
        except OSError:
            pass
    print(f"已清理商品缓存 {len(set(keys))} 个")


def product_ids_by_code():
    rows = {}
    for line in mysql_exec("SELECT id,product_code FROM product;").splitlines():
        parts = line.split("\t")
        if len(parts) == 2 and parts[0].strip().isdigit():
            rows[parts[1].strip()] = int(parts[0])
    return rows


def main():
    ensure_local()
    if not os.path.isdir(IMG_DIR):
        sys.exit(f"图片目录不存在：{IMG_DIR}")
    token = login()
    uploaded = {}
    for asset in sorted(set(ASSIGN_BY_CODE.values())):
        path = os.path.join(IMG_DIR, asset + ".jpg")
        if not os.path.isfile(path):
            raise SystemExit(f"缺少图片：{path}")
        uploaded[asset] = upload(token, path)
        print(f"上传 {asset} -> {uploaded[asset]}")
    ids = product_ids_by_code()
    missing = [code for code in ASSIGN_BY_CODE if code not in ids]
    if missing:
        raise SystemExit("找不到示例商品（请先导入 dev/fixtures/demo.sql）：" + ", ".join(missing))
    sql = ["START TRANSACTION;"]
    for code, asset in ASSIGN_BY_CODE.items():
        url = uploaded[asset].replace("'", "")
        sql.append(f"UPDATE product SET main_image='{url}' WHERE product_code='{code}';")
    sql.append("COMMIT;")
    mysql_exec("\n".join(sql))
    print(f"已更新 {len(ASSIGN_BY_CODE)} 个示例商品的 main_image")
    redis_delete_cache()
    print("完成。刷新小程序首页/分类即可看到商品图（必要时下拉刷新）。")


if __name__ == "__main__":
    main()
