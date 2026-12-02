package com.example.mediahub.core.vod

import com.example.mediahub.core.config.Json
import com.example.mediahub.core.model.Vod

/** 片单是从网络拿到的，还是从落盘快照读出来的。 */
enum class CatalogOrigin { NETWORK, CACHE }

/**
 * 一次片单加载的结果。
 *
 * 之所以不直接返回 `List<Vod>`：空列表把三件事混成了一件 ——
 * 「站点确实没有内容」「网络挂了但还有旧快照可用」「网络挂了且连快照都没有」。
 * 界面看起来一模一样，用户没法判断该点刷新还是该换源。
 */
data class CatalogLoad(
    val items: List<Vod>,
    val origin: CatalogOrigin,
    /** [origin] = CACHE 时是快照年龄；其余情况为 0。 */
    val ageMillis: Long = 0L,
    /** 网络失败原因。[origin] = CACHE 时是「为什么退到旧快照」，[items] 为空时是「为什么什么都没有」。 */
    val error: String? = null,
) {
    val fromCache: Boolean get() = origin == CatalogOrigin.CACHE

    /** 彻底失败：网络挂了，而且没有可用快照。 */
    val failed: Boolean get() = error != null && items.isEmpty()

    /** 「3 分钟前」这类相对时间，给界面标注缓存新鲜度。 */
    fun ageLabel(): String = when {
        ageMillis < 60_000L -> "刚刚"
        ageMillis < 3_600_000L -> "${ageMillis / 60_000L} 分钟前"
        ageMillis < 86_400_000L -> "${ageMillis / 3_600_000L} 小时前"
        else -> "${ageMillis / 86_400_000L} 天前"
    }
}

/**
 * 一份落盘的片单快照。
 *
 * [siteId] 一起存进去并参与校验：缓存文件按 siteId 命名，万一路径冲突或被换过，
 * 只靠文件名会把别的站的片单当成这个站的显示出来 —— 那比没有缓存更误导。
 */
data class CatalogSnapshot(
    val siteId: String,
    val items: List<Vod>,
    val savedAt: Long,
) {
    fun encode(): String = buildString {
        append("{\"siteId\":\"").append(esc(siteId)).append("\",")
        append("\"savedAt\":").append(savedAt).append(",")
        append("\"items\":[")
        items.forEachIndexed { index, vod ->
            if (index > 0) append(",")
            append("{\"id\":\"").append(esc(vod.id)).append("\",")
            append("\"name\":\"").append(esc(vod.name)).append("\",")
            append("\"cat\":\"").append(esc(vod.category)).append("\",")
            append("\"desc\":\"").append(esc(vod.desc)).append("\",")
            append("\"year\":\"").append(esc(vod.year)).append("\",")
            append("\"pic\":\"").append(esc(vod.pic)).append("\"}")
        }
        append("]}")
    }

    companion object {
        /**
         * 容错解析：坏 JSON / 缺字段 / siteId 对不上都返回 null，调用方按「没有缓存」处理。
         * 缓存是补救手段，绝不能因为它把片单页搞崩。
         */
        fun decode(json: String, expectSiteId: String? = null): CatalogSnapshot? {
            if (json.isBlank()) return null
            val obj = Json.asObject(runCatching { Json.parse(json) }.getOrNull())
            val siteId = Json.str(obj["siteId"])
            if (expectSiteId != null && siteId != expectSiteId) return null
            val items = Json.asArray(obj["items"]).mapNotNull { raw ->
                val item = Json.asObject(raw)
                val id = Json.str(item["id"])
                val name = Json.str(item["name"])
                if (id.isBlank() || name.isBlank()) {
                    null
                } else {
                    Vod(
                        id = id,
                        name = name,
                        category = Json.str(item["cat"]),
                        desc = Json.str(item["desc"]),
                        year = Json.str(item["year"]),
                        pic = Json.str(item["pic"]),
                    )
                }
            }
            if (items.isEmpty()) return null
            return CatalogSnapshot(siteId, items, num(obj["savedAt"]))
        }

        private fun num(value: Any?): Long = when (value) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull() ?: 0L
            else -> 0L
        }

        private fun esc(text: String): String = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    }
}

/** 片单快照的读写。core 不碰 IO，方便单测用内存实现。 */
interface CatalogStore {
    fun read(siteId: String): String?
    fun write(siteId: String, text: String)
}

/**
 * 片单缓存的决策逻辑：成功就落盘，失败就回退，两边都不成立才如实报错。
 *
 * 刻意不接管 fetch —— core 没有协程依赖，`homeContent()` 又是挂起函数。
 * 调用方在 IO 线程里 `try { cache.onLoaded(...) } catch { cache.onFailed(...) }` 即可。
 */
class CatalogCache(
    private val store: CatalogStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 网络拿到了片单。空结果不落盘：站点偶尔抽风返回空，不该把上一份能用的快照冲掉。 */
    fun onLoaded(siteId: String, items: List<Vod>): CatalogLoad {
        if (items.isNotEmpty()) {
            // 写盘失败不影响这次显示，缓存是补救手段而不是前置条件
            runCatching { store.write(siteId, CatalogSnapshot(siteId, items, clock()).encode()) }
        }
        return CatalogLoad(items, CatalogOrigin.NETWORK)
    }

    /** 网络失败了。有快照就回退并把年龄/原因带出去，没有就如实报错。 */
    fun onFailed(siteId: String, error: String?): CatalogLoad {
        val snapshot = runCatching { store.read(siteId) }.getOrNull()
            ?.let { CatalogSnapshot.decode(it, expectSiteId = siteId) }
        return if (snapshot != null) {
            CatalogLoad(
                items = snapshot.items,
                origin = CatalogOrigin.CACHE,
                ageMillis = (clock() - snapshot.savedAt).coerceAtLeast(0L),
                error = error,
            )
        } else {
            CatalogLoad(
                items = emptyList(),
                origin = CatalogOrigin.NETWORK,
                error = error?.takeIf { it.isNotBlank() } ?: "片单拉取失败",
            )
        }
    }
}
