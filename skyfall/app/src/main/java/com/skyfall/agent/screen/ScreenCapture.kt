package com.skyfall.agent.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Owns the MediaProjection + ImageReader. Capture is on demand: the agent
 * asks for one JPEG per turn, scaled so a frame stays small enough to ship
 * to a free endpoint without lag.
 */
object ScreenCapture {

    @Volatile var isRunning: Boolean = false
        private set

    @Volatile var width: Int = 0
        private set
    @Volatile var height: Int = 0
        private set

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var projectionCallback: MediaProjection.Callback? = null

    /** Must be called from the ScreenCaptureService (FGS type mediaProjection). */
    fun start(context: Context, resultCode: Int, data: android.content.Intent): Boolean {
        stop()
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(resultCode, data) ?: return false

        val (w, h) = displaySize(context)
        width = w
        height = h

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
                ScreenCaptureService.stop(context)
            }
        }
        proj.registerCallback(callback, null)

        val vd = proj.createVirtualDisplay(
            "skyfall",
            w, h, (context.resources.displayMetrics.densityDpi).coerceAtLeast(120),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, null,
        ) ?: run {
            proj.stop()
            return false
        }

        projection = proj
        projectionCallback = callback
        imageReader = reader
        virtualDisplay = vd
        isRunning = true
        return true
    }

    fun stop() {
        isRunning = false
        try {
            virtualDisplay?.release()
            imageReader?.close()
            projectionCallback?.let { projection?.unregisterCallback(it) }
            projection?.stop()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        imageReader = null
        projection = null
        projectionCallback = null
    }

    /**
     * Latest frame as base64 JPEG, scaled so max(w,h) <= [maxDim].
     * Retries briefly: the first frames land a moment after the VD starts.
     */
    fun captureB64(maxDim: Int = 1024, quality: Int = 55): String? {
        val bmp = acquireBitmap() ?: return null
        return try {
            encodeB64(scaleTo(bmp, maxDim), quality)
        } finally {
            bmp.recycle()
        }
    }

    /** Crop a region given in 0-1000 grid coords → base64 JPEG (for inspect). */
    fun cropB64(gx: Int, gy: Int, gw: Int, gh: Int): String? {
        val bmp = acquireBitmap() ?: return null
        return try {
            val x = (gx / 1000f * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
            val y = (gy / 1000f * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
            val w = (gw / 1000f * bmp.width).roundToInt().coerceAtLeast(1).coerceAtMost(bmp.width - x)
            val h = (gh / 1000f * bmp.height).roundToInt().coerceAtLeast(1).coerceAtMost(bmp.height - y)
            val cropped = Bitmap.createBitmap(bmp, x, y, w, h)
            try {
                encodeB64(scaleTo(cropped, 768), 60)
            } finally {
                if (cropped !== bmp) cropped.recycle()
            }
        } finally {
            bmp.recycle()
        }
    }

    // ------------------------------------------------------------- helpers

    private fun acquireBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        repeat(15) {
            val image: Image = try {
                reader.acquireLatestImage() ?: run {
                    Thread.sleep(80)
                    return@repeat
                }
            } catch (_: Exception) {
                return null
            }
            image.use { img ->
                return try {
                    imageToBitmap(img)
                } catch (_: Exception) {
                    null
                }
            }
        }
        return null
    }

    /** RGBA_8888 planes can have rowStride > width*4; copy row by row. */
    private fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return null

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (pixelStride == 4 && rowStride == w * 4) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
        } else {
            val tight = ByteArray(w * 4 * h)
            for (y in 0 until h) {
                val srcPos = y * rowStride
                if (srcPos >= buffer.capacity()) break
                buffer.position(srcPos)
                val len = minOf(w * 4, buffer.remaining())
                buffer.get(tight, y * w * 4, len)
            }
            bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(tight))
        }
        return bitmap
    }

    private fun scaleTo(src: Bitmap, maxDim: Int): Bitmap {
        val biggest = max(src.width, src.height)
        if (biggest <= maxDim) return src
        val scale = maxDim.toFloat() / biggest
        val w = (src.width * scale).roundToInt().coerceAtLeast(1)
        val h = (src.height * scale).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createScaledBitmap(src, w, h, true)
        if (out !== src) src.recycle()
        return out
    }

    private fun encodeB64(bmp: Bitmap, quality: Int): String {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun displaySize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val point = android.graphics.Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(point)
            point.x to point.y
        }
    }

    @Suppress("unused")
    private fun rectOf(r: Rect): String = "${r.left},${r.top} ${r.width()}x${r.height()}"
}
