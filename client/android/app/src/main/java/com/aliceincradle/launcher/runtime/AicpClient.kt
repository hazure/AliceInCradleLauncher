package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.AicpBinaryResolution
import com.aliceincradle.launcher.capability.AicpBinarySource
import com.aliceincradle.launcher.capability.AicpEngineProvider
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class AicpErrorDetail(
    val code: String,
    val message: String,
    val details: String = ""
)

data class AicpResponseEnvelope(
    val schemaVersion: Int,
    val command: String,
    val success: Boolean,
    val dataJson: String? = null,
    val error: AicpErrorDetail? = null,
    val timestamp: String = "",
    val exitCode: Int = 0,
    val stderrLogs: List<String> = emptyList()
)

data class AicpProgressUpdate(
    val percent: Int,
    val detail: String = ""
)

data class AicpApplySummary(
    val ok: Boolean,
    val patchId: String,
    val patchVersion: String,
    val gameDir: String,
    val dryRun: Boolean,
    val changedCount: Int,
    val autoRolledBack: Boolean,
    val durationMs: Long,
    val error: AicpErrorDetail? = null
)

data class AicpVersionInfo(
    val schemaVersion: Int,
    val version: String,
    val buildNumber: String,
    val commit: String,
    val os: String,
    val arch: String
)

object AicpEnvelopeParser {
    private val PROGRESS_LINE_REGEX = Regex("""^\[PROGRESS\]\s+(\d{1,3})%(?:\s+\(([^)]+)\))?.*$""")

    fun parseProgressLine(line: String): AicpProgressUpdate? {
        val trimmed = line.trim()
        val match = PROGRESS_LINE_REGEX.matchEntire(trimmed) ?: return null
        val percent = match.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
        val detail = match.groupValues.getOrNull(2)?.trim().orEmpty()
        return AicpProgressUpdate(percent = percent, detail = detail)
    }

    fun parse(
        rawStdout: String,
        exitCode: Int,
        stderrLogs: List<String>,
        fallbackCommand: String = ""
    ): AicpResponseEnvelope {
        val trimmed = rawStdout.trim()
        if (trimmed.isEmpty()) {
            val stderrTail = stderrLogs.takeLast(5).joinToString(" | ")
            return AicpResponseEnvelope(
                schemaVersion = 2,
                command = fallbackCommand,
                success = false,
                error = AicpErrorDetail(
                    code = "EMPTY_STDOUT",
                    message = "AICP exited with code $exitCode without JSON output",
                    details = stderrTail
                ),
                exitCode = exitCode,
                stderrLogs = stderrLogs
            )
        }
        return try {
            val obj = JSONObject(trimmed)
            val errObj = obj.optJSONObject("error")
            val parsedError = errObj?.let {
                AicpErrorDetail(
                    code = it.optString("code", "UNKNOWN_ERROR"),
                    message = it.optString("message", "AICP command failed"),
                    details = it.optString("details", "")
                )
            }
            val dataAny = obj.opt("data")
            val dataJson = when (dataAny) {
                null, JSONObject.NULL -> null
                is JSONObject -> dataAny.toString()
                else -> dataAny.toString()
            }
            AicpResponseEnvelope(
                schemaVersion = obj.optInt("schemaVersion", 2),
                command = obj.optString("command", fallbackCommand),
                success = obj.optBoolean("success", false) && exitCode == 0,
                dataJson = dataJson,
                error = parsedError,
                timestamp = obj.optString("timestamp", ""),
                exitCode = exitCode,
                stderrLogs = stderrLogs
            )
        } catch (t: Throwable) {
            AicpResponseEnvelope(
                schemaVersion = 2,
                command = fallbackCommand,
                success = false,
                error = AicpErrorDetail(
                    code = "INVALID_JSON_RESPONSE",
                    message = "Failed to parse AICP JSON output",
                    details = t.message ?: trimmed.take(200)
                ),
                exitCode = exitCode,
                stderrLogs = stderrLogs
            )
        }
    }

    fun parseApplySummary(envelope: AicpResponseEnvelope): AicpApplySummary? {
        val raw = envelope.dataJson ?: return null
        return try {
            val obj = JSONObject(raw)
            val errObj = obj.optJSONObject("error")
            AicpApplySummary(
                ok = obj.optBoolean("ok", envelope.success),
                patchId = obj.optString("patchId", ""),
                patchVersion = obj.optString("patchVersion", ""),
                gameDir = obj.optString("gameDir", ""),
                dryRun = obj.optBoolean("dryRun", false),
                changedCount = obj.optInt("changedCount", 0),
                autoRolledBack = obj.optBoolean("autoRolledBack", false),
                durationMs = obj.optLong("durationMs", 0L),
                error = errObj?.let {
                    AicpErrorDetail(
                        code = it.optString("code", "APPLY_ERROR"),
                        message = it.optString("message", ""),
                        details = it.optString("details", "")
                    )
                }
            )
        } catch (t: Throwable) {
            AppLogger.w("AICL_AICP", "Failed parsing ApplyResult payload", t)
            null
        }
    }

    fun parseVersionInfo(envelope: AicpResponseEnvelope): AicpVersionInfo? {
        val raw = envelope.dataJson ?: return null
        return try {
            val obj = JSONObject(raw)
            AicpVersionInfo(
                schemaVersion = obj.optInt("schemaVersion", 2),
                version = obj.optString("version", ""),
                buildNumber = obj.optString("buildNumber", ""),
                commit = obj.optString("commit", ""),
                os = obj.optString("os", ""),
                arch = obj.optString("arch", "")
            )
        } catch (t: Throwable) {
            AppLogger.w("AICL_AICP", "Failed parsing VersionPayload", t)
            null
        }
    }
}

/**
 * Stateless ProcessBuilder wrapper for the standalone `aicp` Go CLI.
 * Enforces `--json` on stdout and streams `[PROGRESS]` updates from stderr.
 */
class AICPClient(
    private val binaryResolver: () -> AicpBinaryResolution,
    private val processFactory: (List<String>, File?) -> Process = { cmd, workDir ->
        ProcessBuilder(cmd).apply {
            if (workDir != null && workDir.isDirectory) {
                directory(workDir)
            }
        }.start()
    },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val expectedSha256: String? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun version(): AicpResponseEnvelope = execute("version")

    suspend fun modules(capabilityType: String? = null): AicpResponseEnvelope {
        val args = buildList {
            if (!capabilityType.isNullOrBlank()) {
                add("--type")
                add(capabilityType.trim())
            }
        }
        return execute("modules", args)
    }

    suspend fun verify(
        manifestPath: String,
        gameDir: String,
        onProgress: (AicpProgressUpdate) -> Unit = {}
    ): AicpResponseEnvelope = execute(
        subcommand = "verify",
        args = listOf("--manifest", manifestPath, "--game-dir", gameDir, "--progress"),
        onProgress = onProgress
    )

    suspend fun apply(
        manifestPath: String,
        gameDir: String,
        dryRun: Boolean = false,
        packagePath: String? = null,
        onProgress: (AicpProgressUpdate) -> Unit = {}
    ): AicpResponseEnvelope {
        val args = buildList {
            add("--manifest")
            add(manifestPath)
            add("--game-dir")
            add(gameDir)
            if (!packagePath.isNullOrBlank()) {
                add("--package")
                add(packagePath)
            }
            add("--progress")
            if (dryRun) {
                add("--dry-run")
            }
        }
        return execute(subcommand = "apply", args = args, onProgress = onProgress)
    }

    suspend fun rollback(
        gameDir: String,
        manifestPath: String? = null,
        patchId: String? = null,
        onProgress: (AicpProgressUpdate) -> Unit = {}
    ): AicpResponseEnvelope {
        val args = buildList {
            add("--game-dir")
            add(gameDir)
            if (!manifestPath.isNullOrBlank()) {
                add("--manifest")
                add(manifestPath)
            }
            if (!patchId.isNullOrBlank()) {
                add("--id")
                add(patchId)
            }
            add("--progress")
        }
        return execute(subcommand = "rollback", args = args, onProgress = onProgress)
    }

    suspend fun execute(
        subcommand: String,
        args: List<String> = emptyList(),
        workingDir: File? = null,
        onProgress: (AicpProgressUpdate) -> Unit = {}
    ): AicpResponseEnvelope = withContext(ioDispatcher) {
        val resolution = binaryResolver()
        val binary = resolution.file
        if (binary == null || resolution.source == AicpBinarySource.MISSING || !binary.isFile || !binary.canExecute()) {
            AppLogger.w("AICL_AICP", "AICP binary unavailable", null, "diagnostic" to resolution.diagnostic)
            return@withContext AicpResponseEnvelope(
                schemaVersion = 2,
                command = subcommand,
                success = false,
                error = AicpErrorDetail(
                    code = "AICP_BINARY_UNAVAILABLE",
                    message = "AICP executable not found or not executable",
                    details = resolution.diagnostic
                ),
                exitCode = -1
            )
        }

        if (!expectedSha256.isNullOrBlank() && !AicpAssetDeployer.verifySha256(binary, expectedSha256)) {
            AppLogger.e("AICL_AICP", "AICP binary SHA-256 verification failed", null, "path" to binary.absolutePath)
            return@withContext AicpResponseEnvelope(
                schemaVersion = 2,
                command = subcommand,
                success = false,
                error = AicpErrorDetail(
                    code = "AICP_CHECKSUM_MISMATCH",
                    message = "AICP binary failed SHA-256 integrity verification",
                    details = binary.absolutePath
                ),
                exitCode = -1
            )
        }

        val command = buildList {
            add(binary.absolutePath)
            add(subcommand)
            addAll(args)
            if (!args.contains("--json")) {
                add("--json")
            }
        }

        var process: Process? = null
        val stdoutBuffer = StringBuilder()
        val stderrLogs = Collections.synchronizedList(mutableListOf<String>())

        try {
            process = processFactory(command, workingDir)
            val proc = process

            val stdoutThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            stdoutBuffer.append(line).append('\n')
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w("AICL_AICP", "Error reading AICP stdout", t)
                }
            }, "aicp-stdout-reader").apply { isDaemon = true }

            val stderrThread = Thread({
                try {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            if (stderrLogs.size >= MAX_STDERR_LINES) {
                                stderrLogs.removeAt(0)
                            }
                            stderrLogs.add(line)
                            AicpEnvelopeParser.parseProgressLine(line)?.let(onProgress)
                            line = reader.readLine()
                        }
                    }
                } catch (t: Throwable) {
                    AppLogger.w("AICL_AICP", "Error reading AICP stderr", t)
                }
            }, "aicp-stderr-reader").apply { isDaemon = true }

            stdoutThread.start()
            stderrThread.start()

            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                stdoutThread.join(1_000L)
                stderrThread.join(1_000L)
                return@withContext AicpResponseEnvelope(
                    schemaVersion = 2,
                    command = subcommand,
                    success = false,
                    error = AicpErrorDetail(
                        code = "AICP_TIMEOUT",
                        message = "AICP command timed out after ${timeoutMs}ms",
                        details = stderrLogs.takeLast(5).joinToString(" | ")
                    ),
                    exitCode = -1,
                    stderrLogs = stderrLogs.toList()
                )
            }

            stdoutThread.join(2_000L)
            stderrThread.join(2_000L)

            val exitCode = proc.exitValue()
            return@withContext AicpEnvelopeParser.parse(
                rawStdout = stdoutBuffer.toString(),
                exitCode = exitCode,
                stderrLogs = stderrLogs.toList(),
                fallbackCommand = subcommand
            )
        } catch (t: Throwable) {
            AppLogger.e("AICL_AICP", "Failed executing AICP command: $subcommand", t)
            process?.destroyForcibly()
            val rawMsg = t.message.orEmpty()
            val isNoExec = rawMsg.contains("Permission denied", ignoreCase = true) ||
                rawMsg.contains("error=13", ignoreCase = true) ||
                rawMsg.contains("EACCES", ignoreCase = true)
            val errDetail = if (isNoExec) {
                AicpErrorDetail(
                    code = "AICP_NOEXEC_EACCES",
                    message = "系统拦截了应用私有目录的可执行文件 (Android W^X / noexec)，请改用内置 libaicp.so 的版本或检查权限",
                    details = rawMsg
                )
            } else {
                AicpErrorDetail(
                    code = "AICP_EXECUTION_ERROR",
                    message = t.message ?: "Failed to execute AICP process",
                    details = t.javaClass.simpleName
                )
            }
            return@withContext AicpResponseEnvelope(
                schemaVersion = 2,
                command = subcommand,
                success = false,
                error = errDetail,
                exitCode = -1,
                stderrLogs = stderrLogs.toList()
            )
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 120_000L
        private const val MAX_STDERR_LINES = 200
    }
}

/**
 * CapabilityRegistry module exposing the local AICP CLI engine.
 */
class AicpEngineModule(
    private val pathProvider: StoragePathProvider,
    override val priority: Int = 10
) : AicpEngineProvider {
    override val id: String = ID
    override val displayName: String = "AICP 补丁引擎"
    override val description: String = "本地 Go 静态二进制补丁管线（通过 --json 契约与进度流通信）"
    override val capabilityType: String = CapabilityType.AICP_ENGINE

    private val clientInstance: AICPClient by lazy {
        AICPClient(binaryResolver = { pathProvider.resolveAicpBinary() })
    }

    override fun isAvailable(): Boolean = pathProvider.resolveAicpBinary().file != null
    override fun register() = Unit
    override fun unregister() = Unit
    override fun client(): AICPClient = clientInstance

    companion object {
        const val ID = "engine.aicp"
    }
}
