package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.ProotExecutables
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GamePathException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

data class ResolvedGameLaunchPaths(
    val gameRootDir: File,
    val executableFile: File
)

/**
 * Validates game root / target executable accessibility (including spaces, Chinese Unicode paths,
 * and cross-partition Android storage permissions) and builds independent ProcessBuilder argv lists.
 */
object GamePathValidator {
    fun resolveAndValidate(
        gameRootDir: File,
        requestedExecutable: File?,
        candidateNames: List<String> = FexWineRuntimeConfig.DEFAULT_TARGET_EXECUTABLES
    ): ResolvedGameLaunchPaths {
        val rawRootPath = gameRootDir.path
        validateNoControlChars(rawRootPath, "游戏根目录")
        if (!gameRootDir.exists() || !gameRootDir.isDirectory) {
            throw GamePathException("GAME_DIR_MISSING", "游戏根目录不存在: ${gameRootDir.absolutePath}")
        }
        if (!gameRootDir.canRead()) {
            throw GamePathException(
                code = "GAME_DIR_PERMISSION_DENIED",
                message = "无法读取游戏目录（可能存在跨分区或存储权限受限）: ${gameRootDir.absolutePath}"
            )
        }
        val canonicalRoot = gameRootDir.canonicalFile
        val resolvedExe = when {
            requestedExecutable != null && requestedExecutable.isFile -> requestedExecutable
            else -> findExecutableByCandidates(canonicalRoot, candidateNames)
        } ?: throw GamePathException(
            code = "EXECUTABLE_NOT_FOUND",
            message = "未在游戏目录 ${canonicalRoot.absolutePath} 中找到目标可执行文件 (${candidateNames.joinToString(" / ")})"
        )

        validateNoControlChars(resolvedExe.path, "游戏可执行文件路径")
        val canonicalExe = resolvedExe.canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar)
        if (canonicalExe.path != rootPrefix && !canonicalExe.path.startsWith(rootPrefix + File.separatorChar)) {
            throw GamePathException(
                code = "EXECUTABLE_OUTSIDE_GAME_DIR",
                message = "拒绝越权启动游戏目录外的可执行文件: ${canonicalExe.absolutePath}"
            )
        }
        if (!canonicalExe.isFile || !canonicalExe.canRead()) {
            throw GamePathException(
                code = "EXECUTABLE_PERMISSION_DENIED",
                message = "目标可执行文件不可读取（跨分区权限受限）: ${canonicalExe.absolutePath}"
            )
        }
        // Probe actual file descriptor readability to surface Android EACCES before launching Wine.
        try {
            FileInputStream(canonicalExe).use { input ->
                input.read()
            }
        } catch (t: Throwable) {
            throw GamePathException(
                code = "EXECUTABLE_UNREADABLE",
                message = "无法打开目标可执行文件（跨分区/权限异常）: ${canonicalExe.absolutePath} (${t.message})",
                cause = t
            )
        }

        return ResolvedGameLaunchPaths(
            gameRootDir = canonicalRoot,
            executableFile = canonicalExe
        )
    }

    /**
     * Constructs an independent argv list for ProcessBuilder so spaces, quotes, and Unicode/Chinese
     * characters in absolute paths are passed directly to execve without shell word splitting.
     */
    fun buildIndependentArgv(wineBinary: File, executableFile: File): List<String> =
        listOf(wineBinary.canonicalFile.absolutePath, executableFile.canonicalFile.absolutePath)

    /**
     * Constructs a `proot`-wrapped independent argv list using `nativeLibraryDir/libproot.so`
     * (`-0 --link2symlink -r /` + soft-coded `-b` bind mounts) so Wine runs cleanly under Android W^X.
     */
    fun buildProotWrappedArgv(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        gameRootDir: File,
        executableFile: File,
        prootTmpDir: File,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig()
    ): List<String> {
        val canonicalGameRoot = gameRootDir.canonicalFile
        val canonicalExe = executableFile.canonicalFile
        val relExe = canonicalExe.relativeTo(canonicalGameRoot).path.replace(File.separatorChar, '/')
        val guestExePath = "${guestLayout.guestGameDir.trimEnd('/')}/$relExe"
        val wineRootCanonical = wineLayout.runtimeRoot.canonicalFile.absolutePath
        val wineBinCanonical = wineLayout.wineBinary.canonicalFile.absolutePath

        return buildList {
            add(prootBinary.canonicalFile.absolutePath)
            add("-0")
            add("--link2symlink")
            add("-r")
            add(guestLayout.guestRoot)
            add("-b")
            add("${prootTmpDir.canonicalFile.absolutePath}:${guestLayout.guestTmpDir}")
            add("-b")
            add("$wineBinCanonical:${guestLayout.guestWineBinPath}")
            val wine64 = File(File(wineLayout.runtimeRoot, "bin"), "wine64")
            if (wine64.isFile && wine64.canonicalFile.absolutePath != wineBinCanonical) {
                add("-b")
                add("${wine64.canonicalFile.absolutePath}:${guestLayout.guestWine64BinPath}")
            }
            wineLayout.wineserverBinary?.takeIf { it.isFile }?.let { srv ->
                add("-b")
                add("${srv.canonicalFile.absolutePath}:${guestLayout.guestWineserverBinPath}")
            }
            add("-b")
            add("$wineRootCanonical:${guestLayout.guestWineRootDir}")
            add("-b")
            add("${winePrefixDir.canonicalFile.absolutePath}:${guestLayout.guestWinePrefixDir}")
            add("-b")
            add("${canonicalGameRoot.absolutePath}:${guestLayout.guestGameDir}")
            add("-w")
            add(guestLayout.guestGameDir)
            add(guestLayout.guestWineBinPath)
            add(guestExePath)
        }
    }

    /** POSIX single-quote escaping for safe human-readable display or diagnostic shell logging. */
    fun escapeForShellArgument(arg: String): String {
        if (arg.isEmpty()) return "''"
        val safeSimple = arg.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in "/._-:=@+"
        }
        if (safeSimple) return arg
        return "'" + arg.replace("'", "'\\''") + "'"
    }

    fun formatEscapedCommandForLog(command: List<String>): String =
        command.joinToString(" ") { escapeForShellArgument(it) }

    private fun validateNoControlChars(path: String, label: String) {
        if (path.contains('\u0000') || path.contains('\n') || path.contains('\r')) {
            throw GamePathException("INVALID_PATH_CHARS", "$label 包含非法控制字符")
        }
    }

    private fun findExecutableByCandidates(gameRootDir: File, candidates: List<String>): File? {
        for (candidate in candidates) {
            val clean = candidate.trim()
            if (clean.isEmpty()) continue
            val scan = GameInstallScanner.scan(gameRootDir, LaunchTargetConfig(defaultExecutableName = clean))
            if (scan is GameScanResult.Found && scan.executableFile.isFile) {
                return scan.executableFile
            }
        }
        return null
    }
}

/**
 * Real FEX + Wine + DXVK [GameRuntimeBackend] replacing [PlaceholderFexBackend] via [CapabilityRegistry].
 */
class FexWineGameRuntimeBackend(
    private val pathProvider: StoragePathProvider,
    private val configProvider: () -> FexWineRuntimeConfig = {
        FexWineRuntimeConfig.loadFromFile(pathProvider.runtimeConfigFile)
    },
    private val baseEnvProvider: () -> Map<String, String> = { System.getenv() },
    private val processFactory: (List<String>, File, Map<String, String>) -> Process = { cmd, workDir, env ->
        ProcessBuilder(cmd).apply {
            directory(workDir)
            val procEnv = environment()
            procEnv.clear()
            procEnv.putAll(env)
        }.start()
    },
    private val requireProotWrapper: Boolean = false,
    private val guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : GameRuntimeBackend {

    override val backendId: String = BACKEND_ID
    override val displayName: String = "FEX + Wine + DXVK 运行时"
    override val priority: Int = BACKEND_PRIORITY

    private val activeProcess = AtomicReference<Process?>(null)
    private val stopRequested = AtomicBoolean(false)

    override fun isAvailable(): Boolean =
        WineRuntimeExtractor.hasWineAsset(
            depsWineDir = pathProvider.depsWineDir,
            wineRuntimeDir = pathProvider.wineRuntimeDir,
            nativeLibraryDir = pathProvider.nativeLibraryDir
        )

    override fun isRunning(): Boolean = activeProcess.get() != null

    override fun stop(): Boolean {
        val proc = activeProcess.get() ?: return false
        stopRequested.set(true)
        return try {
            proc.destroy()
            val exited = proc.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)
            if (!exited) {
                proc.destroyForcibly()
            }
            true
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Error stopping active game process", t)
            proc.destroyForcibly()
            true
        }
    }

    override suspend fun launch(request: RuntimeLaunchRequest): RuntimeLaunchResult = withContext(ioDispatcher) {
        if (activeProcess.get() != null) {
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = "已有正在运行的游戏进程，请先停止后再启动",
                isPlaceholder = false
            )
        }
        stopRequested.set(false)

        val config = configProvider()
        val resolvedPaths = try {
            GamePathValidator.resolveAndValidate(
                gameRootDir = request.gameRootDir,
                requestedExecutable = request.executableFile,
                candidateNames = config.targetExecutableCandidates
            )
        } catch (t: Throwable) {
            val msg = t.message ?: "游戏路径校验失败"
            AppLogger.e(TAG, "Game path validation failed", t)
            request.onLog("[ERROR] $msg")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false
            )
        }

        val wineLayout = try {
            WineRuntimeExtractor.ensureWineRuntimeReady(
                depsWineDir = pathProvider.depsWineDir,
                wineRuntimeDir = pathProvider.wineRuntimeDir,
                nativeLibraryDir = pathProvider.nativeLibraryDir,
                onLog = request.onLog
            )
        } catch (t: Throwable) {
            val isWxBlocked = (t is WineRuntimeException && t.code == "WINE_NOEXEC_BLOCKED") ||
                isPermissionDeniedError(t)
            val msg = if (isWxBlocked) {
                WX_EACCES_USER_MESSAGE
            } else {
                t.message ?: "Wine 运行时初始化失败"
            }
            AppLogger.e(TAG, "Wine runtime preparation failed", t)
            request.onLog("[ERROR] $msg")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false,
                errorCode = if (isWxBlocked) ERROR_CODE_WX_EACCES else "WINE_PREPARE_FAILED"
            )
        }

        // Only call setExecutable on writable private files; never mutate read-only nativeLibraryDir.
        if (!wineLayout.usedNativeLibraryCarrier && !wineLayout.wineBinary.canExecute()) {
            wineLayout.wineBinary.setExecutable(true, false)
        }

        val winePrefixDir = try {
            pathProvider.winePrefixDir
        } catch (t: Throwable) {
            val msg = "无法初始化独立 WINEPREFIX 目录: ${t.message}"
            AppLogger.e(TAG, msg, t)
            request.onLog("[ERROR] $msg")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false
            )
        }

        val prootExecs: ProotExecutables = pathProvider.resolveProotExecutables()
        val useProot = prootExecs.isAvailable
        if (!useProot && (requireProotWrapper || (wineLayout.noExecDetected && !wineLayout.usedNativeLibraryCarrier))) {
            AppLogger.e(TAG, "libproot.so unavailable under W^X / proot-required environment")
            request.onLog("[ERROR] $WX_EACCES_USER_MESSAGE")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = WX_EACCES_USER_MESSAGE,
                isPlaceholder = false,
                errorCode = ERROR_CODE_WX_EACCES
            )
        }

        val prootTmpDir = if (useProot) {
            try {
                pathProvider.prootTmpDir
            } catch (t: Throwable) {
                val msg = "无法创建 proot 临时目录: ${t.message}"
                AppLogger.e(TAG, msg, t)
                request.onLog("[ERROR] $msg")
                return@withContext RuntimeLaunchResult(
                    success = false,
                    backendId = backendId,
                    message = msg,
                    isPlaceholder = false
                )
            }
        } else {
            null
        }

        val builtEnv = try {
            FexWineEnvBuilder.build(
                wineLayout = wineLayout,
                depsDir = pathProvider.depsDir,
                depsFexDir = pathProvider.depsFexDir,
                winePrefixDir = winePrefixDir,
                gameRootDir = resolvedPaths.gameRootDir,
                config = config,
                baseEnv = baseEnvProvider(),
                envOverrides = request.envOverrides,
                prootExecutables = prootExecs.takeIf { useProot },
                prootTmpDir = prootTmpDir,
                guestLayout = guestLayout
            )
        } catch (t: Throwable) {
            val msg = t.message ?: "环境变量构建失败"
            AppLogger.e(TAG, "FEX/Wine environment build failed", t)
            request.onLog("[ERROR] $msg")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false
            )
        }
        builtEnv.warnings.forEach(request.onLog)
        request.onLog(
            "[ENV] proot=$useProot, WINEPREFIX=${builtEnv.env["WINEPREFIX"]}, " +
                "PROOT_TMP_DIR=${builtEnv.env["PROOT_TMP_DIR"] ?: "<none>"}, " +
                "FEX_X87REDUCEDPRECISION=${builtEnv.env["FEX_X87REDUCEDPRECISION"]}, " +
                "WINEDLLOVERRIDES=${builtEnv.env["WINEDLLOVERRIDES"]}, " +
                "FEX_ROOTFS=${builtEnv.env["FEX_ROOTFS"] ?: "<skipped>"}"
        )

        try {
            val dxvkReport = DxvkMounter.mount(
                depsDxvkDir = pathProvider.depsDxvkDir,
                winePrefixDir = winePrefixDir,
                dllNames = config.dxvkDllNames,
                requireAll = config.requireDxvk,
                onLog = request.onLog
            )
            request.onLog(
                "[DXVK] 挂载完成 (copied=${dxvkReport.copiedCount}, skipped=${dxvkReport.skippedCount}, target=${dxvkReport.system32Dir.absolutePath})"
            )
        } catch (t: Throwable) {
            val msg = t.message ?: "DXVK 挂载失败"
            AppLogger.e(TAG, "DXVK mount failed", t)
            request.onLog("[ERROR] $msg")
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false
            )
        }

        val command = if (useProot) {
            GamePathValidator.buildProotWrappedArgv(
                prootBinary = prootExecs.proot!!,
                wineLayout = wineLayout,
                winePrefixDir = winePrefixDir,
                gameRootDir = resolvedPaths.gameRootDir,
                executableFile = resolvedPaths.executableFile,
                prootTmpDir = prootTmpDir!!,
                guestLayout = guestLayout
            )
        } else {
            GamePathValidator.buildIndependentArgv(
                wineBinary = wineLayout.wineBinary,
                executableFile = resolvedPaths.executableFile
            )
        }
        request.onLog("[LAUNCH] ${GamePathValidator.formatEscapedCommandForLog(command)}")

        var process: Process? = null
        var stdoutThread: Thread? = null
        var stderrThread: Thread? = null
        val stderrPermissionDenied = AtomicBoolean(false)

        try {
            process = processFactory(command, resolvedPaths.gameRootDir, builtEnv.env)
            val proc = process
            if (!activeProcess.compareAndSet(null, proc)) {
                proc.destroyForcibly()
                return@withContext RuntimeLaunchResult(
                    success = false,
                    backendId = backendId,
                    message = "检测到并发启动冲突，已中止本次拉起",
                    isPlaceholder = false,
                    commandLine = command
                )
            }

            stdoutThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            request.onLog("[OUT] $line")
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Error draining game stdout", t)
                }
            }, "fex-wine-stdout").apply { isDaemon = true }

            stderrThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            if (line.contains("Permission denied", ignoreCase = true) ||
                                line.contains("EACCES", ignoreCase = true) ||
                                line.contains("Operation not permitted", ignoreCase = true)
                            ) {
                                stderrPermissionDenied.set(true)
                            }
                            request.onLog("[ERR] $line")
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Error draining game stderr", t)
                }
            }, "fex-wine-stderr").apply { isDaemon = true }

            stdoutThread.start()
            stderrThread.start()

            val exitCode = proc.waitFor()
            stdoutThread.join(STREAM_JOIN_TIMEOUT_MS)
            stderrThread.join(STREAM_JOIN_TIMEOUT_MS)

            val wasStopped = stopRequested.get()
            val hitWxExit = !wasStopped && exitCode != 0 && stderrPermissionDenied.get()
            val summary = when {
                wasStopped -> "游戏进程已手动停止 (exitCode=$exitCode)"
                hitWxExit -> WX_EACCES_USER_MESSAGE
                exitCode == 0 -> "游戏进程正常退出 (exitCode=0)"
                else -> "游戏进程异常退出 (exitCode=$exitCode)"
            }
            request.onLog("[EXIT] $summary")
            return@withContext RuntimeLaunchResult(
                success = exitCode == 0 || wasStopped,
                backendId = backendId,
                message = summary,
                isPlaceholder = false,
                exitCode = exitCode,
                commandLine = command,
                errorCode = if (hitWxExit) ERROR_CODE_WX_EACCES else null
            )
        } catch (ce: CancellationException) {
            process?.destroyForcibly()
            request.onLog("[STOP] 启动任务已取消，进程已终止")
            throw ce
        } catch (t: Throwable) {
            val isWxBlocked = isPermissionDeniedError(t)
            val msg = if (isWxBlocked) {
                WX_EACCES_USER_MESSAGE
            } else {
                "拉起 FEX + Wine 进程失败: ${t.message ?: t.javaClass.simpleName}"
            }
            AppLogger.e(TAG, msg, t)
            request.onLog("[ERROR] $msg")
            if (isWxBlocked && !t.message.isNullOrBlank()) {
                request.onLog("[DETAIL] ${t.message}")
            }
            process?.destroyForcibly()
            return@withContext RuntimeLaunchResult(
                success = false,
                backendId = backendId,
                message = msg,
                isPlaceholder = false,
                commandLine = command,
                errorCode = if (isWxBlocked) ERROR_CODE_WX_EACCES else "PROCESS_START_FAILED"
            )
        } finally {
            activeProcess.compareAndSet(process, null)
            try {
                process?.inputStream?.close()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed closing process stdout", t)
            }
            try {
                process?.errorStream?.close()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed closing process stderr", t)
            }
            try {
                process?.outputStream?.close()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed closing process stdin", t)
            }
            stdoutThread?.join(500L)
            stderrThread?.join(500L)
        }
    }

    companion object {
        const val BACKEND_ID = "fex_wine_real"
        const val BACKEND_PRIORITY = 50
        const val ERROR_CODE_WX_EACCES = "WINE_WX_EACCES"
        const val WX_EACCES_USER_MESSAGE = "当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行"
        private const val TAG = "AICL_FEX_WINE"
        private const val STOP_GRACE_MS = 2_000L
        private const val STREAM_JOIN_TIMEOUT_MS = 3_000L

        internal fun isPermissionDeniedError(error: Throwable): Boolean {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < 8) {
                val msg = current.message.orEmpty()
                if (msg.contains("error=13", ignoreCase = true) ||
                    msg.contains("Permission denied", ignoreCase = true) ||
                    msg.contains("EACCES", ignoreCase = true) ||
                    msg.contains("noexec", ignoreCase = true)
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }
    }
}

/**
 * CapabilityRegistry module binding [FexWineGameRuntimeBackend] into [GameRuntimeBackendRegistry].
 */
class FexWineRuntimeModule(
    private val pathProvider: StoragePathProvider,
    private val backendInstance: FexWineGameRuntimeBackend = FexWineGameRuntimeBackend(pathProvider),
    override val priority: Int = FexWineGameRuntimeBackend.BACKEND_PRIORITY
) : GameRuntimeProvider {
    override val id: String = ID
    override val displayName: String = "FEX + Wine 游戏运行时"
    override val description: String = "真实 ARM64 Wine + FEX + DXVK 游戏启动后端，支持自动环境映射与实时日志重定向"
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
        const val ID = "runtime.fex_wine"
    }
}
