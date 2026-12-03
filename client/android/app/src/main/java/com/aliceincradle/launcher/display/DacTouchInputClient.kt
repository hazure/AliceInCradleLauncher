package com.aliceincradle.launcher.display

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.view.KeyEvent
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
    val pointerId: Int = 0,
    val normX: Float = 0f,
    val normY: Float = 0f,
    val pressure: Float = 1.0f,
    val keyCode: Int = 0,
    val keySym: String = "",
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toNdjsonLine(): String = JSONObject().apply {
        put("type", type)
        if (sessionId.isNotEmpty()) put("sessionId", sessionId)
        put("pointerId", pointerId)
        put("normX", sanitizeUnitFloat(normX, 0f))
        put("normY", sanitizeUnitFloat(normY, 0f))
        put("pressure", sanitizeNonNegativeFloat(pressure, 1.0f))
        if (keyCode > 0) put("keyCode", keyCode)
        if (keySym.isNotEmpty()) put("keySym", keySym)
        put("timestampMs", timestampMs)
    }.toString()

    companion object {
        const val TYPE_TOUCH_DOWN = "touch_down"
        const val TYPE_TOUCH_MOVE = "touch_move"
        const val TYPE_TOUCH_UP = "touch_up"
        const val TYPE_TOUCH_CANCEL = "touch_cancel"
        const val TYPE_POINTER_MOVE = "pointer_move"
        const val TYPE_KEY_DOWN = "key_down"
        const val TYPE_KEY_UP = "key_up"

        fun fromKeyEvent(event: KeyEvent, sessionId: String): DacInputEvent? {
            val type = when (event.action) {
                KeyEvent.ACTION_DOWN -> TYPE_KEY_DOWN
                KeyEvent.ACTION_UP -> TYPE_KEY_UP
                else -> return null
            }
            val evdev = androidKeyCodeToEvdev(event.keyCode)
            if (evdev <= 0) return null
            return DacInputEvent(
                type = type,
                sessionId = sessionId,
                pointerId = 0,
                normX = 0f,
                normY = 0f,
                pressure = 0f,
                keyCode = evdev,
                timestampMs = event.eventTime
            )
        }

        /** Maps Android [KeyEvent] keycodes to Linux evdev keycodes expected by Wayland `wl_keyboard.key`. */
        fun androidKeyCodeToEvdev(androidKeyCode: Int): Int = when (androidKeyCode) {
            KeyEvent.KEYCODE_ESCAPE -> 1
            KeyEvent.KEYCODE_1 -> 2
            KeyEvent.KEYCODE_2 -> 3
            KeyEvent.KEYCODE_3 -> 4
            KeyEvent.KEYCODE_4 -> 5
            KeyEvent.KEYCODE_5 -> 6
            KeyEvent.KEYCODE_6 -> 7
            KeyEvent.KEYCODE_7 -> 8
            KeyEvent.KEYCODE_8 -> 9
            KeyEvent.KEYCODE_9 -> 10
            KeyEvent.KEYCODE_0 -> 11
            KeyEvent.KEYCODE_MINUS -> 12
            KeyEvent.KEYCODE_EQUALS -> 13
            KeyEvent.KEYCODE_DEL -> 14
            KeyEvent.KEYCODE_TAB -> 15
            KeyEvent.KEYCODE_Q -> 16
            KeyEvent.KEYCODE_W -> 17
            KeyEvent.KEYCODE_E -> 18
            KeyEvent.KEYCODE_R -> 19
            KeyEvent.KEYCODE_T -> 20
            KeyEvent.KEYCODE_Y -> 21
            KeyEvent.KEYCODE_U -> 22
            KeyEvent.KEYCODE_I -> 23
            KeyEvent.KEYCODE_O -> 24
            KeyEvent.KEYCODE_P -> 25
            KeyEvent.KEYCODE_LEFT_BRACKET -> 26
            KeyEvent.KEYCODE_RIGHT_BRACKET -> 27
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 28
            KeyEvent.KEYCODE_CTRL_LEFT -> 29
            KeyEvent.KEYCODE_A -> 30
            KeyEvent.KEYCODE_S -> 31
            KeyEvent.KEYCODE_D -> 32
            KeyEvent.KEYCODE_F -> 33
            KeyEvent.KEYCODE_G -> 34
            KeyEvent.KEYCODE_H -> 35
            KeyEvent.KEYCODE_J -> 36
            KeyEvent.KEYCODE_K -> 37
            KeyEvent.KEYCODE_L -> 38
            KeyEvent.KEYCODE_SEMICOLON -> 39
            KeyEvent.KEYCODE_APOSTROPHE -> 40
            KeyEvent.KEYCODE_GRAVE -> 41
            KeyEvent.KEYCODE_SHIFT_LEFT -> 42
            KeyEvent.KEYCODE_BACKSLASH -> 43
            KeyEvent.KEYCODE_Z -> 44
            KeyEvent.KEYCODE_X -> 45
            KeyEvent.KEYCODE_C -> 46
            KeyEvent.KEYCODE_V -> 47
            KeyEvent.KEYCODE_B -> 48
            KeyEvent.KEYCODE_N -> 49
            KeyEvent.KEYCODE_M -> 50
            KeyEvent.KEYCODE_COMMA -> 51
            KeyEvent.KEYCODE_PERIOD -> 52
            KeyEvent.KEYCODE_SLASH -> 53
            KeyEvent.KEYCODE_SHIFT_RIGHT -> 54
            KeyEvent.KEYCODE_ALT_LEFT -> 56
            KeyEvent.KEYCODE_SPACE -> 57
            KeyEvent.KEYCODE_F1 -> 59
            KeyEvent.KEYCODE_F2 -> 60
            KeyEvent.KEYCODE_F3 -> 61
            KeyEvent.KEYCODE_F4 -> 62
            KeyEvent.KEYCODE_F5 -> 63
            KeyEvent.KEYCODE_F6 -> 64
            KeyEvent.KEYCODE_F7 -> 65
            KeyEvent.KEYCODE_F8 -> 66
            KeyEvent.KEYCODE_F9 -> 67
            KeyEvent.KEYCODE_F10 -> 68
            KeyEvent.KEYCODE_F11 -> 87
            KeyEvent.KEYCODE_F12 -> 88
            KeyEvent.KEYCODE_CTRL_RIGHT -> 97
            KeyEvent.KEYCODE_ALT_RIGHT -> 100
            KeyEvent.KEYCODE_DPAD_UP -> 103
            KeyEvent.KEYCODE_DPAD_LEFT -> 105
            KeyEvent.KEYCODE_DPAD_RIGHT -> 106
            KeyEvent.KEYCODE_DPAD_DOWN -> 108
            KeyEvent.KEYCODE_FORWARD_DEL -> 111
            else -> 0
        }

        private fun sanitizeUnitFloat(value: Float, fallback: Float): Double =
            if (value.isFinite()) value.coerceIn(0f, 1f).toDouble() else fallback.toDouble()

        private fun sanitizeNonNegativeFloat(value: Float, fallback: Float): Double =
            if (value.isFinite() && value >= 0f) value.toDouble() else fallback.toDouble()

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

    private data class QueuedInput(
        val line: String,
        val isDroppableMove: Boolean
    )

    private val queue = LinkedBlockingQueue<QueuedInput>(MAX_QUEUED_EVENTS)
    private val running = AtomicBoolean(true)
    private var socket: LocalSocket? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null

    private val workerThread = Thread({
        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val item = queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: continue
                sendLine(item.line)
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
        val line = runCatching { event.toNdjsonLine() }.onFailure { t ->
            AppLogger.w(TAG, "Failed encoding DAC touch event ${event.type}", t)
        }.getOrNull() ?: return false
        val isMove = event.type == DacInputEvent.TYPE_TOUCH_MOVE || event.type == DacInputEvent.TYPE_POINTER_MOVE
        val item = QueuedInput(line = line, isDroppableMove = isMove)
        if (queue.offer(item)) return true

        // Queue is full: evict an older intermediate move event, never dropping down/up/cancel/key events.
        val evictedMove = removeOldestMove()
        if (evictedMove) {
            return queue.offer(item)
        }
        return if (isMove) {
            false
        } else {
            queue.poll()
            queue.offer(item)
        }
    }

    private fun removeOldestMove(): Boolean {
        val it = queue.iterator()
        while (it.hasNext()) {
            val next = it.next()
            if (next.isDroppableMove) {
                it.remove()
                return true
            }
        }
        return false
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
