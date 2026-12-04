package com.aliceincradle.launcher.display

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceHolder
import com.aliceincradle.launcher.logging.AppLogger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Renders frames from a [DisplayFrameSource] onto an Android [SurfaceHolder] at ~30fps
 * with aspect-ratio-preserving scaling, viewport reporting via [DisplayViewportMapper],
 * and single-buffer reuse.
 */
class GameDisplayRenderer(
    private val frameSource: DisplayFrameSource,
    private val targetFps: Int = DEFAULT_TARGET_FPS,
    private val onFirstFrameRendered: (DisplayFrameInfo) -> Unit = {},
    private val onViewportUpdated: (DisplayViewportRect) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private val framePending = AtomicBoolean(false)
    private val frameSignalLock = Object()
    private var renderThread: Thread? = null

    fun notifyFrameAvailable() {
        framePending.set(true)
        synchronized(frameSignalLock) {
            frameSignalLock.notifyAll()
        }
    }

    fun start(holder: SurfaceHolder) {
        if (!running.compareAndSet(false, true)) return
        val intervalMs = (1000L / targetFps.coerceAtLeast(1)).coerceAtLeast(1L)
        frameSource.setFrameAvailableListener { notifyFrameAvailable() }
        renderThread = Thread({
            var pixelBuffer = IntArray(0)
            var bitmap: Bitmap? = null
            var firstFrameNotified = false
            val srcRect = Rect()
            val dstRect = RectF()
            try {
                while (running.get() && !Thread.currentThread().isInterrupted) {
                    val frameStartMs = System.currentTimeMillis()
                    val header = frameSource.readHeader()
                    if (header != null) {
                        val pixelCount = header.width * header.height
                        if (pixelBuffer.size < pixelCount) {
                            pixelBuffer = IntArray(pixelCount)
                        }
                        val currentBitmap = bitmap
                        if (currentBitmap == null ||
                            currentBitmap.width != header.width ||
                            currentBitmap.height != header.height
                        ) {
                            currentBitmap?.recycle()
                            bitmap = Bitmap.createBitmap(
                                header.width,
                                header.height,
                                Bitmap.Config.ARGB_8888
                            )
                        }
                        val renderedInfo = frameSource.readFrameArgb(pixelBuffer)
                        if (renderedInfo != null) {
                            val renderedPixels = renderedInfo.width * renderedInfo.height
                            if (renderedPixels > pixelBuffer.size) {
                                pixelBuffer = IntArray(renderedPixels)
                                continue
                            }
                            var activeBitmap = bitmap
                            if (activeBitmap == null ||
                                activeBitmap.width != renderedInfo.width ||
                                activeBitmap.height != renderedInfo.height
                            ) {
                                activeBitmap?.recycle()
                                activeBitmap = Bitmap.createBitmap(
                                    renderedInfo.width,
                                    renderedInfo.height,
                                    Bitmap.Config.ARGB_8888
                                )
                                bitmap = activeBitmap
                            }
                            activeBitmap.setPixels(
                                pixelBuffer,
                                0,
                                renderedInfo.width,
                                0,
                                0,
                                renderedInfo.width,
                                renderedInfo.height
                            )
                            drawBitmapToSurface(holder, activeBitmap, srcRect, dstRect)
                            if (!firstFrameNotified) {
                                firstFrameNotified = true
                                onFirstFrameRendered(renderedInfo)
                            }
                        }
                    }
                    val elapsedMs = System.currentTimeMillis() - frameStartMs
                    val waitMs = intervalMs - elapsedMs
                    if (waitMs > 0L && !framePending.getAndSet(false)) {
                        synchronized(frameSignalLock) {
                            if (!framePending.get() && running.get()) {
                                frameSignalLock.wait(waitMs)
                            }
                        }
                        framePending.set(false)
                    } else {
                        framePending.set(false)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "GameDisplayRenderer loop terminated with error", t)
            } finally {
                frameSource.setFrameAvailableListener(null)
                bitmap?.recycle()
                runCatching { frameSource.close() }.onFailure { t ->
                    AppLogger.w(TAG, "Failed closing DisplayFrameSource", t)
                }
            }
        }, "aicl-display-renderer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        synchronized(frameSignalLock) {
            frameSignalLock.notifyAll()
        }
        val thread = renderThread
        renderThread = null
        if (thread != null) {
            thread.interrupt()
            try {
                thread.join(STOP_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } else {
            runCatching { frameSource.close() }.onFailure { t ->
                AppLogger.w(TAG, "Failed closing idle DisplayFrameSource", t)
            }
        }
    }

    private fun drawBitmapToSurface(
        holder: SurfaceHolder,
        bitmap: Bitmap,
        srcRect: Rect,
        dstRect: RectF
    ) {
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        val canvas = try {
            holder.lockCanvas()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed locking surface canvas", t)
            null
        } ?: return

        try {
            canvas.drawColor(Color.BLACK)
            val viewW = canvas.width.toFloat()
            val viewH = canvas.height.toFloat()
            val bmpW = bitmap.width.toFloat()
            val bmpH = bitmap.height.toFloat()
            if (viewW > 0f && viewH > 0f && bmpW > 0f && bmpH > 0f) {
                val viewport = DisplayViewportMapper.computeAspectFitViewport(viewW, viewH, bmpW, bmpH)
                onViewportUpdated(viewport)
                srcRect.set(0, 0, bitmap.width, bitmap.height)
                dstRect.set(viewport.left, viewport.top, viewport.right, viewport.bottom)
                canvas.drawBitmap(bitmap, srcRect, dstRect, null)
            }
        } finally {
            try {
                holder.unlockCanvasAndPost(canvas)
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed unlocking surface canvas", t)
            }
        }
    }

    companion object {
        private const val TAG = "AICL_DISPLAY_RENDERER"
        const val DEFAULT_TARGET_FPS = 30
        private const val STOP_JOIN_TIMEOUT_MS = 300L
    }
}
