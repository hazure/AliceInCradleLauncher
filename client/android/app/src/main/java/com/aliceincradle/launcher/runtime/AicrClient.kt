package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class AicrNdjsonEvent(
    val schemaVersion: Int,
    val command: String,
    val event: String,
    val success: Boolean,
    val data: JSONObject?,
    val errorCode: String?,
    val errorMessage: String?,
    val timestamp: String
) {
    companion object {
        fun parseOrNull(line: String): AicrNdjsonEvent? {
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) return null
            return try {
                val root = JSONObject(trimmed)
                val errObj = root.optJSONObject("error")
                AicrNdjsonEvent(
                    schemaVersion = root.optInt("schemaVersion", 1),
                    command = root.optString("command", ""),
                    event = root.optString("event", ""),
                    success = root.optBoolean("success", false),
                    data = root.optJSONObject("data"),
                    errorCode = errObj?.optString("code")?.takeIf { it.isNotBlank() },
                    errorMessage = errObj?.optString("message")?.takeIf { it.isNotBlank() },
                    timestamp = root.optString("timestamp", "")
                )
            } catch (t: Throwable) {
                AppLogger.w("AICL_AICR_CLIENT", "Failed parsing aicr NDJSON line", t)
                null
            }
        }
    }
}

data class AicrSessionConfig(
    val sessionId: String,
    val displayBackend: String = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC,
    val dacLayerDir: String? = null,
    val width: Int = 1280,
    val height: Int = 720,
    val displaySocketPath: String = "",
    val inputSocketPath: String = "",
    val fullscreen: Boolean = true,
    val wineRuntimeDir: String = "",
    val winePrefixDir: String = "",
    val gameRootDir: String = "",
    val executablePath: String = "",
    val gameArgs: List<String> = emptyList(),
    val dxvkDir: String? = null,
    val fexRootfs: String? = null,
    val translator: String = TRANSLATOR_BOX64,
    val box64Dir: String? = null,
    val componentManifestPath: String? = null,
    val componentHashes: Map<String, String> = emptyMap(),
    val dxvkDlls: List<String> = emptyList(),
    val extraEnv: Map<String, String> = emptyMap(),
    val pidFilePath: String? = null
) {
    fun toJsonString(): String = JSONObject().apply {
        put("sessionId", sessionId)
        if (displayBackend.isNotBlank()) put("displayBackend", displayBackend)
        if (!dacLayerDir.isNullOrBlank()) put("dacLayerDir", dacLayerDir)
        if (width > 0) put("width", width)
        if (height > 0) put("height", height)
        if (displaySocketPath.isNotBlank()) put("displaySocketPath", displaySocketPath)
        if (inputSocketPath.isNotBlank()) put("inputSocketPath", inputSocketPath)
        put("fullscreen", fullscreen)
        if (wineRuntimeDir.isNotBlank()) put("wineRuntimeDir", wineRuntimeDir)
        if (winePrefixDir.isNotBlank()) put("winePrefixDir", winePrefixDir)
        if (gameRootDir.isNotBlank()) put("gameRootDir", gameRootDir)
        if (executablePath.isNotBlank()) put("executablePath", executablePath)
        if (gameArgs.isNotEmpty()) put("gameArgs", JSONArray(gameArgs))
        if (!dxvkDir.isNullOrBlank()) put("dxvkDir", dxvkDir)
        if (!fexRootfs.isNullOrBlank()) put("fexRootfs", fexRootfs)
        if (translator.isNotBlank()) put("translator", translator)
        if (!box64Dir.isNullOrBlank()) put("box64Dir", box64Dir)
        if (!componentManifestPath.isNullOrBlank()) put("componentManifestPath", componentManifestPath)
        if (componentHashes.isNotEmpty()) {
            put("componentHashes", JSONObject().apply {
                componentHashes.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            })
        }
        if (dxvkDlls.isNotEmpty()) put("dxvkDlls", JSONArray(dxvkDlls))
        if (extraEnv.isNotEmpty()) {
            put("extraEnv", JSONObject().apply {
                extraEnv.forEach { (k, v) ->
                    if (k.isNotBlank()) put(k, v)
                }
            })
        }
        if (!pidFilePath.isNullOrBlank()) put("pidFilePath", pidFilePath)
    }.toString()

    fun writeToFile(file: File): File {
        file.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw java.io.IOException("Failed creating parent dir for ${file.absolutePath}")
            }
        }
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(toJsonString(), StandardCharsets.UTF_8)
        if (file.exists() && !file.delete()) {
            AppLogger.w("AICL_AICR_CLIENT", "Failed replacing existing config ${file.absolutePath}")
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            if (!tmp.delete()) {
                AppLogger.w("AICL_AICR_CLIENT", "Failed deleting temp config ${tmp.absolutePath}")
            }
        }
        return file
    }

    companion object {
        const val TRANSLATOR_BOX64 = "box64"
        const val TRANSLATOR_FEX = "fex"
    }
}

data class AicrCommandResult(
    val exitCode: Int,
    val events: List<AicrNdjsonEvent>,
    val stderrLines: List<String>
) {
    val lastResultEvent: AicrNdjsonEvent?
        get() = events.lastOrNull { it.event == "result" || it.event == "error" }

    val displayEvent: AicrNdjsonEvent?
        get() = events.lastOrNull { it.event == "display" && it.success }
}

/**
 * Invokes the Go `libaicr.so` orchestrator binary with `--json` NDJSON streaming and
 * coroutine-cancellation cleanup.
 */
class AicrClient(
    private val binaryProvider: () -> File?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val processFactory: ((List<String>, File?) -> Process)? = null,
    private val envProcessFactory: (List<String>, File?, Map<String, String>) -> Process = { cmd, workDir, extraEnv ->
        ProcessBuilder(cmd).apply {
            if (workDir != null) directory(workDir)
            if (extraEnv.isNotEmpty()) environment().putAll(extraEnv)
        }.start()
    }
) {
    constructor(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        binaryProvider = { pathProvider.resolveAicrBinary() },
        ioDispatcher = ioDispatcher
    )

    suspend fun probe(
        runtimeDir: File? = null,
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("probe")
            add("--json")
            if (runtimeDir != null) {
                add("--runtime-dir")
                add(runtimeDir.absolutePath)
            }
        }
        return exec(args, runtimeDir, onEvent, onLog)
    }

    suspend fun launch(
        configFile: File? = null,
        sessionId: String,
        displaySocketPath: String,
        inputSocketPath: String,
        fullscreen: Boolean,
        runtimeDir: File,
        prefixDir: File,
        gameRootDir: File,
        executableFile: File,
        dxvkDir: File? = null,
        translator: String = AicrSessionConfig.TRANSLATOR_BOX64,
        box64Dir: File? = null,
        componentManifestFile: File? = null,
        pidFile: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {},
        onProcessStarted: (Process) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("launch")
            add("--json")
            if (configFile != null) {
                add("--config")
                add(configFile.absolutePath)
            } else {
                add("--session-id")
                add(sessionId)
                if (displaySocketPath.isNotBlank()) {
                    add("--display-socket")
                    add(displaySocketPath)
                }
                if (inputSocketPath.isNotBlank()) {
                    add("--input-socket")
                    add(inputSocketPath)
                }
                add("--fullscreen=${if (fullscreen) "true" else "false"}")
                add("--runtime-dir")
                add(runtimeDir.absolutePath)
                add("--prefix")
                add(prefixDir.absolutePath)
                add("--game-dir")
                add(gameRootDir.absolutePath)
                add("--exe")
                add(executableFile.absolutePath)
                if (dxvkDir != null) {
                    add("--dxvk-dir")
                    add(dxvkDir.absolutePath)
                }
                if (translator.isNotBlank()) {
                    add("--translator")
                    add(translator)
                }
                if (box64Dir != null) {
                    add("--box64-dir")
                    add(box64Dir.absolutePath)
                }
                if (componentManifestFile != null) {
                    add("--component-manifest")
                    add(componentManifestFile.absolutePath)
                }
                if (pidFile != null) {
                    add("--pid-file")
                    add(pidFile.absolutePath)
                }
            }
        }
        return exec(args, gameRootDir, onEvent, onLog, onProcessStarted, extraEnv)
    }

    suspend fun emitLayout(
        outFile: File? = null,
        manifestFile: File? = null,
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("layout")
            add("--json")
            if (outFile != null) {
                add("--out")
                add(outFile.absolutePath)
            }
            if (manifestFile != null) {
                add("--manifest")
                add(manifestFile.absolutePath)
            }
        }
        return exec(args, outFile?.parentFile, {}, onLog)
    }

    suspend fun verifyComponents(
        runtimeDir: File? = null,
        dxvkDir: File? = null,
        box64Dir: File? = null,
        dacLayerDir: File? = null,
        manifestFile: File? = null,
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("verify-components")
            add("--json")
            if (runtimeDir != null) {
                add("--runtime-dir")
                add(runtimeDir.absolutePath)
            }
            if (dxvkDir != null) {
                add("--dxvk-dir")
                add(dxvkDir.absolutePath)
            }
            if (box64Dir != null) {
                add("--box64-dir")
                add(box64Dir.absolutePath)
            }
            if (dacLayerDir != null) {
                add("--dac-layer-dir")
                add(dacLayerDir.absolutePath)
            }
            if (manifestFile != null) {
                add("--component-manifest")
                add(manifestFile.absolutePath)
            }
        }
        return exec(args, runtimeDir, {}, onLog)
    }

    suspend fun stop(
        pidFile: File,
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): AicrCommandResult = exec(
        args = listOf("stop", "--json", "--pid-file", pidFile.absolutePath),
        workDir = pidFile.parentFile,
        onEvent = onEvent,
        onLog = onLog
    )

    private suspend fun exec(
        args: List<String>,
        workDir: File?,
        onEvent: (AicrNdjsonEvent) -> Unit,
        onLog: (String) -> Unit,
        onProcessStarted: (Process) -> Unit = {},
        extraEnv: Map<String, String> = emptyMap()
    ): AicrCommandResult = withContext(ioDispatcher) {
        val bin = binaryProvider()
        if (bin == null || !bin.isFile) {
            val msg = "libaicr.so not found"
            onLog("[AICR][ERROR] $msg")
            return@withContext AicrCommandResult(exitCode = 1, events = emptyList(), stderrLines = listOf(msg))
        }

        val cmd = listOf(bin.absolutePath) + args
        val proc = try {
            processFactory?.invoke(cmd, workDir) ?: envProcessFactory(cmd, workDir, extraEnv)
        } catch (e: IOException) {
            val msg = "启动原生引擎失败 (${bin.name}): ${e.message ?: "IOException"}"
            AppLogger.w(TAG, msg, e, "binary" to bin.absolutePath)
            onLog("[AICR][ERROR] $msg")
            return@withContext AicrCommandResult(exitCode = 1, events = emptyList(), stderrLines = listOf(msg))
        } catch (e: SecurityException) {
            val msg = "无权限执行原生引擎 (${bin.name}): ${e.message ?: "SecurityException"}"
            AppLogger.w(TAG, msg, e, "binary" to bin.absolutePath)
            onLog("[AICR][ERROR] $msg")
            return@withContext AicrCommandResult(exitCode = 1, events = emptyList(), stderrLines = listOf(msg))
        }
        onProcessStarted(proc)

        val events = Collections.synchronizedList(mutableListOf<AicrNdjsonEvent>())
        val stderrLines = Collections.synchronizedList(mutableListOf<String>())

        val stdoutThread = Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        val parsed = AicrNdjsonEvent.parseOrNull(line)
                        if (parsed != null) {
                            events.add(parsed)
                            onEvent(parsed)
                        } else if (line.isNotBlank()) {
                            onLog("[AICR][OUT] $line")
                        }
                        line = reader.readLine()
                    }
                }
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Error reading aicr stdout", t)
            }
        }, "aicl-aicr-stdout").apply {
            isDaemon = true
            start()
        }

        val stderrThread = Thread({
            try {
                BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        stderrLines.add(line)
                        onLog("[AICR][ERR] $line")
                        line = reader.readLine()
                    }
                }
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Error reading aicr stderr", t)
            }
        }, "aicl-aicr-stderr").apply {
            isDaemon = true
            start()
        }

        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching {
                    proc.destroy()
                    if (!proc.waitFor(CANCEL_GRACE_MS, TimeUnit.MILLISECONDS)) {
                        proc.destroyForcibly()
                    }
                }.onFailure { t ->
                    AppLogger.w(TAG, "Failed terminating aicr process on cancel", t)
                }
            }
        }
        val exitCode = try {
            try {
                proc.waitFor()
            } catch (ce: CancellationException) {
                runCatching {
                    proc.destroy()
                    proc.destroyForcibly()
                }.onFailure { t ->
                    AppLogger.w(TAG, "Failed destroying cancelled aicr process", t)
                }
                throw ce
            } catch (ie: InterruptedException) {
                runCatching {
                    proc.destroy()
                    proc.destroyForcibly()
                }.onFailure { t ->
                    AppLogger.w(TAG, "Failed destroying interrupted aicr process", t)
                }
                Thread.currentThread().interrupt()
                throw CancellationException("aicr process wait interrupted", ie)
            } finally {
                cancelHandle?.dispose()
            }
        } finally {
            try {
                stdoutThread.join(JOIN_TIMEOUT_MS)
            } catch (ie: InterruptedException) {
                AppLogger.w(TAG, "Interrupted joining aicr stdout thread", ie)
                Thread.currentThread().interrupt()
            }
            try {
                stderrThread.join(JOIN_TIMEOUT_MS)
            } catch (ie: InterruptedException) {
                AppLogger.w(TAG, "Interrupted joining aicr stderr thread", ie)
                Thread.currentThread().interrupt()
            }
            runCatching { proc.outputStream.close() }.onFailure { t ->
                AppLogger.w(TAG, "Failed closing aicr stdin stream", t)
            }
            runCatching { proc.inputStream.close() }.onFailure { t ->
                AppLogger.w(TAG, "Failed closing aicr stdout stream", t)
            }
            runCatching { proc.errorStream.close() }.onFailure { t ->
                AppLogger.w(TAG, "Failed closing aicr stderr stream", t)
            }
        }

        AicrCommandResult(
            exitCode = exitCode,
            events = events.toList(),
            stderrLines = stderrLines.toList()
        )
    }

    companion object {
        private const val TAG = "AICL_AICR_CLIENT"
        private const val JOIN_TIMEOUT_MS = 2_000L
        private const val CANCEL_GRACE_MS = 500L
    }
}
