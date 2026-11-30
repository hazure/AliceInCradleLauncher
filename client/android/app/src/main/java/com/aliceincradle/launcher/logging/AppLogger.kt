package com.aliceincradle.launcher.logging

import android.content.Context
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified, pluggable, thread-safe logging facade for AICL.
 */
object AppLogger {
    private val sinks = ConcurrentHashMap<String, LogSink>()
    private val throttle = LogThrottle()
    private val traceLocal = ThreadLocal<String?>()
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Volatile
    var config: LoggingConfig = LoggingConfig()
        private set

    val ringBufferSink = InMemoryRingBufferSink(config.ringBufferCapacity)
    private var rollingFileSink: RollingFileLogSink? = null

    init {
        registerSink(LogcatSink())
        registerSink(ringBufferSink)
    }

    fun init(context: Context) {
        runCatching {
            val loaded = LoggingConfigStore.load(context)
            applyConfig(loaded)
            val pathProvider = StoragePathProvider(context)
            val fileSink = RollingFileLogSink(
                logsDirProvider = { pathProvider.logsDir },
                configProvider = { config }
            )
            rollingFileSink = fileSink
            registerSink(fileSink)
            i("AICL_LOG", "AppLogger initialized", "minLevel" to config.minLevel.label)
        }
    }

    fun applyConfig(newConfig: LoggingConfig) {
        config = newConfig
        ringBufferSink.updateCapacity(newConfig.ringBufferCapacity)
    }

    fun registerSink(sink: LogSink) {
        sinks[sink.id] = sink
    }

    fun unregisterSink(id: String) {
        sinks.remove(id)
    }

    fun listSinks(): List<LogSink> = sinks.values.toList()

    fun newTraceId(): String = UUID.randomUUID().toString().substring(0, 8)

    inline fun <T> withTrace(traceId: String = newTraceId(), block: (String) -> T): T {
        val prev = currentTraceId()
        setTraceId(traceId)
        return try {
            block(traceId)
        } finally {
            setTraceId(prev)
        }
    }

    fun currentTraceId(): String? = traceLocal.get()
    fun setTraceId(traceId: String?) {
        if (traceId == null) traceLocal.remove() else traceLocal.set(traceId)
    }

    fun v(tag: String, message: String, vararg fields: Pair<String, Any?>) =
        log(LogLevel.VERBOSE, tag, message, null, *fields)

    fun d(tag: String, message: String, vararg fields: Pair<String, Any?>) =
        log(LogLevel.DEBUG, tag, message, null, *fields)

    fun i(tag: String, message: String, vararg fields: Pair<String, Any?>) =
        log(LogLevel.INFO, tag, message, null, *fields)

    fun w(tag: String, message: String, throwable: Throwable? = null, vararg fields: Pair<String, Any?>) =
        log(LogLevel.WARN, tag, message, throwable, *fields)

    fun e(tag: String, message: String, throwable: Throwable? = null, vararg fields: Pair<String, Any?>) =
        log(LogLevel.ERROR, tag, message, throwable, *fields)

    fun progress(
        key: String,
        tag: String,
        message: String,
        percent: Int,
        vararg fields: Pair<String, Any?>
    ) {
        if (!throttle.shouldLog(
                key = key,
                level = LogLevel.INFO,
                intervalMs = config.throttleIntervalMs,
                percent = percent,
                percentStep = config.throttlePercentStep
            )
        ) {
            return
        }
        log(LogLevel.INFO, tag, message, null, "pct" to percent, *fields)
    }

    fun flush() {
        sinks.values.forEach { runCatching { it.flush() } }
    }

    fun listRuntimeLogFiles(): List<File> = rollingFileSink?.listLogFiles().orEmpty()

    fun clearAllLogs() {
        ringBufferSink.clear()
        rollingFileSink?.clearLogs()
        throttle.clear()
    }

    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        vararg fields: Pair<String, Any?>
    ) {
        val cfg = config
        if (!cfg.enabled || level.priority < cfg.minLevel.priority) return
        runCatching {
            val now = System.currentTimeMillis()
            val ts = timeFormat.get()?.format(Date(now)) ?: ""
            val thread = Thread.currentThread().name
            val tr = currentTraceId() ?: "-"
            val sanitizedMsg = LogSanitizer.sanitize(message)
            val kv = if (fields.isNotEmpty()) {
                " | " + fields.joinToString(" ") { (k, v) ->
                    "$k=${LogSanitizer.sanitize(v?.toString() ?: "null")}"
                }
            } else {
                ""
            }
            val stack = if (throwable != null) {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                "\n${LogSanitizer.sanitize(sw.toString().trimEnd())}"
            } else {
                ""
            }
            val formatted = "[$ts][${level.label}][$thread][$tag][tr=$tr] $sanitizedMsg$kv$stack"
            val record = LogRecord(
                timestampMs = now,
                level = level,
                threadName = thread,
                tag = tag,
                traceId = tr,
                message = sanitizedMsg,
                formattedLine = formatted
            )
            sinks.values.forEach { sink ->
                runCatching { sink.emit(record) }
            }
        }
    }
}
