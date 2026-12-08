# 新机器上手 · MediaHub

从克隆仓库到可构建 APK，只需三步。前置条件先装好，遇到问题看文末「失败速查」。
更完整的说明（真机验证、构建脚本、常见坑详解）见仓库内 `MIGRATION.md`。

---

## 前置条件（先装好）

| 软件 | 版本 | 说明 |
|---|---|---|
| JDK | **17** | 不要用系统里可能存在的 JDK 8，构建会失败 |
| Android SDK | `platforms;android-35` + `build-tools;35.0.0` | 用 Android Studio 的 SDK Manager 安装 |
| Gradle | **不用装** | 仓库已带 Wrapper，自动下载 Gradle 8.11.1 |

> 装 SDK 时顺手装 `platform-tools`（adb），真机验证要用。

---

## 第 1 步 · 克隆仓库

```bash
git clone <仓库地址>.git
cd MediaHub-migration
```

放到**纯英文、无空格**的路径下：

- Windows：`D:\work\MediaHub-migration`
- macOS / Linux：`~/work/MediaHub-migration`

> 路径含中文或空格，在 Gradle + d8 + adb 组合下偶发编码错误，务必避开。

---

## 第 2 步 · 配置 SDK 路径

进入项目根目录，复制模板并改一行：

```bash
cp local.properties.example local.properties
```

编辑 `local.properties`，把 `sdk.dir` 改成你本机的 SDK 路径（**用正斜杠**）：

```properties
# Windows 示例
sdk.dir=D:/AndroidDev/sdk

# macOS / Linux 示例
# sdk.dir=/Users/you/Library/Android/sdk
```

> `local.properties` 含本机绝对路径，故意不入库，每台电脑各写一份。

---

## 第 3 步 · 构建验证

```bash
# 3a. 纯 JVM 单测：应 489 项全绿，不需要模拟器或真机
./gradlew :core:test

# 3b. 打 debug APK
./gradlew :app:assembleDebug
```

产物位置：`app/build/outputs/apk/debug/app-debug.apk`

**Windows 命令差异**：
- CMD：把 `./gradlew` 换成 `gradlew.bat`
- PowerShell：把 `./gradlew` 换成 `.\gradlew`

首次运行会联网下载 Gradle 8.11.1（已配腾讯云镜像）和 Maven 依赖，耗时几分钟；之后离线可用。

看到 `BUILD SUCCESSFUL` 且单测 **489 项全绿**，构建验证通过。

---

## 装到手机（可选）

APK 装真机不能 `adb install`（MIUI 会拦截），必须手动确认：

```bash
adb push app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/mediahub.apk
adb shell am start -a android.intent.action.VIEW \
  -t application/vnd.android.package-archive \
  -d file:///sdcard/Download/mediahub.apk
```

然后在手机上点「继续安装 → 安装 → 完成」。各演练按钮也要手动点（`adb input tap` 被 MIUI 拦）。详见 `MIGRATION.md` 第 3 节。

---

## 失败速查

| 现象 | 原因 | 处理 |
|---|---|---|
| `SDK location not found` | 没建 `local.properties` 或路径错 | 重做第 2 步，`sdk.dir` 用正斜杠 |
| `Unsupported class file major version` / d8 失败 | `JAVA_HOME` 指向 JDK 8 | 改成 JDK 17 |
| `./gradlew` 报找不到 | Windows shell 差异 | CMD 用 `gradlew.bat`，PowerShell 用 `.\gradlew` |
| 下载依赖极慢 | 网络问题 | 确认能访问 `maven.aliyun.com`；Gradle 分发走腾讯云镜像 |
| 点演练按钮无数据 | 演示 jar 缺失/损坏 | 检查 `app/src/main/assets/spiders/`，必要时按 `MIGRATION.md` 2.3 重建 |
| 装包后验的是旧功能 | MIUI 覆盖安装路径变化 | 每次都 `adb shell pm path` 重查并比对 md5 |
