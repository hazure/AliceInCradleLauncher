package com.aliceincradle.launcher.display

import android.os.Build
import android.view.Surface
import com.aliceincradle.launcher.logging.AppLogger
import java.io.Closeable
import java.io.FileDescriptor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * JNI-backed [AhbNativeSurfacePresenter] for zero-copy `AHardwareBuffer` FD presentation
 * onto an Android [Surface] (`ANativeWindow`).
 *
 * Gracefully degrades (returning `false` so [DacDisplayFrameSource] falls back to the
 * LINEAR SHM `DirectByteBuffer` path) when the optional `libaicl_ahb_jni.so` native bridge
 * is unavailable, on API < 26, or when no valid [Surface] is attached.
 */
class AhbNativeSurfacePresenterImpl(
    private val nativeBridge: NativeAhbBridge = JniNativeAhbBridge
) : AhbNativeSurfacePresenter, Closeable {

    interface NativeAhbBridge {
        fun isLoaded(): Boolean
        fun presentFdToSurface(
            surface: Surface,
            fd: FileDescriptor,
            width: Int,
            height: Int,
            format: String
        ): Boolean
    }

    private val attachedSurface = AtomicReference<Surface?>(null)
    private val closed = AtomicBoolean(false)

    fun attachSurface(surface: Surface?) {
        if (closed.get()) return
        attachedSurface.set(surface)
    }

    fun detachSurface() {
        attachedSurface.set(null)
    }

    fun isNativeBridgeReady(): Boolean = !closed.get() && nativeBridge.isLoaded()

    override fun presentAhbFd(
        fd: FileDescriptor,
        width: Int,
        height: Int,
        format: String
    ): Boolean {
        if (closed.get() || width <= 0 || height <= 0) return false
        if (!fd.valid()) return false
        if (!format.equals(FORMAT_AHB, ignoreCase = true)) return false
        val surface = attachedSurface.get() ?: return false
        if (!surface.isValid) return false
        if (!nativeBridge.isLoaded()) return false

        return try {
            nativeBridge.presentFdToSurface(surface, fd, width, height, format)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "AHB native surface presentation failed; falling back to SHM path", t)
            false
        }
    }

    override fun close() {
        closed.set(true)
        attachedSurface.set(null)
    }

    object JniNativeAhbBridge : NativeAhbBridge {
        private val loadAttempted = AtomicBoolean(false)
        @Volatile
        private var loaded = false

        override fun isLoaded(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            if (loadAttempted.compareAndSet(false, true)) {
                loaded = try {
                    System.loadLibrary(NATIVE_LIB_NAME)
                    true
                } catch (t: UnsatisfiedLinkError) {
                    AppLogger.d(TAG, "Optional $NATIVE_LIB_NAME not loaded (${t.message}); SHM fallback active")
                    false
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Unexpected error loading $NATIVE_LIB_NAME", t)
                    false
                }
            }
            return loaded
        }

        override fun presentFdToSurface(
            surface: Surface,
            fd: FileDescriptor,
            width: Int,
            height: Int,
            format: String
        ): Boolean {
            if (!isLoaded()) return false
            return nativePresentAhbFd(surface, fd, width, height, format)
        }

        @JvmStatic
        private external fun nativePresentAhbFd(
            surface: Surface,
            fd: FileDescriptor,
            width: Int,
            height: Int,
            format: String
        ): Boolean
    }

    companion object {
        private const val TAG = "AICL_AHB_PRESENTER"
        private const val NATIVE_LIB_NAME = "aicl_ahb_jni"
        const val FORMAT_AHB = "AHB"
    }
}
