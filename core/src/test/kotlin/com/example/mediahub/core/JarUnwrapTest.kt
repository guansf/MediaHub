package com.example.mediahub.core

import com.example.mediahub.core.dynamic.JarClassIndex
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * 伪装 jar 的剥壳。
 *
 * TVBox 配置里的 `spider` 常写成 `.jpg`：内容是「图片头 + zip/dex」，md5 校验的是整包。
 * 所以顺序必须是「先校验原始字节、再剥壳加载」——这条单测锁住剥壳本身，
 * 真机上「加载失败」时才不用猜是 md5 的问题还是剥壳的问题。
 */
class JarUnwrapTest {

    private fun filler(size: Int) = ByteArray(size) { 0x11 }

    @Test
    fun keepsNormalZipUntouched() {
        val zip = byteArrayOf(0x50.toByte(), 0x4B.toByte(), 0x03.toByte(), 0x04.toByte(), 1, 2, 3)
        assertContentEquals(zip, JarClassIndex.unwrap(zip), "容器在开头就不该改动")
    }

    @Test
    fun stripsImagePrefixBeforeZip() {
        val zip = byteArrayOf(0x50.toByte(), 0x4B.toByte(), 0x03.toByte(), 0x04.toByte(), 9, 9)
        val disguised = filler(20) + zip
        assertContentEquals(zip, JarClassIndex.unwrap(disguised), "jpg 头后接 zip 时要剥到 PK 起点")
    }

    @Test
    fun stripsImagePrefixBeforeDex() {
        val dex = "dex\n035".toByteArray(Charsets.US_ASCII)
        val disguised = filler(16) + dex
        assertContentEquals(dex, JarClassIndex.unwrap(disguised), "jpg 头后接裸 dex 时要剥到 dex 魔数")
    }

    @Test
    fun returnsOriginalWhenNoMagic() {
        val junk = ByteArray(10) { 0x22 }
        assertContentEquals(junk, JarClassIndex.unwrap(junk), "找不到魔数就原样返回，让上层自己报错")
    }
}
