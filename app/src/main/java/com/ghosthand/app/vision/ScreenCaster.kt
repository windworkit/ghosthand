package com.ghosthand.app.vision

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import java.nio.ByteOrder

/**
 * Mirrors the default display into an ImageReader and hands full-resolution
 * [Frame]s to [onFrame].
 *
 *  - Throttles copies to one per [MIN_FRAME_INTERVAL_MS] but never drops the last
 *    image of a burst: a throttled image is picked up by a deferred copy, so the
 *    final state of an animation is always delivered (the old reader dropped it,
 *    which starved the agent on static screens).
 *  - Follows fold/unfold: when the captured content changes size the reader and
 *    virtual display are resized instead of ending Smart Play.
 */
class ScreenCaster(private val ctx: Context) {

    companion object {
        private const val TAG = "GhostHandCapture"
        /** Longest frame edge handed to vision. Cover 1080x2520 and inner 1968x2184 stay native. */
        private const val MAX_CAPTURE_DIMENSION = 2560
        private const val MIN_FRAME_INTERVAL_MS = 66L
    }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastCopyAt = 0L
    private var deferredPending = false
    private var captureWidth = 0
    private var captureHeight = 0
    private var densityDpi = 0
    private var frameSink: ((Frame, Long) -> Unit)? = null
    private var signalSink: (() -> Unit)? = null

    @Synchronized
    fun start(
        resultCode: Int,
        data: Intent,
        onStopped: () -> Unit = {},
        onSignal: () -> Unit = {},
        onFrame: (Frame, Long) -> Unit,
    ): Boolean {
        stop()
        val manager = ctx.getSystemService(MediaProjectionManager::class.java)
        val proj = manager.getMediaProjection(resultCode, data) ?: return false
        projection = proj
        frameSink = onFrame
        signalSink = onSignal

        val (width, height, dpi) = activeDisplaySize()
        captureWidth = width
        captureHeight = height
        densityDpi = dpi

        val thread = HandlerThread("GhostHandScreenCapture").apply { start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        try {
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "Screen capture was stopped by Android or the user")
                    if (stopIfCurrent(proj)) onStopped()
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) return
                    handler.post { resizeIfCurrent(proj, width, height) }
                }
            }
            projectionCallback = callback
            proj.registerCallback(callback, handler)

            val imageReader = newReader(width, height, handler)
            reader = imageReader
            val virtualDisplay = proj.createVirtualDisplay(
                "ghosthand", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface, null, handler,
            ) ?: throw IllegalStateException("Android did not create the screen-capture display")
            display = virtualDisplay
            Log.i(TAG, "Screen capture started at ${width}x$height")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start screen capture", e)
            stop()
            throw e
        }
    }

    private fun activeDisplaySize(): Triple<Int, Int, Int> {
        val targetDisplay = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val displayContext = if (targetDisplay != null) ctx.createDisplayContext(targetDisplay) else ctx
        val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && targetDisplay != null) {
            displayContext.createWindowContext(targetDisplay, WindowManager.LayoutParams.TYPE_APPLICATION, null)
        } else displayContext
        val metrics = windowContext.resources.displayMetrics
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { windowContext.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds }.getOrNull()
        } else null
        val realSize = Point()
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
            @Suppress("DEPRECATION")
            runCatching { targetDisplay?.getRealSize(realSize) }
        }
        val w = bounds?.width()?.takeIf { it > 0 } ?: realSize.x.takeIf { it > 0 } ?: metrics.widthPixels
        val h = bounds?.height()?.takeIf { it > 0 } ?: realSize.y.takeIf { it > 0 } ?: metrics.heightPixels
        val dpi = windowContext.resources.configuration.densityDpi.takeIf { it > 0 } ?: metrics.densityDpi
        return Triple(w, h, dpi)
    }

    private fun newReader(width: Int, height: Int, handler: Handler): ImageReader {
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ source -> onImageAvailable(source, handler) }, handler)
        return r
    }

    private fun onImageAvailable(source: ImageReader, handler: Handler) {
        signalSink?.invoke()
        val now = SystemClock.elapsedRealtime()
        val wait = MIN_FRAME_INTERVAL_MS - (now - lastCopyAt)
        if (wait > 0) {
            if (!deferredPending) {
                deferredPending = true
                handler.postDelayed({
                    deferredPending = false
                    if (reader === source) copyLatest(source)
                }, wait)
            }
            return
        }
        copyLatest(source)
    }

    private fun copyLatest(source: ImageReader) {
        val startedAt = SystemClock.elapsedRealtime()
        val image = try {
            source.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire screen frame", e)
            null
        } ?: return
        lastCopyAt = startedAt
        try {
            val width = image.width
            val height = image.height
            val plane = image.planes.firstOrNull() ?: return
            val pixelStride = plane.pixelStride.coerceAtLeast(1)
            val rowStridePx = plane.rowStride / pixelStride
            val scale = minOf(1f, MAX_CAPTURE_DIMENSION.toFloat() / maxOf(width, height))
            val ints = plane.buffer.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            val frame = if (scale >= 1f) {
                val out = IntArray(width * height)
                val row = IntArray(rowStridePx)
                for (y in 0 until height) {
                    ints.position(y * rowStridePx)
                    ints.get(row, 0, minOf(rowStridePx, ints.remaining()))
                    val base = y * width
                    for (x in 0 until width) out[base + x] = abgrToArgb(row[x])
                }
                Frame(width, height, out)
            } else {
                val fw = (width * scale).toInt().coerceAtLeast(1)
                val fh = (height * scale).toInt().coerceAtLeast(1)
                val out = IntArray(fw * fh)
                for (y in 0 until fh) {
                    val sy = (y / scale).toInt().coerceAtMost(height - 1)
                    for (x in 0 until fw) {
                        val sx = (x / scale).toInt().coerceAtMost(width - 1)
                        out[y * fw + x] = abgrToArgb(ints.get(sy * rowStridePx + sx))
                    }
                }
                Frame(fw, fh, out)
            }
            frameSink?.invoke(frame, startedAt)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process screen frame", e)
        } finally {
            image.close()
        }
    }

    private fun abgrToArgb(v: Int): Int =
        (v and 0xFF00FF00.toInt()) or ((v and 0xFF) shl 16) or ((v shr 16) and 0xFF)

    private fun resizeIfCurrent(expected: MediaProjection, width: Int, height: Int) {
        synchronized(this) {
            if (projection !== expected) return
            if (width == captureWidth && height == captureHeight) return
            val handler = captureHandler ?: return
            Log.i(TAG, "Captured display changed from ${captureWidth}x$captureHeight to ${width}x$height; resizing")
            val old = reader
            val fresh = newReader(width, height, handler)
            reader = fresh
            captureWidth = width
            captureHeight = height
            val dpi = activeDisplaySize().third
            densityDpi = dpi
            runCatching {
                display?.resize(width, height, dpi)
                display?.surface = fresh.surface
            }.onFailure { Log.e(TAG, "Virtual display resize failed", it) }
            runCatching { old?.setOnImageAvailableListener(null, null) }
            runCatching { old?.close() }
        }
    }

    private fun stopIfCurrent(expected: MediaProjection): Boolean =
        synchronized(this) {
            if (projection !== expected) false else { stopLocked(); true }
        }

    @Synchronized
    fun stop() { stopLocked() }

    private fun stopLocked() {
        val oldReader = reader
        val oldDisplay = display
        val oldProjection = projection
        val oldCallback = projectionCallback
        val oldThread = captureThread
        reader = null
        display = null
        projection = null
        projectionCallback = null
        captureThread = null
        captureHandler = null
        frameSink = null
        signalSink = null
        lastCopyAt = 0L
        deferredPending = false
        captureWidth = 0
        captureHeight = 0
        runCatching { oldReader?.setOnImageAvailableListener(null, null) }
        runCatching { oldDisplay?.release() }
        runCatching { oldReader?.close() }
        if (oldProjection != null) {
            if (oldCallback != null) runCatching { oldProjection.unregisterCallback(oldCallback) }
            runCatching { oldProjection.stop() }
        }
        runCatching { oldThread?.quitSafely() }
    }
}
