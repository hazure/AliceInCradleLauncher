package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

data class AicrCommandResult(
    val exitCode: Int,
    val events: List<AicrNdjsonEvent>,
    val stderrLines: List<String>
) {
    val lastResultEvent: AicrNdjsonEvent?
        get() = events.lastOrNull { it.event == "result" || it.event == "error" } ?: events.lastOrNull()

    val isSuccess: Boolean
        get() = exitCode == 0 && (lastResultEvent?.success ?: true)
}

/**
 * Stateless CLI wrapper around `libaicr.so` (`cmd/aicr`), streaming stdout NDJSON events
 * and stderr diagnostic lines concurrently without any hardcoded paths.
 */
class AicrClient(
    private val pathProvider: StoragePathProvider,
    private val binaryProvider: () -> File? = { pathProvider.aicrNativeBinaryFile },
    private val processFactory: (List<String>, File?) -> Process = { cmd, workDir ->
        ProcessBuilder(cmd).apply {
            if (workDir != null && workDir.isDirectory) {
                directory(workDir)
            }
            redirectErrorStream(false)
        }.start()
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    fun isAvailable(): Boolean = binaryProvider()?.let { it.isFile && it.canExecute() } == true

    suspend fun probe(
        runtimeDir: File,
        vendorHint: String = "",
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("probe")
            add("--json")
            add("--runtime-dir")
            add(runtimeDir.absolutePath)
            if (vendorHint.isNotBlank()) {
                add("--vendor")
                add(vendorHint)
            }
        }
        return exec(args, runtimeDir, onEvent, onLog)
    }

    suspend fun init(
        runtimeDir: File,
        prefixDir: File,
        dxvkDir: File? = null,
        fexRootFs: String = "",
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("init")
            add("--json")
            add("--runtime-dir")
            add(runtimeDir.absolutePath)
            add("--prefix")
            add(prefixDir.absolutePath)
            if (dxvkDir != null) {
                add("--dxvk-dir")
                add(dxvkDir.absolutePath)
            }
            if (fexRootFs.isNotBlank()) {
                add("--fex-rootfs")
                add(fexRootFs)
            }
        }
        return exec(args, prefixDir, onEvent, onLog)
    }

    suspend fun launch(
        sessionId: String,
        displaySocketPath: String,
        inputSocketPath: String,
        fullscreen: Boolean,
        runtimeDir: File,
        prefixDir: File,
        gameRootDir: File,
        executableFile: File,
        dxvkDir: File? = null,
        pidFile: File? = null,
        onProcessStarted: (Process) -> Unit = {},
        onEvent: (AicrNdjsonEvent) -> Unit = {},
        onLog: (String) -> Unit = {}
    ): AicrCommandResult {
        val args = buildList {
            add("launch")
            add("--json")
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
            if (pidFile != null) {
                add("--pid-file")
                add(pidFile.absolutePath)
            }
        }
        return exec(args, gameRootDir, onEvent, onLog, onProcessStarted)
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
        onProcessStarted: (Process) -> Unit = {}
    ): AicrCommandResult = withContext(ioDispatcher) {
        val bin = binaryProvider()
        if (bin == null || !bin.isFile) {
            val msg = "libaicr.so not found"
            onLog("[AICR][ERROR] $msg")
            return@withContext AicrCommandResult(exitCode = 1, events = emptyList(), stderrLines = listOf(msg))
        }

        val cmd = listOf(bin.absolutePath) + args
        val proc = processFactory(cmd, workDir)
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

        val exitCode = proc.waitFor()
        stdoutThread.join(STREAM_JOIN_TIMEOUT_MS)
        stderrThread.join(STREAM_JOIN_TIMEOUT_MS)

        AicrCommandResult(
            exitCode = exitCode,
            events = events.toList(),
            stderrLines = stderrLines.toList()
        )
    }

    companion object {
        private const val TAG = "AICL_AICR_CLIENT"
        private const val STREAM_JOIN_TIMEOUT_MS = 1_500L
    }
}
