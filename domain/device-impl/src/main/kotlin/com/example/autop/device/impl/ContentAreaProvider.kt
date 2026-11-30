/**
 * 最近一次快照的内容区缓存（N204）：截图链（screenshot 工具、动作后截图）不重新采集
 * 快照，取这里最近一次采集/降级外的真实内容区；从未采集过时为 null（视作全屏）。
 */
package com.example.autop.device.impl

import com.example.autop.core.common.RunId
import com.example.autop.core.config.ConfigProvider
import com.example.autop.core.config.DeviceConfig
import com.example.autop.device.DisplayTarget
import com.example.autop.device.Rect
import com.example.autop.device.ScreenSnapshot
import com.example.autop.device.currentDisplayTarget
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** 内容区缓存（采集侧写、截图侧读）。 */
@Singleton
public class ContentAreaProvider
    @Inject
    constructor(
        private val configProvider: ConfigProvider,
    ) {
        private val latest = ConcurrentHashMap<DisplayTarget, Rect>()

        /** 采集到真实窗口数据时更新；降级快照（无窗口）不覆盖上次的值。按显示目标隔离。 */
        public fun update(
            area: Rect,
            target: DisplayTarget = DisplayTarget.Main,
        ) {
            latest[target] = area
        }

        /** 最近内容区（像素）；null 表示尚无采集数据，调用方视作全屏。 */
        public fun current(target: DisplayTarget = DisplayTarget.Main): Rect? = latest[target]

        /** 会话结束移除缓存，避免长期运行累积已释放显示的坐标区。 */
        public fun clear(owner: RunId) {
            latest.keys.removeAll { it is DisplayTarget.Background && it.owner == owner }
        }

        /** Host 整体关闭时清空所有后台目标。 */
        public fun clearAll() {
            latest.keys.removeAll { it is DisplayTarget.Background }
        }

        /**
         * 生效的坐标基准区（N204）：`hideSystemDecoration` 开（默认）时为最近内容区，
         * 关时为 null（全屏，图与树都保持旧行为）。
         */
        public suspend fun base(): Rect? = base(currentDisplayTarget() ?: DisplayTarget.Main)

        public fun base(target: DisplayTarget): Rect? {
            val hide = configProvider.current()[DeviceConfig.SERIALIZER].hideSystemDecoration
            return if (hide) latest[target] else null
        }

        /** 真实屏与后台屏使用同一装饰区开关；后台额外记录该显示自己的快照内容区。 */
        public suspend fun forSnapshot(snapshot: ScreenSnapshot): Rect? {
            val target = currentDisplayTarget() ?: DisplayTarget.Main
            if (target is DisplayTarget.Background) {
                val area =
                    snapshot.contentArea?.takeIf {
                        it.l >= 0 &&
                            it.t >= 0 &&
                            it.r <= snapshot.screenWidth &&
                            it.b <= snapshot.screenHeight &&
                            it.area > 0
                    }
                // 内容区必须与本次快照同源；空树/超时降级时不能继续使用旧窗口几何。
                if (area == null) latest.remove(target) else update(area, target)
            }
            return base(target)
        }
    }
