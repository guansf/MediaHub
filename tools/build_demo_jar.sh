#!/usr/bin/env bash
# 构建演示用动态爬虫 jar：javac -> d8 -> 打包成含 classes.dex 的 jar -> 放进 assets。
#
# 产出四个包：
#   demo_spider.jar         实现本工程 DynamicSpiderAbi 的原生爬虫
#   catvod_spider.jar       继承 com.github.catvod.crawler.Spider 的 TVBox 生态爬虫（靠宿主垫片跑）
#   thirdparty_spider.jar   只用 gson/jsoup/okhttp3 的生态爬虫（靠宿主第三方垫片跑）
#   alien_spider.jar        两个契约都不实现的类（用于验证拒绝路径的报错质量）
#
# 两个关键点：
# 1. 动态爬虫的类必须「不在 APK 的编译期类路径里」，否则无法证明运行时真做了 dex 加载。
# 2. catvod_spider.jar **不能**把 Spider/SpiderReq 一起打进去。它对着宿主 app 模块的垫片
#    源码编译（-sourcepath），只 dex 自己的类；一旦把基类打进去，jar 里就会有一份和宿主
#    并存的 com.github.catvod.crawler.Spider（两套类），instanceof 与静态状态全分裂。
set -euo pipefail

SDK="${ANDROID_SDK:-/d/AndroidDev/sdk}"
# 不能用 $JAVA_HOME：这台机器全局指向 JDK 8，d8 与 --release 11 都需要 11+。
JDK="${MEDIAHUB_JDK:-/d/AndroidDev/jdk/jdk-17.0.21.1+2}"
BUILD_TOOLS="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
D8_JAR="$BUILD_TOOLS/lib/d8.jar"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/tools/demo-spider"
OUT="$ROOT/tools/demo-spider/build"
CORE_JAR="$ROOT/core/build/libs/core.jar"
HOST_SRC="$ROOT/app/src/main/java"
ASSETS="$ROOT/app/src/main/assets/spiders"

for f in "$JDK/bin/javac.exe" "$D8_JAR" "$ANDROID_JAR"; do
  if [ ! -e "$f" ]; then echo "缺少依赖：$f"; exit 1; fi
done
if [ ! -f "$CORE_JAR" ]; then echo "缺少 core.jar，先执行: gradle :core:jar"; exit 1; fi
if [ ! -f "$HOST_SRC/com/github/catvod/crawler/Spider.java" ]; then
  echo "缺少宿主垫片源码：$HOST_SRC/com/github/catvod/crawler/Spider.java"; exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$ASSETS"

CP="$(cygpath -w "$CORE_JAR");$(cygpath -w "$ANDROID_JAR")"

echo "[1/6] javac 编译（对宿主垫片源码编译，保证编译期契约=运行期契约）"
mapfile -t JAVA_SRC < <(find "$SRC/com" -name '*.java')
"$JDK/bin/javac" -encoding UTF-8 --release 11 \
  -cp "$CP" \
  -sourcepath "$(cygpath -w "$HOST_SRC")" \
  -d "$OUT/classes" "${JAVA_SRC[@]}"

dex_and_pack() {
  local name="$1"; shift
  local out="$OUT/dex-$name"
  mkdir -p "$out"
  local args=()
  for cls in "$@"; do
    args+=("$(cygpath -w "$OUT/classes/$cls")")
  done
  "$JDK/bin/java" -cp "$(cygpath -w "$D8_JAR")" com.android.tools.r8.D8 \
    --min-api 26 --lib "$(cygpath -w "$ANDROID_JAR")" \
    --output "$(cygpath -w "$out")" "${args[@]}"
  python - "$out/classes.dex" "$ASSETS/$name.jar" <<'PY'
import os, sys, zipfile
dex, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
print('  ->', os.path.basename(out), os.path.getsize(out), 'bytes')
PY
}

echo "[2/6] d8 原生 ABI 爬虫"
dex_and_pack demo_spider "com/example/mediahub/spider/DemoJarSpider.class"

echo "[3/6] d8 catvod 爬虫（只 dex 爬虫类，不含垫片）"
# catvod_spider.jar 里放两个类：
#   com.github.catvod.spider.Demo           —— csp_Demo 按 TVBox 约定推导出来的入口
#   com.example.mediahub.spider.CatVodDemoSpider —— 它的父类（Demo 只是继承，不写逻辑）
# 一个 jar 里多个类也是真实现场的常态（真实 jar 塞几百个爬虫类），
# 顺带验证「推导能挑对类」而不是拿到第一个就返回。
dex_and_pack catvod_spider \
  "com/github/catvod/spider/Demo.class" \
  "com/example/mediahub/spider/CatVodDemoSpider.class"

echo "[4/6] d8 第三方垫片爬虫（gson/jsoup/okhttp3，宿主提供依赖）"
dex_and_pack thirdparty_spider \
  "com/github/catvod/spider/ThirdParty.class" \
  "com/example/mediahub/spider/ThirdPartyDemoSpider.class"

echo "[5/6] d8 契约自检 jar"
dex_and_pack alien_spider "com/example/mediahub/spider/AlienSpider.class"

echo "[6/7] 造两个演示 bundle（验证同名类冲突检测）"
# 先单独 dex 一个「只有父类」的 dex，给 bundle_shared 的第二个 jar 用。
# 这样 main.jar 含 Demo+父类，extra.jar 只含父类 —— 重复的是共享父类（非致命），
# 入口类 Demo 仍唯一，才能走到「共享 loader 成功」而不是被入口重复挡住。
ONLYBASE="$OUT/dex-onlybase"
mkdir -p "$ONLYBASE"
"$JDK/bin/java" -cp "$(cygpath -w "$D8_JAR")" com.android.tools.r8.D8 \
  --min-api 26 --lib "$(cygpath -w "$ANDROID_JAR")" \
  --output "$(cygpath -w "$ONLYBASE")" \
  "$(cygpath -w "$OUT/classes/com/example/mediahub/spider/CatVodDemoSpider.class")"

# bundle_conflict.zip：两个 jar 都定义了 com.github.catvod.spider.Demo（入口类重复）。
# 直接复用已 dex 好的 catvod_spider classes.dex 打两份，类描述符相同即构成冲突。
python - "$OUT/dex-catvod_spider/classes.dex" "$ASSETS/bundle_conflict.zip" <<'PY'
import sys, zipfile, io
dex_path, out = sys.argv[1], sys.argv[2]
dex = open(dex_path, 'rb').read()
def inner_jar():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as inner:
        inner.writestr('classes.dex', dex)
    return buf.getvalue()
# 每个 inner jar 本身是含 classes.dex 的 zip；两份都定义了 Demo -> 入口类重复
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    for name in ('siteA.jar', 'siteB.jar'):
        z.writestr(name, inner_jar())
print('  ->', out.rsplit('/', 1)[-1], '两份同名入口类 Demo')
PY
# bundle_shared.zip：main.jar 含 Demo+父类（完整 dex），extra.jar 只含父类副本（onlybase dex）。
# 父类 CatVodDemoSpider 重复属 DUPLICATE_SHARED（非致命），入口类 Demo 唯一，
# 于是走共享 loader 成功 —— 正好验证「共享类不误杀，入口重复才拒绝」的分界。
python - "$ASSETS" "$OUT/dex-catvod_spider/classes.dex" "$ONLYBASE/classes.dex" <<'PY'
import sys, zipfile, io, os
assets, full_dex_path, base_dex_path = sys.argv[1], sys.argv[2], sys.argv[3]
out = os.path.join(assets, 'bundle_shared.zip')
def inner_jar(dex):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('classes.dex', dex)
    return buf.getvalue()
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    z.writestr('main.jar', inner_jar(open(full_dex_path, 'rb').read()))
    z.writestr('extra.jar', inner_jar(open(base_dex_path, 'rb').read()))
print('  ->', os.path.basename(out), '共享父类(非致命), 入口唯一, 应走共享 loader')
PY

echo "[7/7] 用 dexdump 校验 jar 里没有夹带宿主垫片"
# 之前只检查 zip 条目名，而 dex jar 的条目恒为 classes.dex，等于什么都没检查。
# 换成 dexdump 读类描述符：这才看得见「jar 到底定义了哪些类」。
python - "$(cygpath -w "$BUILD_TOOLS/dexdump.exe")" "$OUT" <<'PY'
import subprocess, sys

dexdump, out = sys.argv[1], sys.argv[2]

def defined_classes(dex_path):
    text = subprocess.run([dexdump, "-f", dex_path], capture_output=True, text=True,
                          errors="replace").stdout
    # dexdump 里每个被定义的类都有一行 "  Class descriptor  : 'Lcom/foo/Bar;'"
    return [ln.split("'")[1] for ln in text.splitlines() if "Class descriptor" in ln]

SHIM = ("Lcom/github/catvod/crawler/", "Lcom/github/catvod/net/",
        "Lcom/google/gson/", "Lorg/jsoup/", "Lokhttp3/")
targets = {
    "demo_spider": ["Lcom/example/mediahub/spider/DemoJarSpider;"],
    "catvod_spider": ["Lcom/github/catvod/spider/Demo;",
                      "Lcom/example/mediahub/spider/CatVodDemoSpider;"],
    "thirdparty_spider": ["Lcom/github/catvod/spider/ThirdParty;",
                          "Lcom/example/mediahub/spider/ThirdPartyDemoSpider;"],
}
failed = False
for name, must in targets.items():
    classes = defined_classes(f"{out}/dex-{name}/classes.dex")
    leaked = [c for c in classes if c.startswith(SHIM)]
    missing = [c for c in must if c not in classes]
    print(f"  {name}: defined={classes}")
    if leaked:
        print(f"  !! 夹带了宿主垫片类，必须剔除：{leaked}")
        failed = True
    if missing:
        print(f"  !! 缺少预期类：{missing}")
        failed = True
print("  ok: 只含爬虫自身，基类由宿主提供" if not failed else "  校验失败")
sys.exit(1 if failed else 0)
PY

rm -f "$ASSETS/legacy_tvbox.jar"
ls -la "$ASSETS"
