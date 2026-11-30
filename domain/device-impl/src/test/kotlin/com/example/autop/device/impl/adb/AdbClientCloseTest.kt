package com.example.autop.device.impl.adb

import com.google.common.truth.Truth.assertThat
import java.net.ServerSocket
import java.net.Socket
import org.junit.Test
import sun.misc.Unsafe

class AdbClientCloseTest {
    @Test
    fun `close shuts down socket before touching uninitialized streams`() {
        val server = ServerSocket(0)
        val socket = Socket("127.0.0.1", server.localPort)
        val peer = server.accept()
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as Unsafe
        val key = unsafe.allocateInstance(AdbKey::class.java) as AdbKey
        val client = AdbClient("127.0.0.1", server.localPort, key)
        AdbClient::class.java.getDeclaredField("socket").apply {
            isAccessible = true
            set(client, socket)
        }

        client.close()

        assertThat(socket.isClosed).isTrue()
        assertThat(peer.getInputStream().read()).isEqualTo(-1)
        peer.close()
        server.close()
    }
}
