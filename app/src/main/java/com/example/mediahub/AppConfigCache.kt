package com.example.mediahub

import android.content.Context
import com.example.mediahub.core.config.ConfigBlobStore
import java.io.File

/**
 * 配置原文的落盘缓存：`files/config-cache/<url-md5>.json`。
 *
 * 存在的理由很具体：`ConfigRepository` 的内存缓存随进程消失，而用户遇到的真实场景
 * 恰恰是「设置好源 → 杀进程 → 断网重进」。没有这份文件，那次加载必然是空配置。
 *
 * 与 jar 缓存同一套写法：临时文件写完再 rename，避免进程被杀时留下半截 JSON
 * （半截 JSON 会让下次启动以为「有缓存」，然后解析失败，比没缓存更难查）。
 */
class AppConfigCache(context: Context) : ConfigBlobStore {

    private val dir = File(context.filesDir, "config-cache")

    override fun read(key: String): String? {
        val file = File(dir, "$key.json")
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    override fun write(key: String, text: String) {
        if (text.isBlank()) return
        dir.mkdirs()
        val target = File(dir, "$key.json")
        val tmp = File(dir, "$key.json.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // 某些文件系统上 rename 覆盖已有文件会失败，退一步先删再改
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("配置缓存写入失败：$key")
            }
        }
    }

    override fun remove(key: String) {
        File(dir, "$key.json").delete()
        File(dir, "$key.json.tmp").delete()
    }

    /** 概况（界面/日志用）。 */
    fun stats(): String {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()
        return "${files.size} 份 · ${files.sumOf { it.length() } / 1024}KB"
    }

    /** 清空缓存，返回删除的份数。 */
    fun clear(): Int {
        val files = dir.listFiles() ?: return 0
        var n = 0
        files.forEach { if (it.delete()) n++ }
        return n
    }
}
