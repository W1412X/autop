package com.example.autop.device.impl.bgdisplay

import com.example.autop.core.common.Logger
import com.example.autop.core.common.Outcome
import com.example.autop.core.common.RunId
import com.example.autop.core.config.DeviceBackgroundSection
import com.example.autop.core.testing.FakeConfigProvider
import com.example.autop.core.testing.TestDispatcherProvider
import com.example.autop.device.DeviceErrorCodes
import com.example.autop.device.DisplayTarget
import com.example.autop.device.impl.ContentAreaProvider
import com.example.autop.device.impl.bgdisplay.helper.BackgroundDisplayWire
import com.example.autop.device.impl.shell.AdbConnectPorts
import com.example.autop.device.impl.shell.ShellHostClient
import com.example.autop.device.impl.shell.ShellHostConnector
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class BackgroundDisplayManagerTest {
    @Test
    fun `uncertain create request retires its host`() =
        runTest {
            val client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger)
            val owner = RunId("background-run")

            val result =
                openBackgroundDisplaySession(
                    owner = owner,
                    config = DeviceBackgroundSection(launchTimeoutMs = 100L),
                    client = client,
                    logger = NoopLogger,
                )

            assertThat(result).isInstanceOf(Outcome.Err::class.java)
            assertThat((result as Outcome.Err).error.code).isEqualTo(DeviceErrorCodes.BG_CHANNEL_UNAVAILABLE)
            assertThat(client.isAlive).isFalse()
        }

    @Test
    fun `cancellation during create request keeps shared host alive`() =
        runTest {
            val client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger)
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    openBackgroundDisplaySession(
                        owner = RunId("cancelled-background-run"),
                        config = DeviceBackgroundSection(launchTimeoutMs = 100L),
                        client = client,
                        logger = NoopLogger,
                    )
                }

            job.cancelAndJoin()

            assertThat(client.isAlive).isTrue()
        }

    @Test
    fun `launch timeout is retryable while a real target change is terminal`() =
        runTest {
            val session =
                BackgroundDisplaySession(
                    target = DisplayTarget.Background(RunId("background-run"), 9, 720, 1600, 320),
                    client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger),
                    config = DeviceBackgroundSection(),
                )

            val timeout = session.hostError(BackgroundDisplayWire.ERR_TIMEOUT)
            val changed = session.hostError(BackgroundDisplayWire.ERR_TARGET_CHANGED)

            assertThat(timeout.code).isEqualTo(DeviceErrorCodes.TIMEOUT)
            assertThat(timeout.retryable).isTrue()
            assertThat(timeout.abortRun).isFalse()
            assertThat(changed.code).isEqualTo(DeviceErrorCodes.BG_TARGET_CHANGED)
            assertThat(changed.retryable).isFalse()
            assertThat(changed.abortRun).isTrue()
        }

    @Test
    fun `launch rpc budget includes command wait and launch polling`() {
        val config = DeviceBackgroundSection(launchTimeoutMs = 4_000L, requestTimeoutMs = 1_000L)
        val request = JSONObject().put("op", BackgroundDisplayWire.OP_LAUNCH)

        assertThat(backgroundRequestTimeoutMs(config, request)).isEqualTo(11_000L)
    }

    @Test
    fun `gesture rpc budget covers maximum gesture duration`() {
        val config = DeviceBackgroundSection(requestTimeoutMs = 1_000L)
        val request =
            JSONObject()
                .put("op", BackgroundDisplayWire.OP_SWIPE)
                .put("durationMs", BackgroundDisplayWire.MAX_GESTURE_MS)

        assertThat(backgroundRequestTimeoutMs(config, request)).isEqualTo(61_000L)
    }

    @Test
    fun `automation rpc budget outlasts host operation timeout`() {
        val config = DeviceBackgroundSection(requestTimeoutMs = 30_000L)
        val request = JSONObject().put("op", BackgroundDisplayWire.OP_SNAPSHOT)

        assertThat(backgroundRequestTimeoutMs(config, request)).isEqualTo(31_000L)
    }

    @Test
    fun `foreground lookup failure is retryable and does not poison the session`() =
        runTest {
            val session =
                BackgroundDisplaySession(
                    target = DisplayTarget.Background(RunId("background-run"), 9, 720, 1600, 320),
                    client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger),
                    config = DeviceBackgroundSection(),
                )

            val unavailable = session.hostError(BackgroundDisplayWire.ERR_FOREGROUND_UNAVAILABLE)

            assertThat(unavailable.code).isEqualTo(DeviceErrorCodes.ACTION_FAILED)
            assertThat(unavailable.retryable).isTrue()
            assertThat(unavailable.abortRun).isFalse()
            assertThat(session.isTerminal).isFalse()
        }

    @Test
    fun `cancelled request leaves the background session usable`() =
        runTest {
            val client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger)
            val session =
                BackgroundDisplaySession(
                    target = DisplayTarget.Background(RunId("background-run"), 9, 720, 1600, 320),
                    client = client,
                    config = DeviceBackgroundSection(),
                )
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    session.request(JSONObject().put("op", BackgroundDisplayWire.OP_SNAPSHOT))
                }

            job.cancelAndJoin()

            assertThat(client.isAlive).isTrue()
            assertThat(session.isTerminal).isFalse()
        }

    @Test
    fun `launch intent failures keep their specific device errors`() =
        runTest {
            val session =
                BackgroundDisplaySession(
                    target = DisplayTarget.Background(RunId("background-run"), 9, 720, 1600, 320),
                    client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger),
                    config = DeviceBackgroundSection(),
                )

            assertThat(session.hostError(BackgroundDisplayWire.ERR_APP_NOT_FOUND).code)
                .isEqualTo(DeviceErrorCodes.APP_NOT_FOUND)
            assertThat(session.hostError(BackgroundDisplayWire.ERR_LAUNCH_DENIED).code)
                .isEqualTo(DeviceErrorCodes.LAUNCH_DENIED)
        }

    @Test
    fun `create and release rpc budgets cover host worst case work`() {
        val config = DeviceBackgroundSection(launchTimeoutMs = 4_000L, requestTimeoutMs = 1_000L)

        assertThat(backgroundCreateTimeoutMs(config)).isEqualTo(8_000L)
        assertThat(backgroundReleaseTimeoutMs(config)).isEqualTo(61_000L)
    }

    @Test
    fun `automation timeout is retryable without poisoning the display session`() =
        runTest {
            val session =
                BackgroundDisplaySession(
                    target = DisplayTarget.Background(RunId("background-run"), 9, 720, 1600, 320),
                    client = ShellHostClient(StandardTestDispatcher(testScheduler), 1_000L, NoopLogger),
                    config = DeviceBackgroundSection(),
                )

            val unavailable = session.hostError(BackgroundDisplayWire.ERR_AUTOMATION_UNAVAILABLE)

            assertThat(unavailable.code).isEqualTo(DeviceErrorCodes.ACTION_FAILED)
            assertThat(unavailable.retryable).isTrue()
            assertThat(unavailable.abortRun).isFalse()
            assertThat(session.isTerminal).isFalse()
        }

    @Test
    fun `repeated main runs do not retain release tombstones`() =
        runTest {
            val context = RuntimeEnvironment.getApplication()
            val config = FakeConfigProvider()
            val dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
            val manager =
                BackgroundDisplayManagerImpl(
                    configProvider = config,
                    contentAreas = ContentAreaProvider(config),
                    connector = ShellHostConnector(context, AdbConnectPorts(context, config), dispatchers, NoopLogger),
                    dispatchers = dispatchers,
                    logger = NoopLogger,
                )

            repeat(10) { index ->
                val owner = RunId("main-run-$index")
                val opened = manager.open(owner, backgroundScreen = false)
                assertThat((opened as Outcome.Ok).value).isEqualTo(DisplayTarget.Main)
                manager.release(owner)
            }

            assertThat(manager.releasedOwners).isEmpty()
            manager.closeAll()
        }

    @Test
    fun `closed manager rejects new background runs`() =
        runTest {
            val context = RuntimeEnvironment.getApplication()
            val config = FakeConfigProvider()
            val dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler))
            val manager =
                BackgroundDisplayManagerImpl(
                    configProvider = config,
                    contentAreas = ContentAreaProvider(config),
                    connector = ShellHostConnector(context, AdbConnectPorts(context, config), dispatchers, NoopLogger),
                    dispatchers = dispatchers,
                    logger = NoopLogger,
                )

            manager.closeAll()
            val opened = manager.open(RunId("late-run"), backgroundScreen = true)

            assertThat(opened).isInstanceOf(Outcome.Err::class.java)
            assertThat((opened as Outcome.Err).error.code).isEqualTo(DeviceErrorCodes.BG_RELEASED)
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
}
