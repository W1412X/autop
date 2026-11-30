package com.example.autop.device.impl.bgdisplay.helper

import android.content.Intent

/** Shell Host 内显式指定目标屏的启动命令，避免 PendingIntent 的 display 选项被系统忽略。 */
internal fun backgroundLaunchCommand(
    displayId: Int,
    componentName: String,
): List<String> {
    require(displayId > 0) { "displayId" }
    require(componentName.isNotBlank()) { "componentName" }
    // NEW_TASK lets an idempotent retry reuse the existing task instead of creating duplicates.
    val flags = Intent.FLAG_ACTIVITY_NEW_TASK
    return listOf(
        "/system/bin/am",
        "start",
        "--display",
        displayId.toString(),
        "--user",
        "current",
        "-f",
        "0x${flags.toString(HEX_RADIX)}",
        "-n",
        componentName,
    )
}

private const val HEX_RADIX = 16
