# MediaHub 迁移与继续开发指南

本包是 MediaHub（TVBox 类 Android MVP + 纯 JVM core）的**干净源码快照**，已剔除全部本机缓存、构建产物、过程日志与临时 APK。解压后按本文配置即可在新电脑继续开发。

> **只想快速开始？** 先看包内 `QUICKSTART.md`（三步上手一页纸），本文是完整参考。

---

## 0. 本包已验证的构建基线（务必对齐）

| 组件 | 版本 | 备注 |
|---|---|---|
| Gradle | 8.11.1 | 已内置 Wrapper，`./gradlew` 会自动下载，无需预装 Gradle |
| JDK（构建用） | 17.0.21.1 | **必须 17**，AGP 8.7.3 + d8 + `--release 11` 都依赖它 |
| Android Gradle Plugin | 8.7.3 | 写在根 `build.gradle.kts`，自动下载 |
| Kotlin | 2.0.21 | 含 compose 插件，自动下载 |
| Compose BOM | 2024.12.01 | 自动下载 |
| Media3 | 1.5.1 | exoplayer / hls / ui |
| compileSdk / build-tools | 35 / 35.0.0 | SDK 里必须装这两个 |
| minSdk / targetSdk | 26 / 34 | |
| 单测基线 | **228 项全绿** | `./gradlew :core:test`（纯 JVM，不需要模拟器） |

> 仓库依赖优先走阿里云 Maven 镜像（见 `settings.gradle.kts`），首次构建会联网下载依赖。

---

## 1. 新电脑环境准备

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
本包已带 Gradle Wrapper（`gradlew` / `gradlew.bat` / `gradle/wrapper/`）。首次运行会自动下载 Gradle 8.11.1 并缓存到用户目录，之后离线可用。

> 分发地址已指向**腾讯云镜像**（`https://mirrors.cloud.tencent.com/gradle/gradle-8.11.1-bin.zip`），国内下载速度快；官方 `services.gradle.org` 在国内常被重定向拦截。若某网络下腾讯云也不通，可编辑 `gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl`，换成华为云 `https://mirrors.huaweicloud.com/gradle/gradle-8.11.1-bin.zip`（已实测可达）。

---

## 2. 迁移步骤

### 2.1 解压
把 zip 解压到一个**纯英文、无空格**的路径，例如：
- Windows：`D:\work\MediaHub`
- Mac/Linux：`~/work/MediaHub`

> 路径含中文/空格在 Gradle + d8 + adb 组合下偶发编码问题，务必避开。

### 2.2 配置 SDK 路径
```bash
# Windows（Git Bash 里执行）
cp local.properties.example local.properties
# 然后编辑 local.properties，把 sdk.dir 改成你的 SDK 路径，例如：
# sdk.dir=D:/dev/android-sdk
```
Mac/Linux 同理，路径用正斜杠。

`local.properties` 含本机绝对路径，**故意不入库、不迁移**，每台电脑各写一份。

### 2.3 验证构建（按顺序执行）
```bash
# 1) 纯 JVM 单测：应 228 项全绿，不需要模拟器或真机
./gradlew :core:test

# 2) 编译 core jar（演示 jar 脚本依赖它）
./gradlew :core:jar

# 3) 打 debug APK
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```
Windows CMD 用 `gradlew.bat`，PowerShell 用 `.\gradlew`。

### 2.4 可选：重建演示爬虫 jar / bundle
`app/src/main/assets/spiders/` 里已附带现成的演示 jar 与 bundle，解压后**直接可点演练按钮**。只有改了演示爬虫源码才需要重建：
```bash
# Windows Git Bash（脚本里默认值写死了原机器的 /d/AndroidDev/sdk 与 JDK 17 路径，必须覆盖）
export ANDROID_SDK=/d/你的SDK路径
export MEDIAHUB_JDK=/d/你的jdk17路径
bash tools/build_demo_jar.sh
```
该脚本用 `d8` 把 class 转 dex、再包成 jar/bundle，并用 `dexdump` 校验类组成，所以 SDK 与 JDK 路径必须正确。

---

## 3. 真机验证（沿用现有流程，不随机器的 SDK 配置走）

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
5. **日志**：`adb logcat -d -t 600 | grep '\[CHECK\]'` 抓演练证据（各轮验证点都打 `[CHECK]` 标签）。

完整 18 轮验证记录与截图见包内 `android-verify/MVP_verification_report.md` 及同目录截图。

---

## 4. 项目结构速览

```
MediaHub/
├── core/                   纯 JVM 模块（可单测，零 Android 依赖）
│   ├── .../core/parse/     配置/订阅/解析派发/JSON API/WebView 嗅探规则/proxyLocal
│   ├── .../core/dynamic/   JS(JRhino)/JAR(DexClassLoader)/csp 下发/类名推导/缓存/断点续传/bundle 冲突
│   ├── .../core/player/    清晰度/容错换线/EPG
│   └── .../core/shim/      gson/jsoup/okhttp3 垫片
├── app/                    Android 平台层（Compose UI + Media3）
│   ├── .../java/com/github/catvod/    catvod 契约垫片（Spider/SpiderReq/Proxy）
│   ├── .../java/com/google/gson/      gson 垫片
│   ├── .../java/org/jsoup/            jsoup 垫片
│   ├── .../java/okhttp3/              okhttp3 垫片
│   └── src/main/assets/spiders/      演示 jar / bundle（演练资产，故意不忽略）
├── tools/                  演示 jar 构建脚本 + 源码
├── gradle/wrapper/         Wrapper（本包新增，免预装 Gradle）
├── .gitignore              本包新增
├── local.properties.example 本包新增
└── MIGRATION.md            本文件
```

---

## 5. 常见坑（按出现频率排序）

| 现象 | 根因 | 处理 |
|---|---|---|
| 构建报 `SDK location not found` | 没建 `local.properties` 或路径错 | 按 2.2 重建，`sdk.dir` 用正斜杠 |
| 构建报 `Unsupported class file major version` / d8 失败 | `JAVA_HOME` 指向 JDK 8 | 改成 JDK 17；脚本另用 `MEDIAHUB_JDK` 覆盖 |
| `./gradlew` 在 Windows 报找不到 | Git Bash 下权限或 CRLF | 用 `gradlew.bat`（CMD）或 `.\gradlew`（PowerShell） |
| 首次构建下载依赖极慢 | 走境外仓库 | `settings.gradle.kts` 已配阿里云镜像，确认网络可访问 maven.aliyun.com |
| 点演练按钮无数据 | 演示 jar 缺失或损坏 | 检查 `app/src/main/assets/spiders/`，必要时按 2.4 重建 |
| 装包后验的是旧功能 | MIUI 覆盖安装路径变化 | 每次都 `pm path` 重查并比对 md5 |
| `adb input tap` 无反应 | MIUI 拦截 | 手动点，这是环境限制不是 bug |

---

## 6. 建议：初始化 Git（本包原目录无 Git 仓库）

迁移完成后强烈建议在**新电脑**上初始化版本控制，避免下次迁移重复踩坑：
```bash
git init
git add .                 # .gitignore 已排好缓存/日志/local.properties
git commit -m "chore: import MediaHub baseline (18 rounds verified)"
```
以后迁移只需 `git clone`，再单独写一份 `local.properties` 即可。

需要重新打迁移包时，用包内自带脚本（白名单打包，自动排除缓存/日志/APK）：
```bash
python tools/pack_migration.py [可选输出路径]
```

---

## 7. 未覆盖项（续做方向）

> 本节原写作于迁移当时，多数条目后来已补齐，2026-12-01 重写。进度以 `android-verify/verification_checklist.md` 为准。

### 7.1 已补齐（原列在此处，现已完成）

硬软解切换、手动选清晰度 UI、脚本签名与域名白名单、稳定性压测（50 次换台 + 1 小时长稳）、TVBox 带注释配置兼容、换台耗时打点、配置与片单的落盘离线兜底、**后台播放 + 通知栏/锁屏控制**（2026-12-01：播放器搬进 `MediaSessionService`，切后台/息屏继续播，通知栏与锁屏可控）、**分类浏览 + 分页**（2026-12-01：分类改从 `ac=list` 的 class 取 `type_id`，按 `t=<type_id>&pg=<n>` 翻页；原实现按分类名当 `t` 传，真实站必然返回空）、**收藏与追剧**（2026-12-01：`Favorite`/`FavoriteList` + `FavoriteStore` 落盘，键为 `站点::vodId`；追剧只存 `lastEpisode`/`lastUrl` 锚点，进度仍归观看记录；顶栏 `★ N` 进收藏视图，可一键续看）。

### 7.2 仍未做

**功能**

0. ~~**真实直播源内容**~~ → **已解决（2026-12-02 第 36 轮）**。默认频道列表是 `MockData.mockPlaylist()`
   写死的 4 个假频道（全部指向内置 testclip），顶栏「源」按钮只在 4 个内置假源间循环，前几轮的回看/换台/长稳
   验的都是假数据上的管道。第 35 轮补齐自定义直播源入口（`LiveSourceActivity` + `LiveSourceStore` +
   `LiveSourceLoader`），第 36 轮补上**影视仓 / TVBox 配置地址**这一层：用户给的 `http://www.饭太硬.cc/tv`
   确实是影视仓的「配置地址」，不是 m3u —— 它按 UA 分流（浏览器 UA → 302 导航页，`okhttp/3.15.0` → 配置本体），
   本体是「JPEG 图头 + base64 JSON」的伪装配置，JSON 里 `lives[]` 才是直播源。新增 `core/live/TvBoxConfig.kt`
   剥图解码 + 剥注释 + 拆 `lives`/`urls`，`LiveSourceLoader` 改为内容判定 + UA 尝试链 + 多层降级。
   真机实测：该地址 → `lives` 的「综合」→ `http://203.0.113.10:14888/TV/iptv.php` → 112 个频道
   （6 个分组：央视频道/卫视频道/睛彩频道/咪视界/历年春晚/轮播），点 CCTV1 播的是真
   `http://173.208.212.130:8181/720p/cctv1.m3u8`，画面为 CCTV-1 台标 + 实时时间戳的直播内容；
   杀进程重进仍是 112 个真频道。见清单第 22 节 / 报告第三十六轮。
   仍未做的只是「源本身失效时要换源」这类内容运营，不是工程缺口。

0a. ~~**点播多仓线路切换**~~ → **已完成（2026-12-03 第 37 轮）**：`AppState.switchLine()` 原先写死 `mockRepo`，真实配置加载后 `realRepo` 里的 `urls[]` 线路列表用不上；改为按 mode 选 repo、重建 source 时 REAL 传 `AndroidHttp`、`applyKeySet`，DYNAMIC 明确报错。`ConfigActivity` 切线路移到 IO 线程（真实源线路会联网拉子配置），失败红字不改当前生效项，线路数据改为实时读 AppState（回前台 + 切换成功双触发），修掉「点播页加载真实源 back 回来列表还停在演示源」的快照问题。真机：加载 `/tv-multi.json` → 线路页显示线路甲/乙 → 点乙切到「多仓线路-乙」，`mode=REAL`。见清单 / 报告第三十七轮。
   仍未做：~~杀进程后点播真实源不自动恢复~~ → **已完成（2026-12-03 第 38 轮）**：新增 `VodSourceStore`（复用历史键 `mediahub_vod/real_url`）+ `AppState.startRestore/awaitRestore`（`CompletableDeferred` 去重），MainActivity 启动异步恢复、点播页与线路页等待恢复落地。原文不重复存（`AppConfigCache` 已落盘）。真机联网重进与断网重进（`fromCache=true`）均自动还原真实源，点播页片单如实标注「断网中，显示的是 X 分钟前保存的列表」。见报告第三十八轮。
   关于线路甲乙的 127.0.0.1：那是第 37 轮验证造的 mock 配置残留，非真实配置；饭太硬 `www.饭太硬.cc/tv` 解开是 50 站点全 type=3 `csp_*` 脚本爬虫 + 5 lives、无 `urls`/`parses`，本 App 点播只认 type=1 JSON API，故**只能直播不能点播**。真实点播需用户提供含 type=1 站点的 TVBox 配置地址。
   2026-12-03 按用户选择已清除测试残留：删构建期 `MOCK_SITE_URL` 与地址栏兜底、点播页加「清除地址」按钮，真机不再出现 127.0.0.1；自动恢复能力保留，填真实地址即生效。见报告 38.4。

0b. ~~**点播能看剧/电影/动漫**~~ → **已跑通（2026-12-04 第 41 轮）**。第 40 轮卡在饭太硬的加固 spider jar，
   本轮先排除 drpy 路线（`drpy2.min.js` 是 ES Module，8 个 import 里 2 个指向影视仓私有 `assets://js/lib/`，
   Rhino 1.7.14 不支持 `import`/`export`，要跑得换 JS 引擎 + 补 8 个库，暂不投入），再确认**直播源与点播源
   本就是两个独立入口**：直播留饭太硬（112 频道），点播填含 `type=1` 采集接口的配置即可。真机实测
   `https://ys.cxkjg.cn/api/provide/tvbox`（创享影视，9 站全 type=1）→ 分类 6 个、片单 20 条、详情 8 条线路、
   「朝九晚六 · 第1集」HLS 播放 1:02:56 失败 0、重启自动恢复。同时修掉一处真 bug：`pickSite` 只判
   `api.isNotBlank()`，把 `csp_DouDouGuard` 当采集接口拼出 `bad url`；现改为 `isDirectApi()`（http(s) 且非
   `.js`/`drpy`），配置全不支持时抛人话提示，地址只在加载成功时落盘、失败回滚，配置不受支持时自动恢复
   清地址。见报告第四十一轮 / 清单「点播换配置跑通」节。
   追加（同日）：多采集接口配置新增 `MultiSiteSpider` 换站（`type=1` 优先、失败过的站排后、空片单也换、
   全挂报每站原因），修掉「只取第一个站点、第一个挂了整份配置就废」的问题。真机小马 62 站配置：
   电影天堂 12s 超时后自动切到天涯，片单 20 条。见报告 41.6。
   仍未做：跑 drpy 需换 JS 引擎（`drpy2.min.js` 是 ES Module，Rhino 1.7.14 不支持 import/export）。
   加壳 csp jar 已打通（同日第 42 轮）：R8 keep 垫片包名 → `Init.init` / `DexNative` 解密 → `Init.getSpider`，
   补 okhttp3 的 `Dns`/`Interceptor`/`ConnectionPool`/`Dispatcher` 与 gson `PojoBinder`，
   自动装配改为「按 `supportsVideo()` 挑能播的站」（配置里第一个 `csp_DouDouGuard` 其实叫「片单」，
   只有列表没有详情/播放），本地反代启动即绑 9978 并应答 `do=ck` 探测，`ProxyLocal` 兼容 catvod 的
   `do=m3u8|key|media`。真机饭太硬配置：片单 20 条 / 分类 22 个 → 详情 → 播放 24:01 HLS 失败 0。
   见报告第四十二轮 / 清单「饭太硬 csp 站点真机播通」节。
   源名表达修正（同日第 43 轮）：点播标题原先取 `source.spider.name`，自动选站后变成
   `CSP · 🌞光影┃不卡`，用户填的是饭太硬，屏幕写着「光影」，看着像填错了配置。新增
   `SourceTitle`（手写 > 配置自报 > 地址推导，中文域名 punycode 反解），`AppState.sourceTitle`
   作为单一事实来源，标题/状态行/线路页统一说「配置源」，站点名只留日志；展开态可手写显示名。
   见报告第四十三轮 / 清单「点播源名显示配置源」节。
   追加：地址框显示用户填的原文（`http://www.饭太硬.net/tv`），但中文域名不能直接丢给
   `HttpURLConnection`，新增 `core/net/UrlIdn`（只转 authority 里的 host）在 `AndroidHttp`
   三处建连接前调用；保存与展示保持原文。真机 `config payload ok sites=50`、冷启动自动恢复、
   片单 20 条。见报告 43.5 / 清单「中文域名配置地址」节。
   分类浏览修复（同日第 44-45 轮）：页码不再显示站点用来占位的 `2147483647`（`VodPage.knownPageCount`
   剔除哨兵值、空页不再摆「加载更多」）；分类点进去全空的真因是站点 `type_id` 写成 JSON 数字，
   `Json.str` 只认字符串导致 id 退化成中文名，改用 `textOf()` 后 tid=21，动作片 19 条、
   国产剧两页 39 条都能翻。见报告第四十四、四十五轮 / 清单「分类页码」「分类页取不到内容」节。
   入口合并（2026-12-05 第 46 轮）：首页「点播 / 线路 / 直播源」三按钮收成「点播 / 设置」两按钮
   （原来三个入口配的其实是同一份源）。新建 `SettingsActivity` 作唯一配置入口，`LazyColumn` 分
   点播源 / 直播源 / 配置内线路三段；删 `ConfigActivity`、`LiveSourceActivity`。点播页不再内联编辑地址，
   「配置源」行点「改」跳设置页；`reloadToken` + `onResume` 比对保证换源回点播页自动重拉片单。
   首页 `onResume` 比对直播源 url 变了就 `recreate()` 重建频道表；按钮后加 `Spacer(28.dp)` 抬出手势区。
   真机两按钮一点即中、设置页三段齐全可滚动、点「改」跳设置页；debug+release 编译过，单测 469 全绿。
   见报告第四十六轮 / 清单「三个配置入口合并」节。

1. **桌面端 Tauri + mpv 骨架**：未开工。

**工程化**

2. ~~Git：仓库无 `.git`~~ → **已完成（2026-12-02）**：本地仓库已建（`39f2376` 首个可交付快照 + `c2f6127` 换行符规则）。用户确认只建本地仓库、不上传远程。密钥、口令、`local.properties`、构建产物均未入库。

**验证覆盖**

3. **设备矩阵单一**：全部真机证据来自 Xiaomi MI 6 / Android 9 / arm64-v8a。手机端用户系统普遍更新，**Android 10~14 一台都没跑过**。2026-12-02 补齐了静态侧：`android-verify/static_compat_check.py` 15 项全 PASS（分区存储路径、PendingIntent mutability、`exported`、通知权限声明与 SDK 分支、前台服务类型、合并后 Manifest、ABI、lint `NewApi`），并反编译确认 Media3 1.5.1 在 API 29+ 带 `type=mediaPlayback` 调 `startForeground`。**仍需 13/14 真机**：通知权限首次弹窗的允许/拒绝路径、Android 14 后台前台服务豁免、授权后通知条是否出现；`abiFilters` 只保留 `arm64-v8a`（Chaquopy 17 起无 32 位运行时），armeabi-v7a 老机器装不上，无解。见清单第 19 节。
4. ~~真实站播放置信度~~ → **已完成（2026-12-02）**：手机侧直连真实站，从分享页 `/share/<hash>` 的 HTML 里提取到真实 m3u8，用 `am start-foreground-service` 投喂 release 包的 `PlaybackService`（本来就是 `exported=true`，无需改 Manifest / 出 debug 包）。三次复现 `BUFFERING → READY → PLAYING`，media_session 位置 7536 → 10327 → 14454ms、时长 47:20，`progress saved` + `history recorded` 落盘正常。播放器吃真实站 HLS 没问题。
   ~~真正的缺口是「分享页 → m3u8」解析~~ → **也已关闭（2026-12-02 第 34 轮）**：新增 `SharePageParseResolver` 从分享页 HTML 提取 `const url` 字面量并补齐相对地址，`needParse` 识别网页形态 URL，`dispatch` 由「首个命中即返回」改为逐个尝试、失败降级的链。真机 App 内完整链路（加载真实源 → 详情 → 每条线路首集走 dispatcher）实测：分享页线路 `mode=SHARE_PAGE` 解析出真实带签 m3u8（Referer/UA 头齐），直链线路 `mode=DIRECT` 未误解析，0 崩溃。见清单第 20 节 / 报告第三十一、三十四轮。
5. ~~公网站分类分页缺一次完整设备侧链路~~ → **已完成（2026-12-02）**：设备直连 `api.ffzyapi.com`（数字 `type_id`），点播页「加载真实源」后 `mode=REAL`，`vod categories=27`；动作片 `id=6` 第 1/2 页各 20 条、`pagecount=231 total=4604`，喜剧片 `id=7` 第 1 页 20 条、`pagecount=361`；界面页码与页脚同步。mock 服务日志无任何分页请求，证明设备确实直连公网而非本地假数据。空分类/到底提示仍只有 mock 站证据（公网无空分类样本、231 页翻不到底）。见清单第 21 节 / 报告第三十二轮。
6. ~~**长稳曲线**~~ → **已完成（2026-12-02）**：首跑 1 小时的「31MB/h 线性上涨」在 3 小时尺度上被证伪 —— 全程锯齿状震荡，PSS 63~84MB、窗口均值 70.6→74.1MB（约 1.4MB/h），尾部斜率 0.98MB/h，判 PASS 且 converged=true，0 崩溃/ANR。增长是播放器循环重建的缓存填充，有回落有上限，不是泄漏；hprof 定性不再必要。判定逻辑同步升级为按采样时长归一化 + 尾部斜率收敛（`analyzeLongRun`）。见 `android-verify/soak_3h_report.txt`。

> **已完成（2026-12-01）**：release 签名包 + R8 混淆。密钥（PKCS12，10000 天）与口令只存在 `local.properties` / `keystore/`（均不入库），`apksigner` 验到 v2+v3 双方案，APK 34.0MB → 22.1MB。混淆规则里 5 条 keep 全部对应「非法引用」，其中 `core.dynamic.**` 那条是真机抓出来的 bug（`NoClassDefFoundError: SpiderNetBridge`）。细节见 `android-verify/verification_checklist.md` 第 18 节。

### 7.2 补充（2026-12-05）

- **影视仓式 UI 落地** → **已完成**：三款深色提案被用户推翻，改为照影视仓官网界面语言改造——浅色底 + 橙红 #FF5C38、顶部搜索与频道 Tab、海报网格、底部四 Tab（首页/直播/点播/设置）；详情页加海报头图与「讨论/弹幕暂未开放」标注。海报用自研 `PosterImage`（HttpURLConnection + UrlIdn + 双层缓存）而非 Coil，避开与 CSP jar 的 okhttp3 垫片类冲突。真机五界面逐页验证通过，单测 469 全绿。见报告第四十七轮 / 清单第 47 节。

### 7.3 已决定不做

以下几项不再计入待办：

- **时移（直播中往回拖）**：2026-12-02 用户决定手机端不做。时移窗口由源站提供，接入的源大多不支持；硬做 UI 只会让少数频道可用、多数点了没反应，反而不像功能像 bug。已有的节目级回看（`CatchupResolver` 拼 `playseek`，要求节目已结束）覆盖「播完再看」，不覆盖「边播边拖」。若将来找到确实带时移窗口的源，先抓到它的 URL 规则再重估，不要反过来先画 UI。
- **TV 桌面入口**（`LEANBACK_LAUNCHER` / banner / `uses-feature touchscreen=false`）：原列在 7.2，手机端不需要。
- **TV 遥控器三项**（方向键焦点、数字键跳台、长按快进）：真机无法注入按键，且手机端用触摸，2026-12-01 用户决定暂不做。
- ~~**长稳 3 小时复跑 / hprof 定性**~~ → 复跑 2026-12-02 完成（平台期，见 7.2 第 6 条）；曲线已定性，hprof 不再需要。

