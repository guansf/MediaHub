plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false
    // Chaquopy：把 CPython 运行时打进 APK，供 Python 爬虫执行。
    // 只在 :app 生效（:core 必须保持纯 JVM，不能依赖 Android 运行时）。
    id("com.chaquo.python") version "17.2.0" apply false
}
