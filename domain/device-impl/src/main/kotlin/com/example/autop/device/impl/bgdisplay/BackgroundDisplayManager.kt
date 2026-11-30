package com.example.autop.device.impl.bgdisplay

import android.os.Build
import com.example.autop.core.common.AppError
import com.example.autop.core.common.DispatcherProvider
import com.example.autop.core.common.Logger
import com.example.autop.core.common.Outcome
import com.example.autop.core.common.RunId
import com.example.autop.core.config.ConfigProvider
import com.example.autop.core.config.DeviceBackgroundSection
import com.example.autop.core.config.DeviceConfig
import com.example.autop.device.DeviceErrorCodes
import com.example.autop.device.DisplayTarget
import com.example.autop.device.RunDisplayController
import com.example.autop.device.impl.ContentAreaProvider
import com.example.autop.device.impl.bgdisplay.helper.AUTOMATION_OPERATION_TIMEOUT_MS
import com.example.autop.device.impl.bgdisplay.helper.BackgroundDisplayWire
import com.example.autop.device.impl.bgdisplay.helper.LAUNCH_COMMAND_TIMEOUT_MS
import com.example.autop.device.impl.bgdisplay.helper.LAUNCH_OUTPUT_DRAIN_TIMEOUT_MS
import com.example.autop.device.impl.shell.ShellHostClient
import com.example.autop.device.impl.shell.ShellHostConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** 一个 Run 独占的显示会话；所有 Run 复用同一 Host，显示操作在会话内串行。 */
internal class BackgroundDisplaySession(
    val target: DisplayTarget.Background,
    val client: ShellHostClient,
    private val config: DeviceBackgroundSection,
) {
    private val sessionId = target.owner.value
    val mutex = Mutex()

    @Volatile
    var released = false
        private set

    private var terminalError: AppError? = null

    internal val isTerminal: Boolean
        get() = terminalError != null

    suspend fun request(op: JSONObject): Outcome<JSONObject> =
        mutex.withLock {
            terminalError?.let { return@withLock Outcome.Err(it) }
            if (released || !client.isAlive) return@withLock unavailable()
            try {
                val reply =
                    client.request(
                        JSONObject(op.toString()).apply { put("sessionId", sessionId) },
                        backgroundRequestTimeoutMs(config, op),
                    )
                if (reply.optBoolean("ok")) {
                    Outcome.Ok(reply)
                } else {
                    val error = hostError(reply.optString("error"))
                    if (error.abortRun) terminalError = error
                    Outcome.Err(error)
                }
            } catch (e: CancellationException) {
                // 调用方取消只结束这次请求，不代表显示会话或共享 Host 已失效。
                throw e
            } catch (e: IOException) {
                // An RPC timeout cannot establish whether the helper already performed the operation.
                val error =
                    AppError(DeviceErrorCodes.BG_RELEASED, "background host disconnected", cause = e, abortRun = true)
                terminalError = error
                Outcome.Err(error)
            }
        }

    val launchTimeoutMs: Long = config.launchTimeoutMs

    suspend fun release() {
        if (released) return
        withContext(NonCancellable) {
            mutex.withLock {
                if (released) return@withLock
                released = true
                try {
                    if (client.isAlive) {
                        val reply =
                            client.request(
                                JSONObject()
                                    .put("op", BackgroundDisplayWire.OP_RELEASE)
                                    .put("sessionId", sessionId),
                                backgroundReleaseTimeoutMs(config),
                            )
                        if (!reply.optBoolean("ok")) {
                            // Host removes the session before releasing it; an error reply leaves no retry target.
                            client.close()
                            return@withLock
                        }
                    }
                } catch (_: IOException) {
                    // The display may still exist. Closing the owner transport forces resource retirement.
                    client.close()
                }
            }
        }
    }

    private fun unavailable(): Outcome<JSONObject> =
        Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "background display session released", abortRun = true))

    internal fun hostError(code: String): AppError =
        AppError(
            code = deviceErrorCode(code),
            message = code,
            retryable =
                code == BackgroundDisplayWire.ERR_STALE_NODE ||
                    code == BackgroundDisplayWire.ERR_TIMEOUT ||
                    code == BackgroundDisplayWire.ERR_FRAME_NOT_READY ||
                    code == BackgroundDisplayWire.ERR_FOREGROUND_UNAVAILABLE ||
                    code == BackgroundDisplayWire.ERR_AUTOMATION_UNAVAILABLE,
            abortRun = code in TERMINAL_HOST_ERRORS,
        )

    private fun deviceErrorCode(code: String): String = inputErrorCode(code) ?: displayErrorCode(code)

    private fun inputErrorCode(code: String): String? =
        when (code) {
            BackgroundDisplayWire.ERR_INJECTION_FAILED,
            BackgroundDisplayWire.ERR_INPUT_NOT_FOUND,
            BackgroundDisplayWire.ERR_SET_TEXT_FAILED,
            -> DeviceErrorCodes.BG_INPUT_REJECTED
            BackgroundDisplayWire.ERR_STALE_NODE -> DeviceErrorCodes.NODE_STALE
            BackgroundDisplayWire.ERR_ACTION_UNSUPPORTED -> DeviceErrorCodes.BG_ACTION_UNSUPPORTED
            else -> null
        }

    private fun displayErrorCode(code: String): String =
        when (code) {
            BackgroundDisplayWire.ERR_DISPLAY_UNAVAILABLE,
            -> DeviceErrorCodes.BG_RELEASED
            BackgroundDisplayWire.ERR_CAPTURE_FAILED -> DeviceErrorCodes.SCREENSHOT_FAILED
            BackgroundDisplayWire.ERR_FRAME_NOT_READY -> DeviceErrorCodes.BG_FRAME_NOT_READY
            BackgroundDisplayWire.ERR_TREE_UNAVAILABLE -> DeviceErrorCodes.APP_TREE_EMPTY
            BackgroundDisplayWire.ERR_LAUNCH_FAILED -> DeviceErrorCodes.LAUNCH_FAILED
            BackgroundDisplayWire.ERR_APP_NOT_FOUND -> DeviceErrorCodes.APP_NOT_FOUND
            BackgroundDisplayWire.ERR_LAUNCH_DENIED -> DeviceErrorCodes.LAUNCH_DENIED
            BackgroundDisplayWire.ERR_APP_ON_OTHER_DISPLAY -> DeviceErrorCodes.BG_APP_ON_OTHER_DISPLAY
            BackgroundDisplayWire.ERR_TARGET_CHANGED,
            -> DeviceErrorCodes.BG_TARGET_CHANGED
            BackgroundDisplayWire.ERR_LOCKED -> DeviceErrorCodes.BG_LOCKED
            BackgroundDisplayWire.ERR_TIMEOUT -> DeviceErrorCodes.TIMEOUT
            BackgroundDisplayWire.ERR_DISPLAY_CREATE_FAILED -> DeviceErrorCodes.BG_DISPLAY_CREATE_FAILED
            else -> DeviceErrorCodes.ACTION_FAILED
        }

    private companion object {
        val TERMINAL_HOST_ERRORS =
            setOf(
                BackgroundDisplayWire.ERR_TARGET_CHANGED,
                BackgroundDisplayWire.ERR_DISPLAY_UNAVAILABLE,
                BackgroundDisplayWire.ERR_LOCKED,
            )
    }
}

/** Run 级后台显示会话；默认关闭，任何后台失败均不返回真实屏目标。 */
@Singleton
public class BackgroundDisplayManagerImpl
    @Inject
    constructor(
        private val configProvider: ConfigProvider,
        private val contentAreas: ContentAreaProvider,
        private val connector: ShellHostConnector,
        dispatchers: DispatcherProvider,
        private val logger: Logger,
    ) : RunDisplayController {
        private val mutex = Mutex()
        private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
        private val sessions = HashMap<RunId, BackgroundDisplaySession>()
        private val creating = HashMap<RunId, CompletableDeferred<Outcome<BackgroundDisplaySession>>>()

        // 同一 owner 的 CREATE/RELEASE 必须完整串行：Host 按 sessionId 索引，旧 RELEASE 晚到会删掉新屏。
        private val lifecycles = HashMap<RunId, OwnerLifecycle>()
        private var closed = false
        private val released = HashSet<RunId>()
        internal val releasedOwners: Set<RunId>
            get() = released
        private var hostClient: ShellHostClient? = null
        private var hostConnecting: CompletableDeferred<ShellHostClient>? = null
        private var hostGeneration = 0L

        override suspend fun open(
            owner: RunId,
            backgroundScreen: Boolean,
        ): Outcome<DisplayTarget> {
            if (!backgroundScreen) return Outcome.Ok(DisplayTarget.Main)
            configProvider.awaitLoaded()
            val snapshot = configProvider.current()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                return Outcome.Err(
                    AppError(DeviceErrorCodes.BG_UNSUPPORTED_SDK, "background screen requires Android 14"),
                )
            }
            return try {
                val pending = sessionOrCreate(owner, snapshot[DeviceConfig.BACKGROUND])
                when (val result = pending.await()) {
                    is Outcome.Ok -> {
                        val current =
                            mutex.withLock {
                                val session = sessions[owner]
                                session
                                    ?.takeUnless { it.released || it.isTerminal }
                                    ?.takeIf { it === result.value }
                            }
                        if (current != null) {
                            Outcome.Ok(current.target)
                        } else {
                            Outcome.Err(
                                AppError(
                                    code = DeviceErrorCodes.BG_RELEASED,
                                    message = "background display session unavailable",
                                    abortRun = true,
                                ),
                            )
                        }
                    }
                    is Outcome.Err -> result
                }
            } catch (e: CancellationException) {
                // 创建在 manager 作用域中继续到确定结果，避免取消调用方后留下无人回收的显示。
                withContext(NonCancellable) { release(owner) }
                throw e
            }
        }

        private suspend fun sessionOrCreate(
            owner: RunId,
            config: DeviceBackgroundSection,
        ): CompletableDeferred<Outcome<BackgroundDisplaySession>> =
            mutex.withLock {
                if (closed) {
                    return@withLock CompletableDeferred(
                        Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "background display manager closed")),
                    )
                }
                sessions[owner]?.takeUnless { it.released }?.let {
                    return@withLock CompletableDeferred(Outcome.Ok(it))
                }
                creating[owner]?.takeIf { owner in released }?.let {
                    val error = Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "run released"))
                    it.complete(error)
                    return@withLock CompletableDeferred(error)
                }
                released.remove(owner)
                creating[owner] ?: CompletableDeferred<Outcome<BackgroundDisplaySession>>().also {
                    creating[owner] = it
                    val lifecycle = retainLifecycleLocked(owner)
                    scope.launch {
                        try {
                            lifecycle.mutex.withLock { create(owner, config, it) }
                        } finally {
                            withContext(NonCancellable) { finishLifecycle(owner, lifecycle) }
                        }
                    }
                }
            }

        internal suspend fun session(target: DisplayTarget.Background): Outcome<BackgroundDisplaySession> {
            val session = mutex.withLock { sessions[target.owner] }
            return session
                ?.takeIf { !it.released && it.target.displayId == target.displayId }
                ?.let { Outcome.Ok(it) }
                ?: Outcome.Err(
                    AppError(DeviceErrorCodes.BG_RELEASED, "background display session unavailable", abortRun = true),
                )
        }

        override suspend fun release(owner: RunId) {
            contentAreas.clear(owner)
            val (session, lifecycle) =
                mutex.withLock {
                    if (owner in creating) released.add(owner) else released.remove(owner)
                    val session = sessions.remove(owner)
                    // 即使没有显示，也要等正在进行的 CREATE 落定，防止下一次 CREATE 与旧资源交错。
                    val lifecycle = if (session != null || owner in creating) retainLifecycleLocked(owner) else null
                    session to lifecycle
                }
            if (lifecycle != null) {
                try {
                    lifecycle.mutex.withLock { session?.release() }
                } finally {
                    withContext(NonCancellable) { finishLifecycle(owner, lifecycle) }
                }
            }
        }

        /** 在 [mutex] 内调用：登记生命周期使用者，避免两次操作之间引用被回收。 */
        private fun retainLifecycleLocked(owner: RunId): OwnerLifecycle =
            lifecycles.getOrPut(owner) { OwnerLifecycle(owner) }.also { it.users += 1 }

        private suspend fun finishLifecycle(
            owner: RunId,
            lifecycle: OwnerLifecycle,
        ) {
            mutex.withLock {
                lifecycle.users -= 1
                if (lifecycle.users == 0 && lifecycles[owner] === lifecycle) lifecycles.remove(owner)
            }
        }

        override suspend fun closeAll() {
            contentAreas.clearAll()
            val (active, locks, client) =
                mutex.withLock {
                    closed = true
                    released.addAll(creating.keys)
                    (sessions.keys + creating.keys).forEach { retainLifecycleLocked(it) }
                    hostGeneration += 1L
                    hostConnecting = null
                    val current = hostClient
                    hostClient = null
                    Triple(sessions.values.toList(), lifecycles.values.toList(), current)
                }
            // 禁止新 CREATE 入场，并等待已在途的 CREATE/RELEASE 完成；不能只摘 map 后异步关闭 Host。
            locks.forEach { it.mutex.lock() }
            try {
                mutex.withLock { sessions.clear() }
                active.forEach { it.release() }
                client?.let {
                    runCatching {
                        it.request(
                            JSONObject().put("op", BackgroundDisplayWire.OP_SHUTDOWN),
                            SHUTDOWN_TIMEOUT_MS,
                        )
                    }
                    it.close()
                }
            } finally {
                locks.forEach { it.mutex.unlock() }
                withContext(NonCancellable) {
                    locks.forEach { finishLifecycle(it.owner, it) }
                    mutex.withLock { creating.clear() }
                }
            }
        }

        @Suppress("TooGenericExceptionCaught") // 最后兜底必须完成创建 deferred，避免等待方永久挂起。
        private suspend fun create(
            owner: RunId,
            config: com.example.autop.core.config.DeviceBackgroundSection,
            result: CompletableDeferred<Outcome<BackgroundDisplaySession>>,
        ) {
            if (mutex.withLock { closed }) {
                mutex.withLock {
                    creating.remove(owner)
                    released.remove(owner)
                }
                result.complete(
                    Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "background display manager closed")),
                )
                return
            }
            try {
                val outcome = openHost(owner, config)
                val (cancelled, lateSession) =
                    mutex.withLock {
                        creating.remove(owner)
                        val cancelled = released.remove(owner) || closed
                        val lateSession =
                            if (cancelled) {
                                (outcome as? Outcome.Ok)?.value
                            } else {
                                (outcome as? Outcome.Ok)?.let { sessions[owner] = it.value }
                                null
                            }
                        cancelled to lateSession
                    }
                lateSession?.release()
                result.complete(
                    if (cancelled) {
                        Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "run released during display creation"))
                    } else {
                        outcome
                    },
                )
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        creating.remove(owner)
                        released.remove(owner)
                    }
                }
                result.complete(
                    Outcome.Err(AppError(DeviceErrorCodes.BG_RELEASED, "display creation cancelled", cause = e)),
                )
                throw e
            } catch (e: Exception) {
                mutex.withLock { creating.remove(owner) }
                result.complete(
                    Outcome.Err(
                        AppError(
                            DeviceErrorCodes.BG_DISPLAY_CREATE_FAILED,
                            "background display creation failed",
                            cause = e,
                        ),
                    ),
                )
            }
        }

        private suspend fun openHost(
            owner: RunId,
            config: DeviceBackgroundSection,
        ): Outcome<BackgroundDisplaySession> =
            try {
                val client = acquireHost(config)
                openBackgroundDisplaySession(owner, config, client, logger)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger.w("BackgroundDisplay", "host_unavailable", "runId" to owner.value, error = e)
                Outcome.Err(
                    AppError(
                        code = DeviceErrorCodes.BG_CHANNEL_UNAVAILABLE,
                        message = "background host unavailable",
                        cause = e,
                    ),
                )
            }

        private suspend fun acquireHost(config: DeviceBackgroundSection): ShellHostClient {
            val pending =
                mutex.withLock {
                    hostClient?.takeIf { it.isAlive }?.let { return@withLock CompletableDeferred(it) }
                    hostConnecting ?: CompletableDeferred<ShellHostClient>().also { deferred ->
                        hostConnecting = deferred
                        val generation = hostGeneration
                        scope.launch {
                            val connected =
                                runCatching {
                                    connector.connectBackground(
                                        config.launchTimeoutMs,
                                        config.launchTimeoutMs,
                                    )
                                }
                            mutex.withLock {
                                if (hostConnecting === deferred) hostConnecting = null
                                if (generation != hostGeneration) {
                                    connected.getOrNull()?.close()
                                    deferred.completeExceptionally(IOException("background host closed during connect"))
                                } else {
                                    connected.fold(
                                        onSuccess = {
                                            hostClient = it
                                            deferred.complete(it)
                                        },
                                        onFailure = deferred::completeExceptionally,
                                    )
                                }
                            }
                        }
                    }
                }
            return pending.await()
        }
    }

private const val SHUTDOWN_TIMEOUT_MS = 1_000L

/** 同一 Run 的显示创建/释放串行槽；[users] 只在 manager 全局锁内修改。 */
private class OwnerLifecycle(
    val owner: RunId,
) {
    val mutex = Mutex()
    var users = 0
}

private const val RPC_GRACE_MS = 1_000L
private const val HOST_CREATE_OPERATION_TIMEOUT_MS = 3_000L

/** RPC 等待窗口必须覆盖 Host 的阻塞操作与固定收尾，不能反过来提前退役共享 Host。 */
internal fun backgroundRequestTimeoutMs(
    config: DeviceBackgroundSection,
    op: JSONObject,
): Long =
    when (op.optString("op")) {
        BackgroundDisplayWire.OP_LAUNCH ->
            maxOf(
                config.requestTimeoutMs,
                LAUNCH_COMMAND_TIMEOUT_MS + LAUNCH_OUTPUT_DRAIN_TIMEOUT_MS + config.launchTimeoutMs + RPC_GRACE_MS,
            )
        BackgroundDisplayWire.OP_TAP,
        BackgroundDisplayWire.OP_SWIPE,
        ->
            maxOf(
                config.requestTimeoutMs,
                op.optLong("durationMs", 0L).coerceIn(0L, BackgroundDisplayWire.MAX_GESTURE_MS) + RPC_GRACE_MS,
            )
        // Host 的 UiAutomation 操作上限为 30s；客户端必须留出回传/收尾余量，
        // 否则会在 Host 返回明确错误前误判共享传输失效。
        else -> maxOf(config.requestTimeoutMs, AUTOMATION_OPERATION_TIMEOUT_MS + RPC_GRACE_MS)
    }

/** 创建包含自动化连接与虚拟屏初始化，不能只给 launch 轮询预算。 */
internal fun backgroundCreateTimeoutMs(config: DeviceBackgroundSection): Long =
    maxOf(
        config.requestTimeoutMs,
        config.launchTimeoutMs + HOST_CREATE_OPERATION_TIMEOUT_MS + RPC_GRACE_MS,
    )

/** 释放会等待当前串行操作完成，必须覆盖最长手势。 */
internal fun backgroundReleaseTimeoutMs(config: DeviceBackgroundSection): Long =
    maxOf(config.requestTimeoutMs, BackgroundDisplayWire.MAX_GESTURE_MS + RPC_GRACE_MS)

@Suppress("TooGenericExceptionCaught") // 协议响应解析及隐藏 API 失败统一收口为稳定设备错误
internal suspend fun openBackgroundDisplaySession(
    owner: RunId,
    config: DeviceBackgroundSection,
    client: ShellHostClient,
    logger: Logger,
): Outcome<BackgroundDisplaySession> =
    try {
        val reply =
            client.request(
                JSONObject()
                    .put("op", BackgroundDisplayWire.OP_CREATE)
                    .put("sessionId", owner.value)
                    .put("width", config.width)
                    .put("height", config.height)
                    .put("dpi", config.dpi)
                    .put("jpegQuality", config.jpegQuality)
                    .put("maxPayloadBytes", config.maxPayloadBytes),
                backgroundCreateTimeoutMs(config),
            )
        if (!reply.optBoolean("ok")) {
            Outcome.Err(AppError(DeviceErrorCodes.BG_DISPLAY_CREATE_FAILED, reply.optString("error")))
        } else {
            Outcome
                .Ok(
                    BackgroundDisplaySession(
                        DisplayTarget.Background(
                            owner,
                            reply.getInt("displayId").also { require(it > 0) },
                            reply.getInt("width"),
                            reply.getInt("height"),
                            reply.getInt("dpi"),
                        ),
                        client,
                        config,
                    ),
                )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        client.close()
        logger.w("BackgroundDisplay", "host_unavailable", "runId" to owner.value, error = e)
        Outcome.Err(
            AppError(
                code = DeviceErrorCodes.BG_CHANNEL_UNAVAILABLE,
                message = "background host unavailable",
                cause = e,
            ),
        )
    } catch (e: Exception) {
        client.close()
        logger.w("BackgroundDisplay", "create_failed", "runId" to owner.value, error = e)
        Outcome.Err(
            AppError(
                code = DeviceErrorCodes.BG_DISPLAY_CREATE_FAILED,
                message = "background display creation failed",
                cause = e,
            ),
        )
    }
