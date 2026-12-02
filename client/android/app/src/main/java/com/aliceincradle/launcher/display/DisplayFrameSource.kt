package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import java.io.Closeable
import java.io.File

data class DisplayFrameInfo(
    val width: Int,
    val height: Int,
    val bitsPerPixel: Int,
    val bytesPerLine: Int,
    val pixelOffset: Long
)

/**
 * Decoupled frame source abstraction for rendering guest display output to an Android Surface.
 * Route 1 uses [XvfbFbdirFrameSource]; future Bionic Wine + Go backends can plug in a new implementation
 * without changing UI or renderer code.
 */
interface DisplayFrameSource : Closeable {
    val sourceId: String
    fun isAvailable(): Boolean
    fun readHeader(): DisplayFrameInfo?
    fun readFrameArgb(destArgb: IntArray): DisplayFrameInfo?
}

object DisplayFrameSourceFactory {
    fun create(descriptor: RuntimeDisplayDescriptor?): DisplayFrameSource? {
        if (descriptor == null || !descriptor.isActive) return null
        return when (descriptor.kind) {
            RuntimeDisplayDescriptor.KIND_XVFB_FBDIR ->
                descriptor.framebufferFile?.let { file -> XvfbFbdirFrameSource(file) }
            else -> null
        }
    }

    fun createFromPath(displayKind: String?, framebufferPath: String?, isActive: Boolean): DisplayFrameSource? {
        if (!isActive || framebufferPath.isNullOrBlank()) return null
        val kind = displayKind ?: RuntimeDisplayDescriptor.KIND_XVFB_FBDIR
        return create(
            RuntimeDisplayDescriptor(
                kind = kind,
                framebufferFile = File(framebufferPath),
                isActive = isActive
            )
        )
    }
}
