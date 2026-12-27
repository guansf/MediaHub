package com.example.mediahub

import com.example.mediahub.core.config.ConfigRepository

import android.content.Context
import com.example.mediahub.core.vod.CatalogStore
import java.io.File

/**
 * 片单快照的落盘缓存：`files/catalog-cache/<siteId-md5>.json`。
 *
 * 和配置缓存（[AppConfigCache]）是两条独立的线，因为它们的失效条件不一样：
 * 配置文件很小、几乎不变，存一份就够；片单是内容列表，会随时间变旧，
 * 所以快照里带 `savedAt`，界面把「几小时前」如实标出来，而不是假装是刚拉的。
 *
 * 同样用「临时文件写完再 rename」：进程被杀时留下半截 JSON，
 * 下次读会解析失败退化成「没有缓存」，比没有缓存更难查。
 */
class VodCatalogCache(context: Context) : CatalogStore {

    private val dir = File(context.filesDir, "catalog-cache")

    private fun file(siteId: String) = File(dir, "${ConfigRepository.md5(siteId)}.json")

    override fun read(siteId: String): String? {
        val file = file(siteId)
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    override fun write(siteId: String, text: String) {
        if (text.isBlank()) return
        dir.mkdirs()
        val target = file(siteId)
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // 部分文件系统上 rename 覆盖已有文件会失败，退一步先删再改
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("片单缓存写入失败：$siteId")
            }
        }
    }

    /** 概况（日志/界面用）。 */
    fun stats(): String {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()
        return "${files.size} 份 · ${files.sumOf { it.length() } / 1024}KB"
    }

    /** 清空缓存，返回删除的份数。 */
    fun clear(): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        files.forEach { if (it.delete()) removed++ }
        return removed
    }
}
