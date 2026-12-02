package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.logging.AppLogger
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean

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

    override val sourceId: String = "ahb_dac"

    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var currentInfo: DisplayFrameInfo? = null
    private var latestPixels: IntArray = IntArray(0)
    private var hasPixelFrame = false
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

    fun currentStats(): DacDisplayStats = synchronized(lock) { stats }

    override fun readHeader(): DisplayFrameInfo? {
        ensureStarted()
        return synchronized(lock) { currentInfo }
    }

    override fun readFrameArgb(destArgb: IntArray): DisplayFrameInfo? {
        ensureStarted()
        return synchronized(lock) {
            val info = currentInfo ?: return@synchronized null
            if (!hasPixelFrame) return@synchronized null
            val count = info.width * info.height
            if (destArgb.size < count || latestPixels.size < count) return@synchronized null
            System.arraycopy(latestPixels, 0, destArgb, 0, count)
            info
        }
    }

    override fun onFrameFd(fd: FileDescriptor, message: DacDisplayControlMessage): Boolean {
        val w = message.width.takeIf { it > 0 } ?: synchronized(lock) { currentInfo?.width ?: 0 }
        val h = message.height.takeIf { it > 0 } ?: synchronized(lock) { currentInfo?.height ?: 0 }
        if (w <= 0 || h <= 0) return false

        if (ahbPresenter != null && ahbPresenter.presentAhbFd(fd, w, h, message.format)) {
            updateStats { it.copy(frameCount = it.frameCount + 1L, width = w, height = h) }
            return true
        }

        val strideBytes = if (message.stride >= w * 4) message.stride else w * 4
        val requiredBytes = strideBytes.toLong() * h.toLong()
        return try {
            FileInputStream(fd).use { fis ->
                val channel = fis.channel
                val size = channel.size()
                if (size < requiredBytes) return false
                val mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0L, requiredBytes)
                mapped.order(ByteOrder.LITTLE_ENDIAN)
                val count = w * h
                synchronized(lock) {
                    if (latestPixels.size < count) {
                        latestPixels = IntArray(count)
                    }
                    if (strideBytes == w * 4) {
                        mapped.asIntBuffer().get(latestPixels, 0, count)
                    } else {
                        var dst = 0
                        for (y in 0 until h) {
                            mapped.position(y * strideBytes)
                            mapped.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(latestPixels, dst, w)
                            dst += w
                        }
                    }
                    val alpha = 0xFF000000.toInt()
                    for (i in 0 until count) {
                        latestPixels[i] = latestPixels[i] or alpha
                    }
                    currentInfo = DisplayFrameInfo(
                        width = w,
                        height = h,
                        bitsPerPixel = 32,
                        bytesPerLine = strideBytes,
                        pixelOffset = 0L
                    )
                    hasPixelFrame = true
                }
                updateStats { it.copy(frameCount = it.frameCount + 1L, width = w, height = h) }
                true
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed mapping SHM frame FD", t)
            false
        }
    }

    internal fun handleControlMessage(msg: DacDisplayControlMessage) {
        synchronized(lock) {
            if (msg.width > 0 && msg.height > 0) {
                val stride = if (msg.stride >= msg.width * 4) msg.stride else msg.width * 4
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
        socketClient.close()
    }

    companion object {
        private const val TAG = "AICL_DAC_FRAME_SRC"
    }
}
