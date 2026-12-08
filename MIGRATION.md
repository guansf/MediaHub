# MediaHub 开发与排障指南

本仓库是 TVBox 类 Android MVP（Jetpack Compose + Media3）与纯 JVM core 模块的源码。本文记录构建基线、本机配置、真机验证流程与常见坑。

> **只想快速开始？** 先看仓库内 `QUICKSTART.md`（三步上手一页纸）。

---

## 0. 构建基线（务必对齐）

| 组件 | 版本 | 备注 |
|---|---|---|
| Gradle | 8.11.1 | 已内置 Wrapper，`./gradlew` 会自动下载，无需预装 Gradle |
| JDK（构建用） | 17 | **必须 17**，AGP 8.7.3 + d8 + `--release 11` 都依赖它 |
| Android Gradle Plugin | 8.7.3 | 写在根 `build.gradle.kts`，自动下载 |
| Kotlin | 2.0.21 | 含 compose 插件，自动下载 |
| Compose BOM | 2024.12.01 | 自动下载 |
| Media3 | 1.5.1 | exoplayer / hls / ui |
| compileSdk / build-tools | 35 / 35.0.0 | SDK 里必须装这两个 |
| minSdk / targetSdk | 26 / 34 | |
| 单测基线 | **489 项全绿** | `./gradlew :core:test`（纯 JVM，不需要模拟器） |

> 仓库依赖优先走阿里云 Maven 镜像（见 `settings.gradle.kts`），首次构建会联网下载依赖。

---

## 1. 环境准备

### 1.1 安装 JDK 17

- 推荐 Temurin / Microsoft Build of OpenJDK 17。
- 安装后记下路径，例如 `D:\dev\jdk-17`（Windows）或 `/opt/jdk-17`（Mac/Linux）。
- **关键**：构建用的 JDK 是 17，不要用系统里可能的 JDK 8。Gradle 会读取 `JAVA_HOME`；若 `JAVA_HOME` 指向 8，构建会失败。

### 1.2 安装 Android SDK

用 Android Studio 的 SDK Manager 或命令行 `sdkmanager` 安装：

```
platforms;android-35
build-tools;35.0.0
platform-tools          # adb
```

记下 SDK 根目录，例如 `D:\AndroidDev\sdk`。

### 1.3 不需要预装 Gradle

仓库已带 Gradle Wrapper（`gradlew` / `gradlew.bat` / `gradle/wrapper/`）。首次运行会自动下载 Gradle 8.11.1 并缓存到用户目录，之后离线可用。

> 分发地址已指向**腾讯云镜像**（`https://mirrors.cloud.tencent.com/gradle/gradle-8.11.1-bin.zip`），国内下载速度快；官方 `services.gradle.org` 在国内常被重定向拦截。若某网络下腾讯云也不通，可编辑 `gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl`，换成华为云 `https://mirrors.huaweicloud.com/gradle/gradle-8.11.1-bin.zip`（已实测可达）。

---

## 2. 本机配置与构建

### 2.1 配置 SDK 路径

```bash
# Windows（Git Bash 里执行）
cp local.properties.example local.properties
# 然后编辑 local.properties，把 sdk.dir 改成你的 SDK 路径，例如：
# sdk.dir=D:/dev/android-sdk
```

Mac/Linux 同理，路径用正斜杠。

`local.properties` 含本机绝对路径与签名口令，**故意不入库**，每台电脑各写一份。

### 2.2 验证构建（按顺序执行）

```bash
# 1) 纯 JVM 单测：应 489 项全绿，不需要模拟器或真机
./gradlew :core:test

# 2) 编译 core jar（演示 jar 脚本依赖它）
./gradlew :core:jar

# 3) 打 debug APK
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

Windows CMD 用 `gradlew.bat`，PowerShell 用 `.\gradlew`。

### 2.3 可选：重建演示爬虫 jar / bundle

`app/src/main/assets/spiders/` 里已附带现成的演示 jar 与 bundle，clone 后**直接可点演练按钮**。只有改了演示爬虫源码才需要重建：

```bash
# Windows Git Bash（脚本里默认值写死了原机器的 SDK 与 JDK 路径，必须覆盖）
export ANDROID_SDK=/d/你的SDK路径
export MEDIAHUB_JDK=/d/你的jdk17路径
bash tools/build_demo_jar.sh
```

该脚本用 `d8` 把 class 转 dex、再包成 jar/bundle，并用 `dexdump` 校验类组成，所以 SDK 与 JDK 路径必须正确。

---

## 3. 真机验证

已验证机型：Xiaomi MI 6（MIUI）。注意事项：

1. **MIUI 拦截 USB 静默安装**：不能直接 `adb install`，必须：
   ```bash
   adb push app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/mediahub.apk
   adb shell am start -a android.intent.action.VIEW \
     -t application/vnd.android.package-archive \
     -d file:///sdcard/Download/mediahub.apk
   ```
   然后在手机上手动点「继续安装 → 安装 → 完成」。
2. **核对装机包 md5**：拉回 `base.apk` 与构建包比对，避免验到旧包：
   ```bash
   adb shell pm path com.example.mediahub     # 查路径
   adb pull <上一步路径>/base.apk ./installed.apk
   certutil -hashfile installed.apk MD5        # Windows
   # md5sum installed.apk                      # Mac/Linux
   ```
3. **UI 操作需手动点**：`adb input tap` 在 MIUI 上被拦，点播页各演练按钮请手动点击。
4. **不要用 `adb reverse`**：不稳定。App 内置 `LoopbackProbeServer` 作为演练源站与反代出口，离线可复现。
5. **日志**：`adb logcat -d -t 600 | grep '\[CHECK\]'` 抓验证证据（各验证点都打 `[CHECK]` 标签）。

完整验证记录与截图见 `android-verify/MVP_verification_report.md`，进度清单见 `android-verify/verification_checklist.md`。

---

## 4. 项目结构速览

```text
MediaHub/
├── core/                     纯 JVM 模块（可单测，零 Android 依赖）
│   ├── .../core/parse/       配置/订阅/解析派发/JSON API/WebView 嗅探规则/proxyLocal
│   ├── .../core/dynamic/     JS(JRhino)/JAR(DexClassLoader)/csp 下发/缓存/断点续传
│   ├── .../core/live/        频道表/EPG/回看/TVBox 配置
│   ├── .../core/player/      清晰度/容错换线/播放清单
│   ├── .../core/vod/         片单/搜索/多站爬虫
│   └── .../core/shim/        gson/jsoup/okhttp3 垫片
├── app/                      Android 平台层（Compose UI + Media3）
│   ├── .../java/com/github/catvod/   catvod 契约垫片（Spider/SpiderReq/Proxy）
│   ├── .../java/com/google/gson/     gson 垫片
│   ├── .../java/org/jsoup/           jsoup 垫片
│   ├── .../java/okhttp3/             okhttp3 垫片
│   └── src/main/assets/spiders/      演示 jar / bundle（演练资产）
├── tools/                    演示 jar 构建脚本；pack_migration.py 是旧迁移包工具，日常开发不用
├── gradle/wrapper/           Wrapper（免预装 Gradle）
├── android-verify/           真机验证脚本、截图与报告
└── local.properties.example  本机配置模板（需复制为 local.properties）
```

---

## 5. 常见坑（按出现频率排序）

| 现象 | 根因 | 处理 |
|---|---|---|
| 构建报 `SDK location not found` | 没建 `local.properties` 或路径错 | 按 2.1 重建，`sdk.dir` 用正斜杠 |
| 构建报 `Unsupported class file major version` / d8 失败 | `JAVA_HOME` 指向 JDK 8 | 改成 JDK 17；脚本另用 `MEDIAHUB_JDK` 覆盖 |
| `./gradlew` 在 Windows 报找不到 | Git Bash 下权限或 CRLF | 用 `gradlew.bat`（CMD）或 `.\gradlew`（PowerShell） |
| 首次构建下载依赖极慢 | 走境外仓库 | `settings.gradle.kts` 已配阿里云镜像，确认网络可访问 maven.aliyun.com |
| 点演练按钮无数据 | 演示 jar 缺失或损坏 | 检查 `app/src/main/assets/spiders/`，必要时按 2.3 重建 |
| 装包后验的是旧功能 | MIUI 覆盖安装路径变化 | 每次都 `pm path` 重查并比对 md5 |
| `adb input tap` 无反应 | MIUI 拦截 | 手动点，这是环境限制不是 bug |

---

## 6. 设计取舍

以下方向明确不做，避免重复投入：

- **直播时移**（边播边往回拖）：时移窗口由源站提供，接入的源大多不支持；硬做 UI 只会让少数频道可用。已有的节目级回看覆盖「播完再看」，不覆盖「边播边拖」。
- **TV 桌面入口与遥控器操作**：手机端用触摸，不需要 `LEANBACK_LAUNCHER`，也不做方向键焦点/数字键跳台。
- **32 位 ABI**：Chaquopy 17 起无 32 位 CPython 运行时，`abiFilters` 只保留 `arm64-v8a`。
