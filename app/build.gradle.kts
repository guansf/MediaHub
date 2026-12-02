import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    // Python 爬虫运行时。Python 源码放 src/main/python，构建期编译成 pyc 打进 APK。
    id("com.chaquo.python")
}

/**
 * local.properties 只在本机存在（含 SDK 路径、签名口令、mock 地址），一律不入库。
 * 换机器只改这一处，代码与构建脚本里不出现任何具体 IP 或口令。
 */
val localProps: Properties = Properties().also { props ->
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { props.load(it) }
}

/**
 * 本机 mock 服务地址。
 *
 * 以前写死在 VodActivity 里，迁移机器（IP 段从 192.168.100.x 换到 192.168.0.x）后
 * 每次都得改代码重编。改从 local.properties 读。
 *
 * 缺省用 127.0.0.1 —— 配合 `adb reverse tcp:8765 tcp:8765`，与
 * android-verify/mock_site_server.py 的设计一致，和所在网段无关。
 * 注意要给完整 URL（含 /tv-public.json）：只给 host 会请求到根路径，表现是「超时」。
 */
val mockSiteUrl: String = localProps.getProperty("mock.site.url", "http://127.0.0.1:8765/tv-public.json")

/**
 * release 签名配置。
 *
 * 密钥与口令都只存在 local.properties（已被 .gitignore 忽略），代码与仓库里不出现。
 * 四个键缺任意一个就退回不签名：这样换台没配密钥的机器 `assembleRelease` 仍能产出
 * 可安装包（用 debug 口令自签），不至于因为拿不到密钥而整条构建链断掉——但那种包
 * 不能对外分发，构建日志里会打一行警告。
 */
val releaseStoreFile: File? = localProps.getProperty("release.store.file")
    ?.takeIf { it.isNotBlank() }
    ?.let { rootProject.file(it) }

val hasReleaseSigning: Boolean = releaseStoreFile?.exists() == true &&
    !localProps.getProperty("release.store.password").isNullOrBlank() &&
    !localProps.getProperty("release.key.alias").isNullOrBlank() &&
    !localProps.getProperty("release.key.password").isNullOrBlank()

android {
    namespace = "com.example.mediahub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.mediahub"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-mvp"

        buildConfigField("String", "MOCK_SITE_URL", "\"$mockSiteUrl\"")

        ndk {
            // Chaquopy 17 起只提供 64 位 CPython 运行时，32 位 ABI 已不再支持。
            // 这里只保留 arm64-v8a：x86_64 仅为模拟器服务，本机验证用真机，
            // 多带一份运行时会让 APK 翻倍、打包内存也跟着翻倍。
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = localProps.getProperty("release.store.password")
                keyAlias = localProps.getProperty("release.key.alias")
                keyPassword = localProps.getProperty("release.key.password")
                // v1 关掉：minSdk 26 起系统只校验 v2/v3，v1 反而让 APK 多带一份签名块。
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // 混淆与裁剪：release 包体积、反编译成本都靠这一项。
            // 规则集中在 proguard-rules.pro，那里的每一条 keep 都对应一个「只有
            // 反编译后才看得出来」的坑（Python 反射取类、外部 jar 实现的 ABI 接口等）。
            isMinifyEnabled = true
            // 刻意关掉资源裁剪：Chaquopy 的 CPython 运行时是 assets 里的 .so / .zip，
            // 由 Python 侧按文件名动态加载，R8 的资源分析看不到这条引用，会把它们当
            // 无用资源删掉——表现为装上去一启动就崩，且崩在 native 层，堆栈毫无线索。
            // 代码混淆已经拿走了大部分收益，这里不再赌。
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "[MediaHub] 未在 local.properties 找到 release.store.file / 口令，" +
                        "release 包将使用本地自签（不可对外分发）"
                )
                signingConfigs.getByName("debug")
            }
        }
    }

    // buildConfigField 依赖这一项；AGP 8 起默认关闭，不显式打开会生成不出 BuildConfig
    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // MediaSessionService / MediaController：后台播放、通知栏与锁屏控制都靠它
    implementation("androidx.media3:media3-session:1.5.1")
}
