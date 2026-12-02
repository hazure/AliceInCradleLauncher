package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Bionic Wine + Native DAC runtime backend orchestrated via `libaicr.so` ([AicrClient]).
 * Activates automatically when both `libaicr.so` and the `deps/bionic_wine` bundle are present;
 * otherwise [isAvailable] returns false so [FexWineGameRuntimeBackend] handles launches.
 */
class BionicAicrGameRuntimeBackend(
    private val pathProvider: StoragePathProvider,
    private val aicrClient: AicrClient = AicrClient(pathProvider),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : GameRuntimeBackend {

    override val backendId: String = BACKEND_ID
    override val displayName: String = "Bionic Wine + Native DAC (aicr)"
    override val priority: Int = BACKEND_PRIORITY

    private val activeProcess = AtomicReference<Process?>(null)
    private val activePidFile = AtomicReference<File?>(null)
    private val activeDisplayDescriptor = AtomicReference<RuntimeDisplayDescriptor?>(null)

    override fun isAvailable(): Boolean =
        aicrClient.isAvailable() && File(pathProvider.bionicWineDir, "bin/wine").isFile

    override fun isRunning(): Boolean = activeProcess.get() != null

    override fun currentDisplayDescriptor(): RuntimeDisplayDescriptor? = activeDisplayDescriptor.get()

    override fun stop(): Boolean {
        val pidFile = activePidFile.getAndSet(null)
        val proc = activeProcess.getAndSet(null)
        activeDisplayDescriptor.set(null)
        if (pidFile != null && pidFile.isFile) {
            runCatching {
                runBlocking(ioDispatcher) { aicrClient.stop(pidFile) }
            }.onFailure { t ->
                AppLogger.w(TAG, "aicr stop failed for ${pidFile.absolutePath}", t)
            }
        }
        if (proc == null) return pidFile != null
        return try {
            proc.destroy()
            if (!proc.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
            }
            true
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Error stopping aicr process", t)
            proc.destroyForcibly()
            true
        }
    }

    override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult = withContext(ioDispatcher) {
        if (!isAvailable()) {
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "Bionic Wine 运行时或 libaicr.so 尚未就绪",
                errorCode = "BIONIC_AICR_UNAVAILABLE"
            )
        }
        val sessionId = "bionic-" + UUID.randomUUID().toString().take(8)
        val sockDir = pathProvider.dacSocketDir
        val displaySock = File(sockDir, "$sessionId-display.sock").absolutePath
        val inputSock = File(sockDir, "$sessionId-input.sock").absolutePath
        val pidFile = File(sockDir, "$sessionId.pid")
        val winePrefixDir = pathProvider.winePrefixDir

        activePidFile.set(pidFile)
        val activeDesc = RuntimeDisplayDescriptor(
            kind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
            framebufferFile = null,
            isActive = true,
            winePrefixDir = winePrefixDir,
            inputSocketPath = inputSock,
            sessionId = sessionId
        )
        activeDisplayDescriptor.set(activeDesc)
        request.onDisplayStateChanged(activeDesc)

        try {
            val res = aicrClient.launch(
                sessionId = sessionId,
                displaySocketPath = displaySock,
                inputSocketPath = inputSock,
                fullscreen = true,
                runtimeDir = pathProvider.bionicWineDir,
                prefixDir = winePrefixDir,
                gameRootDir = request.gameRootDir,
                executableFile = request.executableFile,
                dxvkDir = pathProvider.depsDxvkDir.takeIf { it.isDirectory },
                pidFile = pidFile,
                onProcessStarted = { proc -> activeProcess.set(proc) },
                onEvent = { ev ->
                    if (!ev.success && ev.errorMessage != null) {
                        request.onLog("[AICR][${ev.errorCode ?: "ERR"}] ${ev.errorMessage}")
                    }
                },
                onLog = request.onLog
            )
            val errEvent = res.lastResultEvent
            val msg = if (res.isSuccess) {
                "Bionic Wine 会话已结束 (exitCode=${res.exitCode})"
            } else {
                errEvent?.errorMessage ?: "Bionic Wine 启动失败 (exitCode=${res.exitCode})"
            }
            RuntimeLaunchResult(
                success = res.isSuccess,
                backendId = backendId,
                message = msg,
                exitCode = res.exitCode,
                errorCode = errEvent?.errorCode
            )
        } finally {
            activeProcess.set(null)
            activePidFile.set(null)
            activeDisplayDescriptor.set(null)
            request.onDisplayStateChanged(
                activeDesc.copy(isActive = false)
            )
        }
    }

    companion object {
        private const val TAG = "AICL_BIONIC_AICR"
        const val BACKEND_ID = "bionic_aicr"
        const val BACKEND_PRIORITY = 120
        private const val STOP_GRACE_MS = 1_500L
    }
}

/**
 * CapabilityRegistry module binding [BionicAicrGameRuntimeBackend] into [GameRuntimeBackendRegistry].
 */
class BionicAicrRuntimeModule(
    pathProvider: StoragePathProvider,
    private val backendInstance: BionicAicrGameRuntimeBackend = BionicAicrGameRuntimeBackend(pathProvider),
    override val priority: Int = BionicAicrGameRuntimeBackend.BACKEND_PRIORITY
) : GameRuntimeProvider {

    override val id: String = ID
    override val displayName: String = "Bionic Wine + Native DAC 运行时模块"
    override val description: String = "通过 libaicr.so 编排 Bionic Wine、Vulkan GPU 路由与独立 :game 触摸 IPC"
    override val capabilityType: String = CapabilityType.GAME_RUNTIME

    override fun isAvailable(): Boolean = backendInstance.isAvailable()

    override fun register() {
        GameRuntimeBackendRegistry.register(backendInstance)
    }

    override fun unregister() {
        backendInstance.stop()
        GameRuntimeBackendRegistry.unregister(backendInstance.backendId)
    }

    override fun backend(): GameRuntimeBackend = backendInstance

    companion object {
        const val ID = "runtime_bionic_aicr"
    }
}
