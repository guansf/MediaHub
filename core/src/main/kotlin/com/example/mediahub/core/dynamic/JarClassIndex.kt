package com.example.mediahub.core.dynamic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** 一段 jar 字节 + 它的名字（bundle 里的条目名或下载文件名）。 */
class JarBlob(val name: String, val bytes: ByteArray)

/**
 * jar 内部结构探测：类名索引、bundle 拆包。
 *
 * 必须先说清一件事，否则会写出「看起来能用、对真实 jar 完全无效」的代码：
 * **真实的 TVBox 爬虫 jar 里放的是 `classes.dex`，不是 `.class` 文件。**
 * 所以「扫描 zip 条目拿到类名」这条路只对源码形态的 jar（`.class` 打包）有效，
 * 对 dex jar 什么也扫不出来 —— 那种情况下类名只能靠**约定 + 加载时逐候选试用**来确定。
 *
 * 因此这里的定位是「有索引就用索引精确命中，没索引就返回空表，让上层走试加载」，
 * 而不是假装能从 dex 里读出类名。
 */
object JarClassIndex {

    /**
     * jar 里可作为入口的类（点分全限定名）。
     * 跳过：目录项、内部类（`$`）、`META-INF`、`module-info`。
     */
    fun classNames(jarBytes: ByteArray): List<String> {
        val out = LinkedHashSet<String>()
        try {
            ZipInputStream(ByteArrayInputStream(jarBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!name.endsWith(".class", ignoreCase = true)) continue
                    if (name.contains('$')) continue
                    if (name.startsWith("META-INF/", ignoreCase = true)) continue
                    val fqcn = name.removeSuffix(".class").replace('/', '.')
                    if (fqcn.equals("module-info", ignoreCase = true)) continue
                    out += fqcn
                }
            }
        } catch (e: Exception) {
            // 不是合法 zip / 截断的下载内容：由上层按「无索引」处理，报错信息里带出原因
            throw JarIntegrityException("jar 结构损坏，无法读取条目：${e.message}", e)
        }
        return out.toList()
    }

    /**
     * bundle zip（里面装若干 jar）拆成字符串节。不是 bundle 就返回空表。
     *
     * 判断依据是内容而不是扩展名：真实配置里 .zip 可能是单 jar，也可能只是改了个名。
     */
    fun splitBundle(zipBytes: ByteArray): List<JarBlob> {
        val out = ArrayList<JarBlob>()
        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!name.endsWith(".jar", ignoreCase = true)) continue
                    out += JarBlob(name.substringAfterLast('/'), zip.readEntryBytes())
                }
            }
        } catch (e: Exception) {
            throw JarIntegrityException("bundle 解析失败：${e.message}", e)
        }
        return out
    }

    /** 错误提示用：这个 jar 里到底有哪些爬虫类（只挑 spider 包，避免把工具类也倒出来）。 */
    fun spiderClasses(classNames: Collection<String>, limit: Int = 8): List<String> =
        classNames.asSequence()
            .filter { it.contains("spider", ignoreCase = true) }
            .sorted()
            .take(limit)
            .toList()

    private fun ZipInputStream.readEntryBytes(): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
