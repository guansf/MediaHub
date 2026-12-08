<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="MediaHub" width="96">
</p>

<h1 align="center">MediaHub</h1>

<p align="center">
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-2.0.21-A97BFF?logo=kotlin&logoColor=white" alt="Kotlin"></a>
  <a href="https://developer.android.com/"><img src="https://img.shields.io/badge/API-26%2B-3DDC84?logo=android&logoColor=white" alt="Android"></a>
  <a href="https://developer.android.com/media/media3"><img src="https://img.shields.io/badge/Media3-1.5.1-4285F4?logo=android&logoColor=white" alt="Media3"></a>
  <img src="https://img.shields.io/badge/unit%20tests-489%20passed-brightgreen" alt="tests">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License: Apache-2.0"></a>
</p>

一个用 Kotlin + Jetpack Compose 编写的 Android 聚合播放器：直播、点播、剧集续播、收藏与后台播放。

**项目不内置、不提供任何影视或直播资源**。内置数据仅用于验证解析链路；真实源地址由使用者在应用设置页自行配置。

## 功能

| 模块 | 能力 |
| --- | --- |
| 首页 | 搜索、分类标签、推荐横幅、继续观看（最近 10 条，同一部剧只保留最近一集）、海报网格、分类分页加载更多 |
| 电视 TV | 影视仓式频道表、分组与本地搜索、TVBox 配置地址与 m3u 订阅、EPG 节目单、节目回看 |
| 点播 | 搜索、分类、分页、详情、剧集列表、播完自动接下一集、收藏与追剧 |
| 播放 | Media3 ExoPlayer，硬软解切换、清晰度选择、多线路容错、后台播放与通知栏／锁屏控制 |
| 源与解析 | JSON API、分享页、WebView 嗅探；JS（Rhino）、JAR、Python（Chaquopy）、CSP 动态脚本；脚本签名校验与域名白名单 |
| 离线与缓存 | 片单快照秒显、配置与频道表落盘、海报内存／磁盘双层缓存、断点续播 |

## 技术栈

| 层次 | 选型 |
| --- | --- |
| UI | Kotlin 2.0.21、Jetpack Compose（BOM 2024.12.01）、Material 3 |
| 播放 | Media3 ExoPlayer / HLS / MediaSession 1.5.1 |
| 构建 | AGP 8.7.3、Gradle 8.11.1（Wrapper 自带）、JDK 17 |
| SDK | minSdk 26 / targetSdk 34 / compileSdk 35 |
| 动态脚本 | Rhino 1.7.14（JS）、DexClassLoader（JAR）、Chaquopy 17.2.0（CPython） |
| 测试 | kotlin-test，纯 JVM，44 个测试类 / 489 个用例 |

## 目录结构

```text
.
├── app/                          Android 应用层
│   ├── src/main/java/...         Activity、播放服务、桥接层、Compose UI
│   ├── src/main/python/          Chaquopy 演示爬虫
│   └── src/main/assets/          演示脚本、签名公钥、演练用 jar
├── core/                         纯 JVM 核心模块（零 Android 依赖，可直接单测）
│   ├── config/                   配置模型与解析
│   ├── dynamic/                  动态脚本加载、签名与完整性校验
│   ├── live/                     频道表、EPG、回看、TVBox 配置
│   ├── parse/                    解析派发与规则
│   ├── player/                   线路容错、清晰度、播放清单
│   ├── shim/                     gson / jsoup / okhttp3 兼容垫片
│   └── vod/                      片单、搜索、多站爬虫
├── tools/                        演示 jar 构建脚本
├── LICENSE                       Apache-2.0 许可全文
├── NOTICE                        第三方组件归属声明
├── MIGRATION.md                  开发与排障指南
└── QUICKSTART.md                 新机上手
```

## 快速开始

### 环境要求

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17 | 用 JDK 8 会构建失败 |
| Android SDK | `platforms;android-35`、`build-tools;35.0.0` | 用 Android Studio SDK Manager 安装 |
| Gradle | 无需预装 | 仓库自带 Wrapper，首次运行自动下载 8.11.1 |

### 构建

```bash
git clone <你的仓库地址>.git
cd MediaHub-migration

cp local.properties.example local.properties
# 编辑 local.properties，把 sdk.dir 改成你本机的 SDK 路径（用正斜杠）

./gradlew :core:test           # 纯 JVM 单测，不需要模拟器或真机
./gradlew :app:assembleDebug   # 产物：app/build/outputs/apk/debug/app-debug.apk
```

Windows 下把 `./gradlew` 换成 `gradlew.bat`（PowerShell 用 `.\gradlew`）。

建议把项目放在**纯英文、无空格**的路径下，避免 Gradle / d8 / adb 组合下的编码问题。

### release 签名

密钥与口令只从 `local.properties` 读取，不写在构建脚本里，也不入库。需要配置 `release.store.file`、`release.store.password`、`release.key.alias`、`release.key.password` 四项；生成方法见 `local.properties.example`。四项缺任意一项，`assembleRelease` 会退回 debug 自签 —— 能安装，但**不能对外分发**。

## 使用

首次启动展示内置演示数据。要接入真实源，在「设置」页填写：

- **点播配置源**：影视仓 / TVBox 配置地址
- **直播订阅源**：m3u 列表或影视仓配置地址

保存后会自动加载；配置与片单会落盘，下次冷启动先显示上次成功的快照，再在后台更新。

## 测试与验证

```bash
./gradlew :core:test        # 489 个用例，当前基线全绿
./gradlew :app:assembleRelease
```

真机验证记录与截图保留在本地 `android-verify/`（含第三方源地址，不随仓库公开）。

## 已知限制

- 只保留 `arm64-v8a`：Chaquopy 17 不再提供 32 位运行时，x86 模拟器无法运行。
- 未实现直播时移；已结束节目走回看（`playseek`），不支持边播边拖。
- 动态脚本依赖源站契约，源站改版可能导致解析失效；项目提供多线路容错与离线缓存兜底，但不保证第三方源长期可用。

## 文档

- [QUICKSTART.md](QUICKSTART.md) — 新机三步上手、安装与失败速查
- [MIGRATION.md](MIGRATION.md) — 开发、构建与排障指南

## 免责声明

本项目仅用于 Android 播放器架构与解析技术的学习研究。仓库不包含、也不提供任何影视或直播资源及其地址；动态脚本与源地址均由使用者自行配置，内容合法性与可用性由使用者及源站负责。请遵守所在地区法律法规，仅访问你有权使用的资源。

## 许可证

本项目采用 [Apache License 2.0](LICENSE)。第三方组件的归属声明见 [NOTICE](NOTICE)。

你可以自由使用、修改、分发，包括用于商业用途和闭源衍生作品；需要保留版权声明、许可文本与 NOTICE，并在改动过的文件上标注变更。Apache-2.0 同时包含明确的专利授权条款。
