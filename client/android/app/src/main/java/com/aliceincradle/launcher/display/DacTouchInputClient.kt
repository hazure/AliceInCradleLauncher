package com.aliceincradle.launcher.display

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.view.MotionEvent
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

data class DacInputEvent(
    val type: String,
    val sessionId: String = "",
    val pointerId: Int,
    val normX: Float,
    val normY: Float,
    val pressure: Float = 1.0f,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toNdjsonLine(): String = JSONObject().apply {
        put("type", type)
        if (sessionId.isNotEmpty()) put("sessionId", sessionId)
        put("pointerId", pointerId)
        put("normX", normX.toDouble())
        put("normY", normY.toDouble())
        put("pressure", pressure.toDouble())
        put("timestampMs", timestampMs)
    }.toString()

    companion object {
        const val TYPE_TOUCH_DOWN = "touch_down"
        const val TYPE_TOUCH_MOVE = "touch_move"
        const val TYPE_TOUCH_UP = "touch_up"
        const val TYPE_TOUCH_CANCEL = "touch_cancel"

        fun fromMotionEvent(
            event: MotionEvent,
            viewport: DisplayViewportRect,
            sessionId: String
        ): List<DacInputEvent> {
            val action = event.actionMasked
            val ts = event.eventTime
            return when (action) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = event.actionIndex
                    val mapped = DisplayViewportMapper.mapTouchToNormalized(
                        rawX = event.getX(idx),
                        rawY = event.getY(idx),
                        viewport = viewport
                    )
                    listOf(
                        DacInputEvent(
                            type = TYPE_TOUCH_DOWN,
                            sessionId = sessionId,
                            pointerId = event.getPointerId(idx),
                            normX = mapped.normX,
                            normY = mapped.normY,
                            pressure = event.getPressure(idx),
                            timestampMs = ts
                        )
                    )
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> {
                    val idx = event.actionIndex
                    val mapped = DisplayViewportMapper.mapTouchToNormalized(
                        rawX = event.getX(idx),
                        rawY = event.getY(idx),
                        viewport = viewport
                    )
                    listOf(
                        DacInputEvent(
                            type = TYPE_TOUCH_UP,
                            sessionId = sessionId,
                            pointerId = event.getPointerId(idx),
                            normX = mapped.normX,
                            normY = mapped.normY,
                            pressure = event.getPressure(idx),
                            timestampMs = ts
                        )
                    )
                }
                MotionEvent.ACTION_MOVE -> {
                    buildList(event.pointerCount) {
                        for (idx in 0 until event.pointerCount) {
                            val mapped = DisplayViewportMapper.mapTouchToNormalized(
                                rawX = event.getX(idx),
                                rawY = event.getY(idx),
                                viewport = viewport
                            )
                            add(
                                DacInputEvent(
                                    type = TYPE_TOUCH_MOVE,
                                    sessionId = sessionId,
                                    pointerId = event.getPointerId(idx),
                                    normX = mapped.normX,
                                    normY = mapped.normY,
                                    pressure = event.getPressure(idx),
                                    timestampMs = ts
                                )
                            )
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    buildList(event.pointerCount.coerceAtLeast(1)) {
                        for (idx in 0 until event.pointerCount) {
                            val mapped = DisplayViewportMapper.mapTouchToNormalized(
                                rawX = event.getX(idx),
                                rawY = event.getY(idx),
                                viewport = viewport
                            )
                            add(
                                DacInputEvent(
                                    type = TYPE_TOUCH_CANCEL,
                                    sessionId = sessionId,
                                    pointerId = event.getPointerId(idx),
                                    normX = mapped.normX,
                                    normY = mapped.normY,
                                    pressure = 0f,
                                    timestampMs = ts
                                )
                            )
                        }
                    }
                }
                else -> emptyList()
            }
        }
    }
}

/**
 * Asynchronous multi-touch NDJSON client forwarding normalized [DacInputEvent] lines
 * to the DAC Unix Domain Socket via [LocalSocket] ([LocalSocketAddress.Namespace.FILESYSTEM]).
 */
class DacTouchInputClient(
    private val inputSocketPath: String,
    private val onError: (String) -> Unit = {}
) : Closeable {

    private val queue = LinkedBlockingQueue<String>(MAX_QUEUED_EVENTS)
    private val running = AtomicBoolean(true)
    private var socket: LocalSocket? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null

    private val workerThread = Thread({
        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val line = queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: continue
                sendLine(line)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "DAC touch worker terminated", t)
            onError("DAC 触摸输入线程异常: ${t.message}")
        } finally {
            closeConnection()
        }
    }, "aicl-dac-touch-client").apply {
        isDaemon = true
        start()
    }

    fun enqueue(event: DacInputEvent): Boolean {
        if (!running.get() || inputSocketPath.isBlank()) return false
        val line = event.toNdjsonLine()
        if (!queue.offer(line)) {
            queue.poll()
            return queue.offer(line)
        }
        return true
    }

    private fun sendLine(line: String) {
        try {
            val w = ensureConnectedWriter() ?: return
            w.write(line)
            w.write("\n")
            w.flush()
            val r = reader
            if (r != null) {
                drainAckLine(r, onError)
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed writing DAC touch event to $inputSocketPath", t)
            closeConnection()
        }
    }

    private fun ensureConnectedWriter(): OutputStreamWriter? {
        writer?.let { return it }
        if (inputSocketPath.isBlank()) return null
        return try {
            val s = LocalSocket()
            s.connect(LocalSocketAddress(inputSocketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = ACK_READ_TIMEOUT_MS
            val w = OutputStreamWriter(s.outputStream, StandardCharsets.UTF_8)
            val r = BufferedReader(InputStreamReader(s.inputStream, StandardCharsets.UTF_8))
            socket = s
            writer = w
            reader = r
            w
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Unable to connect DAC input socket $inputSocketPath", t)
            closeConnection()
            null
        }
    }

    private fun closeConnection() {
        runCatching { reader?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Error closing DAC reader", t)
        }
        runCatching { writer?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Error closing DAC writer", t)
        }
        runCatching { socket?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Error closing DAC LocalSocket", t)
        }
        reader = null
        writer = null
        socket = null
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        workerThread.interrupt()
        try {
            workerThread.join(JOIN_TIMEOUT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        closeConnection()
    }

    companion object {
        private const val TAG = "AICL_DAC_TOUCH"
        private const val MAX_QUEUED_EVENTS = 512
        private const val POLL_TIMEOUT_MS = 100L
        private const val JOIN_TIMEOUT_MS = 250L
        private const val ACK_READ_TIMEOUT_MS = 250

        internal fun drainAckLine(reader: BufferedReader, onError: (String) -> Unit = {}): Boolean {
            val ackLine = reader.readLine() ?: return false
            val trimmed = ackLine.trim()
            if (trimmed.isEmpty()) return true
            return try {
                val obj = JSONObject(trimmed)
                val ok = obj.optBoolean("ok", true)
                if (!ok) {
                    val err = obj.optString("error", "unknown error")
                    AppLogger.w(TAG, "DAC input server rejected event: $err")
                    onError("DAC 触摸事件被拒绝: $err")
                }
                ok
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Malformed DAC input ACK: $trimmed", t)
                false
            }
        }
    }
}
