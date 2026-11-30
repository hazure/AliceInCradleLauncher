package com.aliceincradle.launcher.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LoggingSystemTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizerMasksSensitiveTokensAndHeaders() {
        val raw = "GET https://example.com/a.7z?x-oss-signature=SECRET123&__cf_chl_tk=CF999 Authorization: Bearer abc.def.ghi Cookie: cf_clearance=xyz"
        val sanitized = LogSanitizer.sanitize(raw)
        assertFalse(sanitized.contains("SECRET123"))
        assertFalse(sanitized.contains("CF999"))
        assertFalse(sanitized.contains("abc.def.ghi"))
        assertFalse(sanitized.contains("xyz"))
        assertTrue(sanitized.contains("x-oss-signature=***"))
        assertTrue(sanitized.contains("__cf_chl_tk=***"))
    }

    @Test
    fun throttleSuppressesFrequentProgressButNeverWarnOrError() {
        var now = 1000L
        val throttle = LogThrottle(clockMs = { now })
        assertTrue(throttle.shouldLog("dl", LogLevel.INFO, intervalMs = 1000L, percent = 1, percentStep = 5))
        now = 1200L
        assertFalse(throttle.shouldLog("dl", LogLevel.INFO, intervalMs = 1000L, percent = 2, percentStep = 5))
        assertTrue(throttle.shouldLog("dl", LogLevel.WARN, intervalMs = 1000L, percent = 2, percentStep = 5))
        assertTrue(throttle.shouldLog("dl", LogLevel.ERROR, intervalMs = 1000L, percent = 2, percentStep = 5))
        assertTrue(throttle.shouldLog("dl", LogLevel.INFO, intervalMs = 1000L, percent = 7, percentStep = 5))
    }

    @Test
    fun ringBufferEvictsOldestWhenCapacityExceeded() {
        val sink = InMemoryRingBufferSink(capacity = 3)
        repeat(5) { idx ->
            sink.emit(
                LogRecord(
                    timestampMs = idx.toLong(),
                    level = LogLevel.INFO,
                    threadName = "main",
                    tag = "T",
                    traceId = "-",
                    message = "m$idx",
                    formattedLine = "m$idx"
                )
            )
        }
        val snap = sink.snapshot()
        assertEquals(listOf("m2", "m3", "m4"), snap.map { it.message })
    }

    @Test
    fun appLoggerDynamicSinkAndTraceIdFormatting() {
        val captured = mutableListOf<LogRecord>()
        val customSink = object : LogSink {
            override val id: String = "sink.test"
            override fun emit(record: LogRecord) {
                captured.add(record)
            }
        }
        AppLogger.applyConfig(LoggingConfig(enabled = true, minLevel = LogLevel.DEBUG))
        AppLogger.registerSink(customSink)
        try {
            AppLogger.withTrace("tr123456") {
                AppLogger.v("TAG", "ignored verbose")
                AppLogger.i("TAG", "hello", "k" to "v")
            }
            assertEquals(1, captured.size)
            assertTrue(captured[0].formattedLine.contains("[tr=tr123456]"))
            assertTrue(captured[0].formattedLine.contains("hello | k=v"))
        } finally {
            AppLogger.unregisterSink("sink.test")
        }
    }

    @Test
    fun rollingFileSinkRotatesAndPrunesOldFiles() {
        val logsDir = tempFolder.newFolder("logs")
        val cfg = LoggingConfig(
            fileLoggingEnabled = true,
            maxFileBytes = 120L,
            maxRetainedFiles = 2
        )
        val sink = RollingFileLogSink(logsDirProvider = { logsDir }, configProvider = { cfg })
        repeat(10) { idx ->
            sink.emit(
                LogRecord(
                    timestampMs = idx.toLong(),
                    level = LogLevel.INFO,
                    threadName = "t",
                    tag = "TAG",
                    traceId = "-",
                    message = "line-$idx-padding-to-exceed-limit",
                    formattedLine = "line-$idx-padding-to-exceed-limit-0123456789abcdef"
                )
            )
            Thread.sleep(15)
        }
        sink.flush()
        val files = sink.listLogFiles()
        assertTrue(files.size <= 3)
    }
}
