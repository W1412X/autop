/**
 * scroll 坐标工具（coordinate-node-action-split WP3）：每步只走容器内手势，
 * 不再有节点分支；执行行只写坐标手势。
 */
package com.example.autop.device.impl.tools

import com.example.autop.agent.PreparedAction
import com.example.autop.core.common.Outcome
import com.example.autop.device.Rect
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScrollToolTest {
    @Test
    fun `one step sends only gesture in container`() =
        runTest {
            val env = ToolTestEnv()
            val screen = a11yScreenOf(listOf(clickableNode(1, "确定", Rect(300, 200, 700, 300))))
            env.queue(screen)
            val tool = env.scrollTool()
            val ctx = env.ctx()
            val prepared =
                okOf(tool.prepare(args("""{"direction":"down","steps":1}"""), ctx))

            val out = tool.perform(prepared, ctx)

            assertThat(out.ok).isTrue()
            assertThat(env.gestures.swipes).hasSize(1)
            assertThat(env.gestures.nodeActions).isEmpty()
            assertThat(env.reader.snapshotCalls).isEqualTo(1)
            val text = out.content.joinToString("\n") { it.toString() }
            val seen = text + out.trace.joinToString(" ")
            assertThat(seen).contains("第 1 步")
            assertThat(seen).contains("执行：坐标手势")
        }

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun okOf(outcome: Outcome<PreparedAction>): PreparedAction =
        when (outcome) {
            is Outcome.Ok -> outcome.value
            is Outcome.Err -> error("expected ok, was ${outcome.error.code}")
        }
}
