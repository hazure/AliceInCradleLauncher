package com.aliceincradle.launcher.logging

import android.content.Context
import java.io.File
import java.util.Properties

enum class LogLevel(val priority: Int, val label: String) {
    VERBOSE(2, "VERBOSE"),
    DEBUG(3, "DEBUG"),
    INFO(4, "INFO"),
    WARN(5, "WARN"),
    ERROR(6, "ERROR");

    companion object {
        fun fromLabel(label: String?): LogLevel =
            entries.firstOrNull { it.label.equals(label?.trim(), ignoreCase = true) } ?: INFO
    }
}

data class LoggingConfig(
    val enabled: Boolean = true,
    val minLevel: LogLevel = LogLevel.INFO,
    val fileLoggingEnabled: Boolean = true,
    val maxFileBytes: Long = 2L * 1024L * 1024L,
    val maxRetainedFiles: Int = 5,
    val ringBufferCapacity: Int = 500,
    val throttleIntervalMs: Long = 1000L,
    val throttlePercentStep: Int = 5,
    val includeLogcatOnExport: Boolean = true
)

object LoggingConfigStore {
    private const val FILE_NAME = "logging_config.properties"

    fun load(context: Context): LoggingConfig {
        val file = File(File(context.applicationContext.filesDir, "config"), FILE_NAME)
        if (!file.isFile) return LoggingConfig()
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            LoggingConfig(
                enabled = props.getProperty("enabled")?.toBooleanStrictOrNull() ?: true,
                minLevel = LogLevel.fromLabel(props.getProperty("minLevel")),
                fileLoggingEnabled = props.getProperty("fileLoggingEnabled")?.toBooleanStrictOrNull() ?: true,
                maxFileBytes = props.getProperty("maxFileBytes")?.toLongOrNull()?.coerceAtLeast(64 * 1024L)
                    ?: (2L * 1024L * 1024L),
                maxRetainedFiles = props.getProperty("maxRetainedFiles")?.toIntOrNull()?.coerceIn(1, 20) ?: 5,
                ringBufferCapacity = props.getProperty("ringBufferCapacity")?.toIntOrNull()?.coerceIn(50, 5000) ?: 500,
                throttleIntervalMs = props.getProperty("throttleIntervalMs")?.toLongOrNull()?.coerceAtLeast(0L) ?: 1000L,
                throttlePercentStep = props.getProperty("throttlePercentStep")?.toIntOrNull()?.coerceIn(1, 50) ?: 5,
                includeLogcatOnExport = props.getProperty("includeLogcatOnExport")?.toBooleanStrictOrNull() ?: true
            )
        }.getOrDefault(LoggingConfig())
    }

    fun save(context: Context, config: LoggingConfig) {
        runCatching {
            val dir = File(context.applicationContext.filesDir, "config").apply { mkdirs() }
            val file = File(dir, FILE_NAME)
            val props = Properties().apply {
                setProperty("enabled", config.enabled.toString())
                setProperty("minLevel", config.minLevel.label)
                setProperty("fileLoggingEnabled", config.fileLoggingEnabled.toString())
                setProperty("maxFileBytes", config.maxFileBytes.toString())
                setProperty("maxRetainedFiles", config.maxRetainedFiles.toString())
                setProperty("ringBufferCapacity", config.ringBufferCapacity.toString())
                setProperty("throttleIntervalMs", config.throttleIntervalMs.toString())
                setProperty("throttlePercentStep", config.throttlePercentStep.toString())
                setProperty("includeLogcatOnExport", config.includeLogcatOnExport.toString())
            }
            file.outputStream().use { props.store(it, "AICL LoggingConfig") }
        }
    }
}
