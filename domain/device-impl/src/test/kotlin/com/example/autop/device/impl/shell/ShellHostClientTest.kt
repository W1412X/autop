package com.example.autop.device.impl.shell

import com.example.autop.core.common.Logger
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ShellHostClientTest {
    @Test
    fun `stream closure retires client and fails readiness`() =
        runTest {
            val client = ShellHostClient(UnconfinedTestDispatcher(testScheduler), 1_000L, NoopLogger)

            client.onClosed(IOException("socket closed"))

            assertThat(client.isAlive).isFalse()
            val failure = runCatching { client.awaitReady() }.exceptionOrNull()
            assertThat(failure).isInstanceOf(ShellHostTransportException::class.java)
            assertThat(failure).hasCauseThat().isInstanceOf(IOException::class.java)
        }

    @Test
    fun `closed client rejects later requests without attaching a stream`() =
        runTest {
            val client = ShellHostClient(UnconfinedTestDispatcher(testScheduler), 1_000L, NoopLogger)
            client.close()

            val failure = runCatching { client.request(ShellHostRequests.cancel("job-1"), 1_000L) }.exceptionOrNull()

            assertThat(failure).isInstanceOf(ShellHostTransportException::class.java)
        }
}

private object NoopLogger : Logger {
    override fun d(
        tag: String,
        event: String,
        vararg kv: Pair<String, Any?>,
    ) = Unit

    override fun i(
        tag: String,
        event: String,
        vararg kv: Pair<String, Any?>,
    ) = Unit

    override fun w(
        tag: String,
        event: String,
        vararg kv: Pair<String, Any?>,
        error: Throwable?,
    ) = Unit

    override fun e(
        tag: String,
        event: String,
        vararg kv: Pair<String, Any?>,
        error: Throwable?,
    ) = Unit
}
