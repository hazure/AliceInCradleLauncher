package com.aliceincradle.launcher.logging

import android.util.Log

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
