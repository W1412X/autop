package com.example.autop.device.impl

import com.example.autop.device.NodeFlags
import com.example.autop.device.NodeSnapshot
import com.example.autop.device.Rect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NodeSnapshotIdentityTest {
    private val node =
        NodeSnapshot(
            idx = 0,
            children = emptyList(),
            childIndex = 0,
            className = "android.widget.Button",
            text = "发送",
            viewId = "com.example:id/send",
            bounds = Rect(10, 20, 100, 80),
            flags = NodeFlags.CLICKABLE,
            inputType = 0,
            packageName = "com.example",
        )

    @Test
    fun `same position reused by another semantic control is stale`() {
        val replacement = node.copy(text = "删除", viewId = "com.example:id/delete")

        assertThat(NodeSnapshotIdentity.sameActionTarget(replacement, node)).isFalse()
    }

    @Test
    fun `password identity change cannot reuse a normal control`() {
        val replacement = node.copy(flags = node.flags or NodeFlags.PASSWORD)

        assertThat(NodeSnapshotIdentity.sameActionTarget(replacement, node)).isFalse()
    }

    @Test
    fun `dynamic text alone does not invalidate a scroll target`() {
        val current = node.copy(text = "发送（2）")

        assertThat(NodeSnapshotIdentity.sameActionTarget(current, node)).isTrue()
    }
}
