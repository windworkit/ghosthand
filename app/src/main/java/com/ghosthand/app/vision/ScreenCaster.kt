package com.ghosthand.app.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.ghosthand.app.agent.AgentBus

class ScreenCaster(private val ctx: Context) {

    companion object {
        private const val TAG = "GhostHandCapture"
        // Keep screen analysis lightweight on phones with high-resolution foldable displays.
        // Pixel Flow has cubes a few pixels wide and moving pigs, so it needs more of both.
        private val MAX_CAPTURE_DIMENSION get() = if (com.ghosthand.app.agent.PixelFlow.build) 1680 else 720
        private const val MIN_FRAME_INTERVAL_MS = 400L
    }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var newest: NewestImage? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastFrameAt = 0L
    private var captureWidth = 0
    private var captureHeight = 0

    @Synchronized
    fun start(
        resultCode: Int,
        data: Intent,
        onStopped: () -> Unit = {},
        /**
         * Set: every capture is announced here with the function that fetches the newest one, at the
         * reduced size, and [onFrame] is never called. The caller's thread does the copying.
         */
        onArrived: ((() -> AgentBus.Shot?) -> Unit)? = null,
        onFrame: (Bitmap) -> Unit
    ): Boolean {
        stop()

        val manager = ctx.getSystemService(MediaProjectionManager::class.java)
        val proj = manager.getMediaProjection(resultCode, data) ?: return false
        projection = proj

        // Resolve metrics from the active default display, not this service's
        // possibly stale app resources. On a Fold this is the currently active
        // cover or inner panel, depending on the physical fold state.
        val targetDisplay = ctx.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        val displayContext = if (targetDisplay != null) ctx.createDisplayContext(targetDisplay) else ctx
        val windowContext = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && targetDisplay != null
        ) {
            displayContext.createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION, null
            )
        } else displayContext
        val metrics = windowContext.resources.displayMetrics
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                windowContext.getSystemService(WindowManager::class.java)
                    .maximumWindowMetrics.bounds
            }.getOrNull()
        } else null
        val realSize = Point()
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
            runCatching {
                @Suppress("DEPRECATION")
                targetDisplay?.getRealSize(realSize)
            }
        }
        val width = bounds?.width()?.takeIf { it > 0 }
            ?: realSize.x.takeIf { it > 0 }
            ?: metrics.widthPixels
        val height = bounds?.height()?.takeIf { it > 0 }
            ?: realSize.y.takeIf { it > 0 }
            ?: metrics.heightPixels
        captureWidth = width
        captureHeight = height
        val densityDpi = windowContext.resources.configuration.densityDpi
            .takeIf { it > 0 } ?: metrics.densityDpi
        // Keep the VirtualDisplay at the active panel's exact dimensions.
        // Only downscale the bitmap after ImageReader has received it.
        val frameScale = minOf(1f, MAX_CAPTURE_DIMENSION.toFloat() / maxOf(width, height))
        val frameW = (width * frameScale).toInt().coerceAtLeast(240)
        val frameH = (height * frameScale).toInt().coerceAtLeast(240)

        // Fetching on demand also lets Android do the scaling: the virtual display is mirrored into
        // any surface with the same proportions, centred and uniformly scaled. Touch coordinates are
        // fractions, and captureWidth/Height above stay the panel's for onCapturedContentResize().
        val pull = onArrived != null
        val surfaceW = if (pull) frameW else width
        val surfaceH = if (pull) frameH else height

        val thread = if (pull) HandlerThread("GhostHandScreenCapture", Process.THREAD_PRIORITY_DISPLAY)
            else HandlerThread("GhostHandScreenCapture")
        thread.start()
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        try {
            // One image waits to be fetched while acquireLatestImage() needs two more.
            val imageReader = ImageReader.newInstance(surfaceW, surfaceH, PixelFormat.RGBA_8888, if (pull) 3 else 2)
            reader = imageReader

            // Android requires the callback to be registered before createVirtualDisplay().
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "Screen capture was stopped by Android or the user")
                    if (stopIfCurrent(proj)) onStopped()
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) return
                    val previousSize = synchronized(this@ScreenCaster) {
                        if (projection === proj &&
                            (width != captureWidth || height != captureHeight)
                        ) {
                            captureWidth to captureHeight
                        } else {
                            null
                        }
                    }
                    if (previousSize != null && stopIfCurrent(proj)) {
                        Log.w(
                            TAG,
                            "Captured display changed from ${previousSize.first}x${previousSize.second} " +
                                "to ${width}x${height}; stopping Smart Play to avoid stale coordinates"
                        )
                        onStopped()
                    }
                }
            }
            projectionCallback = callback
            proj.registerCallback(callback, handler)

            if (onArrived != null) {
                val waiting = NewestImage(imageReader, surfaceW, surfaceH)
                newest = waiting
                val take = waiting::take
                imageReader.setOnImageAvailableListener({ if (waiting.arrived()) onArrived(take) }, handler)
            } else imageReader.setOnImageAvailableListener({ source ->
                val image = try {
                    source.acquireLatestImage()
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to acquire screen frame", e)
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastFrameAt < MIN_FRAME_INTERVAL_MS) {
                        return@setOnImageAvailableListener
                    }
                    lastFrameAt = now

                    val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                    val pixelStride = plane.pixelStride.coerceAtLeast(1)
                    val rowPaddingBytes = (plane.rowStride - pixelStride * width).coerceAtLeast(0)
                    val rowPaddingPixels = rowPaddingBytes / pixelStride
                    val paddedWidth = width + rowPaddingPixels

                    val padded = Bitmap.createBitmap(
                        paddedWidth, height, Bitmap.Config.ARGB_8888
                    )
                    val buffer = plane.buffer
                    buffer.rewind()
                    padded.copyPixelsFromBuffer(buffer)

                    val fullFrame = if (paddedWidth > width) {
                        Bitmap.createBitmap(padded, 0, 0, width, height).also {
                            padded.recycle()
                        }
                    } else {
                        padded
                    }
                    // Keep the virtual display and touch coordinate space full
                    // resolution; reduce only the bitmap handed to vision.
                    val frame = if (frameW != width || frameH != height) {
                        Bitmap.createScaledBitmap(fullFrame, frameW, frameH, true).also {
                            fullFrame.recycle()
                        }
                    } else fullFrame

                    try {
                        onFrame(frame)
                    } catch (e: Exception) {
                        if (!frame.isRecycled) frame.recycle()
                        throw e
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to process screen frame", e)
                } finally {
                    image.close()
                }
            }, handler)

            val virtualDisplay = proj.createVirtualDisplay(
                "ghosthand",
                surfaceW,
                surfaceH,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler
            ) ?: throw IllegalStateException("Android did not create the screen-capture display")
            display = virtualDisplay
            Log.i(TAG, "Screen capture started at ${surfaceW}x${surfaceH} of ${width}x${height}, " + if (pull) "newest on demand" else "throttled")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start screen capture", e)
            stop()
            throw e
        }
    }

    private fun stopIfCurrent(expected: MediaProjection): Boolean =
        synchronized(this) {
            if (projection !== expected) {
                false
            } else {
                stopLocked()
                true
            }
        }

    @Synchronized
    fun stop() {
        stopLocked()
    }

    private fun stopLocked() {
        val oldReader = reader
        val oldDisplay = display
        val oldProjection = projection
        val oldCallback = projectionCallback
        val oldThread = captureThread
        val oldNewest = newest

        reader = null
        newest = null
        display = null
        projection = null
        projectionCallback = null
        captureThread = null
        captureHandler = null
        lastFrameAt = 0L
        captureWidth = 0
        captureHeight = 0

        runCatching { oldReader?.setOnImageAvailableListener(null, null) }
        runCatching { oldDisplay?.release() }
        oldNewest?.close() // Before the reader: its close() frees the memory of a waiting image.
        runCatching { oldReader?.close() }

        if (oldProjection != null) {
            if (oldCallback != null) {
                runCatching { oldProjection.unregisterCallback(oldCallback) }
            }
            runCatching { oldProjection.stop() }
        }
        runCatching { oldThread?.quitSafely() }
    }

    /**
     * Keeps only the newest image and copies it when asked, so a slow reader never works through a
     * queue and skipped images cost nothing. The capture thread calls [arrived], the decision loop
     * [take], any thread [close]; the lock keeps the reader's memory alive during a copy.
     */
    private class NewestImage(private val reader: ImageReader, private val w: Int, private val h: Int) {
        private var waiting: Image? = null
        private var capturedAt = 0L
        private var closed = false
        private var padded: Bitmap? = null
        private val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

        /** False when there was nothing new. */
        @Synchronized fun arrived(): Boolean {
            if (closed) return false
            val image = try { reader.acquireLatestImage() } catch (e: Exception) {
                Log.w(TAG, "Unable to acquire screen frame", e)
                null
            } ?: return false
            waiting?.close()
            waiting = image
            // Android stamps the image when it is composed, on nanoTime() for a mirrored display. Its
            // documentation leaves the time base open, so an implausible age counts as "just now".
            val age = (System.nanoTime() - image.timestamp) / 1_000_000
            capturedAt = SystemClock.elapsedRealtime() - if (age in 0..200) age else 0
            return true
        }

        /** The caller owns the Bitmap. Null when the newest image has already been fetched. */
        @Synchronized fun take(): AgentBus.Shot? {
            val image = waiting ?: return null
            waiting = null
            return try {
                val plane = image.planes[0]
                val rowPixels = plane.rowStride / plane.pixelStride
                val buffer = plane.buffer.apply { rewind() }
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                if (rowPixels == w) out.copyPixelsFromBuffer(buffer)
                else {
                    val rows = padded?.takeIf { it.width == rowPixels }
                        ?: Bitmap.createBitmap(rowPixels, h, Bitmap.Config.ARGB_8888).also { padded = it }
                    rows.copyPixelsFromBuffer(buffer)
                    canvas.drawBitmap(rows, 0f, 0f, paint)
                }
                AgentBus.pill?.let { hide(it.buttons, out, canvas); hide(it.text, out, canvas) }
                AgentBus.Shot(out, capturedAt)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to process screen frame", e)
                null
            } finally {
                image.close()
            }
        }

        /** Our own text would be read as the game's. Paint it over in the colour of the floor just below. */
        private fun hide(at: RectF, out: Bitmap, canvas: Canvas) {
            if (at.isEmpty) return
            val bottom = at.bottom * h + 1
            paint.color = (0xFF shl 24) or
                out.getPixel((at.centerX() * w).toInt().coerceIn(0, w - 1), (bottom.toInt() + 1).coerceIn(0, h - 1))
            canvas.drawRect(at.left * w - 1, at.top * h - 1, at.right * w + 1, bottom, paint)
        }

        @Synchronized fun close() {
            closed = true
            runCatching { waiting?.close() }
            waiting = null
            padded = null
        }
    }
}
