package com.aliceincradle.launcher.logging

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class LogRecord(
    val timestampMs: Long,
    val level: LogLevel,
    val threadName: String,
    val tag: String,
    val traceId: String,
    val message: String,
    val formattedLine: String
)

interface LogSink {
    val id: String
    fun emit(record: LogRecord)
    fun flush() {}
}

class LogcatSink : LogSink {
    override val id: String = "sink.logcat"

    override fun emit(record: LogRecord) {
        runCatching {
            when (record.level) {
                LogLevel.VERBOSE -> Log.v(record.tag, record.formattedLine)
                LogLevel.DEBUG -> Log.d(record.tag, record.formattedLine)
                LogLevel.INFO -> Log.i(record.tag, record.formattedLine)
                LogLevel.WARN -> Log.w(record.tag, record.formattedLine)
                LogLevel.ERROR -> Log.e(record.tag, record.formattedLine)
            }
        }
    }
}

class InMemoryRingBufferSink(
    @Volatile private var capacity: Int = 500
) : LogSink {
    override val id: String = "sink.ring_buffer"
    private val lock = Any()
    private val buffer = ArrayDeque<LogRecord>(capacity.coerceAtLeast(1))

    fun updateCapacity(newCapacity: Int) {
        synchronized(lock) {
            capacity = newCapacity.coerceAtLeast(1)
            while (buffer.size > capacity) {
                buffer.removeFirst()
            }
        }
    }

    override fun emit(record: LogRecord) {
        synchronized(lock) {
            if (capacity <= 0) return
            while (buffer.size >= capacity) {
                buffer.removeFirst()
            }
            buffer.addLast(record)
        }
    }

    fun snapshot(minLevel: LogLevel = LogLevel.VERBOSE, limit: Int = capacity): List<LogRecord> {
        synchronized(lock) {
            return buffer.asSequence()
                .filter { it.level.priority >= minLevel.priority }
                .toList()
                .takeLast(limit.coerceAtLeast(1))
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
    }
}

class RollingFileLogSink(
    private val logsDirProvider: () -> File,
    @Volatile private var configProvider: () -> LoggingConfig
) : LogSink {
    override val id: String = "sink.rolling_file"

    private sealed interface Op {
        data class Write(val line: String) : Op
        data class Flush(val latch: CountDownLatch) : Op
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = Channel<Op>(capacity = Channel.BUFFERED)
    private val dayFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMdd", Locale.US)
    }

    init {
        scope.launch {
            for (op in channel) {
                when (op) {
                    is Op.Write -> writeLineSafe(op.line)
                    is Op.Flush -> op.latch.countDown()
                }
            }
        }
    }

    override fun emit(record: LogRecord) {
        val cfg = configProvider()
        if (!cfg.fileLoggingEnabled) return
        channel.trySend(Op.Write(record.formattedLine + "\n"))
    }

    override fun flush() {
        val latch = CountDownLatch(1)
        if (channel.trySend(Op.Flush(latch)).isSuccess) {
            runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) }
        }
    }

    fun listLogFiles(): List<File> {
        return runCatching {
            val dir = logsDirProvider()
            if (!dir.isDirectory) return emptyList()
            dir.listFiles()?.filter { it.isFile && it.name.startsWith("AICL_runtime_") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    fun clearLogs() {
        runCatching {
            listLogFiles().forEach { it.delete() }
        }
    }

    private fun writeLineSafe(line: String) {
        runCatching {
            val cfg = configProvider()
            val dir = logsDirProvider().apply { mkdirs() }
            val day = dayFormat.get()?.format(Date()) ?: "00000000"
            val active = File(dir, "AICL_runtime_${day}.log")
            if (active.exists() && active.length() >= cfg.maxFileBytes) {
                val rotated = File(dir, "AICL_runtime_${day}_${System.currentTimeMillis()}.log")
                active.renameTo(rotated)
                pruneOldFiles(dir, cfg.maxRetainedFiles)
            }
            active.appendText(line, Charsets.UTF_8)
        }
    }

    private fun pruneOldFiles(dir: File, maxRetained: Int) {
        val files = dir.listFiles()?.filter {
            it.isFile && it.name.startsWith("AICL_runtime_")
        }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.size > maxRetained) {
            files.drop(maxRetained).forEach { it.delete() }
        }
    }
}
