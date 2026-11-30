package com.example.autop.device.impl.bgdisplay.helper

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackgroundDisplayLaunchCommandTest {
    @Test
    fun `launch command pins the app to the requested display`() {
        val command = backgroundLaunchCommand(9, "cn.soulapp.android/.Main")

        assertThat(command)
            .containsExactly(
                "/system/bin/am",
                "start",
                "--display",
                "9",
                "--user",
                "current",
                "-f",
                "0x10000000",
                "-n",
                "cn.soulapp.android/.Main",
            ).inOrder()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `launch command rejects the physical display`() {
        backgroundLaunchCommand(0, "cn.soulapp.android/.Main")
    }
}
