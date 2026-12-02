package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.logging.AppLogger
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * [DisplayFrameSource] backed by Go `DACDisplayServer` over a Unix Domain Socket.
 * Receives control frames (`hello`, `surface_ready`, `surface_resize`, `frame_presented`,
 * `surface_destroyed`) and zero-copy `SCM_RIGHTS` FDs via [ShmFdFrameConsumer] / optional
 * [AhbNativeSurfacePresenter].
 */
class DacDisplayFrameSource(
    private val displaySocketPath: String,
    private val sessionId: String,
    private val ahbPresenter: AhbNativeSurfacePresenter? = null,
    private val onStatsChanged: (DacDisplayStats) -> Unit = {},
    private val autoConnect: Boolean = true
) : DisplayFrameSource, ShmFdFrameConsumer {

    private data class FrameSnapshot(
        val info: DisplayFrameInfo,
        val pixelsArgb: IntArray
    )

    override val sourceId: String = "ahb_dac"

    private val started = AtomicBoolean(false)
    private val lock = Any()
    private val latestSnapshot = AtomicReference<FrameSnapshot?>(null)
    private val frameAvailableListener = AtomicReference<(() -> Unit)?>(null)
    private var currentInfo: DisplayFrameInfo? = null
    private var directReadBuffer: ByteBuffer? = null
    private var stats = DacDisplayStats()

    private val socketClient = DacDisplaySocketClient(
        displaySocketPath = displaySocketPath,
        sessionId = sessionId,
        onControlMessage = ::handleControlMessage,
        fdConsumer = this,
        onStateChanged = { state, err ->
            updateStats { it.copy(state = state, lastError = err) }
        }
    )

    override fun isAvailable(): Boolean = displaySocketPath.isNotBlank()

    override fun setFrameAvailableListener(listener: (() -> Unit)?) {
        frameAvailableListener.set(listener)
    }

    private fun notifyFrameAvailable() {
        frameAvailableListener.get()?.invoke()
    }

    fun currentStats(): DacDisplayStats = synchronized(lock) { stats }

    override fun readHeader(): DisplayFrameInfo? {
        ensureStarted()
        latestSnapshot.get()?.let { return it.info }
        return synchronized(lock) { currentInfo }
    }

    override fun readFrameArgb(destArgb: IntArray): DisplayFrameInfo? {
        ensureStarted()
        val snap = latestSnapshot.get() ?: return null
        val count = snap.pixelsArgb.size
        if (destArgb.size < count) return null
        System.arraycopy(snap.pixelsArgb, 0, destArgb, 0, count)
        return snap.info
    }

    override fun onFrameFd(fd: FileDescriptor, message: DacDisplayControlMessage): Boolean {
        val w = message.width.takeIf { it > 0 } ?: synchronized(lock) { currentInfo?.width ?: 0 }
        val h = message.height.takeIf { it > 0 } ?: synchronized(lock) { currentInfo?.height ?: 0 }
        if (w <= 0 || h <= 0) {
            DacDisplaySocketClient.closeAncillaryFds(arrayOf(fd))
            return false
        }

        if (ahbPresenter != null && ahbPresenter.presentAhbFd(fd, w, h, message.format)) {
            DacDisplaySocketClient.closeAncillaryFds(arrayOf(fd))
            updateStats { it.copy(frameCount = it.frameCount + 1L, width = w, height = h) }
            notifyFrameAvailable()
            return true
        }

        val strideBytes = if (message.stride >= w * 4) message.stride else w * 4
        val requiredBytesLong = strideBytes.toLong() * h.toLong()
        if (requiredBytesLong <= 0L || requiredBytesLong > MAX_FRAME_BYTES) {
            DacDisplaySocketClient.closeAncillaryFds(arrayOf(fd))
            return false
        }
        val requiredBytes = requiredBytesLong.toInt()
        val isBgra = message.format.equals("BGRA8888", ignoreCase = true)

        return try {
            FileInputStream(fd).use { fis ->
                val channel = fis.channel
                val size = runCatching { channel.size() }.getOrDefault(-1L)
                if (size < requiredBytesLong) {
                    val errMsg = "Unmappable or truncated frame FD (size=$size, required=$requiredBytesLong)"
                    AppLogger.w(TAG, errMsg)
                    updateStats { it.copy(lastError = errMsg) }
                    return false
                }

                val readBuf = synchronized(lock) {
                    val existing = directReadBuffer
                    if (existing != null && existing.capacity() >= requiredBytes) {
                        existing
                    } else {
                        ByteBuffer.allocateDirect(requiredBytes).also { directReadBuffer = it }
                    }
                }
                readBuf.clear()
                readBuf.limit(requiredBytes)
                var filePos = 0L
                while (readBuf.hasRemaining()) {
                    val n = channel.read(readBuf, filePos)
                    if (n <= 0) break
                    filePos += n
                }
                if (readBuf.hasRemaining()) {
                    return false
                }
                readBuf.flip()

                val decoded = IntArray(w * h)
                var dstIdx = 0
                for (y in 0 until h) {
                    val rowBase = y * strideBytes
                    for (x in 0 until w) {
                        val pxOff = rowBase + x * 4
                        val b0 = readBuf.get(pxOff).toInt() and 0xFF
                        val b1 = readBuf.get(pxOff + 1).toInt() and 0xFF
                        val b2 = readBuf.get(pxOff + 2).toInt() and 0xFF
                        decoded[dstIdx++] = if (isBgra) {
                            // BGRA8888 bytes [B, G, R, A] -> Android ARGB_8888 0xFFRRGGBB
                            (0xFF shl 24) or (b2 shl 16) or (b1 shl 8) or b0
                        } else {
                            // RGBA8888 bytes [R, G, B, A] -> Android ARGB_8888 0xFFRRGGBB
                            (0xFF shl 24) or (b0 shl 16) or (b1 shl 8) or b2
                        }
                    }
                }

                val info = DisplayFrameInfo(
                    width = w,
                    height = h,
                    bitsPerPixel = 32,
                    bytesPerLine = strideBytes,
                    pixelOffset = 0L
                )
                synchronized(lock) {
                    currentInfo = info
                }
                latestSnapshot.set(FrameSnapshot(info = info, pixelsArgb = decoded))
                updateStats { it.copy(frameCount = it.frameCount + 1L, width = w, height = h, lastError = null) }
                notifyFrameAvailable()
                true
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading SHM frame FD (AHB FD without AhbNativeSurfacePresenter?)", t)
            updateStats { it.copy(lastError = t.message ?: t.javaClass.simpleName) }
            false
        }
    }

    internal fun handleControlMessage(msg: DacDisplayControlMessage) {
        synchronized(lock) {
            if (msg.type == DacDisplayControlMessage.TYPE_SURFACE_DESTROYED) {
                latestSnapshot.set(null)
                currentInfo = null
            } else if (msg.width > 0 && msg.height > 0) {
                val stride = if (msg.stride >= msg.width * 4) msg.stride else msg.width * 4
                val prev = currentInfo
                val dimensionsChanged = prev != null && (prev.width != msg.width || prev.height != msg.height)
                if (msg.type == DacDisplayControlMessage.TYPE_SURFACE_RESIZE || dimensionsChanged) {
                    latestSnapshot.set(null)
                }
                currentInfo = DisplayFrameInfo(
                    width = msg.width,
                    height = msg.height,
                    bitsPerPixel = 32,
                    bytesPerLine = stride,
                    pixelOffset = 0L
                )
            }
        }
        updateStats { prev ->
            val nextFrames = if ((msg.type == DacDisplayControlMessage.TYPE_FRAME_PRESENTED ||
                    msg.type == DacDisplayControlMessage.TYPE_FRAME_PRESENT) && !msg.hasFd
            ) {
                prev.frameCount + 1L
            } else {
                prev.frameCount
            }
            prev.copy(
                frameCount = nextFrames,
                width = if (msg.width > 0) msg.width else prev.width,
                height = if (msg.height > 0) msg.height else prev.height,
                lastMessageType = msg.type,
                lastError = if (msg.type == DacDisplayControlMessage.TYPE_ERROR) msg.message else prev.lastError
            )
        }
        if (msg.type == DacDisplayControlMessage.TYPE_FRAME_PRESENTED ||
            msg.type == DacDisplayControlMessage.TYPE_FRAME_PRESENT
        ) {
            notifyFrameAvailable()
        }
    }

    private fun ensureStarted() {
        if (autoConnect && started.compareAndSet(false, true)) {
            socketClient.start()
        }
    }

    private inline fun updateStats(transform: (DacDisplayStats) -> DacDisplayStats) {
        val snapshot = synchronized(lock) {
            stats = transform(stats)
            stats
        }
        onStatsChanged(snapshot)
    }

    override fun close() {
        frameAvailableListener.set(null)
        latestSnapshot.set(null)
        socketClient.close()
    }

    companion object {
        private const val TAG = "AICL_DAC_FRAME_SRC"
        private const val MAX_FRAME_BYTES = 64L * 1024L * 1024L
    }
}
