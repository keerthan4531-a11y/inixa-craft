package com.skyfall.agent.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Freefall's on-screen companion, as a floating dot: it glides to the spot
 * the agent is about to touch and pulses once on impact, so you always see
 * where the next action lands. The window is full-screen but
 * FLAG_NOT_TOUCHABLE — every touch passes straight through to the app
 * below; the dot never intercepts anything.
 *
 * All work is posted to the main thread (WindowManager requirement), so
 * this object is safe to call from the agent loop's background threads.
 */
object CompanionOverlay {

    private val main = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var marker: View? = null          // the translated carrier
    private var dotView: View? = null
    private var ringView: View? = null
    private var dotDrawable: GradientDrawable? = null
    private var ringDrawable: GradientDrawable? = null
    private var density = 1f
    private var ringPx = 0
    private var screenW = 0
    private var screenH = 0
    private var color = 0xFF4C8DFF.toInt()

    fun hasPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * Show (or recolor) the companion. Returns false when the overlay
     * permission is missing — the caller can log a hint, the run continues.
     */
    fun show(context: Context, @androidx.annotation.ColorInt newColor: Int): Boolean {
        if (!hasPermission(context)) return false
        main.post {
            try {
                color = newColor
                if (marker != null) {
                    setColor(newColor)
                    marker?.alpha = 1f
                    return@post
                }
                val app = context.applicationContext
                density = app.resources.displayMetrics.density
                val dotPx = (40 * density).toInt()
                ringPx = (66 * density).toInt()
                displaySize(app)

                dotDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(newColor)
                    setStroke((2 * density).toInt(), 0x55FFFFFF)
                }
                ringDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke((3 * density).toInt(), newColor)
                }

                val ring = View(app).apply { background = ringDrawable; alpha = 0f }
                val dot = View(app).apply {
                    background = dotDrawable
                    elevation = 8 * density
                }

                // Carrier holds ring + dot centered on the same point; we
                // translate the carrier, so both move as one.
                val carrier = FrameLayout(app).apply {
                    addView(ring, FrameLayout.LayoutParams(ringPx, ringPx))
                    addView(
                        dot,
                        FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER),
                    )
                    alpha = 0f
                    // Park top-centre until the first command lands.
                    translationX = screenW / 2f - ringPx / 2f
                    translationY = 72 * density
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = 0
                }

                val manager = app.getSystemService(WindowManager::class.java)
                manager.addView(carrier, params)

                windowManager = manager
                marker = carrier
                dotView = dot
                ringView = ring

                carrier.animate().alpha(1f).setDuration(220).start()
            } catch (_: Exception) {
                // Overlay is cosmetic — never let it break a run.
            }
        }
        return true
    }

    fun hide() {
        main.post {
            val carrier = marker ?: return@post
            carrier.animate().alpha(0f).setDuration(200).withEndAction {
                try {
                    windowManager?.removeView(carrier)
                } catch (_: Exception) {
                }
                marker = null
                dotView = null
                ringView = null
                dotDrawable = null
                ringDrawable = null
            }.start()
        }
    }

    fun setColor(@androidx.annotation.ColorInt newColor: Int) {
        color = newColor
        main.post {
            dotDrawable?.setColor(newColor)
            ringDrawable?.setStroke((3 * density).toInt(), newColor)
        }
    }

    /** Glide to a 0-1000 grid point. */
    fun moveTo(gridX: Int, gridY: Int) {
        main.post {
            val carrier = marker ?: return@post
            if (screenW == 0) return@post
            val x = gridX / 1000f * screenW - ringPx / 2f
            val y = gridY / 1000f * screenH - ringPx / 2f
            carrier.animate()
                .translationX(x)
                .translationY(y)
                .setDuration(260)
                .start()
        }
    }

    /** One impact pulse at the current spot (ring out, dot bounce). */
    fun pulse() {
        main.post {
            val ring = ringView ?: return@post
            ring.animate().cancel()
            ring.scaleX = 0.4f
            ring.scaleY = 0.4f
            ring.alpha = 0.95f
            ring.animate().scaleX(1.3f).scaleY(1.3f).alpha(0f).setDuration(520).start()

            dotView?.let { dot ->
                dot.animate().cancel()
                dot.animate()
                    .scaleX(1.25f).scaleY(1.25f)
                    .setDuration(120)
                    .withEndAction {
                        dot.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    }
                    .start()
            }
        }
    }

    @Suppress("unused")
    fun currentColor(): Int = color

    // ------------------------------------------------------------ internals

    private fun displaySize(context: Context) {
        val wm = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            screenW = b.width()
            screenH = b.height()
        } else {
            @Suppress("DEPRECATION")
            val point = android.graphics.Point().also { wm.defaultDisplay.getRealSize(it) }
            screenW = point.x
            screenH = point.y
        }
    }
}
