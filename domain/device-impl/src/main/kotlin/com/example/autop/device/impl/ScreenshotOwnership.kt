package com.example.autop.device.impl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.autop.device.Screenshot

/**
 * 借用截图像素完成同步处理，并在所有退出路径回收实现持有的 Bitmap。
 * 无 Bitmap handle 的传输实现（后台 JPEG、测试替身）只在处理期间解码一次。
 */
internal inline fun <T> Screenshot.withBitmap(block: (Bitmap?) -> T): T {
    val owned = handle as? Bitmap
    val jpeg = jpegBytes
    val decoded =
        if (owned != null || jpeg == null) {
            null
        } else {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        }
    return try {
        block(owned ?: decoded)
    } finally {
        decoded?.recycle()
        owned?.recycle()
    }
}
