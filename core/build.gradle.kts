plugins {
    `java-library`
    kotlin("jvm")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "11"
    targetCompatibility = "11"
}

dependencies {
    // JS 爬虫引擎。纯 Java 实现，桌面端与 Android 共用同一份，也让 JS 爬虫能在
    // JVM 单测里直接跑真实脚本（不必上真机才敢确认解析逻辑对不对）。
    api("org.mozilla:rhino:1.7.14")

    testImplementation(kotlin("test"))
}
