package com.example.mediahub.core.config

/**
 * 配置原文的落盘存储。
 *
 * 为什么需要它：配置缓存原本是 `ConfigRepository` 里的一个 `LinkedHashMap`，
 * 进程一死就没了 —— 「断网后还能用上次的配置」在杀进程重进这个最常见场景下并不成立。
 * 这里只留三个动作（读/写/删），平台层用文件或 prefs 实现，core 不碰 IO 才能单测。
 *
 * 约定：
 * - [read] 读不到返回 null，**不要抛异常** —— 缓存缺失是常态，不是错误；
 * - [write] 失败可以抛，调用方会吞掉（缓存写不进去不该让这次加载失败）；
 * - [key] 由调用方保证唯一（配置层用 URL 的 MD5）。
 */
interface ConfigBlobStore {
    fun read(key: String): String?
    fun write(key: String, text: String)
    fun remove(key: String)
}
