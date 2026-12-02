package com.aliceincradle.launcher.runtime

import android.system.Os
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.GameRuntimeProvider
import com.aliceincradle.launcher.capability.ProotExecutables
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
     * (`-0 --link2symlink -r /` + soft-coded `-b` bind mounts) binding `winePrefixDir` directly
     * to `/root/.wine` without any split cache prefix copy.
     */
    fun buildProotWrappedArgv(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        gameRootDir: File,
        executableFile: File?,
        prootTmpDir: File,
        miniLibsDir: File? = null,
        miniLibsBindMappings: List<ProotBindMapping> = ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
        wineExtraArgs: List<String>? = null,
        x11TmpDir: File = prootTmpDir,
        shmDir: File? = null,
        kgslDeviceFile: File = File("/dev/kgsl-3d0"),
        guestWorkDir: String? = null,
        ionDeviceFile: File = File("/dev/ion"),
        dmaHeapDir: File = File("/dev/dma_heap")
    ): List<String> {
        val canonicalGameRoot = gameRootDir.canonicalFile
        val resolvedGuestWorkDir = if (!guestWorkDir.isNullOrBlank()) {
            guestWorkDir
        } else if (executableFile != null) {
            val exeParent = executableFile.canonicalFile.parentFile
            val relParent = exeParent
                ?.relativeTo(canonicalGameRoot)?.path
                ?.replace(File.separatorChar, '/')
                ?.trim('/')
            if (!relParent.isNullOrEmpty() && relParent != ".") {
                "${guestLayout.guestGameDir.trimEnd('/')}/$relParent"
            } else {
                guestLayout.guestGameDir
            }
        } else {
            guestLayout.guestGameDir
        }
        val trailingWineArgs = if (!wineExtraArgs.isNullOrEmpty()) {
            wineExtraArgs
        } else {
            val canonicalExe = requireNotNull(executableFile) { "executableFile is required when wineExtraArgs is empty" }.canonicalFile
            val relExe = canonicalExe.relativeTo(canonicalGameRoot).path.replace(File.separatorChar, '/')
            listOf("${guestLayout.guestGameDir.trimEnd('/')}/$relExe")
        }
        val wineRootCanonical = wineLayout.runtimeRoot.canonicalFile.absolutePath
        val wineBinCanonical = wineLayout.wineBinary.canonicalFile.absolutePath

        return buildList {
            add(prootBinary.canonicalFile.absolutePath)
            add("-0")
            add("--link2symlink")
            add("-r")
            add(guestLayout.guestRoot)
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestTmpDir}")
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestXkbVarDir}")
            if (shmDir != null) {
                add("-b")
                add("${shmDir.canonicalFile.absolutePath}:${guestLayout.guestShmDir}")
            }
            if (kgslDeviceFile.exists()) {
                val kgslPath = kgslDeviceFile.canonicalFile.absolutePath
                add("-b")
                add("$kgslPath:/dev/kgsl-3d0")
            }
            if (ionDeviceFile.exists()) {
                val ionPath = ionDeviceFile.canonicalFile.absolutePath
                add("-b")
                add("$ionPath:/dev/ion")
            }
            if (dmaHeapDir.exists()) {
                val dmaHeapPath = dmaHeapDir.canonicalFile.absolutePath
                add("-b")
                add("$dmaHeapPath:/dev/dma_heap")
            }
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
            val wineShareDir = listOf(
                File(wineLayout.runtimeRoot, "share/wine"),
                File(wineLayout.runtimeRoot, "usr/share/wine")
            ).firstOrNull { it.isDirectory }
            if (wineShareDir != null) {
                add("-b")
                add("${wineShareDir.canonicalFile.absolutePath}:${guestLayout.guestWineShareDir}")
            }
            if (miniLibsDir != null && miniLibsDir.isDirectory) {
                val canonicalMiniRoot = miniLibsDir.canonicalFile
                val miniRootPrefix = canonicalMiniRoot.path.trimEnd(File.separatorChar)
                val boundGuestTargets = HashSet<String>()
                val effectiveMappings = ProotGuestLayoutConfig.DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS +
                    miniLibsBindMappings +
                    ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS
                for (mapping in effectiveMappings) {
                    val relSource = mapping.relativeSource.trim().trimStart('/')
                    val guestTarget = mapping.guestTarget.trim()
                    if (relSource.isEmpty() || !guestTarget.startsWith("/") || guestTarget in boundGuestTargets) {
                        continue
                    }
                    val hostCandidate = File(canonicalMiniRoot, relSource)
                    if (!hostCandidate.exists()) continue
                    val canonicalHost = hostCandidate.canonicalFile
                    if (canonicalHost.path != miniRootPrefix &&
                        !canonicalHost.path.startsWith(miniRootPrefix + File.separatorChar)
                    ) {
                        continue
                    }
                    add("-b")
                    add("${canonicalHost.absolutePath}:$guestTarget")
                    boundGuestTargets += guestTarget
                }
            }
            add("-b")
            add("${winePrefixDir.canonicalFile.absolutePath}:${guestLayout.guestWinePrefixDir}")
            add("-b")
            add("${canonicalGameRoot.absolutePath}:${guestLayout.guestGameDir}")
            add("-w")
            add(resolvedGuestWorkDir)
            add("/bin/sh")
            add("-c")
            add("export LD_LIBRARY_PATH=${guestLayout.guestLinkerLibraryPath}; exec ${guestLayout.guestWineBinPath} \"\$@\"")
            add("--")
            addAll(trailingWineArgs)
        }
    }

    /**
     * Constructs the `proot`-wrapped command for launching headless `Xvfb :0 -screen 0 1280x720x24`
     * sharing `<cacheDir>/x11_tmp:/tmp`, `<cacheDir>/shm:/dev/shm`, and Debian glibc mini-libs.
     */
    fun buildProotXvfbArgv(
        prootBinary: File,
        x11TmpDir: File,
        miniLibsDir: File,
        miniLibsBindMappings: List<ProotBindMapping> = ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
        screenSpec: String = "1280x720x24",
        shmDir: File? = null
    ): List<String> {
        val canonicalMiniRoot = miniLibsDir.canonicalFile
        val miniRootPrefix = canonicalMiniRoot.path.trimEnd(File.separatorChar)
        val boundGuestTargets = HashSet<String>()
        val effectiveMappings = ProotGuestLayoutConfig.DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS +
            miniLibsBindMappings +
            ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS

        return buildList {
            add(prootBinary.canonicalFile.absolutePath)
            add("-0")
            add("--link2symlink")
            add("-r")
            add(guestLayout.guestRoot)
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestTmpDir}")
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestXkbVarDir}")
            if (shmDir != null) {
                add("-b")
                add("${shmDir.canonicalFile.absolutePath}:${guestLayout.guestShmDir}")
            }
            for (mapping in effectiveMappings) {
                val relSource = mapping.relativeSource.trim().trimStart('/')
                val guestTarget = mapping.guestTarget.trim()
                if (relSource.isEmpty() || !guestTarget.startsWith("/") || guestTarget in boundGuestTargets) {
                    continue
                }
                val hostCandidate = File(canonicalMiniRoot, relSource)
                if (!hostCandidate.exists()) continue
                val canonicalHost = hostCandidate.canonicalFile
                if (canonicalHost.path != miniRootPrefix &&
                    !canonicalHost.path.startsWith(miniRootPrefix + File.separatorChar)
                ) {
                    continue
                }
                add("-b")
                add("${canonicalHost.absolutePath}:$guestTarget")
                boundGuestTargets += guestTarget
            }
            add("-w")
            add(guestLayout.guestTmpDir)
            add("/bin/sh")
            add("-c")
            add("export LD_LIBRARY_PATH=${guestLayout.guestLinkerLibraryPath}; exec ${guestLayout.guestXvfbBinPath} \"\$@\"")
            add("--")
            add(guestLayout.guestDisplay)
            add("-screen")
            add("0")
            add(screenSpec)
            if (shmDir != null) {
                add("-fbdir")
                add(guestLayout.guestShmDir)
            }
            add("-xkbdir")
            add(guestLayout.guestXkbDir)
            add("-nolisten")
            add("tcp")
            add("-ac")
        }
    }

    /**
     * Constructs the `proot`-wrapped `/wine/bin/wineserver -k` teardown command (never using `killall`).
     */
    fun buildProotWineserverKillArgv(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        x11TmpDir: File,
        shmDir: File?,
        miniLibsDir: File?,
        miniLibsBindMappings: List<ProotBindMapping> = ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig()
    ): List<String> {
        val wineRootCanonical = wineLayout.runtimeRoot.canonicalFile.absolutePath
        return buildList {
            add(prootBinary.canonicalFile.absolutePath)
            add("-0")
            add("--link2symlink")
            add("-r")
            add(guestLayout.guestRoot)
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestTmpDir}")
            if (shmDir != null) {
                add("-b")
                add("${shmDir.canonicalFile.absolutePath}:${guestLayout.guestShmDir}")
            }
            add("-b")
            add("$wineRootCanonical:${guestLayout.guestWineRootDir}")
            if (miniLibsDir != null && miniLibsDir.isDirectory) {
                val canonicalMiniRoot = miniLibsDir.canonicalFile
                val miniRootPrefix = canonicalMiniRoot.path.trimEnd(File.separatorChar)
                val boundGuestTargets = HashSet<String>()
                val effectiveMappings = ProotGuestLayoutConfig.DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS +
                    miniLibsBindMappings +
                    ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS
                for (mapping in effectiveMappings) {
                    val relSource = mapping.relativeSource.trim().trimStart('/')
                    val guestTarget = mapping.guestTarget.trim()
                    if (relSource.isEmpty() || !guestTarget.startsWith("/") || guestTarget in boundGuestTargets) {
                        continue
                    }
                    val hostCandidate = File(canonicalMiniRoot, relSource)
                    if (!hostCandidate.exists()) continue
                    val canonicalHost = hostCandidate.canonicalFile
                    if (canonicalHost.path != miniRootPrefix &&
                        !canonicalHost.path.startsWith(miniRootPrefix + File.separatorChar)
                    ) {
                        continue
                    }
                    add("-b")
                    add("${canonicalHost.absolutePath}:$guestTarget")
                    boundGuestTargets += guestTarget
                }
            }
            add("-b")
            add("${winePrefixDir.canonicalFile.absolutePath}:${guestLayout.guestWinePrefixDir}")
            add("-w")
            add(guestLayout.guestTmpDir)
            add("/bin/sh")
            add("-c")
            add("export LD_LIBRARY_PATH=${guestLayout.guestLinkerLibraryPath}; exec ${guestLayout.guestWineserverBinPath} -k")
        }
    }

    /**
     * Constructs the `proot`-wrapped foreground `wineserver -f -p` command
     * reusing the exact same bind mount table as Wine (`/tmp`, `/var/lib/xkb`, `/dev/shm`,
     * `/dev/kgsl-3d0`, `/wine`, `mini-libs`, `/root/.wine`, `/game`).
     */
    fun buildProotWineserverDebugArgv(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        gameRootDir: File,
        x11TmpDir: File,
        shmDir: File?,
        miniLibsDir: File?,
        miniLibsBindMappings: List<ProotBindMapping> = ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
        kgslDeviceFile: File = File("/dev/kgsl-3d0"),
        ionDeviceFile: File = File("/dev/ion"),
        dmaHeapDir: File = File("/dev/dma_heap")
    ): List<String> {
        val canonicalGameRoot = gameRootDir.canonicalFile
        val wineRootCanonical = wineLayout.runtimeRoot.canonicalFile.absolutePath
        val wineBinCanonical = wineLayout.wineBinary.canonicalFile.absolutePath

        return buildList {
            add(prootBinary.canonicalFile.absolutePath)
            add("-0")
            add("--link2symlink")
            add("-r")
            add(guestLayout.guestRoot)
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestTmpDir}")
            add("-b")
            add("${x11TmpDir.canonicalFile.absolutePath}:${guestLayout.guestXkbVarDir}")
            if (shmDir != null) {
                add("-b")
                add("${shmDir.canonicalFile.absolutePath}:${guestLayout.guestShmDir}")
            }
            if (kgslDeviceFile.exists()) {
                val kgslPath = kgslDeviceFile.canonicalFile.absolutePath
                add("-b")
                add("$kgslPath:/dev/kgsl-3d0")
            }
            if (ionDeviceFile.exists()) {
                val ionPath = ionDeviceFile.canonicalFile.absolutePath
                add("-b")
                add("$ionPath:/dev/ion")
            }
            if (dmaHeapDir.exists()) {
                val dmaHeapPath = dmaHeapDir.canonicalFile.absolutePath
                add("-b")
                add("$dmaHeapPath:/dev/dma_heap")
            }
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
            val wineShareDir = listOf(
                File(wineLayout.runtimeRoot, "share/wine"),
                File(wineLayout.runtimeRoot, "usr/share/wine")
            ).firstOrNull { it.isDirectory }
            if (wineShareDir != null) {
                add("-b")
                add("${wineShareDir.canonicalFile.absolutePath}:${guestLayout.guestWineShareDir}")
            }
            if (miniLibsDir != null && miniLibsDir.isDirectory) {
                val canonicalMiniRoot = miniLibsDir.canonicalFile
                val miniRootPrefix = canonicalMiniRoot.path.trimEnd(File.separatorChar)
                val boundGuestTargets = HashSet<String>()
                val effectiveMappings = ProotGuestLayoutConfig.DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS +
                    miniLibsBindMappings +
                    ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS
                for (mapping in effectiveMappings) {
                    val relSource = mapping.relativeSource.trim().trimStart('/')
                    val guestTarget = mapping.guestTarget.trim()
                    if (relSource.isEmpty() || !guestTarget.startsWith("/") || guestTarget in boundGuestTargets) {
                        continue
                    }
                    val hostCandidate = File(canonicalMiniRoot, relSource)
                    if (!hostCandidate.exists()) continue
                    val canonicalHost = hostCandidate.canonicalFile
                    if (canonicalHost.path != miniRootPrefix &&
                        !canonicalHost.path.startsWith(miniRootPrefix + File.separatorChar)
                    ) {
                        continue
                    }
                    add("-b")
                    add("${canonicalHost.absolutePath}:$guestTarget")
                    boundGuestTargets += guestTarget
                }
            }
            add("-b")
            add("${winePrefixDir.canonicalFile.absolutePath}:${guestLayout.guestWinePrefixDir}")
            add("-b")
            add("${canonicalGameRoot.absolutePath}:${guestLayout.guestGameDir}")
            add("-w")
            add(guestLayout.guestGameDir)
            add("/bin/sh")
            add("-c")
            add("export LD_LIBRARY_PATH=${guestLayout.guestLinkerLibraryPath}; exec ${guestLayout.guestWineserverBinPath} -f -p")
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
            redirectErrorStream(false)
            val procEnv = environment()
            procEnv.clear()
            procEnv.putAll(env)
        }.start()
    },
    private val requireProotWrapper: Boolean = false,
    private val guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
    private val kgslDeviceFile: File = File("/dev/kgsl-3d0"),
    private val ionDeviceFile: File = File("/dev/ion"),
    private val dmaHeapDir: File = File("/dev/dma_heap"),
    private val manageXvfb: Boolean = true,
    private val xvfbReadyTimeoutMs: Long = XVFB_READY_TIMEOUT_MS,
    private val xvfbPollIntervalMs: Long = XVFB_POLL_INTERVAL_MS,
    private val manageForegroundWineserver: Boolean = true,
    private val wineserverReadyTimeoutMs: Long = WINESERVER_READY_TIMEOUT_MS,
    private val wineserverPollIntervalMs: Long = WINESERVER_POLL_INTERVAL_MS,
    private val manageWinebootInit: Boolean = true,
    private val winebootTimeoutMs: Long = WINEBOOT_INIT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : GameRuntimeBackend {

    override val backendId: String = BACKEND_ID
    override val displayName: String = "FEX + Wine + DXVK 运行时"
    override val priority: Int = BACKEND_PRIORITY

    private val activeProcess = AtomicReference<Process?>(null)
    private val activeXvfbProcess = AtomicReference<Process?>(null)
    private val activeWineserverProcess = AtomicReference<Process?>(null)
    private val activeDisplayDescriptor = AtomicReference<RuntimeDisplayDescriptor?>(null)
    private val stopRequested = AtomicBoolean(false)

    override fun isAvailable(): Boolean =
        WineRuntimeExtractor.hasWineAsset(
            depsWineDir = pathProvider.depsWineDir,
            wineRuntimeDir = pathProvider.wineRuntimeDir,
            nativeLibraryDir = pathProvider.nativeLibraryDir
        )

    override fun isRunning(): Boolean = activeProcess.get() != null

    override fun currentDisplayDescriptor(): RuntimeDisplayDescriptor? = activeDisplayDescriptor.get()

    override fun stop(): Boolean {
        val proc = activeProcess.get()
        val wineserver = activeWineserverProcess.getAndSet(null)
        val xvfb = activeXvfbProcess.getAndSet(null)
        activeDisplayDescriptor.set(null)
        if (proc == null && wineserver == null && xvfb == null) return false
        stopRequested.set(true)
        if (wineserver != null) {
            terminateProcessGracefully(wineserver)
        }
        if (xvfb != null) {
            terminateProcessGracefully(xvfb)
        }
        if (proc == null) return true
        return terminateProcessGracefully(proc)
    }

    private fun terminateProcessGracefully(proc: Process): Boolean {
        return try {
            proc.destroy()
            val exited = proc.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)
            if (!exited) {
                proc.destroyForcibly()
            }
            true
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Error stopping managed process", t)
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
        val probeMode = (request.envOverrides[ENV_WINE_PROBE]
            ?: config.extraEnv[ENV_WINE_PROBE])
            ?.trim()
            ?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it == WINE_PROBE_CMD || it == WINE_PROBE_NOTEPAD }

        val probeArgs: List<String>? = when (probeMode) {
            WINE_PROBE_CMD -> listOf("cmd", "/c", "echo AICL_WINE_CMD_PROBE_OK & ver")
            WINE_PROBE_NOTEPAD -> listOf("notepad")
            else -> null
        }

        val resolvedPaths = if (probeMode != null) {
            val probeWorkDir = request.gameRootDir.takeIf { it.isDirectory }
                ?: pathProvider.gamesDir
            request.onLog("[PROBE] 启用 Wine 探针模式: $probeMode (args=${probeArgs?.joinToString(" ")})")
            ResolvedGameLaunchPaths(
                gameRootDir = probeWorkDir.canonicalFile,
                executableFile = probeWorkDir.canonicalFile
            )
        } else {
            try {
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

        val miniLibsManifest = MiniLibsManifest.load(
            overrideFile = pathProvider.miniLibsManifestFile,
            assetOpener = pathProvider::openBundledAsset
        )
        val effectiveGuestLayout = guestLayout.copy(
            guestMiniLibsDir = miniLibsManifest.guestMiniLibsDir,
            guestVkIcdPath = miniLibsManifest.guestVkIcdPath,
            guestXvfbBinPath = miniLibsManifest.guestXvfbBinPath,
            guestLibBindMappings = miniLibsManifest.guestLibBindMappings
        )
        val x11TmpDir = if (useProot) {
            try {
                pathProvider.x11TmpDir
            } catch (t: Throwable) {
                val msg = "无法创建 X11 临时目录: ${t.message}"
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
        val shmDir = if (useProot) {
            try {
                pathProvider.shmDir
            } catch (t: Throwable) {
                val msg = "无法创建共享内存临时目录: ${t.message}"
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
        val miniLibsDir = ensureMiniLibsReady(
            manifest = miniLibsManifest,
            onLog = request.onLog
        )
        val hasKgsl = kgslDeviceFile.exists()
        val hasLvpIcd = miniLibsDir != null && File(miniLibsDir, "share/vulkan/icd.d/lvp_icd.aarch64.json").isFile
        val resolvedGuestLayout = if (hasKgsl) {
            request.onLog("[VULKAN] 检测到 ${kgslDeviceFile.path}，使用 Turnip KGSL Vulkan ICD (${effectiveGuestLayout.guestVkIcdPath})")
            effectiveGuestLayout
        } else if (hasLvpIcd) {
            request.onLog("[VULKAN] 未检测到 ${kgslDeviceFile.path}，自动切换至 Mesa Lavapipe Vulkan ICD (${ProotGuestLayoutConfig.DEFAULT_GUEST_LVP_VK_ICD_PATH})")
            effectiveGuestLayout.copy(guestVkIcdPath = ProotGuestLayoutConfig.DEFAULT_GUEST_LVP_VK_ICD_PATH)
        } else {
            request.onLog("[VULKAN] 未检测到 ${kgslDeviceFile.path} 且未找到 Lavapipe ICD，保留默认 ${effectiveGuestLayout.guestVkIcdPath}")
            effectiveGuestLayout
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
                miniLibsDir = miniLibsDir,
                guestLayout = resolvedGuestLayout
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
                "WINELOADER=${builtEnv.env["WINELOADER"]}, " +
                "DISPLAY=${builtEnv.env["DISPLAY"] ?: "<none>"}, " +
                "VK_ICD_FILENAMES=${builtEnv.env["VK_ICD_FILENAMES"] ?: "<none>"}, " +
                "PROOT_TMP_DIR=${builtEnv.env["PROOT_TMP_DIR"] ?: "<none>"}, " +
                "FEX_TSOENABLED=${builtEnv.env["FEX_TSOENABLED"]}, " +
                "FEX_X87REDUCEDPRECISION=${builtEnv.env["FEX_X87REDUCEDPRECISION"]}, " +
                "WINEDEBUG=${builtEnv.env["WINEDEBUG"]}, " +
                "DXVK_HUD=${builtEnv.env["DXVK_HUD"]}, " +
                "WINEDLLOVERRIDES=${builtEnv.env["WINEDLLOVERRIDES"]}, " +
                "FEX_ROOTFS=${builtEnv.env["FEX_ROOTFS"] ?: "<skipped>"}"
        )

        val needsPrefixInit = useProot &&
            manageWinebootInit &&
            probeArgs == null &&
            !File(winePrefixDir, WINEPREFIX_INIT_MARKER_NAME).isFile
        val command = if (useProot) {
            GamePathValidator.buildProotWrappedArgv(
                prootBinary = prootExecs.proot!!,
                wineLayout = wineLayout,
                winePrefixDir = winePrefixDir,
                gameRootDir = resolvedPaths.gameRootDir,
                executableFile = if (probeArgs != null) null else resolvedPaths.executableFile,
                prootTmpDir = prootTmpDir!!,
                miniLibsDir = miniLibsDir,
                miniLibsBindMappings = resolvedGuestLayout.guestLibBindMappings,
                guestLayout = resolvedGuestLayout,
                wineExtraArgs = probeArgs,
                x11TmpDir = x11TmpDir!!,
                shmDir = shmDir,
                kgslDeviceFile = kgslDeviceFile,
                ionDeviceFile = ionDeviceFile,
                dmaHeapDir = dmaHeapDir
            )
        } else if (probeArgs != null) {
            listOf(wineLayout.wineBinary.canonicalFile.absolutePath) + probeArgs
        } else {
            GamePathValidator.buildIndependentArgv(
                wineBinary = wineLayout.wineBinary,
                executableFile = resolvedPaths.executableFile
            )
        }
        request.onLog("[LAUNCH] ${GamePathValidator.formatEscapedCommandForLog(command)}")

        var process: Process? = null
        var xvfbProcess: Process? = null
        var xvfbStderrThread: Thread? = null
        var wineserverProcess: Process? = null
        var wineserverStdoutThread: Thread? = null
        var wineserverStderrThread: Thread? = null
        val wineserverDiagLines = java.util.Collections.synchronizedList(mutableListOf<String>())
        var stdoutThread: Thread? = null
        var stderrThread: Thread? = null
        val stderrPermissionDenied = AtomicBoolean(false)
        val traceServerMsgCount = AtomicInteger(0)
        val desktopQueueSpamCount = AtomicInteger(0)
        val priorityDiagCount = AtomicInteger(0)
        val loadDllOverflowNotified = AtomicBoolean(false)

        val launchEnv = builtEnv.env.filterKeys { key ->
            key != "LD_PRELOAD" && !(useProot && key == "LD_LIBRARY_PATH")
        }
        try {
            if (useProot && shmDir != null) {
                ensureShmDir0777(shmDir, request.onLog)
            }
            // Step 1 (STRICT ORDER): Before Xvfb/wineserver ever start, clean & prepare winePrefixDir (if uninitialized) and clean .wine-0
            if (needsPrefixInit) {
                prepareFreshWinePrefixDir(winePrefixDir, request.onLog)
            }
            if (useProot && x11TmpDir != null) {
                cleanStaleWineServerLockDirs(x11TmpDir, request.onLog)
            }
            if (useProot && manageXvfb && x11TmpDir != null && miniLibsDir != null) {
                cleanStaleX11LockFiles(x11TmpDir, request.onLog)
                if (shmDir != null) {
                    val staleFbFile = File(shmDir, effectiveGuestLayout.guestXvfbScreenFileName)
                    if (staleFbFile.exists() && !staleFbFile.delete()) {
                        AppLogger.w(TAG, "Unable to delete stale Xvfb framebuffer file: ${staleFbFile.absolutePath}")
                    }
                }
                val xvfbHostBin = File(miniLibsDir, "bin/Xvfb")
                if (xvfbHostBin.isFile) {
                    val xvfbCmd = GamePathValidator.buildProotXvfbArgv(
                        prootBinary = prootExecs.proot!!,
                        x11TmpDir = x11TmpDir,
                        miniLibsDir = miniLibsDir,
                        miniLibsBindMappings = effectiveGuestLayout.guestLibBindMappings,
                        guestLayout = effectiveGuestLayout,
                        shmDir = shmDir
                    )
                    request.onLog("[X11] 启动独立 Xvfb: ${GamePathValidator.formatEscapedCommandForLog(xvfbCmd)}")
                    val startedXvfb = processFactory(xvfbCmd, x11TmpDir, launchEnv)
                    xvfbProcess = startedXvfb
                    activeXvfbProcess.set(startedXvfb)
                    val xvfbStderrLines = java.util.Collections.synchronizedList(mutableListOf<String>())
                    xvfbStderrThread = Thread({
                        try {
                            BufferedReader(InputStreamReader(startedXvfb.errorStream, StandardCharsets.UTF_8)).use { reader ->
                                var line = reader.readLine()
                                while (line != null) {
                                    if (xvfbStderrLines.size < 40) {
                                        xvfbStderrLines.add(line)
                                    }
                                    request.onLog("[X11] $line")
                                    line = reader.readLine()
                                }
                            }
                        } catch (t: Throwable) {
                            AppLogger.w(TAG, "Error draining Xvfb stderr", t)
                        }
                    }, "aicl-xvfb-stderr").apply {
                        isDaemon = true
                        start()
                    }
                    val socketReady = waitForX11SocketReady(
                        x11TmpDir = x11TmpDir,
                        xvfbProcess = startedXvfb,
                        timeoutMs = xvfbReadyTimeoutMs,
                        pollIntervalMs = xvfbPollIntervalMs
                    )
                    if (socketReady) {
                        request.onLog("[X11] Xvfb ${effectiveGuestLayout.guestDisplay} 已就绪 (/tmp/.X11-unix/X0)")
                    } else {
                        terminateProcessGracefully(startedXvfb)
                        activeXvfbProcess.compareAndSet(startedXvfb, null)
                        xvfbProcess = null
                        xvfbStderrThread.join(300L)
                        val stderrSnippet = synchronized(xvfbStderrLines) {
                            xvfbStderrLines.joinToString(" | ").trim()
                        }
                        val failMsg = if (stderrSnippet.isNotEmpty()) {
                            "$XVFB_START_FAILED_MESSAGE: $stderrSnippet"
                        } else {
                            XVFB_START_FAILED_MESSAGE
                        }
                        AppLogger.e(TAG, failMsg)
                        request.onLog("[ERROR] $failMsg")
                        return@withContext RuntimeLaunchResult(
                            success = false,
                            backendId = backendId,
                            message = failMsg,
                            isPlaceholder = false,
                            errorCode = ERROR_CODE_XVFB_START_FAILED
                        )
                    }
                }
            }
            if (useProot && manageForegroundWineserver && x11TmpDir != null && prootTmpDir != null) {
                val wineserverCmd = GamePathValidator.buildProotWineserverDebugArgv(
                    prootBinary = prootExecs.proot!!,
                    wineLayout = wineLayout,
                    winePrefixDir = winePrefixDir,
                    gameRootDir = resolvedPaths.gameRootDir,
                    x11TmpDir = x11TmpDir,
                    shmDir = shmDir,
                    miniLibsDir = miniLibsDir,
                    miniLibsBindMappings = effectiveGuestLayout.guestLibBindMappings,
                    guestLayout = effectiveGuestLayout,
                    kgslDeviceFile = kgslDeviceFile
                )
                request.onLog("[WINESERVER] 启动前台服务: ${GamePathValidator.formatEscapedCommandForLog(wineserverCmd)}")
                val startedWineserver = processFactory(wineserverCmd, x11TmpDir, launchEnv)
                wineserverProcess = startedWineserver
                activeWineserverProcess.set(startedWineserver)
                val handleWineserverLine: (String) -> Unit = { line ->
                    synchronized(wineserverDiagLines) {
                        if (wineserverDiagLines.size < 40) {
                            wineserverDiagLines.add(line)
                        }
                    }
                }
                wineserverStdoutThread = Thread({
                    try {
                        BufferedReader(InputStreamReader(startedWineserver.inputStream, StandardCharsets.UTF_8)).use { reader ->
                            var line = reader.readLine()
                            while (line != null) {
                                handleWineserverLine(line)
                                line = reader.readLine()
                            }
                        }
                    } catch (t: Throwable) {
                        AppLogger.w(TAG, "Error draining wineserver stdout", t)
                    }
                }, "aicl-wineserver-stdout").apply {
                    isDaemon = true
                    start()
                }
                wineserverStderrThread = Thread({
                    try {
                        BufferedReader(InputStreamReader(startedWineserver.errorStream, StandardCharsets.UTF_8)).use { reader ->
                            var line = reader.readLine()
                            while (line != null) {
                                handleWineserverLine(line)
                                line = reader.readLine()
                            }
                        }
                    } catch (t: Throwable) {
                        AppLogger.w(TAG, "Error draining wineserver stderr", t)
                    }
                }, "aicl-wineserver-stderr").apply {
                    isDaemon = true
                    start()
                }
                val wsSocket = waitForWineserverSocketReady(
                    x11TmpDir = x11TmpDir,
                    wineserverProcess = startedWineserver,
                    timeoutMs = wineserverReadyTimeoutMs,
                    pollIntervalMs = wineserverPollIntervalMs
                )
                if (wsSocket != null) {
                    request.onLog("[WINESERVER] 服务 Socket 已就绪: ${wsSocket.absolutePath}")
                } else {
                    terminateProcessGracefully(startedWineserver)
                    activeWineserverProcess.compareAndSet(startedWineserver, null)
                    wineserverProcess = null
                    wineserverStdoutThread.join(300L)
                    wineserverStderrThread.join(300L)
                    val diagSnippet = synchronized(wineserverDiagLines) {
                        wineserverDiagLines.joinToString(" | ").trim()
                    }
                    val failMsg = if (diagSnippet.isNotEmpty()) {
                        "$WINESERVER_START_FAILED_MESSAGE: $diagSnippet"
                    } else {
                        WINESERVER_START_FAILED_MESSAGE
                    }
                    AppLogger.e(TAG, failMsg)
                    request.onLog("[ERROR] $failMsg")
                    return@withContext RuntimeLaunchResult(
                        success = false,
                        backendId = backendId,
                        message = failMsg,
                        isPlaceholder = false,
                        errorCode = ERROR_CODE_WINESERVER_START_FAILED
                    )
                }
            }
            // Step 4: If uninitialized, run wineboot -u in /root/.wine with WINEDLLOVERRIDES=mscoree,mshtml=d; fail fast on non-zero exit
            if (useProot && manageWinebootInit && probeArgs == null && prootTmpDir != null && x11TmpDir != null) {
                val winebootErr = runFirstTimeWinebootIfNeeded(
                    prootBinary = prootExecs.proot!!,
                    wineLayout = wineLayout,
                    winePrefixDir = winePrefixDir,
                    gameRootDir = resolvedPaths.gameRootDir,
                    prootTmpDir = prootTmpDir,
                    x11TmpDir = x11TmpDir,
                    shmDir = shmDir,
                    miniLibsDir = miniLibsDir,
                    guestLayout = effectiveGuestLayout,
                    launchEnv = launchEnv,
                    onLog = request.onLog
                )
                if (winebootErr != null) {
                    AppLogger.e(TAG, winebootErr)
                    request.onLog("[ERROR] $winebootErr")
                    return@withContext RuntimeLaunchResult(
                        success = false,
                        backendId = backendId,
                        message = winebootErr,
                        isPlaceholder = false,
                        errorCode = ERROR_CODE_WINEBOOT_FAILED
                    )
                }
            }
            // Step 5: Mount DXVK d3d11.dll/dxgi.dll directly into unified winePrefixDir/drive_c/windows/system32/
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
            // Step 6: Launch target game
            request.onLog("[GAME] 启动目标游戏进程: exe=${resolvedPaths.executableFile.name}, vkIcd=${launchEnv["VK_ICD_FILENAMES"] ?: "<none>"}")
            process = processFactory(command, resolvedPaths.gameRootDir, launchEnv)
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
                            if (isDesktopQueueSpamLine(line)) {
                                val spamCount = desktopQueueSpamCount.incrementAndGet()
                                if (spamCount <= MAX_DESKTOP_QUEUE_SPAM_LINES) {
                                    request.onLog("[ERR] $line")
                                } else if (spamCount == MAX_DESKTOP_QUEUE_SPAM_LINES + 1) {
                                    request.onLog("[WARN] get_server_queue_handle/get_desktop_window 重复刷屏已超过 $MAX_DESKTOP_QUEUE_SPAM_LINES 条，后续同类日志已去重限流防淹没")
                                }
                            } else if (isCrashOrFatalStderrLine(line)) {
                                AppLogger.e(TAG, "[STDERR_CRASH] $line")
                                request.onLog("[ERR][CRASH] $line")
                            } else if (isPriorityX11OrLoadDllLine(line)) {
                                val pCount = priorityDiagCount.incrementAndGet()
                                val isNoisyLoadDllTrace = line.contains("trace:loaddll", ignoreCase = true) &&
                                    !line.contains("x11drv", ignoreCase = true) &&
                                    !line.contains("nodrv", ignoreCase = true) &&
                                    !line.contains("failed", ignoreCase = true)
                                if (pCount <= MAX_PRIORITY_DIAG_LINES || !isNoisyLoadDllTrace) {
                                    request.onLog("[ERR] $line")
                                } else if (loadDllOverflowNotified.compareAndSet(false, true)) {
                                    request.onLog("[WARN] x11drv/loaddll/nodrv/failed 优先诊断日志已保留前 $MAX_PRIORITY_DIAG_LINES 行，后续常规 trace:loaddll 已限流")
                                }
                            } else if (isHighFreqServerOrMsgTrace(line)) {
                                val count = traceServerMsgCount.incrementAndGet()
                                if (count <= MAX_TRACE_SERVER_MSG_LINES) {
                                    request.onLog("[ERR] $line")
                                } else if (count == MAX_TRACE_SERVER_MSG_LINES + 1) {
                                    request.onLog("[WARN] trace:server/trace:msg 高频日志已超过 $MAX_TRACE_SERVER_MSG_LINES 行，后续同类 trace 已限流（完整保留 err: 与 [WINESERVER] 输出）")
                                }
                            } else {
                                request.onLog("[ERR] $line")
                            }
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Error draining game stderr", t)
                    request.onLog("[ERR] stderr 读取异常: ${t.message ?: t.javaClass.simpleName}")
                }
            }, "fex-wine-stderr").apply { isDaemon = true }

            stdoutThread.start()
            stderrThread.start()
            val fbFile = shmDir?.let { File(it, resolvedGuestLayout.guestXvfbScreenFileName) }
            val activeDescriptor = RuntimeDisplayDescriptor(
                kind = RuntimeDisplayDescriptor.KIND_XVFB_FBDIR,
                framebufferFile = fbFile,
                isActive = true,
                winePrefixDir = winePrefixDir
            )
            activeDisplayDescriptor.set(activeDescriptor)
            request.onDisplayStateChanged(activeDescriptor)
            request.onLog("[X11] 共享内存直显帧缓冲路径: ${fbFile?.absolutePath ?: "<none>"}")
            request.onLog("[GAME] 主进程已拉起，正在捕获 stdout/stderr...")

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
            activeWineserverProcess.compareAndSet(wineserverProcess, null)
            activeXvfbProcess.compareAndSet(xvfbProcess, null)
            val fbFile = shmDir?.let { File(it, resolvedGuestLayout.guestXvfbScreenFileName) }
            activeDisplayDescriptor.set(null)
            request.onDisplayStateChanged(
                RuntimeDisplayDescriptor(
                    kind = RuntimeDisplayDescriptor.KIND_XVFB_FBDIR,
                    framebufferFile = fbFile,
                    isActive = false,
                    winePrefixDir = winePrefixDir
                )
            )
            if (useProot && process != null && x11TmpDir != null) {
                shutdownWineserverViaProot(
                    prootBinary = prootExecs.proot!!,
                    wineLayout = wineLayout,
                    winePrefixDir = winePrefixDir,
                    x11TmpDir = x11TmpDir,
                    shmDir = shmDir,
                    miniLibsDir = miniLibsDir,
                    guestLayout = effectiveGuestLayout,
                    launchEnv = launchEnv,
                    onLog = request.onLog
                )
            }
            if (wineserverProcess != null) {
                val wsExitedAbnormally = !wineserverProcess.isAlive &&
                    runCatching { wineserverProcess.exitValue() != 0 }.getOrDefault(false)
                terminateProcessGracefully(wineserverProcess)
                runCatching { wineserverProcess.inputStream.close() }
                runCatching { wineserverProcess.errorStream.close() }
                runCatching { wineserverProcess.outputStream.close() }
                wineserverStdoutThread?.join(500L)
                wineserverStderrThread?.join(500L)
                if (wsExitedAbnormally) {
                    val wsExitCode = runCatching { wineserverProcess.exitValue() }.getOrDefault(-1)
                    val diagSnippet = synchronized(wineserverDiagLines) {
                        wineserverDiagLines.joinToString(" | ").trim()
                    }
                    val wsErrMsg = if (diagSnippet.isNotEmpty()) {
                        "[WINESERVER][ERR] 前台服务异常退出 (exitCode=$wsExitCode): $diagSnippet"
                    } else {
                        "[WINESERVER][ERR] 前台服务异常退出 (exitCode=$wsExitCode)"
                    }
                    AppLogger.e(TAG, wsErrMsg)
                    request.onLog(wsErrMsg)
                }
            }
            if (xvfbProcess != null) {
                terminateProcessGracefully(xvfbProcess)
                runCatching { xvfbProcess.inputStream.close() }
                runCatching { xvfbProcess.errorStream.close() }
                runCatching { xvfbProcess.outputStream.close() }
                xvfbStderrThread?.join(500L)
            }
            if (x11TmpDir != null) {
                cleanStaleX11LockFiles(x11TmpDir) {}
                cleanStaleWineServerLockDirs(x11TmpDir) {}
            }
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

    private fun runFirstTimeWinebootIfNeeded(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        gameRootDir: File,
        prootTmpDir: File,
        x11TmpDir: File,
        shmDir: File?,
        miniLibsDir: File?,
        guestLayout: ProotGuestLayoutConfig,
        launchEnv: Map<String, String>,
        onLog: (String) -> Unit
    ): String? {
        val initMarker = File(winePrefixDir, WINEPREFIX_INIT_MARKER_NAME)
        if (initMarker.isFile) {
            onLog("[WINEBOOT] 检测到已完成初始化标记 (${initMarker.name})，跳过 wineboot -u")
            return null
        }
        // NOTE: Residual winePrefixDir cleanup & dosdevices symlink creation MUST already have happened BEFORE wineserver started.
        val winebootCmd = GamePathValidator.buildProotWrappedArgv(
            prootBinary = prootBinary,
            wineLayout = wineLayout,
            winePrefixDir = winePrefixDir,
            gameRootDir = gameRootDir,
            executableFile = null,
            prootTmpDir = prootTmpDir,
            miniLibsDir = miniLibsDir,
            miniLibsBindMappings = guestLayout.guestLibBindMappings,
            guestLayout = guestLayout,
            wineExtraArgs = listOf("wineboot", "-u"),
            x11TmpDir = x11TmpDir,
            shmDir = shmDir,
            kgslDeviceFile = kgslDeviceFile,
            guestWorkDir = guestLayout.guestWinePrefixDir
        )
        val winebootEnv = LinkedHashMap(launchEnv).apply {
            put("WINEDLLOVERRIDES", WINEBOOT_DLL_OVERRIDES)
        }
        val bootDisplay = winebootEnv["DISPLAY"] ?: guestLayout.guestDisplay
        onLog("[WINEBOOT] 首次初始化 WINEPREFIX (cwd=${guestLayout.guestWinePrefixDir}, DISPLAY=$bootDisplay, WINEDLLOVERRIDES=$WINEBOOT_DLL_OVERRIDES, timeout=${winebootTimeoutMs}ms): ${GamePathValidator.formatEscapedCommandForLog(winebootCmd)}")
        var bootProc: Process? = null
        var bootOutThread: Thread? = null
        var bootErrThread: Thread? = null
        val bootErrLines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val bootLoggedLines = AtomicInteger(0)
        val emitBootLine: (String, String) -> Unit = { prefix, line ->
            val count = bootLoggedLines.incrementAndGet()
            if (count <= MAX_WINEBOOT_LOG_LINES) {
                onLog("$prefix $line")
            } else if (count == MAX_WINEBOOT_LOG_LINES + 1) {
                onLog("[WARN] [WINEBOOT] 日志已超过 $MAX_WINEBOOT_LOG_LINES 行，后续输出已限流防刷屏")
            }
        }
        try {
            bootProc = processFactory(winebootCmd, winePrefixDir, winebootEnv)
            val proc = bootProc
            bootOutThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            emitBootLine("[WINEBOOT][OUT]", line)
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Error draining wineboot stdout", t)
                }
            }, "aicl-wineboot-stdout").apply {
                isDaemon = true
                start()
            }
            bootErrThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            synchronized(bootErrLines) {
                                if (bootErrLines.size < 20) bootErrLines.add(line)
                            }
                            emitBootLine("[WINEBOOT][ERR]", line)
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Error draining wineboot stderr", t)
                }
            }, "aicl-wineboot-stderr").apply {
                isDaemon = true
                start()
            }
            val deadlineMs = System.currentTimeMillis() + winebootTimeoutMs
            var exitedNaturally = false
            var completedByArtifacts = false
            while (System.currentTimeMillis() < deadlineMs) {
                if (proc.waitFor(250L, TimeUnit.MILLISECONDS)) {
                    exitedNaturally = true
                    break
                }
                if (hasCompletedWinePrefixInit(winePrefixDir)) {
                    Thread.sleep(500L)
                    completedByArtifacts = true
                    break
                }
            }
            if (!exitedNaturally) {
                terminateProcessGracefully(proc)
                bootOutThread.join(500L)
                bootErrThread.join(500L)
                logWinePrefixRootListing(winePrefixDir, onLog)
                if (completedByArtifacts) {
                    initMarker.writeText("initialized_at=${System.currentTimeMillis()}\n", StandardCharsets.UTF_8)
                    onLog("[WINEBOOT] 检测到 .update-timestamp 与 system.reg 已生成，WINEPREFIX 初始化完成，已写入标记 ${initMarker.name}")
                    return null
                }
                return "WINEPREFIX 初始化失败: wineboot -u 超时 (${winebootTimeoutMs}ms)"
            }
            bootOutThread.join(500L)
            bootErrThread.join(500L)
            logWinePrefixRootListing(winePrefixDir, onLog)
            val exitCode = proc.exitValue()
            val system32Ready = hasGeneratedSystem32Dir(winePrefixDir)
            if (exitCode == 0 && system32Ready) {
                initMarker.writeText("initialized_at=${System.currentTimeMillis()}\n", StandardCharsets.UTF_8)
                onLog("[WINEBOOT] WINEPREFIX 初始化完成 (C:\\windows\\system32 已就绪)，已写入标记 ${initMarker.name}")
                return null
            }
            val diag = synchronized(bootErrLines) { bootErrLines.joinToString(" | ").trim() }
            return if (exitCode != 0) {
                if (diag.isNotEmpty()) {
                    "WINEPREFIX 初始化失败: wineboot -u 退出码=$exitCode ($diag)"
                } else {
                    "WINEPREFIX 初始化失败: wineboot -u 退出码=$exitCode"
                }
            } else {
                "WINEPREFIX 初始化失败: wineboot -u 返回 0 但未检测到 C:\\windows\\system32"
            }
        } catch (t: Throwable) {
            AppLogger.e(TAG, "wineboot -u failed", t)
            bootProc?.let(::terminateProcessGracefully)
            return "WINEPREFIX 初始化失败: wineboot -u 执行异常 (${t.message ?: t.javaClass.simpleName})"
        } finally {
            runCatching { bootProc?.inputStream?.close() }
            runCatching { bootProc?.errorStream?.close() }
            runCatching { bootProc?.outputStream?.close() }
            bootOutThread?.join(300L)
            bootErrThread?.join(300L)
        }
    }

    private fun hasCompletedWinePrefixInit(prefixDir: File): Boolean {
        val updateTs = File(prefixDir, ".update-timestamp")
        val systemReg = File(prefixDir, "system.reg")
        return updateTs.isFile && systemReg.isFile && systemReg.length() > 0L && hasGeneratedSystem32Dir(prefixDir)
    }

    private fun logWinePrefixRootListing(prefixDir: File, onLog: (String) -> Unit) {
        val names = prefixDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        val formatted = if (names.isEmpty()) "<empty>" else names.joinToString(", ")
        onLog("[WINEPREFIX] 根目录文件列表 (${names.size}): $formatted")
    }

    private fun hasGeneratedSystem32Dir(prefixDir: File): Boolean {
        val driveC = findChildCaseInsensitive(prefixDir, "drive_c") ?: return false
        val windows = findChildCaseInsensitive(driveC, "windows") ?: return false
        val system32 = findChildCaseInsensitive(windows, "system32") ?: return false
        return system32.isDirectory
    }

    private fun findChildCaseInsensitive(parent: File, targetName: String): File? {
        if (!parent.isDirectory) return null
        val direct = File(parent, targetName)
        if (direct.exists()) return direct
        return parent.listFiles()?.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
    }

    private fun prepareFreshWinePrefixDir(targetPrefixDir: File, onLog: (String) -> Unit) {
        var removedCount = 0
        if (targetPrefixDir.exists()) {
            // Unlink any existing dosdevices symlinks (especially z: -> /) before recursive cleanup
            val existingDosdevices = File(targetPrefixDir, "dosdevices")
            if (existingDosdevices.isDirectory) {
                existingDosdevices.listFiles().orEmpty().forEach { entry ->
                    if (Files.isSymbolicLink(entry.toPath())) {
                        Files.deleteIfExists(entry.toPath())
                    }
                }
            }
            val children = targetPrefixDir.listFiles().orEmpty()
            for (child in children) {
                if (Files.isSymbolicLink(child.toPath())) {
                    if (Files.deleteIfExists(child.toPath())) removedCount++
                } else if (child.deleteRecursively()) {
                    removedCount++
                }
            }
        } else {
            targetPrefixDir.mkdirs()
        }
        val system32Dir = File(targetPrefixDir, "drive_c/windows/system32")
        val dosdevicesDir = File(targetPrefixDir, "dosdevices")
        system32Dir.mkdirs()
        dosdevicesDir.mkdirs()
        createSymlinkSafe(File(dosdevicesDir, "c:"), "../drive_c")
        createSymlinkSafe(File(dosdevicesDir, "z:"), "/")
        onLog(
            "[WINEPREFIX] 已重建干净 WINEPREFIX (cleaned=$removedCount) 并创建 drive_c/windows/system32、dosdevices/c: -> ../drive_c、dosdevices/z: -> /: ${targetPrefixDir.absolutePath}"
        )
    }

    private fun createSymlinkSafe(linkFile: File, targetPath: String) {
        val linkPath = linkFile.toPath()
        runCatching { Files.deleteIfExists(linkPath) }
        try {
            Os.symlink(targetPath, linkFile.absolutePath)
        } catch (osErr: Throwable) {
            AppLogger.w(TAG, "Os.symlink unavailable for ${linkFile.absolutePath}; falling back to java.nio.file.Files.createSymbolicLink", osErr)
        }
        if (!Files.isSymbolicLink(linkPath)) {
            Files.createSymbolicLink(linkPath, Paths.get(targetPath))
        }
    }

    private fun ensureMiniLibsReady(
        manifest: MiniLibsManifest,
        onLog: (String) -> Unit
    ): File? {
        val targetDir = try {
            pathProvider.miniLibsDir
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Unable to initialize mini-libs directory", t)
            return null
        }
        val markerFile = File(targetDir, MINI_LIBS_MARKER_FILE)
        val expectedSha = manifest.archiveSha256.trim()
        val expectedStamp = "${manifest.miniLibsVersion.trim()}:$expectedSha"
        val libSubDir = File(targetDir, "lib")
        if (libSubDir.isDirectory && markerFile.isFile) {
            val recordedStamp = kotlin.runCatching { markerFile.readText(StandardCharsets.UTF_8).trim() }.getOrDefault("")
            val hasRequiredR8H11Assets = hasRequiredMiniLibsAssets(targetDir)
            if (hasRequiredR8H11Assets && (expectedSha.isEmpty() || recordedStamp.equals(expectedStamp, ignoreCase = true))) {
                cleanupStaleNoExecHack(targetDir, onLog)
                return targetDir
            }
        }
        val assetStream = pathProvider.openBundledAsset(manifest.archiveAssetPath)
            ?: manifest.archiveAssetPath
                .takeIf { it.endsWith(".gz", ignoreCase = true) }
                ?.let { pathProvider.openBundledAsset(it.dropLast(3)) }
        if (assetStream == null) {
            cleanupStaleNoExecHack(targetDir, onLog)
            return targetDir.takeIf { libSubDir.isDirectory && (libSubDir.listFiles()?.isNotEmpty() == true) }
        }
        val tempArchive = File(pathProvider.depsCacheDir, "mini-libs.tar.gz.tmp")
        try {
            assetStream.use { input ->
                FileOutputStream(tempArchive).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            val stagingDir = File(targetDir.parentFile ?: targetDir, "${targetDir.name}.staging")
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            if (!stagingDir.mkdirs()) {
                throw IOException("无法创建 mini-libs 临时解包目录: ${stagingDir.absolutePath}")
            }
            try {
                WineRuntimeExtractor.extractTarOrTarGz(tempArchive, stagingDir)
                File(stagingDir, MINI_LIBS_MARKER_FILE).writeText(expectedStamp, StandardCharsets.UTF_8)
                val backupDir = File(targetDir.parentFile ?: targetDir, "${targetDir.name}.old")
                if (backupDir.exists()) backupDir.deleteRecursively()
                if (targetDir.exists() && !targetDir.renameTo(backupDir)) {
                    targetDir.deleteRecursively()
                }
                if (!stagingDir.renameTo(targetDir)) {
                    if (backupDir.exists()) backupDir.renameTo(targetDir)
                    throw IOException("原子替换 mini-libs 目录失败: ${targetDir.absolutePath}")
                }
                if (backupDir.exists()) backupDir.deleteRecursively()
                cleanupStaleNoExecHack(targetDir, onLog)
                onLog("[MINI-LIBS] 已解包并就绪: ${targetDir.absolutePath}")
                return targetDir
            } catch (t: Throwable) {
                if (stagingDir.exists()) stagingDir.deleteRecursively()
                throw t
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed extracting bundled mini-libs.tar.gz", t)
            onLog("[WARN] mini-libs 解包失败: ${t.message}")
            return targetDir.takeIf { libSubDir.isDirectory }
        } finally {
            if (tempArchive.exists()) tempArchive.delete()
        }
    }

    internal fun ensureShmDir0777(shmDir: File, onLog: (String) -> Unit) {
        if (!shmDir.exists() && !shmDir.mkdirs()) {
            AppLogger.w(TAG, "Unable to create shm directory: ${shmDir.absolutePath}")
            return
        }
        val canonicalPath = shmDir.canonicalFile.absolutePath
        try {
            Os.chmod(canonicalPath, 0x1ff)
        } catch (t: Throwable) {
            // Safe fallback on JVM/Robolectric unit test environments without Android bionic Os.chmod.
            AppLogger.d(TAG, "Os.chmod fallback for shmDir ($canonicalPath): ${t.message}")
            shmDir.setReadable(true, false)
            shmDir.setWritable(true, false)
            shmDir.setExecutable(true, false)
        }
        onLog("[SHM] 共享内存目录已就绪 (0777): $canonicalPath")
    }

    internal fun findWineserverSocket(x11TmpDir: File): File? {
        val wine0Dir = File(x11TmpDir, ".wine-0")
        if (!wine0Dir.isDirectory) return null
        val serverDirs = wine0Dir.listFiles { f -> f.isDirectory && f.name.startsWith("server-") } ?: return null
        for (dir in serverDirs) {
            val sock = File(dir, "socket")
            if (sock.exists()) return sock
        }
        return null
    }

    private fun waitForWineserverSocketReady(
        x11TmpDir: File,
        wineserverProcess: Process,
        timeoutMs: Long,
        pollIntervalMs: Long
    ): File? {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(50L)
        val step = pollIntervalMs.coerceAtLeast(10L)
        while (System.currentTimeMillis() <= deadline) {
            findWineserverSocket(x11TmpDir)?.let { return it }
            if (!wineserverProcess.isAlive) {
                return findWineserverSocket(x11TmpDir)
            }
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return findWineserverSocket(x11TmpDir)
            }
        }
        return findWineserverSocket(x11TmpDir)
    }

    private fun cleanStaleWineServerLockDirs(x11TmpDir: File, onLog: (String) -> Unit) {
        val entries = x11TmpDir.listFiles() ?: return
        for (entry in entries) {
            if (entry.name == ".wine-0" || entry.name.startsWith(".wine-")) {
                if (entry.deleteRecursively()) {
                    onLog("[WINE] 已清理残留 wineserver 锁目录: ${entry.name}")
                }
            }
        }
    }

    private fun shutdownWineserverViaProot(
        prootBinary: File,
        wineLayout: WineRuntimeLayout,
        winePrefixDir: File,
        x11TmpDir: File,
        shmDir: File?,
        miniLibsDir: File?,
        guestLayout: ProotGuestLayoutConfig,
        launchEnv: Map<String, String>,
        onLog: (String) -> Unit
    ) {
        val killCmd = GamePathValidator.buildProotWineserverKillArgv(
            prootBinary = prootBinary,
            wineLayout = wineLayout,
            winePrefixDir = winePrefixDir,
            x11TmpDir = x11TmpDir,
            shmDir = shmDir,
            miniLibsDir = miniLibsDir,
            miniLibsBindMappings = guestLayout.guestLibBindMappings,
            guestLayout = guestLayout
        )
        var killProc: Process? = null
        try {
            killProc = processFactory(killCmd, x11TmpDir, launchEnv)
            val exited = killProc.waitFor(WINESERVER_KILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!exited) {
                killProc.destroyForcibly()
            }
            onLog("[WINE] 已通过 proot 执行 wineserver -k 清理残留服务")
        } catch (t: Throwable) {
            AppLogger.w(TAG, "wineserver -k cleanup warning", t)
            killProc?.destroyForcibly()
        } finally {
            runCatching { killProc?.inputStream?.close() }
            runCatching { killProc?.errorStream?.close() }
            runCatching { killProc?.outputStream?.close() }
        }
    }

    internal fun cleanStaleX11LockFiles(x11TmpDir: File, onLog: (String) -> Unit) {
        val lockFile = File(x11TmpDir, ".X0-lock")
        val deletedLock = deletePathEvenIfDanglingSymlink(lockFile)
        if (deletedLock) {
            onLog("[X11] 已清理残留锁文件: ${lockFile.name}")
        }
        val unixSocket = File(File(x11TmpDir, ".X11-unix"), "X0")
        deletePathEvenIfDanglingSymlink(unixSocket)
    }

    private fun deletePathEvenIfDanglingSymlink(target: File): Boolean =
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                java.nio.file.Files.deleteIfExists(target.toPath())
            } else {
                target.delete()
            }
        }.getOrElse { target.delete() }

    private fun waitForX11SocketReady(
        x11TmpDir: File,
        xvfbProcess: Process,
        timeoutMs: Long,
        pollIntervalMs: Long
    ): Boolean {
        val socketFile = File(File(x11TmpDir, ".X11-unix"), "X0")
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(50L)
        val step = pollIntervalMs.coerceAtLeast(10L)
        while (System.currentTimeMillis() <= deadline) {
            if (socketFile.exists()) {
                return true
            }
            if (!xvfbProcess.isAlive) {
                return socketFile.exists()
            }
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return socketFile.exists()
            }
        }
        return socketFile.exists()
    }

    internal fun hasRequiredMiniLibsAssets(miniLibsRoot: File): Boolean =
        File(miniLibsRoot, "bin/Xvfb").isFile &&
            File(miniLibsRoot, "bin/xkbcomp").isFile &&
            File(miniLibsRoot, "bin/sh").isFile &&
            File(miniLibsRoot, "share/X11/xkb").isDirectory &&
            File(miniLibsRoot, "lib/libgnutls.so.30").isFile

    private fun cleanupStaleNoExecHack(miniLibsRoot: File, onLog: (String) -> Unit) {
        val staleCandidates = listOf(
            File(miniLibsRoot, "lib/libnoexec_hack.so"),
            File(miniLibsRoot, "libnoexec_hack.so")
        )
        for (stale in staleCandidates) {
            if (stale.exists() && stale.delete()) {
                onLog("[MINI-LIBS] 已清理残留废弃库: ${stale.name}")
            }
        }
    }

    companion object {
        const val BACKEND_ID = "fex_wine_real"
        const val BACKEND_PRIORITY = 50
        const val ENV_WINE_PROBE = "AICL_WINE_PROBE"
        const val WINE_PROBE_CMD = "cmd"
        const val WINE_PROBE_NOTEPAD = "notepad"
        const val ERROR_CODE_WX_EACCES = "WINE_WX_EACCES"
        const val ERROR_CODE_XVFB_START_FAILED = "XVFB_START_FAILED"
        const val ERROR_CODE_WINESERVER_START_FAILED = "WINESERVER_START_FAILED"
        const val ERROR_CODE_WINEBOOT_FAILED = "WINEBOOT_INIT_FAILED"
        const val WINEBOOT_DLL_OVERRIDES = "mscoree,mshtml=d"
        const val XVFB_START_FAILED_MESSAGE = "Display server (Xvfb) failed to start"
        const val WINESERVER_START_FAILED_MESSAGE = "Wine server (wineserver) failed to start"
        const val WX_EACCES_USER_MESSAGE = "当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行"
        private const val MINI_LIBS_MARKER_FILE = ".mini-libs.sha256"
        private const val TAG = "AICL_FEX_WINE"
        private const val STOP_GRACE_MS = 2_000L
        private const val WINESERVER_KILL_TIMEOUT_MS = 1_500L
        private const val STREAM_JOIN_TIMEOUT_MS = 3_000L
        private const val XVFB_READY_TIMEOUT_MS = 5_000L
        private const val XVFB_POLL_INTERVAL_MS = 50L
        private const val WINESERVER_READY_TIMEOUT_MS = 5_000L
        private const val WINESERVER_POLL_INTERVAL_MS = 50L
        const val WINEBOOT_INIT_TIMEOUT_MS = 60_000L
        const val WINEPREFIX_INIT_MARKER_NAME = ".initialized"
        const val MAX_TRACE_SERVER_MSG_LINES = 60
        const val MAX_PRIORITY_DIAG_LINES = 50
        const val MAX_DESKTOP_QUEUE_SPAM_LINES = 10
        const val MAX_WINEBOOT_LOG_LINES = 80

        internal fun isDesktopQueueSpamLine(line: String): Boolean =
            line.contains("get_server_queue_handle", ignoreCase = true) ||
                line.contains("get_desktop_window", ignoreCase = true)

        internal fun isPriorityX11OrLoadDllLine(line: String): Boolean =
            line.contains("explorer", ignoreCase = true) ||
                line.contains("winstation", ignoreCase = true) ||
                line.contains("x11drv", ignoreCase = true) ||
                line.contains("loaddll", ignoreCase = true) ||
                line.contains("nodrv", ignoreCase = true) ||
                line.contains("failed", ignoreCase = true)

        internal fun isHighFreqServerOrMsgTrace(line: String): Boolean {
            if (line.contains(":err:", ignoreCase = true)) return false
            return line.contains("trace:server", ignoreCase = true) ||
                line.contains("trace:msg", ignoreCase = true)
        }

        internal fun isCrashOrFatalStderrLine(line: String): Boolean {
            return line.contains("exception", ignoreCase = true) ||
                line.contains("segfault", ignoreCase = true) ||
                line.contains("sigsegv", ignoreCase = true) ||
                line.contains("sigabrt", ignoreCase = true) ||
                line.contains("sigbus", ignoreCase = true) ||
                line.contains("unhandled page fault", ignoreCase = true) ||
                line.contains("fatal", ignoreCase = true) ||
                line.contains("assertion", ignoreCase = true) ||
                line.contains("backtrace", ignoreCase = true)
        }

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
