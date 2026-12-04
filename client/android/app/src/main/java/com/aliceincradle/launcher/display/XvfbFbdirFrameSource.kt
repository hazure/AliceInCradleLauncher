package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Reads Xvfb `-fbdir` XWD v7 shared-memory framebuffer files via `FileChannel.map(READ_ONLY)`.
 * Dynamically parses the big-endian XWD v7 header and converts 32-bit pixels to Android ARGB_8888
 * with `0xFF000000` opaque alpha.
 */
class XvfbFbdirFrameSource(
    private val framebufferFile: File
) : DisplayFrameSource {

    override val sourceId: String = "xvfb_fbdir"

    private var raf: RandomAccessFile? = null
    private var channel: FileChannel? = null
    private var mappedBuffer: MappedByteBuffer? = null
    private var mappedLength: Long = -1L

    override fun isAvailable(): Boolean = framebufferFile.isFile && framebufferFile.length() >= MIN_XWD_HEADER_BYTES

    @Synchronized
    override fun readHeader(): DisplayFrameInfo? {
        val buf = ensureMapped() ?: return null
        return parseHeader(buf, mappedLength)
    }

    @Synchronized
    override fun readFrameArgb(destArgb: IntArray): DisplayFrameInfo? {
        val buf = ensureMapped() ?: return null
        val info = parseHeader(buf, mappedLength) ?: return null
        val pixelCount = info.width * info.height
        if (destArgb.size < pixelCount) return null

        val pixelOrder = if (buf.getInt(OFFSET_BYTE_ORDER) == XWD_MSB_FIRST) {
            ByteOrder.BIG_ENDIAN
        } else {
            ByteOrder.LITTLE_ENDIAN
        }
        val view = buf.duplicate().order(pixelOrder)
        val baseOffset = info.pixelOffset.toInt()
        val rowBytes = info.width * 4

        if (info.bytesPerLine == rowBytes) {
            view.position(baseOffset)
            view.slice().order(pixelOrder).asIntBuffer().get(destArgb, 0, pixelCount)
        } else {
            var dstOffset = 0
            for (y in 0 until info.height) {
                val rowStart = (info.pixelOffset + y.toLong() * info.bytesPerLine.toLong()).toInt()
                view.position(rowStart)
                view.slice().order(pixelOrder).asIntBuffer().get(destArgb, dstOffset, info.width)
                dstOffset += info.width
            }
        }

        val alphaMask = ALPHA_OPAQUE_MASK
        for (i in 0 until pixelCount) {
            destArgb[i] = destArgb[i] or alphaMask
        }
        return info
    }

    @Synchronized
    override fun close() {
        mappedBuffer = null
        mappedLength = -1L
        runCatching { channel?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Failed closing framebuffer channel", t)
        }
        runCatching { raf?.close() }.onFailure { t ->
            AppLogger.w(TAG, "Failed closing framebuffer file", t)
        }
        channel = null
        raf = null
    }

    private fun ensureMapped(): MappedByteBuffer? {
        if (!framebufferFile.isFile) return null
        val currentLength = framebufferFile.length()
        if (currentLength < MIN_XWD_HEADER_BYTES) return null

        val existing = mappedBuffer
        if (existing != null && currentLength == mappedLength) {
            return existing
        }

        close()
        return try {
            val openedRaf = RandomAccessFile(framebufferFile, "r")
            val openedChannel = openedRaf.channel
            val size = openedChannel.size()
            if (size < MIN_XWD_HEADER_BYTES) {
                openedChannel.close()
                openedRaf.close()
                return null
            }
            val mapped = openedChannel.map(FileChannel.MapMode.READ_ONLY, 0L, size)
            mapped.order(ByteOrder.BIG_ENDIAN)
            raf = openedRaf
            channel = openedChannel
            mappedBuffer = mapped
            mappedLength = size
            mapped
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed mapping framebuffer ${framebufferFile.absolutePath}", t)
            close()
            null
        }
    }

    private fun parseHeader(buf: MappedByteBuffer, totalSize: Long): DisplayFrameInfo? {
        if (totalSize < MIN_XWD_HEADER_BYTES) return null
        val headerView = buf.duplicate().order(ByteOrder.BIG_ENDIAN)
        val headerSize = headerView.getInt(OFFSET_HEADER_SIZE)
        val fileVersion = headerView.getInt(OFFSET_FILE_VERSION)
        val width = headerView.getInt(OFFSET_PIXMAP_WIDTH)
        val height = headerView.getInt(OFFSET_PIXMAP_HEIGHT)
        val bitsPerPixel = headerView.getInt(OFFSET_BITS_PER_PIXEL)
        val bytesPerLine = headerView.getInt(OFFSET_BYTES_PER_LINE)
        val ncolors = headerView.getInt(OFFSET_NCOLORS)

        if (fileVersion != XWD_FILE_VERSION) return null
        if (headerSize < MIN_XWD_HEADER_BYTES) return null
        if (width !in 1..MAX_DIMENSION || height !in 1..MAX_DIMENSION) return null
        if (bitsPerPixel != SUPPORTED_BPP) return null
        if (bytesPerLine < width * 4) return null
        if (ncolors !in 0..MAX_NCOLORS) return null

        val pixelOffset = headerSize.toLong() + ncolors.toLong() * XWD_COLOR_ENTRY_BYTES
        val requiredBytes = pixelOffset + bytesPerLine.toLong() * height.toLong()
        if (pixelOffset > Int.MAX_VALUE || requiredBytes > totalSize) return null

        return DisplayFrameInfo(
            width = width,
            height = height,
            bitsPerPixel = bitsPerPixel,
            bytesPerLine = bytesPerLine,
            pixelOffset = pixelOffset
        )
    }

    companion object {
        private const val TAG = "AICL_XVFB_FBDIR"
        private const val MIN_XWD_HEADER_BYTES = 100L
        private const val XWD_FILE_VERSION = 7
        private const val XWD_MSB_FIRST = 1
        private const val SUPPORTED_BPP = 32
        private const val XWD_COLOR_ENTRY_BYTES = 12L
        private const val MAX_DIMENSION = 8192
        private const val MAX_NCOLORS = 65536
        private const val ALPHA_OPAQUE_MASK = 0xFF000000.toInt()

        private const val OFFSET_HEADER_SIZE = 0
        private const val OFFSET_FILE_VERSION = 4
        private const val OFFSET_PIXMAP_WIDTH = 16
        private const val OFFSET_PIXMAP_HEIGHT = 20
        private const val OFFSET_BYTE_ORDER = 28
        private const val OFFSET_BITS_PER_PIXEL = 44
        private const val OFFSET_BYTES_PER_LINE = 48
        private const val OFFSET_NCOLORS = 76
    }
}
