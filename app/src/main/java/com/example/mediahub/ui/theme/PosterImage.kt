package com.example.mediahub.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 轻量海报加载器。
 *
 * 不用 Coil：它依赖真 okhttp3，而本项目 app/src/main/java/okhttp3 下有一套给 CSP jar
 * 用的垫片类，R8 会报 "Type okhttp3.Call is defined multiple times"。排除 okhttp 又会让
 * Coil 的 HttpUriFetcher 缺 CacheControl.Builder。海报只是缩略图，自己用 HttpURLConnection
 * 加载并缓存到 cacheDir 反而更简单，也复用项目的 UrlIdn（中文域名源站）。
 *
 * 三处「不做就白滚一遍」的地方：
 * 1) 在途去重：同一个 URL 同时被多个卡片请求时只发一次连接（分类列表里同名海报很常见）。
 * 2) 并发限流：最多 4 条连接同时跑，滚动时不会一次开二十个 socket 把 4G 队列堆满。
 * 3) 按目标宽度降采样：卡片只要 100dp 宽，没必要把 1080p 原图整张解到内存里。
 */
private object PosterCache {
    private const val MAX_BYTES = 12 * 1024 * 1024

    /** 按字节计的 LRU：张数限不住内存（一张原图能顶二十张缩略图），字节数才限得住。 */
    private val memory = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(key: String): Bitmap? = synchronized(this) { memory.get(key) }

    fun put(key: String, bitmap: Bitmap) {
        synchronized(this) { memory.put(key, bitmap) }
    }

    fun file(cacheDir: File, url: String): File {
        val md5 = MessageDigest.getInstance("MD5")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "poster_$md5.jpg")
    }
}

private object PosterLoader {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** 同时最多 4 条连接。滚动时几十张图排队进来，一次性全发只会互相拖慢。 */
    private val gate = Semaphore(4)

    private val inflight = HashMap<String, Deferred<Bitmap?>>()

    /** 同一 key 复用同一个任务：第二张卡进来时不会再发一次网络请求。 */
    fun load(context: Context, url: String, maxWidthPx: Int): Deferred<Bitmap?> {
        val key = cacheKey(url, maxWidthPx)
        synchronized(inflight) {
            inflight[key]?.let { if (it.isActive) return it }
            val job = scope.async(start = CoroutineStart.LAZY) {
                gate.withPermit { fetch(context, url, maxWidthPx) }
            }
            inflight[key] = job
            job.invokeOnCompletion {
                synchronized(inflight) { if (inflight[key] === job) inflight.remove(key) }
            }
            job.start()
            return job
        }
    }

    private fun cacheKey(url: String, maxWidthPx: Int) = "$url@$maxWidthPx"

    fun cached(url: String, maxWidthPx: Int): Bitmap? =
        PosterCache.get(cacheKey(url, maxWidthPx))

    private fun fetch(context: Context, url: String, maxWidthPx: Int): Bitmap? {
        PosterCache.get(cacheKey(url, maxWidthPx))?.let { return it }
        return try {
            val file = PosterCache.file(context.cacheDir, url)
            val bytes = if (file.exists() && file.length() > 0) {
                file.readBytes()
            } else {
                download(url)?.also { data ->
                    // 存原始字节而不是重压过的成品：同一张图在不同位置要不同尺寸，
                    // 存小图会让大图位置发虚，重压还会多掉一次质量。
                    try {
                        file.outputStream().use { it.write(data) }
                    } catch (_: Exception) {
                        // 缓存写失败无所谓，内存里还有
                    }
                }
            } ?: return null

            val bmp = decode(bytes, maxWidthPx) ?: return null
            PosterCache.put(cacheKey(url, maxWidthPx), bmp)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun download(url: String): ByteArray? {
        // 中文域名源站（如饭太硬）要先转 punycode，否则 URL 打不开
        val ascii = com.example.mediahub.core.net.UrlIdn.toAscii(url)
        val conn = URL(ascii).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 先只读宽高算出采样率，再按采样率解码。
     * 直接 decodeByteArray 得到的是原图：一张 1080×1440 的海报占 6MB，网格里放十张就 OOM 边缘。
     */
    private fun decode(bytes: ByteArray, maxWidthPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, maxWidthPx)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** 采样率必须是 2 的幂；取「解出来仍不小于目标宽度」的最大值。 */
    private fun sampleSize(width: Int, maxWidthPx: Int): Int {
        if (width <= 0 || maxWidthPx <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= maxWidthPx) sample *= 2
        return sample
    }
}

/**
 * [maxWidthPx] 是解码时保留的最大宽度（物理像素）。
 * 卡片传默认值就够；整宽 Banner 这类要清晰的场景自己传大一点。
 */
@Composable
fun PosterImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxWidthPx: Int = 512,
) {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(url, maxWidthPx) {
        mutableStateOf(PosterLoader.cached(url, maxWidthPx))
    }

    LaunchedEffect(url, maxWidthPx) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        bitmap = PosterLoader.load(context, url, maxWidthPx).await()
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
        )
    }
}
