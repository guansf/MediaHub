#!/usr/bin/env python3
"""
打一个干净的 MediaHub 迁移包（白名单方式，避免把缓存/日志/临时 APK 带进去）。

用法：
    python tools/pack_migration.py [输出 zip 路径]

默认输出到工作区顶层 MediaHub-migration-<date>.zip。
"""
import os
import sys
import zipfile
from datetime import date

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))          # MediaHub/
WORKSPACE = os.path.dirname(ROOT)                                            # 工作区顶层
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    WORKSPACE, f"MediaHub-migration-{date.today().isoformat()}.zip"
)

# 顶层要带的文件（白名单）
TOP_FILES = [
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties",
    "gradlew", "gradlew.bat",
    "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties",
    ".gitignore", "local.properties.example", "QUICKSTART.md", "MIGRATION.md",
]

# 整个目录递归带入的（源码 + 工具 + 演练资产）
INCLUDE_DIRS = ["app", "core", "tools"]

# 目录权重：命中即整棵剪掉（构建缓存/产物）
PRUNE_DIRS = {"build", ".gradle", ".kotlin", ".idea", "captures",
              ".externalNativeBuild", ".cxx", "__pycache__"}
# 文件后缀：日志/临时/IDE/本地环境
SKIP_EXT = {".log", ".apk", ".ap_", ".aab", ".hprof", ".tmp", ".part", ".iml", ".class", ".bin"}
SKIP_NAME_PREFIX = ("installed-", ".DS_Store", "Thumbs")

# android-verify：只带验证报告、截图、脚本、py 与 json 数据
VERIFY_DIR = os.path.join(WORKSPACE, "android-verify")
VERIFY_INCLUDE_EXT = {".md", ".png", ".sh", ".py", ".json"}
VERIFY_SKIP_PREFIX = ("installed-", "mock_server.log", "pub_server.log", "r10_mock.log")

count = 0
skipped = 0


def add_file(zf, path, arcname):
    global count
    zf.write(path, arcname)
    count += 1


def walk_dir(zf, directory, arc_prefix):
    global skipped
    for dirpath, dirnames, filenames in os.walk(directory, topdown=True):
        dirnames[:] = [d for d in dirnames if d not in PRUNE_DIRS and not d.startswith(".")]
        rel = os.path.relpath(dirpath, directory)
        for fn in filenames:
            if fn.startswith(SKIP_NAME_PREFIX):
                skipped += 1
                continue
            ext = os.path.splitext(fn)[1].lower()
            if ext in SKIP_EXT:
                skipped += 1
                continue
            full = os.path.join(dirpath, fn)
            arc = os.path.join(arc_prefix, rel, fn) if rel != "." else os.path.join(arc_prefix, fn)
            add_file(zf, full, arc.replace("\\", "/"))


with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
    # 1) 顶层白名单文件
    for relpath in TOP_FILES:
        full = os.path.join(ROOT, relpath.replace("/", os.sep))
        if os.path.isfile(full):
            add_file(zf, full, relpath)
        else:
            print(f"[WARN] 缺失顶层文件: {relpath}")

    # 2) 源码目录整棵递归（剪掉 build 等）
    for d in INCLUDE_DIRS:
        walk_dir(zf, os.path.join(ROOT, d), d)

    # 3) android-verify  selectively
    if os.path.isdir(VERIFY_DIR):
        for fn in os.listdir(VERIFY_DIR):
            full = os.path.join(VERIFY_DIR, fn)
            if not os.path.isfile(full):
                continue
            if fn.startswith(VERIFY_SKIP_PREFIX):
                skipped += 1
                continue
            ext = os.path.splitext(fn)[1].lower()
            if ext not in VERIFY_INCLUDE_EXT:
                skipped += 1
                continue
            add_file(zf, full, "android-verify/" + fn)

print(f"[OK] 打包完成: {OUT}")
print(f"[OK] 条目数: {count}  跳过: {skipped}")
print(f"[OK] 大小: {os.path.getsize(OUT):,} bytes")
