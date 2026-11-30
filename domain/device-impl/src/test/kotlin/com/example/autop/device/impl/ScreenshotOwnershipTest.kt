package com.example.autop.device.impl

import android.graphics.Bitmap
import com.example.autop.device.Screenshot
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScreenshotOwnershipTest {
    @Test
    fun `owned bitmap is recycled after successful processing`() {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val shot = Screenshot(width = 2, height = 2, handle = bitmap)

        val result =
            shot.withBitmap<Any?> {
                assertThat(it).isSameInstanceAs(bitmap)
                null
            }

        assertThat(result).isNull()
        assertThat(bitmap.isRecycled).isTrue()
    }

    @Test
    fun `owned bitmap is recycled when processing fails`() {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val shot = Screenshot(width = 2, height = 2, handle = bitmap)

        val failure = runCatching { shot.withBitmap { error("processing failed") } }.exceptionOrNull()

        assertThat(failure).hasMessageThat().contains("processing failed")
        assertThat(bitmap.isRecycled).isTrue()
    }

    @Test
    fun `missing pixels return null without failing`() {
        val shot = Screenshot(width = 2, height = 2, handle = Any())

        assertThat(shot.withBitmap { it }).isNull()
    }
}
