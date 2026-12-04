package com.aliceincradle.launcher.runtime

import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class RuntimeDisplayDescriptor(
    val kind: String,
    val framebufferFile: File? = null,
    val isActive: Boolean = false,
    val winePrefixDir: File? = null,
    val inputSocketPath: String? = null,
    val sessionId: String = "",
    val displaySocketPath: String? = null,
    val transport: String = TRANSPORT_XVFB_FBDIR
) {
    companion object {
        const val KIND_XVFB_FBDIR = "xvfb_fbdir"
        const val KIND_BIONIC_DAC = "bionic_dac"
        const val TRANSPORT_XVFB_FBDIR = "xvfb-fbdir"
        const val TRANSPORT_SHM_FB = "shm-fb"
        const val TRANSPORT_AHB_DAC = "ahb-dac"
    }
}

data class RuntimeLaunchRequest(
    val gameRootDir: File,
    val executableFile: File,
    val envOverrides: Map<String, String> = emptyMap(),
    val onLog: (String) -> Unit = {},
    val onDisplayStateChanged: (RuntimeDisplayDescriptor) -> Unit = {}
)

data class RuntimeLaunchResult(
    val success: Boolean,
    val backendId: String,
    val message: String,
    val isPlaceholder: Boolean = false,
    val exitCode: Int? = null,
    val commandLine: List<String> = emptyList(),
    val errorCode: String? = null
)

interface GameRuntimeBackend {
    val backendId: String
    val displayName: String
    val priority: Int
    fun isAvailable(): Boolean
    suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult
    fun stop(): Boolean = false
    fun isRunning(): Boolean = false
    fun currentDisplayDescriptor(): RuntimeDisplayDescriptor? = null
}

object GameRuntimeBackendRegistry {
    private val backends = ConcurrentHashMap<String, GameRuntimeBackend>()

    init {
        register(PlaceholderFexBackend())
    }

    fun register(backend: GameRuntimeBackend) {
        backends[backend.backendId] = backend
    }

    fun unregister(backendId: String) {
        backends.remove(backendId)
    }

    fun listBackends(): List<GameRuntimeBackend> =
        backends.values.sortedByDescending { it.priority }

    fun resolveBestBackend(): GameRuntimeBackend? =
        backends.values
            .filter { it.isAvailable() }
            .maxByOrNull { it.priority }
}

class PlaceholderFexBackend : GameRuntimeBackend {
    override val backendId: String = "fex_placeholder"
    override val displayName: String = "FEX 预留占位后端"
    override val priority: Int = 10

    override fun isAvailable(): Boolean = true

    override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
        request.onLog("PlaceholderFexBackend prepared launch for ${request.executableFile.name} in ${request.gameRootDir.name}")
        return RuntimeLaunchResult(
            success = true,
            backendId = backendId,
            message = "FEX 后端尚未接入：已成功识别 ${request.executableFile.name} 并就绪，待 FEX 模块参入后即可直接启动",
            isPlaceholder = true
        )
    }
}
