package com.aliceincradle.launcher.display

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import com.aliceincradle.launcher.logging.AppLogger
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FileDescriptor
import java.io.OutputStreamWriter
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

enum class DacConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class DacDisplayStats(
    val state: DacConnectionState = DacConnectionState.DISCONNECTED,
    val frameCount: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val lastMessageType: String = "",
    val lastError: String? = null
)

data class DacDisplayControlMessage(
    val type: String,
    val sessionId: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val format: String = "RGBA8888",
    val stride: Int = 0,
    val offset: Int = 0,
    val hasFd: Boolean = false,
    val message: String = ""
) {
    companion object {
        const val TYPE_CONSUMER_SUBSCRIBE = "consumer_subscribe"
        const val TYPE_HELLO = "hello"
        const val TYPE_SURFACE_READY = "surface_ready"
        const val TYPE_SURFACE_RESIZE = "surface_resize"
        const val TYPE_FRAME_PRESENTED = "frame_presented"
        const val TYPE_FRAME_PRESENT = "frame_present"
        const val TYPE_SHM_FRAME = "shm_frame"
        const val TYPE_SURFACE_DESTROYED = "surface_destroyed"
        const val TYPE_ACK = "ack"
        const val TYPE_ERROR = "error"

        fun buildConsumerSubscribeJson(sessionId: String): String = JSONObject().apply {
            put("type", TYPE_CONSUMER_SUBSCRIBE)
            put("sessionId", sessionId)
        }.toString()

        fun parseOrNull(rawJson: String): DacDisplayControlMessage? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            return try {
                val obj = JSONObject(trimmed)
                val sid = obj.optString("sessionId", "").ifBlank { obj.optString("session_id", "") }
                val hasFd = obj.optBoolean("hasFd", false) || obj.optBoolean("has_fd", false)
                DacDisplayControlMessage(
                    type = obj.optString("type", ""),
                    sessionId = sid,
                    width = obj.optInt("width", 0),
                    height = obj.optInt("height", 0),
                    format = obj.optString("format", "RGBA8888"),
                    stride = obj.optInt("stride", 0),
                    offset = obj.optInt("offset", 0),
                    hasFd = hasFd,
                    message = obj.optString("message", "")
                )
            } catch (t: Throwable) {
                AppLogger.w("AICL_DAC_DISPLAY_SOCK", "Failed parsing DAC control message", t)
                null
            }
        }
    }
}

/**
 * Reserved extension point for direct AHardwareBuffer FD presentation on an Android Surface.
 */
interface AhbNativeSurfacePresenter {
    fun presentAhbFd(fd: FileDescriptor, width: Int, height: Int, format: String): Boolean
}

/**
 * Consumes zero-copy SCM_RIGHTS FDs received over the DAC display Unix Domain Socket.
 */
interface ShmFdFrameConsumer : Closeable {
    val consumerId: String get() = "shm_fd"
    val priority: Int get() = 50
    fun supports(message: DacDisplayControlMessage): Boolean = true
    fun onFrameFd(fd: FileDescriptor, message: DacDisplayControlMessage): Boolean
}

/**
 * Dynamic registry for [ShmFdFrameConsumer] implementations.
 */
object DacFrameConsumerRegistry {
    private val consumers = ConcurrentHashMap<String, ShmFdFrameConsumer>()

    fun register(consumer: ShmFdFrameConsumer) {
        consumers[consumer.consumerId] = consumer
    }

    fun unregister(consumerId: String) {
        consumers.remove(consumerId)
    }

    fun listConsumers(): List<ShmFdFrameConsumer> =
        consumers.values.sortedByDescending { it.priority }

    fun resolve(message: DacDisplayControlMessage): ShmFdFrameConsumer? =
        listConsumers().firstOrNull { it.supports(message) }
}

/**
 * Connects to Go `DACDisplayServer` via `LocalSocket(Namespace.FILESYSTEM)` on an IO thread,
 * sends `consumer_subscribe`, reads raw NDJSON frames without BufferedReader pre-buffering,
 * and enforces single FD ownership for SCM_RIGHTS ancillary descriptors.
 */
class DacDisplaySocketClient(
    private val displaySocketPath: String,
    private val sessionId: String,
    private val onControlMessage: (DacDisplayControlMessage) -> Unit = {},
    private val fdConsumer: ShmFdFrameConsumer? = null,
    private val onStateChanged: (DacConnectionState, String?) -> Unit = { _, _ -> }
) : Closeable {

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile
    private var activeSocket: LocalSocket? = null

    fun start() {
        if (displaySocketPath.isBlank()) return
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({
            runLoop()
        }, "aicl-dac-display-client").apply {
            isDaemon = true
            start()
        }
    }

    private fun runLoop() {
        var consecutiveFailures = 0
        while (running.get() && !Thread.currentThread().isInterrupted) {
            onStateChanged(DacConnectionState.CONNECTING, null)
            var socket: LocalSocket? = null
            var writer: OutputStreamWriter? = null
            var surfaceDestroyed = false
            try {
                val s = LocalSocket()
                s.connect(LocalSocketAddress(displaySocketPath, LocalSocketAddress.Namespace.FILESYSTEM))
                s.soTimeout = SOCKET_READ_TIMEOUT_MS
                socket = s
                activeSocket = s

                val w = OutputStreamWriter(s.outputStream, StandardCharsets.UTF_8)
                writer = w
                w.write(DacDisplayControlMessage.buildConsumerSubscribeJson(sessionId))
                w.write("\n")
                w.flush()

                consecutiveFailures = 0
                onStateChanged(DacConnectionState.CONNECTED, null)

                val input = s.inputStream
                val chunk = ByteArray(READ_CHUNK_BYTES)
                val pending = ByteArrayOutputStream()

                while (running.get() && !Thread.currentThread().isInterrupted) {
                    val n = try {
                        input.read(chunk)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    if (n < 0) break

                    val fds = runCatching { s.ancillaryFileDescriptors }.onFailure { t ->
                        AppLogger.w(TAG, "Failed reading ancillaryFileDescriptors", t)
                    }.getOrNull()

                    if (n == 0) {
                        closeAncillaryFds(fds)
                        continue
                    }

                    pending.write(chunk, 0, n)
                    val lines = drainCompletedLines(pending)
                    if (lines.isEmpty()) {
                        closeAncillaryFds(fds)
                        if (pending.size() > MAX_LINE_BYTES) {
                            pending.reset()
                        }
                        continue
                    }

                    var remainingFds = fds
                    for (line in lines) {
                        val batchFds = remainingFds
                        remainingFds = null
                        val msg = dispatchRawLine(line, batchFds)
                        if (msg?.type == DacDisplayControlMessage.TYPE_SURFACE_DESTROYED) {
                            surfaceDestroyed = true
                            break
                        }
                    }
                    if (remainingFds != null) {
                        closeAncillaryFds(remainingFds)
                    }
                    if (surfaceDestroyed) break
                }
            } catch (t: Throwable) {
                consecutiveFailures++
                if (running.get()) {
                    AppLogger.w(TAG, "DAC display socket loop error for $displaySocketPath (attempt=$consecutiveFailures)", t)
                    onStateChanged(DacConnectionState.ERROR, t.message ?: t.javaClass.simpleName)
                }
            } finally {
                activeSocket = null
                runCatching { writer?.close() }.onFailure { t ->
                    AppLogger.w(TAG, "Error closing DAC display writer", t)
                }
                runCatching { socket?.close() }.onFailure { t ->
                    AppLogger.w(TAG, "Error closing DAC display LocalSocket", t)
                }
            }

            if (surfaceDestroyed || consecutiveFailures >= MAX_RECONNECT_ATTEMPTS) {
                break
            }

            if (running.get() && !Thread.currentThread().isInterrupted) {
                val shift = (consecutiveFailures - 1).coerceIn(0, 4)
                val backoffMs = (RECONNECT_BACKOFF_MS shl shift).coerceAtMost(MAX_RECONNECT_BACKOFF_MS)
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        onStateChanged(DacConnectionState.DISCONNECTED, null)
    }

    private fun drainCompletedLines(buffer: ByteArrayOutputStream): List<String> {
        val raw = buffer.toByteArray()
        val lines = mutableListOf<String>()
        var start = 0
        for (i in raw.indices) {
            if (raw[i] == '\n'.code.toByte()) {
                val len = i - start
                if (len > 0) {
                    val line = String(raw, start, len, StandardCharsets.UTF_8).trim()
                    if (line.isNotEmpty()) {
                        lines.add(line)
                    }
                }
                start = i + 1
            }
        }
        if (start > 0) {
            buffer.reset()
            if (start < raw.size) {
                buffer.write(raw, start, raw.size - start)
            }
        }
        return lines
    }

    internal fun dispatchRawLine(
        rawLine: String,
        fds: Array<FileDescriptor>?,
        fdCloser: (Array<FileDescriptor>?) -> Unit = ::closeAncillaryFds
    ): DacDisplayControlMessage? {
        val msg = DacDisplayControlMessage.parseOrNull(rawLine)
        if (msg == null) {
            fdCloser(fds)
            return null
        }
        dispatchMessage(msg, fds, fdCloser)
        return msg
    }

    internal fun dispatchMessage(
        msg: DacDisplayControlMessage,
        fds: Array<FileDescriptor>?,
        fdCloser: (Array<FileDescriptor>?) -> Unit = ::closeAncillaryFds
    ) {
        var primaryOwnedByConsumer = false
        try {
            onControlMessage(msg)
            if (fds != null && fds.isNotEmpty()) {
                val consumer = fdConsumer ?: DacFrameConsumerRegistry.resolve(msg)
                if (consumer != null) {
                    primaryOwnedByConsumer = consumer.onFrameFd(fds[0], msg)
                }
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Error handling DAC display message ${msg.type}", t)
            onStateChanged(DacConnectionState.ERROR, t.message ?: t.javaClass.simpleName)
        } finally {
            if (fds != null && fds.isNotEmpty()) {
                if (!primaryOwnedByConsumer) {
                    fdCloser(fds)
                } else if (fds.size > 1) {
                    fdCloser(fds.copyOfRange(1, fds.size))
                }
            }
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { activeSocket?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Error closing active DAC display socket", t)
        }
        val t = workerThread
        workerThread = null
        if (t != null) {
            t.interrupt()
            try {
                t.join(JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    companion object {
        private const val TAG = "AICL_DAC_DISPLAY_SOCK"
        private const val READ_CHUNK_BYTES = 4096
        private const val MAX_LINE_BYTES = 64 * 1024
        private const val SOCKET_READ_TIMEOUT_MS = 5_000
        private const val RECONNECT_BACKOFF_MS = 250L
        private const val MAX_RECONNECT_BACKOFF_MS = 2_000L
        private const val MAX_RECONNECT_ATTEMPTS = 12
        private const val JOIN_TIMEOUT_MS = 300L

        internal fun closeAncillaryFds(fds: Array<FileDescriptor>?) {
            if (fds == null) return
            for (fd in fds) {
                if (fd.valid()) {
                    try {
                        Os.close(fd)
                    } catch (t: Throwable) {
                        AppLogger.w(TAG, "Failed closing ancillary FD", t)
                    }
                }
            }
        }
    }
}
