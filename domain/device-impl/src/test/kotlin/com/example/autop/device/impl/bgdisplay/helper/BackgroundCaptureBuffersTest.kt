package com.example.autop.device.impl.bgdisplay.helper

import android.graphics.Bitmap
import android.graphics.Color
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BackgroundCaptureBuffersTest {
    @Test
    fun `decode strips row padding and leaves source cursor unchanged`() {
        val buffers = BackgroundCaptureBuffers(3, 2)
        val source = pixelSource(3, 2, rowStride = 20, color = Color.RED)
        val bitmap = buffers.decode(source, 20)
        try {
            repeat(6) { index -> assertThat(bitmap.getPixel(index % 3, index / 3)).isEqualTo(Color.RED) }
            assertThat(source.position()).isEqualTo(0)
            assertThat(source.limit()).isEqualTo(source.capacity())
        } finally {
            bitmap.recycle()
            buffers.close()
        }
    }

    @Test
    fun `concurrent decodes return independent bitmaps`() {
        val buffers = BackgroundCaptureBuffers(32, 32)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks =
                (0 until 24).map { index ->
                    Callable {
                        val color = Color.rgb(index, 255 - index, index / 2)
                        val bitmap = buffers.decode(pixelSource(32, 32, rowStride = 160, color = color), 160)
                        Pair(bitmap, color)
                    }
                }
            val decoded = executor.invokeAll(tasks).map { it.get(10, TimeUnit.SECONDS) }
            decoded.forEach { (bitmap, color) ->
                try {
                    assertThat(bitmap.getPixel(17, 19)).isEqualTo(color)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            executor.shutdownNow()
            buffers.close()
        }
    }

    @Test
    fun `encoded bytes remain stable after another encode`() {
        val buffers = BackgroundCaptureBuffers(16, 16)
        val firstBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val secondBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            val first = buffers.encode(firstBitmap, 80)
            val expected = first.copyOf()
            val second = buffers.encode(secondBitmap, 20)
            assertThat(first).isNotEmpty()
            assertThat(second).isNotEmpty()
            assertThat(first).isEqualTo(expected)
        } finally {
            firstBitmap.recycle()
            secondBitmap.recycle()
            buffers.close()
        }
    }

    @Test
    fun `closed buffers reject further capture work`() {
        val buffers = BackgroundCaptureBuffers(2, 2)
        buffers.close()
        val result = runCatching { buffers.decode(pixelSource(2, 2, rowStride = 8, color = Color.RED), 8) }
        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    private fun pixelSource(
        width: Int,
        height: Int,
        rowStride: Int,
        color: Int,
    ): ByteBuffer =
        ByteBuffer.allocate(rowStride * height).apply {
            repeat(height) { y ->
                repeat(rowStride / Int.SIZE_BYTES) { x ->
                    putInt(if (x < width) color else Color.GREEN)
                }
            }
            flip()
        }
}
