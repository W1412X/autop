package com.example.autop.device.impl

import com.example.autop.device.NodeFlags
import com.example.autop.device.NodeSnapshot

/** 路径定位后的第二道防线：同位置复用控件时，不能把旧节点动作施加到新控件。 */
internal object NodeSnapshotIdentity {
    fun sameActionTarget(
        current: NodeSnapshot,
        expected: NodeSnapshot,
    ): Boolean =
        current.className == expected.className &&
            current.viewId == expected.viewId &&
            current.packageName == expected.packageName &&
            current.inputType == expected.inputType &&
            current.contentDesc == expected.contentDesc &&
            current.hint == expected.hint &&
            (current.flags and NodeFlags.PASSWORD) == (expected.flags and NodeFlags.PASSWORD)
}
