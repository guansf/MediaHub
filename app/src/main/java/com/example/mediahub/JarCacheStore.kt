package com.example.mediahub

import android.util.Log
import com.example.mediahub.core.dynamic.JarCacheCodec
import com.example.mediahub.core.dynamic.JarCacheEntry
import com.example.mediahub.core.dynamic.JarCacheKeys
import com.example.mediahub.core.dynamic.JarIntegrity
import com.example.mediahub.core.dynamic.PartialTransfer
import java.io.File
import java.io.RandomAccessFile

/**
 * 续传目标。
 *
 * 抽出来的唯一原因：断点续传要求「边收边落盘」，而且服务端可能要求从头再来。
 * 如果下载 API 返回 ByteArray，中途断流时已经收到的字节就随内存一起丢了，
 * 续传就永远没有断点可用 —— 这是很多「实现了续传但从没生效」的实现根因。
 */
interface TransferSink {
    fun position(): Long
    fun append(buf: ByteArray, off: Int, len: Int)
    fun truncate()
}

/** 半成品文件的追加句柄。位置以真实文件长度为准，不信任内存里的计数。 */
class PartSink(private val file: File) : TransferSink, java.io.Closeable {

    private val raf = RandomAccessFile(file, "rw").also { it.seek(it.length()) }

    override fun position(): Long = raf.length()

    override fun append(buf: ByteArray, off: Int, len: Int) {
        raf.write(buf, off, len)
    }

    override fun truncate() {
        raf.setLength(0)
        raf.seek(0)
    }

    override fun close() {
        runCatching { raf.close() }
    }
}

/**
 * jar 缓存的落盘层。
 *
 * 目录布局（`filesDir/spider-jars`）：
 * ```
 * blob-md5-<hash>.jar    下载完成的原始字节（bundle 也存原文，拆包在内存里做）
 * blob-md5-<hash>.meta   来源地址、md5、落盘时间、ETag
 * part-<sha1(url)>.bin   未完成的下载
 * part-<sha1(url)>.meta  半成品的进度与校验器
 * ```
 *
 * 完成态按内容寻址（key 由配置 md5 决定），半成品按地址寻址（字节流必须来自同一地址）。
 * 两者命名空间分开，是刻意的：同名混放会出现「把 A 线路的半成品接到 B 线路的 blob 上」。
 */
class JarCacheStore(private val root: File) {

    companion object {
        private const val TAG = "MediaHub"

        /** 半成品只活一天：跨天的半截下载基本不会再有价值，续上也是旧内容。 */
        const val PART_MAX_AGE_MS: Long = 24 * 60 * 60 * 1000L

        /** 完成态留 30 天：配置 md5 没变的 jar 会被反复复用，这才是缓存的意义。 */
        const val BLOB_MAX_AGE_MS: Long = 30L * 24 * 60 * 60 * 1000L

        fun forContext(context: android.content.Context): JarCacheStore =
            JarCacheStore(File(context.filesDir, "spider-jars"))
    }

    private fun ensureRoot(): Boolean = root.exists() || root.mkdirs()

    private fun keyOf(url: String, declaredMd5: String): String = JarCacheKeys.keyOf(url, declaredMd5)

    private fun blobFile(key: String) = File(root, "blob-$key.jar")
    private fun metaFile(key: String) = File(root, "blob-$key.meta")

    /**
     * 半成品也走与完成态相同的寻址规则：配置给了 md5 就按内容寻址，否则按地址。
     *
     * 这一条是跨进程续传的命门。半成品原来按 URL 哈希命名，而回环服务每次启动端口都变、
     * 真实 CDN 主备切换也会换域名 —— 进程重启后新地址算出的文件名不同，
     * 上次留下的半成品就永远认领不到了。按 md5 寻址后，同一份 jar 不管从哪个地址下，
     * 都落到同一个半成品文件；跨地址的合法性再由 ResumePlanner 用 If-Range 校验。
     */
    private fun partKey(url: String, declaredMd5: String): String = "part-" + keyOf(url, declaredMd5)
    private fun partFile(url: String, declaredMd5: String) = File(root, "${partKey(url, declaredMd5)}.bin")
    private fun partMetaFile(url: String, declaredMd5: String) = File(root, "${partKey(url, declaredMd5)}.meta")

    /**
     * 读缓存。返回 null 表示不可用（没有文件、meta 坏了、大小不符、md5 对不上）。
     *
     * **每次都重算 md5**：缓存文件可能被系统清理了一半、被别的东西写坏，
     * 而「加载一个损坏的 dex」的现场表现是类加载报错，与「源不可用」完全混在一起。
     * 一个几 MB 的 jar 算 md5 只要几十毫秒，这个代价买的是「缓存命中的一定能用」。
     */
    fun load(url: String, declaredMd5: String): CachedBlob? {
        val key = keyOf(url, declaredMd5)
        val meta = metaFile(key)
        val blob = blobFile(key)
        if (!meta.isFile || !blob.isFile) return null
        val entry = runCatching { JarCacheCodec.decode(meta.readText()) }.getOrNull() ?: return null
        val bytes = runCatching { blob.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        if (entry.size > 0 && entry.size != bytes.size.toLong()) {
            Log.w(TAG, "[CHECK] cache: blob 大小不符，丢弃 entry=${entry.size} actual=${bytes.size}")
            return null
        }
        val md5 = JarIntegrity.md5Hex(bytes)
        if (!md5.equals(entry.actualMd5, ignoreCase = true)) {
            Log.w(TAG, "[CHECK] cache: blob md5 不符，丢弃 entry=${entry.actualMd5.take(8)} actual=${md5.take(8)}")
            return null
        }
        return CachedBlob(entry, bytes)
    }

    /** 存缓存。先写临时文件再 rename，避免「写了一半的 jar」被下次当成完整内容。 */
    fun save(
        bytes: ByteArray,
        url: String,
        declaredMd5: String,
        md5: String,
        fileName: String,
        fetchedAtMs: Long,
        etag: String = "",
        lastModified: String = "",
    ): JarCacheEntry? {
        if (!ensureRoot()) return null
        val key = keyOf(url, declaredMd5)
        val entry = JarCacheEntry(
            url = url,
            declaredMd5 = declaredMd5,
            actualMd5 = md5,
            fileName = fileName,
            size = bytes.size.toLong(),
            fetchedAtMs = fetchedAtMs,
            etag = etag,
            lastModified = lastModified,
        )
        return try {
            val tmp = File(root, "blob-$key.jar.tmp")
            tmp.writeBytes(bytes)
            val target = blobFile(key)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                // 有些 ROM 上跨 rename 会失败，退化成「写完再删」
                target.writeBytes(bytes)
                tmp.delete()
            }
            metaFile(key).writeText(JarCacheCodec.encode(entry))
            entry
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] cache: 落盘失败 ${e.message}")
            null
        }
    }

    /**
     * 读半成品进度。
     *
     * **已下载字节数以真实文件长度为准**，不是取「meta 记录」与「文件长度」的较小值。
     * 因为写入顺序是「先落数据、再写 meta」：连接被掐断的那一刻，数据已经进文件了，
     * 但 meta 还停在上一轮的值（往往是 0）。取 min 就会把已经收到的字节当成没收到，
     * 表现在外就是「续传一次都没生效过」，而且日志里一切正常 —— 这个缺陷最初就是这么漏掉的。
     *
     * 反方向（文件比 meta 短）不需要靠 min 兜底：文件只会被显式 truncate 或 append，
     * 而 truncate 之后一定紧跟一次 meta 写入；即使中途被杀，文件长度也仍然是磁盘上的真值。
     */
    fun partState(url: String, declaredMd5: String): PartialTransfer? {
        val meta = partMetaFile(url, declaredMd5)
        if (!meta.isFile) return null
        val saved = runCatching { JarCacheCodec.decodePartial(meta.readText()) }.getOrNull() ?: return null
        val actual = partFile(url, declaredMd5).let { if (it.isFile) it.length() else 0L }
        if (actual <= 0L) return null
        // 已知总长时以上限钳住：多出来的字节一定是上一次不同内容的残留，不能当进度用
        val usable = if (saved.totalBytes > 0) minOf(actual, saved.totalBytes) else actual
        return saved.copy(downloadedBytes = usable)
    }

    /**
     * 原子写半成品 meta。
     *
     * 直接 writeText 有一个致命窗口：进程恰好在写一半时被杀，meta 就成了半截文本，
     * 下次 decode 失败 → 当成「无半成品」→ 从头重下。跨进程演练杀的就是这个时点，
     * 所以用临时文件写完再 rename，磁盘上要么是旧的完整 meta，要么是新的完整 meta。
     */
    fun savePartMeta(partial: PartialTransfer) {
        try {
            if (!ensureRoot()) return
            val target = partMetaFile(partial.url, partial.declaredMd5)
            val tmp = File(root, target.name + ".tmp")
            tmp.writeText(JarCacheCodec.encodePartial(partial))
            if (!tmp.renameTo(target)) {
                // 少数 ROM 跨 rename 失败，退化成覆盖写（仍比不写好）
                target.writeText(JarCacheCodec.encodePartial(partial))
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "[CHECK] cache: 半成品 meta 写入失败 ${e.message}")
        }
    }

    fun openPart(url: String, declaredMd5: String): PartSink {
        ensureRoot()
        return PartSink(partFile(url, declaredMd5))
    }

    fun partBytes(url: String, declaredMd5: String): Long =
        partFile(url, declaredMd5).let { if (it.isFile) it.length() else 0L }

    /** 读出半成品内容（下载完成时用），读完就删。 */
    fun takePart(url: String, declaredMd5: String): ByteArray? {
        val f = partFile(url, declaredMd5)
        val bytes = runCatching { if (f.isFile) f.readBytes() else null }.getOrNull()
        clearPart(url, declaredMd5)
        return bytes
    }

    fun clearPart(url: String, declaredMd5: String) {
        runCatching { partFile(url, declaredMd5).delete() }
        runCatching { partMetaFile(url, declaredMd5).delete() }
    }

    /** 清掉某个地址的完成态与半成品（演练前要一个干净的起点）。 */
    fun clear(url: String, declaredMd5: String) {
        val key = keyOf(url, declaredMd5)
        runCatching { blobFile(key).delete() }
        runCatching { metaFile(key).delete() }
        clearPart(url, declaredMd5)
    }

    /** 清掉所有半成品（不留任何一个）。 */
    fun clearAllParts(): Int {
        val files = runCatching { root.listFiles() }.getOrNull() ?: return 0
        var n = 0
        files.filter { it.name.startsWith("part-") }
            .forEach { if (runCatching { it.delete() }.getOrDefault(false)) n++ }
        if (n > 0) Log.i(TAG, "[CHECK] cache: 清理残留半成品 $n 个文件")
        return n
    }

    /**
     * 按时间打扫。
     *
     * 半成品会变成孤儿，成因很具体：它的 key 是地址的哈希，而地址里带端口与域名，
     * 端口每次启动都变、CDN 域名也会换。于是一个没下完的半成品可能永远等不到「下次访问同一地址」
     * 那次清理，就一直躺在磁盘上。所以必须有按时间的兜底打扫。
     *
     * 完成态给的时间长得多：配置给了 md5 时它可能被反复复用几个月，那才是缓存的价值所在。
     */
    fun prune(nowMs: Long, partMaxAgeMs: Long = PART_MAX_AGE_MS, blobMaxAgeMs: Long = BLOB_MAX_AGE_MS): Int {
        val files = runCatching { root.listFiles() }.getOrNull() ?: return 0
        var n = 0
        files.forEach { f ->
            val age = nowMs - f.lastModified()
            val limit = when {
                f.name.startsWith("part-") -> partMaxAgeMs
                f.name.endsWith(".tmp") -> 60 * 60 * 1000L
                else -> blobMaxAgeMs
            }
            if (age > limit && runCatching { f.delete() }.getOrDefault(false)) n++
        }
        if (n > 0) Log.i(TAG, "[CHECK] cache: 过期清理 $n 个文件")
        return n
    }

    /** 清空全部缓存（UI 的「清空缓存」用它）。返回删除的文件数。 */
    fun clearAll(): Int {
        val files = runCatching { root.listFiles() }.getOrNull() ?: return 0
        var n = 0
        files.forEach { if (runCatching { it.delete() }.getOrDefault(false)) n++ }
        Log.i(TAG, "[CHECK] cache cleared: $n file(s) dir=${root.absolutePath}")
        return n
    }

    /** 缓存概况，给日志与 UI 用。 */
    fun stats(): String {
        val files = runCatching { root.listFiles() }.getOrNull() ?: emptyArray()
        val total = files.sumOf { runCatching { it.length() }.getOrDefault(0L) }
        val blobs = files.count { it.name.startsWith("blob-") && it.name.endsWith(".jar") }
        val parts = files.count { it.name.startsWith("part-") && it.name.endsWith(".bin") }
        return "blobs=$blobs parts=$parts bytes=$total"
    }
}

/** 缓存命中时返回的内容：记录 + 字节。 */
class CachedBlob(val entry: JarCacheEntry, val bytes: ByteArray)
