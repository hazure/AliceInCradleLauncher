package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.ComponentRoomManager
import com.aliceincradle.launcher.capability.RoomLoadOutcome
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.AiclSettingsSnapshot
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.WineLogRotator
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking

/**
 * Box64 + Wine runtime backend bridging AICL's soft-coded sandbox paths to `libaicr.so`
 * (`translator = "box64"`), emitting display descriptors and supporting clean teardown.
 */
class Box64WineRuntimeBackend(
    private val pathProvider: StoragePathProvider,
    private val aicrClient: AicrClient = AicrClient(pathProvider),
    private val roomManager: ComponentRoomManager = ComponentRoomManager(pathProvider),
    private val settingsProvider: () -> AiclSettingsSnapshot? = { null },
    private val wineDirResolver: (StoragePathProvider) -> File? = { paths ->
        if (!File(paths.bionicWineDir, "bin/wine").isFile && !File(paths.depsWineDir, "bin/wine").isFile) {
            CatalogInstallRouter.migrateLegacyWineFromModsIfNeeded(paths)
        }
        when {
            File(paths.bionicWineDir, "bin/wine").isFile -> paths.bionicWineDir
            File(paths.depsWineDir, "bin/wine").isFile -> paths.depsWineDir
            else -> null
        }
    }
) : GameRuntimeBackend {

    override val backendId: String = BACKEND_ID
    override val displayName: String = "Box64 + Wine 运行时"
    override val priority: Int = BACKEND_PRIORITY

    private val running = AtomicBoolean(false)
    private val activeProcess = AtomicReference<Process?>(null)
    private val activePidFile = AtomicReference<File?>(null)
    private val activeDisplay = AtomicReference<RuntimeDisplayDescriptor?>(null)

    override fun isAvailable(): Boolean =
        pathProvider.resolveAicrBinary() != null && wineDirResolver(pathProvider) != null

    override fun isRunning(): Boolean = running.get()

    override fun currentDisplayDescriptor(): RuntimeDisplayDescriptor? = activeDisplay.get()

    fun buildSessionConfig(
        request: RuntimeLaunchRequest,
        sessionId: String = "box64_${System.currentTimeMillis()}"
    ): AicrSessionConfig {
        val wineDir = wineDirResolver(pathProvider) ?: pathProvider.bionicWineDir
        val prefixDir = pathProvider.bionicWinePrefixDir
        val displaySock = pathProvider.dacDisplaySocketFile(sessionId).absolutePath
        val inputSock = pathProvider.dacInputSocketFile(sessionId).absolutePath
        val pidFile = pathProvider.dacPidFile(sessionId).absolutePath

        val mergedEnv = LinkedHashMap<String, String>(DEFAULT_BOX64_ENV)
        val settings = settingsProvider()
        val scan = runCatching { roomManager.scanAllRooms(verifyHashes = false) }
            .onFailure { err -> AppLogger.w(TAG, "Failed scanning component rooms for env overrides", err) }
            .getOrNull()
        if (settings != null) {
            settings.resolveEnvOverrides(scan?.loadedLayouts.orEmpty()).forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) mergedEnv[k] = v
            }
        }
        request.envOverrides.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                mergedEnv[k.trim()] = v
            }
        }
        if (mergedEnv[ENV_EXTRA_LIBS_DIR].isNullOrBlank()) {
            val extraLibsDir = File(pathProvider.filesRoot, EXTRA_LIBS_DIR_NAME)
            if (extraLibsDir.isDirectory && !extraLibsDir.listFiles().isNullOrEmpty()) {
                mergedEnv[ENV_EXTRA_LIBS_DIR] = extraLibsDir.absolutePath
            }
        }
        val logsDir = runCatching { pathProvider.logsDir }.getOrNull()
        if (logsDir != null) {
            mergedEnv[ENV_LOGS_DIR] = logsDir.absolutePath
            mergedEnv[ENV_LOG_ROTATED] = "1"
        }
        val box64Dir = pathProvider.box64Dir.takeIf { it.isDirectory }
        val dxvkDir = pathProvider.dxvkDir.takeIf { it.isDirectory }
        val dacLayerDir = pathProvider.dacLayerDir.takeIf { it.isDirectory }
        val aicpLayout = scan?.aicpLayout
        val componentHashes = if (aicpLayout != null) {
            roomManager.collectExpectedFileHashes(aicpLayout)
        } else {
            emptyMap()
        }
        val hashesFile = scan?.allocatedRooms
            ?.firstOrNull { it.componentId.equals("aicp", ignoreCase = true) }
            ?.hashesFile
            ?.takeIf { it.isFile }

        return AicrSessionConfig(
            sessionId = sessionId,
            displayBackend = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC,
            dacLayerDir = dacLayerDir?.absolutePath,
            width = request.envOverrides["AICL_DAC_WIDTH"]?.toIntOrNull() ?: DEFAULT_WIDTH,
            height = request.envOverrides["AICL_DAC_HEIGHT"]?.toIntOrNull() ?: DEFAULT_HEIGHT,
            displaySocketPath = displaySock,
            inputSocketPath = inputSock,
            fullscreen = true,
            wineRuntimeDir = wineDir.absolutePath,
            winePrefixDir = prefixDir.absolutePath,
            gameRootDir = request.gameRootDir.absolutePath,
            executablePath = request.executableFile.absolutePath,
            dxvkDir = dxvkDir?.absolutePath,
            translator = AicrSessionConfig.TRANSLATOR_BOX64,
            box64Dir = box64Dir?.absolutePath,
            componentManifestPath = hashesFile?.absolutePath,
            componentHashes = componentHashes,
            extraEnv = mergedEnv,
            pidFilePath = pidFile,
            logDir = logsDir?.absolutePath
        )
    }

    override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult {
        val aicrBin = pathProvider.resolveAicrBinary()
            ?: return RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "未检测到 libaicr.so，无法启动 Box64+Wine 会话",
                errorCode = "AICR_MISSING"
            )
        val wineDir = wineDirResolver(pathProvider)
            ?: return RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "未检测到可用的 Wine 运行时目录（deps/bionic_wine 或 deps/wine）",
                errorCode = "WINE_RUNTIME_MISSING"
            )

        val verifyHashes = settingsProvider()?.verifyHashesOnLaunch ?: true
        val roomScan = roomManager.scanAllRooms(verifyHashes = verifyHashes)
        if (roomScan.hashMismatchNotices.isNotEmpty()) {
            return RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = roomScan.hashMismatchNotices.first(),
                errorCode = "COMPONENT_HASH_MISMATCH"
            )
        }
        if (verifyHashes) {
            for (layout in roomScan.loadedLayouts) {
                val mismatch = roomManager.verifyComponentSpecsOnDisk(layout)
                if (mismatch != null) {
                    return RuntimeLaunchResult(
                        success = false,
                        backendId = backendId,
                        message = mismatch.message,
                        errorCode = "COMPONENT_HASH_MISMATCH"
                    )
                }
            }
        }

        val wineArch = RuntimeFilePermissions.detectWineRuntimeArch(wineDir)
        if (wineArch == WineRuntimeArch.ARM64EC &&
            RuntimeFilePermissions.isAmd64WindowsPe(request.executableFile)
        ) {
            val extraLibsDir = File(pathProvider.filesRoot, EXTRA_LIBS_DIR_NAME).takeIf { it.isDirectory }
            if (!RuntimeFilePermissions.hasArm64ecFexModule(
                    wineRoot = wineDir,
                    box64Dir = pathProvider.box64Dir.takeIf { it.isDirectory },
                    prefixDir = pathProvider.bionicWinePrefixDir.takeIf { it.isDirectory },
                    extraLibsDir = extraLibsDir
                )
            ) {
                return RuntimeLaunchResult(
                    success = false,
                    backendId = backendId,
                    message = "当前 Wine 运行时为 ARM64EC 架构，启动 64 位目标 (${request.executableFile.name}) 缺少 libarm64ecfex.dll（将导致 status=c0000135 / exit -1073741515）。请在「下载」页更新至包含 libarm64ecfex.dll 或 x86_64+Box64 的 AICP 组件包并重置前缀。",
                    errorCode = "ARM64EC_FEX_MISSING"
                )
            }
        } else if (wineArch == WineRuntimeArch.X86_64 &&
            !RuntimeFilePermissions.hasNativeBox64Binary(pathProvider.box64Dir)
        ) {
            return RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "当前 Wine 运行时为 x86_64 架构，但 deps/box64 中缺少原生 ARM64 box64 可执行文件。请在「下载」页重新安装完整的 AICP 组件包。",
                errorCode = "BOX64_BINARY_MISSING"
            )
        }

        if (!running.compareAndSet(false, true)) {
            return RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "Box64+Wine 会话正在运行中",
                errorCode = "ALREADY_RUNNING"
            )
        }

        // Reverse-index rotate wine.log before launching the container (wine.2 -> wine.3, wine.1 -> wine.2, wine -> wine.1)
        runCatching { pathProvider.logsDir }.onSuccess { logsDir ->
            WineLogRotator.rotateBeforeLaunch(logsDir).onFailure { err ->
                AppLogger.w(TAG, "Failed rotating wine.log before launch", err)
            }
        }.onFailure { err ->
            AppLogger.w(TAG, "Failed resolving logsDir before launch", err)
        }

        val sessionId = "box64_${System.currentTimeMillis()}"
        val sessionConfig = buildSessionConfig(request, sessionId)
        val configFile = pathProvider.dacSessionConfigFile(sessionId)
        val writtenConfig = runCatching { sessionConfig.writeToFile(configFile) }.onFailure { t ->
            AppLogger.w(TAG, "Failed writing session config ${configFile.absolutePath}", t)
            request.onLog("[BOX64][WARN] 写入会话配置失败: ${t.message}")
        }.getOrNull()

        val pidFile = sessionConfig.pidFilePath?.let(::File)
        activePidFile.set(pidFile)

        val initialDescriptor = RuntimeDisplayDescriptor(
            kind = RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
            isActive = true,
            winePrefixDir = File(sessionConfig.winePrefixDir),
            inputSocketPath = sessionConfig.inputSocketPath,
            sessionId = sessionId,
            displaySocketPath = sessionConfig.displaySocketPath,
            transport = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC
        )
        activeDisplay.set(initialDescriptor)
        request.onDisplayStateChanged(initialDescriptor)
        request.onLog("[BOX64] translator=box64 aicr=${aicrBin.name} wine=${wineDir.name} target=${request.executableFile.name}")

        return try {
            val result = aicrClient.launch(
                configFile = writtenConfig,
                sessionId = sessionId,
                displaySocketPath = sessionConfig.displaySocketPath,
                inputSocketPath = sessionConfig.inputSocketPath,
                fullscreen = true,
                runtimeDir = wineDir,
                prefixDir = File(sessionConfig.winePrefixDir),
                gameRootDir = request.gameRootDir,
                executableFile = request.executableFile,
                dxvkDir = sessionConfig.dxvkDir?.let(::File),
                translator = AicrSessionConfig.TRANSLATOR_BOX64,
                box64Dir = sessionConfig.box64Dir?.let(::File),
                componentManifestFile = sessionConfig.componentManifestPath?.let(::File),
                pidFile = pidFile,
                extraEnv = sessionConfig.extraEnv,
                onEvent = { ev ->
                    if (ev.event == "display" && ev.success) {
                        val dispSock = ev.data?.optString("displaySocket")?.takeIf { it.isNotBlank() }
                            ?: sessionConfig.displaySocketPath
                        val inSock = ev.data?.optString("inputSocketPath")?.takeIf { it.isNotBlank() }
                            ?: sessionConfig.inputSocketPath
                        val updated = initialDescriptor.copy(
                            displaySocketPath = dispSock,
                            inputSocketPath = inSock,
                            isActive = true
                        )
                        activeDisplay.set(updated)
                        request.onDisplayStateChanged(updated)
                    }
                },
                onLog = request.onLog,
                onProcessStarted = { proc -> activeProcess.set(proc) }
            )

            val lastResult = result.lastResultEvent
            val ok = result.exitCode == 0 && (lastResult?.success != false)
            RuntimeLaunchResult(
                success = ok,
                backendId = backendId,
                message = if (ok) {
                    "Box64+Wine 会话已结束 (exitCode=${result.exitCode})"
                } else {
                    lastResult?.errorMessage ?: "Box64+Wine 运行异常 (exitCode=${result.exitCode})"
                },
                exitCode = result.exitCode,
                errorCode = if (ok) null else (lastResult?.errorCode ?: "LAUNCH_FAILED")
            )
        } finally {
            running.set(false)
            activeProcess.set(null)
            activePidFile.set(null)
            val closed = initialDescriptor.copy(isActive = false)
            activeDisplay.set(closed)
            request.onDisplayStateChanged(closed)
        }
    }

    override fun stop(): Boolean {
        var signaled = false
        val pidFile = activePidFile.get()
        if (pidFile != null && pidFile.isFile) {
            runCatching {
                runBlocking {
                    aicrClient.stop(pidFile)
                }
            }.onSuccess { res ->
                if (res.exitCode == 0) signaled = true
            }.onFailure { t ->
                AppLogger.w(TAG, "Failed stopping Box64 session via pidfile", t)
            }
        }
        val proc = activeProcess.getAndSet(null)
        if (proc != null) {
            runCatching {
                proc.destroy()
                signaled = true
            }.onFailure { t ->
                AppLogger.w(TAG, "Failed destroying active aicr process", t)
            }
        }
        running.set(false)
        return signaled
    }

    companion object {
        private const val TAG = "AICL_BOX64_BACKEND"
        const val BACKEND_ID = "box64_wine"
        const val BACKEND_PRIORITY = 120
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val ENV_EXTRA_LIBS_DIR = "AICL_EXTRA_LIBS_DIR"
        const val ENV_LOGS_DIR = "AICL_LOGS_DIR"
        const val ENV_LOG_ROTATED = "AICL_LOG_ROTATED"
        const val EXTRA_LIBS_DIR_NAME = "extra_libs"

        val DEFAULT_BOX64_ENV: Map<String, String> = mapOf(
            "AICR_TRANSLATOR" to AicrSessionConfig.TRANSLATOR_BOX64,
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "1",
            "BOX64_DYNAREC_SAFEFLAGS" to "1",
            "BOX64_DYNAREC_STRONGMEM" to "1",
            "BOX64_MMAP32" to "1",
            "BOX64_LOG" to "0",
            "BOX64_NOBANNER" to "1"
        )
    }
}
