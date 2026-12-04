package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class DisplayFrameInfo(
    val width: Int,
    val height: Int,
    val bitsPerPixel: Int,
    val bytesPerLine: Int,
    val pixelOffset: Long
)

/**
 * Decoupled frame source abstraction for rendering guest display output to an Android Surface.
 * Supports Xvfb `-fbdir` ([XvfbFbdirFrameSource]) and Bionic DAC ([DacDisplayFrameSource]).
 */
interface DisplayFrameSource : Closeable {
    val sourceId: String
    fun isAvailable(): Boolean
    fun readHeader(): DisplayFrameInfo?
    fun readFrameArgb(destArgb: IntArray): DisplayFrameInfo?

    /**
     * Optional event-driven hook invoked whenever a new frame is ready (e.g. DAC `frame_presented`).
     * Polling sources (such as Xvfb) can leave this as a no-op.
     */
    fun setFrameAvailableListener(listener: (() -> Unit)?) = Unit
}

typealias DisplayFrameSourceCreator = (RuntimeDisplayDescriptor, (DacDisplayStats) -> Unit) -> DisplayFrameSource?

object DisplayFrameSourceFactory {
    private val creators = ConcurrentHashMap<String, DisplayFrameSourceCreator>()

    init {
        val xvfbCreator: DisplayFrameSourceCreator = { desc, _ ->
            desc.framebufferFile?.let { file -> XvfbFbdirFrameSource(file) }
        }
        val dacCreator: DisplayFrameSourceCreator = { desc, onDacStatsChanged ->
            desc.displaySocketPath?.takeIf { it.isNotBlank() }?.let { sockPath ->
                DacDisplayFrameSource(
                    displaySocketPath = sockPath,
                    sessionId = desc.sessionId,
                    onStatsChanged = onDacStatsChanged
                )
            }
        }
        register(RuntimeDisplayDescriptor.KIND_XVFB_FBDIR, xvfbCreator)
        register(RuntimeDisplayDescriptor.TRANSPORT_XVFB_FBDIR, xvfbCreator)
        register(RuntimeDisplayDescriptor.TRANSPORT_SHM_FB, xvfbCreator)
        register(RuntimeDisplayDescriptor.KIND_BIONIC_DAC, dacCreator)
        register(RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC, dacCreator)
    }

    fun register(key: String, creator: DisplayFrameSourceCreator) {
        if (key.isNotBlank()) {
            creators[key] = creator
        }
    }

    fun unregister(key: String) {
        creators.remove(key)
    }

    fun listRegisteredKeys(): Set<String> = creators.keys.toSet()

    fun create(
        descriptor: RuntimeDisplayDescriptor?,
        onDacStatsChanged: (DacDisplayStats) -> Unit = {}
    ): DisplayFrameSource? {
        if (descriptor == null || !descriptor.isActive) return null
        if (!descriptor.displaySocketPath.isNullOrBlank()) {
            val dacCreator = creators[descriptor.transport] ?: creators[RuntimeDisplayDescriptor.KIND_BIONIC_DAC]
            if (dacCreator != null) {
                return dacCreator(descriptor, onDacStatsChanged)
            }
        }
        val byTransport = descriptor.transport.takeIf { it.isNotBlank() }?.let { creators[it] }
        if (byTransport != null) {
            byTransport(descriptor, onDacStatsChanged)?.let { return it }
        }
        val byKind = descriptor.kind.takeIf { it.isNotBlank() }?.let { creators[it] }
        return byKind?.invoke(descriptor, onDacStatsChanged)
    }

    fun createFromPath(
        displayKind: String?,
        framebufferPath: String?,
        isActive: Boolean,
        displaySocketPath: String? = null,
        sessionId: String = "",
        onDacStatsChanged: (DacDisplayStats) -> Unit = {}
    ): DisplayFrameSource? {
        if (!isActive) return null
        if (!displaySocketPath.isNullOrBlank()) {
            return create(
                RuntimeDisplayDescriptor(
                    kind = displayKind ?: RuntimeDisplayDescriptor.KIND_BIONIC_DAC,
                    isActive = true,
                    sessionId = sessionId,
                    displaySocketPath = displaySocketPath,
                    transport = RuntimeDisplayDescriptor.TRANSPORT_AHB_DAC
                ),
                onDacStatsChanged = onDacStatsChanged
            )
        }
        if (framebufferPath.isNullOrBlank()) return null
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
