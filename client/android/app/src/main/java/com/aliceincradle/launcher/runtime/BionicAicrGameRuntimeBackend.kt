package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.SettingsManager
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
        val displaySock = pathProvider.dacDisplaySocketFile(sessionId).absolutePath
        val inputSock = pathProvider.dacInputSocketFile(sessionId).absolutePath
        val pidFile = File(sockDir, "$sessionId.pid")
        val configFile = pathProvider.dacSessionConfigFile(sessionId)
        val winePrefixDir = pathProvider.bionicWinePrefixDir
        val dacLayerDir = pathProvider.dacLayerDir
        val validDxvkDir = pathProvider.depsDxvkDir.takeIf { it.isDirectory }
        val targetWidth = request.envOverrides["AICL_DAC_WIDTH"]?.toIntOrNull() ?: DEFAULT_DISPLAY_WIDTH
        val targetHeight = request.envOverrides["AICL_DAC_HEIGHT"]?.toIntOrNull() ?: DEFAULT_DISPLAY_HEIGHT

        val effectiveExtraEnv = LinkedHashMap<String, String>()
        SettingsManager.globalInstance?.current?.toEffectiveEnvMap()?.forEach { (k, v) ->
            if (k.isNotBlank() && k !in SettingsManager.PROTECTED_ENV_KEYS) {
                effectiveExtraEnv[k] = v
            }
        }
        request.envOverrides.forEach { (k, v) ->
            if (k.isNotBlank() && k !in SettingsManager.PROTECTED_ENV_KEYS) {
                effectiveExtraEnv[k] = v
            }
        }
        val effectiveWineDebug = effectiveExtraEnv["WINEDEBUG"]?.takeIf { it.isNotBlank() } ?: "err+all,fixme-all"
        val extraLibsDir = ensureBionicExtraLibsExtracted(request.onLog)
        if (extraLibsDir != null) {
            effectiveExtraEnv["AICL_EXTRA_LIBS_DIR"] = extraLibsDir.absolutePath
            val existingLd = effectiveExtraEnv["LD_LIBRARY_PATH"]?.trim().orEmpty()
            effectiveExtraEnv["LD_LIBRARY_PATH"] = if (existingLd.isEmpty()) {
                extraLibsDir.absolutePath
            } else {
                "${extraLibsDir.absolutePath}:$existingLd"
            }
        }
        request.onLog("[BIONIC][ENV] WINEDEBUG=$effectiveWineDebug (extraEnvKeys=${effectiveExtraEnv.keys.joinToString(",")})")
        val bionicReadyVer = RuntimeAutoProvisioner.readReadyMarkerVersion(pathProvider.bionicWineDir) ?: "missing"
        val fexReadyVer = RuntimeAutoProvisioner.readReadyMarkerVersion(pathProvider.depsFexDir) ?: "missing"
        val dacReadyVer = RuntimeAutoProvisioner.readReadyMarkerVersion(pathProvider.dacLayerDir) ?: "missing"
        request.onLog("[BIONIC][DEPS] bionic_wine=$bionicReadyVer fex=$fexReadyVer dac_layer=$dacReadyVer")

        val probeMode = effectiveExtraEnv[FexWineGameRuntimeBackend.ENV_WINE_PROBE]
            ?.trim()
            ?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it == WINE_PROBE_CMD || it == WINE_PROBE_WINECFG }

        val resolvedExecutablePath: String
        val resolvedGameArgs: List<String>
        when (probeMode) {
            WINE_PROBE_CMD -> {
                resolvedExecutablePath = "cmd"
                resolvedGameArgs = listOf("/c", "echo AICL_WINE_CMD_PROBE_OK & ver")
                request.onLog("[BIONIC][PROBE] 启用 Wine 探针模式: cmd -> target=$resolvedExecutablePath args=${resolvedGameArgs.joinToString(" ")}")
            }
            WINE_PROBE_WINECFG -> {
                resolvedExecutablePath = "winecfg"
                resolvedGameArgs = emptyList()
                request.onLog("[BIONIC][PROBE] 启用 Wine 探针模式: winecfg -> target=$resolvedExecutablePath")
            }
            else -> {
                resolvedExecutablePath = request.executableFile.absolutePath
                resolvedGameArgs = emptyList()
                request.onLog("[BIONIC][LAUNCH] target=$resolvedExecutablePath")
            }
        }

        val sessionConfig = AicrSessionConfig(
            sessionId = sessionId,
            displayBackend = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC,
            dacLayerDir = dacLayerDir.takeIf { it.isDirectory }?.absolutePath,
            width = targetWidth,
            height = targetHeight,
            displaySocketPath = displaySock,
            inputSocketPath = inputSock,
            fullscreen = true,
            wineRuntimeDir = pathProvider.bionicWineDir.absolutePath,
            winePrefixDir = winePrefixDir.absolutePath,
            gameRootDir = request.gameRootDir.absolutePath,
            executablePath = resolvedExecutablePath,
            gameArgs = resolvedGameArgs,
            dxvkDir = validDxvkDir?.absolutePath,
            fexRootfs = request.envOverrides["FEX_ROOTFS"]?.takeIf { it.isNotBlank() }
                ?: pathProvider.depsFexDir.takeIf { it.isDirectory }?.absolutePath,
            extraEnv = effectiveExtraEnv,
            pidFilePath = pidFile.absolutePath
        )
        val writtenConfigFile = runCatching {
            sessionConfig.writeToFile(configFile)
        }.onFailure { t ->
            AppLogger.w(TAG, "Failed writing AICR session config ${configFile.absolutePath}", t)
            request.onLog("[AICR][WARN] 写入会话配置失败: ${t.message}")
        }.getOrNull()

        val probeRes = aicrClient.probe(
            runtimeDir = pathProvider.bionicWineDir,
            onLog = request.onLog
        )
        val gpuData = probeRes.lastResultEvent?.data
        if (gpuData != null) {
            request.onLog(
                "[GPU] driver=${gpuData.optString("driverKind")}, hasKgsl=${gpuData.optBoolean("hasKgsl")}, " +
                    "icd=${gpuData.optString("icdPath")}, reason=${gpuData.optString("reason")}"
            )
        }

        val dacEnv = buildMap {
            put("AICL_DISPLAY_BACKEND", RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC)
            put("AICL_DAC_LAYER_DIR", dacLayerDir.absolutePath)
            put("AICL_DAC_SESSION_ID", sessionId)
            put("AICL_DAC_SOCKET", displaySock)
            put("AICL_DAC_INPUT_SOCKET", inputSock)
            put("AICL_DAC_FULLSCREEN", "1")
            if (dacLayerDir.isDirectory) {
                put("AICL_DAC_ENABLE", "1")
                put("VK_INSTANCE_LAYERS", "VK_LAYER_AICL_DAC")
                put("VK_LAYER_PATH", dacLayerDir.absolutePath)
            }
            put("AICL_DAC_WIDTH", targetWidth.toString())
            put("AICL_DAC_HEIGHT", targetHeight.toString())
        }

        activePidFile.set(pidFile)
        val activeDesc = RuntimeDisplayDescriptor(
            kind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
            framebufferFile = null,
            isActive = true,
            winePrefixDir = winePrefixDir,
            inputSocketPath = inputSock,
            sessionId = sessionId,
            displaySocketPath = displaySock,
            transport = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC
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
                dxvkDir = validDxvkDir,
                pidFile = pidFile,
                configFile = writtenConfigFile,
                extraEnv = dacEnv,
                onProcessStarted = { proc -> activeProcess.set(proc) },
                onEvent = { ev ->
                    if (ev.event == "display" && ev.data != null) {
                        val updatedSock = ev.data.optString("displaySocketPath", "")
                            .ifBlank { ev.data.optString("displaySocket", "") }
                            .ifBlank { displaySock }
                        val updatedInput = ev.data.optString("inputSocketPath", "").ifBlank { inputSock }
                        val updatedTransport = ev.data.optString("transport", "").ifBlank { RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC }
                        val updatedDesc = activeDesc.copy(
                            displaySocketPath = updatedSock,
                            inputSocketPath = updatedInput,
                            transport = updatedTransport
                        )
                        activeDisplayDescriptor.set(updatedDesc)
                        request.onDisplayStateChanged(updatedDesc)
                        request.onLog("[DAC] 显示事件就绪: transport=$updatedTransport socket=$updatedSock")
                    }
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

    internal fun ensureBionicExtraLibsExtracted(onLog: (String) -> Unit): File? {
        val targetDir = runCatching { pathProvider.bionicExtraLibsDir }.getOrElse { err ->
            AppLogger.w(TAG, "Failed preparing runtime/extra_libs directory", err)
            return null
        }
        var extracted = 0
        var skipped = 0
        var present = 0
        val libNames = pathProvider.listBundledAssets(StoragePathProvider.BIONIC_EXTRA_LIBS_ASSET_DIR)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
            .ifEmpty { StoragePathProvider.BIONIC_EXTRA_LIB_FILES }
            .distinct()
            .sorted()
        for (libName in libNames) {
            val destFile = File(targetDir, libName)
            val assetPath = "${StoragePathProvider.BIONIC_EXTRA_LIBS_ASSET_DIR}/$libName"
            val stream = pathProvider.openBundledAsset(assetPath)
            if (stream == null) {
                if (destFile.isFile && destFile.length() > 0L) {
                    present++
                    skipped++
                }
                continue
            }
            val tmpFile = File(targetDir, "$libName.tmp")
            try {
                stream.use { input ->
                    tmpFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (destFile.isFile && destFile.length() == tmpFile.length() && destFile.length() > 0L) {
                    tmpFile.delete()
                    destFile.setReadable(true, false)
                    destFile.setExecutable(true, false)
                    skipped++
                    present++
                } else {
                    if (destFile.exists()) {
                        destFile.delete()
                    }
                    if (!tmpFile.renameTo(destFile)) {
                        tmpFile.copyTo(destFile, overwrite = true)
                        tmpFile.delete()
                    }
                    destFile.setReadable(true, false)
                    destFile.setWritable(true, true)
                    destFile.setExecutable(true, false)
                    extracted++
                    present++
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                AppLogger.w(TAG, "Failed extracting extra lib $libName", t)
                onLog("[BIONIC][EXTRA_LIBS][WARN] 解压 $libName 失败: ${t.message}")
            }
        }
        if (present > 0) {
            onLog("[BIONIC][EXTRA_LIBS] dir=${targetDir.absolutePath} extracted=$extracted skipped=$skipped total=$present")
            return targetDir
        }
        return null
    }

    companion object {
        private const val TAG = "AICL_BIONIC_AICR"
        const val BACKEND_ID = "bionic_aicr"
        const val BACKEND_PRIORITY = 120
        const val WINE_PROBE_CMD = "cmd"
        const val WINE_PROBE_WINECFG = "winecfg"
        private const val STOP_GRACE_MS = 1_500L
        const val DEFAULT_DISPLAY_WIDTH = 1280
        const val DEFAULT_DISPLAY_HEIGHT = 720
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
