package com.example.mediahub.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * 磁盘缓存按 URL 的 MD5 命名，重启后仍在；失败时静默显示占位，不打断浏览。
 */
private object PosterCache {
    private var memory = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean = size > 48
    }

    fun get(url: String): Bitmap? = synchronized(this) { memory[url] }

    fun put(url: String, bitmap: Bitmap) {
        synchronized(this) { memory[url] = bitmap }
    }

    fun file(cacheDir: File, url: String): File {
        val md5 = MessageDigest.getInstance("MD5")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "poster_$md5.jpg")
    }
}

@Composable
fun PosterImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(PosterCache.get(url)) }
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(url) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            try {
                val cached = PosterCache.get(url)
                if (cached != null) return@withContext cached

                val file = PosterCache.file(context.cacheDir, url)
                if (file.exists() && file.length() > 0) {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        PosterCache.put(url, bmp)
                        return@withContext bmp
                    }
                }

                // 中文域名源站（如饭太硬）要先转 punycode，否则 URL 打不开
                val ascii = com.example.mediahub.core.net.UrlIdn.toAscii(url)
                val conn = URL(ascii).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                conn.instanceFollowRedirects = true
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    return@withContext null
                }
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()

                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    PosterCache.put(url, bmp)
                    try {
                        file.outputStream().use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        }
                    } catch (_: Exception) {
                        // 缓存写失败无所谓，内存里还有
                    }
                }
                bmp
            } catch (_: Exception) {
                null
            }
        }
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
