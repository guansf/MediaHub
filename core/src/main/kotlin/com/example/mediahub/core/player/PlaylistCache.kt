package com.example.mediahub.core.player

/**
 * 剧集清单缓存槽位管理。
 *
 * 为什么需要多槽：清单缓存原来是单键，只记「最近一部」。用户从首页「继续观看」
 * 点开另一部剧时，缓存里躺着的是上一次看的那部，匹配不上就等于没有清单 ——
 * 播完最后一帧不会有任何反应（实测就是这样卡在「播放结束」）。
 *
 * 现在按剧名分槽保留最近若干部，续播列表里刚看过的几部都能直接连播。
 * 更久远的剧靠首页在起播后异步补清单（见 HomeActivity.hydratePlaylist）兜底。
 */
object PlaylistCache {

    /** 默认保留几部。8 部覆盖首页「继续观看」的常见长度，prefs 也不会被撑得太离谱。 */
    const val DEFAULT_SLOTS = 8

    /**
     * 从已缓存的剧名里挑出与 [title] 对应的那部。
     *
     * 取最长匹配而不是第一个匹配：「凡人修仙传」是「凡人修仙传2」的前缀，
     * 取短的那个会把续集当成第一季，连播就接错剧。
     */
    fun pickTitle(cachedTitles: List<String>, title: String): String? {
        if (title.isEmpty()) return null
        return cachedTitles
            .filter { it.isNotEmpty() && title.contains(it) }
            .maxByOrNull { it.length }
    }

    /**
     * 缓存写回后的剧名顺序：最新的排最前、同名去重、超出 [slots] 裁掉最旧的。
     *
     * 返回值就是落盘顺序，调用方据此删掉被挤出槽位的旧清单。
     */
    fun touch(cachedTitles: List<String>, title: String, slots: Int = DEFAULT_SLOTS): List<String> {
        if (title.isEmpty()) return cachedTitles
        if (slots <= 0) return emptyList()
        val next = ArrayList<String>(slots)
        next.add(title)
        for (old in cachedTitles) {
            if (old != title && old.isNotEmpty() && next.size < slots) next.add(old)
        }
        return next
    }
}

/**
 * 「剧名 · 第N集」这类标题与剧集清单之间的反查。
 */
object PlaylistMatcher {

    /**
     * 标题在清单里是第几集，-1 表示对不上。
     *
     * 取最长匹配是为了躲开「第1集」被「第11集」误吞这类问题：集名越具体越可信。
     * 剧名都对不上时直接返回 -1，避免跨剧误配 —— 接错剧比不接更糟。
     */
    fun indexOf(playlist: VodPlaylist, title: String): Int {
        if (title.isEmpty()) return -1
        if (playlist.title.isNotEmpty() && !title.contains(playlist.title)) return -1
        var best = -1
        var bestLength = 0
        playlist.episodes.forEachIndexed { index, episode ->
            val name = episode.name
            if (name.isNotEmpty() && name.length > bestLength && title.contains(name)) {
                best = index
                bestLength = name.length
            }
        }
        return best
    }
}
