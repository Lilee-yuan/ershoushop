"""Build a source-only first-publication archive. No staging, commits, or network calls."""
import hashlib
import json
import posixpath
import re
import stat
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NAME = "shiguang-mall"
TARGET = ROOT / "dist" / "github" / f"{NAME}.zip"
# The initial export may precede a commit. Never implicitly include other untracked files.
NEW_FILES = {
    "LICENSE",
    ".gitattributes", ".github/workflows/backend.yml", "docs/checkout.md", "docs/development-log.md",
    "dev/demo-checkout.mjs", "dev/prepare-github.py",
    "backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutMySqlIT.java",
    "backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutReadProbe.java",
    "backend/mall-common/src/main/java/cn/shiguang/common/AfterCommit.java",
    "backend/mall-common/src/main/java/cn/shiguang/common/StockReturnedEvent.java",
    "backend/mall-ai/src/main/java/cn/shiguang/ai/StockCostLedger.java",
    "miniapp/index.html", "docs/project-description.md", "docs/trade-flow.md", "docs/verification.md",
    "docs/media/start.png", "docs/media/detail.png", "docs/media/orders.png", "docs/media/checkout.png",
    "docs/media/applied.png", "docs/media/refunded.png", "docs/media/review.png", "docs/media/shiguang-demo.mp4",
    "backend/mall-trade/src/main/java/cn/shiguang/trade/CartSnapshot.java",
}
OWNER_ONLY = {"docs/resume.md", "docs/github-publish.md"}
ENV_FILES = {"miniapp/.env.development", "miniapp/.env.test", "miniapp/.env.production", "deploy/.env.prod.example"}
BANNED_DIRS = {".git", ".local", ".idea", ".codex", ".workbuddy", "node_modules", "target",
               "dist", "unpackage", "logs", "secrets", "certs", "__pycache__"}
BANNED_EXTENSIONS = {".pem", ".p12", ".pfx", ".key", ".jks", ".keystore", ".secret", ".log",
                     ".dump", ".zip", ".jar", ".class", ".gz", ".rdb", ".exe", ".pyc"}
SENSITIVE = re.compile(
    rb"(?m)^-----BEGIN (?:[A-Z0-9 ]* )?PRIVATE KEY-----|(?:github_pat_|gh[pousr]_)[a-zA-Z0-9_]{24,}"
    rb"|AKIA[A-Z0-9]{16}|sk-[a-zA-Z0-9_-]{24,}|\bwx[0-9a-fA-F]{16}\b|[a-zA-Z]:[\\/]Users[\\/]"
)


def publishable(name, path):
    if path.is_symlink() or not path.resolve().is_relative_to(ROOT):
        raise ValueError(f"Review symbolic link: {name}")
    if BANNED_DIRS.intersection(path.relative_to(ROOT).parts) or path.suffix.lower() in BANNED_EXTENSIONS:
        raise ValueError(f"Review excluded path: {name}")
    if path.name.startswith(".env") and name not in ENV_FILES:
        raise ValueError(f"Review environment file: {name}")
    data = path.read_bytes()
    if name in {"miniapp/project.config.json", "miniapp/src/manifest.json"}:
        obj = json.loads(data)
        settings = obj if name == "miniapp/project.config.json" else obj["mp-weixin"]
        settings["appid"] = "touristappid"
        data = (json.dumps(obj, ensure_ascii=False, indent=2) + "\n").encode()
    if name == "deploy/.env.prod.example":
        data = re.sub(rb"(?m)^((?:WX|WXPAY)_APPID)=[^\r\n]*", rb"\1=YOUR_WECHAT_APPID", data)
    if SENSITIVE.search(data):
        raise ValueError(f"Review possible sensitive value: {name}")
    # Use the same line endings as a fresh Git checkout on Linux. Leave binary data untouched.
    if path.suffix.lower() not in {".png", ".jpg", ".jpeg", ".webp", ".mp4"} and b"\0" not in data:
        data = data.replace(b"\r\n", b"\n")
        if data.endswith(b"\n\n") and "/db/migration/" not in name:
            data = data.rstrip(b"\n") + b"\n"
    return data


def check_links(files):
    directories = {posixpath.dirname(name) for name in files}
    for name, data in files.items():
        if not name.endswith(".md"):
            continue
        for href in re.findall(r"\]\(([^\s)]+)\)", data.decode("utf-8-sig")):
            path = href.split("#", 1)[0]
            if not path or ":" in path:
                continue
            target = posixpath.normpath(posixpath.join(posixpath.dirname(name), path))
            if target not in files and target not in directories and not any(f.startswith(target + "/") for f in files):
                raise ValueError(f"Broken Markdown link in {name}: {href}")


def main():
    tracked = subprocess.check_output(["git", "ls-files", "--cached", "-z"], cwd=ROOT)
    names = set(tracked.decode().split("\0")) - {""}
    pending = subprocess.check_output(["git", "ls-files", "--others", "--exclude-standard", "-z"], cwd=ROOT)
    extra = set(pending.decode().split("\0")) - NEW_FILES - OWNER_ONLY - {""}
    if extra:
        raise ValueError("Review untracked files before export: " + ", ".join(sorted(extra)))
    files = {}
    for name in sorted((names | NEW_FILES) - OWNER_ONLY):
        path = ROOT / name
        if not path.exists() and name not in NEW_FILES:
            continue  # tracked file deleted in the working tree
        files[name] = publishable(name, path)
    if not {"LICENSE", "README.md", "backend/pom.xml", ".gitignore", "deploy/Dockerfile"} <= files.keys():
        raise ValueError("Missing expected project files")
    check_links(files)
    TARGET.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(TARGET, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in files.items():
            info = zipfile.ZipInfo(f"{NAME}/{name}")
            info.create_system = 3
            info.external_attr = (stat.S_IFREG | (0o755 if name.endswith(".sh") else 0o644)) << 16
            archive.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED)
    print(f"{len(files)} files / {TARGET.relative_to(ROOT)}")
    checksum = hashlib.sha256(TARGET.read_bytes()).hexdigest()
    TARGET.with_suffix(".zip.sha256").write_bytes(f"{checksum}  {TARGET.name}\n".encode("ascii"))
    print("SHA-256", checksum)


if __name__ == "__main__":
    main()
