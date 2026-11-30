package com.example.autop.device.impl.bgdisplay.helper

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * 后台截图会话的复用缓冲。ImageReader 仍按 DSH-go 的方式逐次重建；这里只复用像素打包与 JPEG 输出数组。
 * 解码返回独立 Bitmap，因此调用方可在编码后回收，不会与其他并发截图共享位图。
 */
internal class BackgroundCaptureBuffers(
    private val width: Int,
    private val height: Int,
) : AutoCloseable {
    private val pixelBytes = width.toLong() * height * Int.SIZE_BYTES
    private var pixels: ByteBuffer? = null
    private var jpegOutput = ByteArrayOutputStream()
    private var closed = false

    /** 去掉 ImageReader 的行填充，复制到新 Bitmap；[source] 的当前位置和limit不会被改动。 */
    @Synchronized
    fun decode(
        source: ByteBuffer,
        rowStride: Int,
    ): Bitmap {
        check(!closed) { "capture buffers closed" }
        val rowBytes = width * Int.SIZE_BYTES
        require(rowStride >= rowBytes) { "capture row stride" }
        val required = (height - 1).toLong() * rowStride + rowBytes
        require(source.remaining().toLong() >= required) { "capture buffer size" }
        val target = targetPixels()
        target.clear()
        val input = source.duplicate()
        repeat(height) { row ->
            val start = row * rowStride
            input.limit(start + rowBytes)
            input.position(start)
            target.put(input)
        }
        target.flip()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val copied = runCatching { bitmap.copyPixelsFromBuffer(target) }
        if (copied.isFailure) {
            bitmap.recycle()
            copied.getOrThrow()
        }
        return bitmap
    }

    /** 编码结果独立于复用输出缓冲，调用方转 Base64 期间内容不会被下一次截图覆盖。 */
    @Synchronized
    fun encode(
        bitmap: Bitmap,
        quality: Int,
    ): ByteArray {
        check(!closed) { "capture buffers closed" }
        jpegOutput.reset()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, jpegOutput)) { "jpeg encode" }
        return jpegOutput.toByteArray()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        pixels = null
        jpegOutput = ByteArrayOutputStream()
    }

    private fun targetPixels(): ByteBuffer {
        val existing = pixels
        if (existing != null && existing.capacity().toLong() == pixelBytes) return existing
        require(pixelBytes <= Int.MAX_VALUE) { "capture buffer too large" }
        return ByteBuffer.allocate(pixelBytes.toInt()).also { pixels = it }
    }
}
