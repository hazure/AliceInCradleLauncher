package com.aliceincradle.launcher.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggingSystemTest {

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
}
