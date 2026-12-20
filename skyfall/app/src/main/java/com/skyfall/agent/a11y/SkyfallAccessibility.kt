package com.skyfall.agent.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.roundToInt

/**
 * The executor half of the agent: taps, swipes, typing and app launches,
 * all through the standard AccessibilityService APIs — no root, no backend.
 *
 * Coordinates arrive on the 0-1000 grid and are mapped to screen pixels here.
 */
class SkyfallAccessibility : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: SkyfallAccessibility? = null

        fun enabled(): Boolean = instance != null

        // ------------------------------------------------------- coordinates

        private fun px(grid: Int, size: Int): Int =
            (grid / 1000f * (size - 1).coerceAtLeast(1)).roundToInt().coerceIn(0, (size - 1).coerceAtLeast(0))

        private fun displayBounds(svc: SkyfallAccessibility): android.graphics.Rect {
            val wm = svc.getSystemService(WindowManager::class.java)
            return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                wm.currentWindowMetrics.bounds
            } else {
                @Suppress("DEPRECATION")
                val point = android.graphics.Point().also { wm.defaultDisplay.getRealSize(it) }
                android.graphics.Rect(0, 0, point.x, point.y)
            }
        }

        private fun point(x: Int, y: Int): Pair<Float, Float> {
            val svc = instance ?: return -1f to -1f
            val bounds = displayBounds(svc)
            return px(x, bounds.width()).toFloat() to px(y, bounds.height()).toFloat()
        }

        private fun screenSize(): Pair<Int, Int> {
            val svc = instance ?: return 0 to 0
            val bounds = displayBounds(svc)
            return bounds.width() to bounds.height()
        }

        private fun dispatch(path: Path, durationMs: Long): String {
            val svc = instance ?: return "accessibility service not enabled"
            return try {
                val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                if (svc.dispatchGesture(gesture, null, null)) "ok" else "gesture rejected"
            } catch (e: Exception) {
                "gesture error: ${e.message}"
            }
        }

        // ---------------------------------------------------------- gestures

        fun tap(gx: Int, gy: Int): String {
            val (x, y) = point(gx, gy)
            if (x < 0) return "accessibility service not enabled"
            val path = Path().apply { moveTo(x, y); lineTo(x, y) }
            val result = dispatch(path, 60)
            if (result == "ok") Thread.sleep(160) // let the tap land before the next line
            return result
        }

        fun doubleTap(gx: Int, gy: Int): String {
            val first = tap(gx, gy)
            if (first != "ok") return first
            val (x, y) = point(gx, gy)
            val path = Path().apply { moveTo(x, y); lineTo(x, y) }
            val second = dispatch(path, 60)
            if (second == "ok") Thread.sleep(160)
            return second
        }

        fun longPress(gx: Int, gy: Int): String {
            val (x, y) = point(gx, gy)
            if (x < 0) return "accessibility service not enabled"
            val path = Path().apply { moveTo(x, y); lineTo(x, y) }
            val result = dispatch(path, 700)
            if (result == "ok") Thread.sleep(200)
            return result
        }

        fun swipe(gx1: Int, gy1: Int, gx2: Int, gy2: Int, durationMs: Int): String {
            val (x1, y1) = point(gx1, gy1)
            val (x2, y2) = point(gx2, gy2)
            if (x1 < 0) return "accessibility service not enabled"
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val result = dispatch(path, durationMs.toLong().coerceIn(50, 5_000))
            if (result == "ok") Thread.sleep(durationMs.toLong() + 120)
            return result
        }

        fun scroll(gx: Int, gy: Int, dx: Int, dy: Int): String {
            val (w, h) = screenSize()
            if (w == 0) return "accessibility service not enabled"
            val startX = px(gx, w).toFloat()
            val startY = px(gy, h).toFloat()
            // Grid units → pixels: 1000 grid units span the full screen.
            val endX = (startX + dx / 1000f * w).coerceIn(0f, (w - 1).toFloat())
            val endY = (startY + dy / 1000f * h).coerceIn(0f, (h - 1).toFloat())
            val path = Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
            val result = dispatch(path, 220)
            if (result == "ok") Thread.sleep(340)
            return result
        }

        // ------------------------------------------------------------- typing

        fun typeText(text: String): String {
            val svc = instance ?: return "accessibility service not enabled"
            val root = svc.rootInActiveWindow ?: return "no active window"
            val field = findFocusInput(root) ?: findEditable(root) ?: return "no focused text field"
            if (!field.isEditable) return "focused node not editable"
            val current = field.text?.toString() ?: ""
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    current + text,
                )
            }
            return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok"
            else "set-text failed"
        }

        fun press(key: String): String {
            val svc = instance ?: return "accessibility service not enabled"
            return when (key) {
                "back" -> if (svc.performGlobalAction(GLOBAL_ACTION_BACK)) "ok" else "global action failed"
                "home" -> if (svc.performGlobalAction(GLOBAL_ACTION_HOME)) "ok" else "global action failed"
                "recents" -> if (svc.performGlobalAction(GLOBAL_ACTION_RECENTS)) "ok" else "global action failed"
                "menu" -> "unsupported key 'menu' on Android"
                "enter" -> {
                    val root = svc.rootInActiveWindow ?: return "no active window"
                    val field = findFocusInput(root) ?: return "no focused field"
                    val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                    if (field.performAction(imeEnter)) "ok"
                    else "ime-enter failed"
                }
                "space" -> typeText(" ")
                "delete", "backspace" -> {
                    val root = svc.rootInActiveWindow ?: return "no active window"
                    val field = findFocusInput(root) ?: findEditable(root) ?: return "no focused text field"
                    val current = field.text?.toString() ?: return "empty field"
                    if (current.isEmpty()) "ok (empty)"
                    else {
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                current.dropLast(1),
                            )
                        }
                        if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok"
                        else "set-text failed"
                    }
                }
                "escape" -> press("back") // closest thing Android has
                "tab", "page_up", "page_down", "volume_up", "volume_down" ->
                    "unsupported key '$key' on Android — use tap/scroll instead"
                else -> "unknown key '$key'"
            }
        }

        // -------------------------------------------------------------- apps

        fun openApp(target: String): String {
            val svc = instance ?: return "accessibility service not enabled"

            if (target.startsWith("http://") || target.startsWith("https://")) {
                return try {
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(target))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    svc.startActivity(intent)
                    Thread.sleep(700)
                    "ok"
                } catch (e: Exception) {
                    "no browser: ${e.message}"
                }
            }

            val pm = svc.packageManager
            val launchables = try {
                pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                )
            } catch (_: Exception) {
                emptyList()
            }

            val lower = target.lowercase()
            val match = launchables.firstOrNull { ri ->
                val pkg = ri.activityInfo.packageName
                val label = try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (_: Exception) {
                    pkg
                }
                pkg.equals(target, ignoreCase = true) ||
                    label.lowercase() == lower ||
                    label.lowercase().contains(lower) ||
                    pkg.lowercase().endsWith(lower)
            } ?: return "no app named '$target'"

            return try {
                val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                    ?: return "cannot launch ${match.activityInfo.packageName}"
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                svc.startActivity(intent)
                Thread.sleep(900) // let the app draw before the next frame
                "ok"
            } catch (e: Exception) {
                "launch failed: ${e.message}"
            }
        }

        // ------------------------------------------------------------ context

        fun foregroundLabel(): String? {
            val svc = instance ?: return null
            val pkg = try {
                svc.rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
            } ?: return null
            return try {
                val pm = svc.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
        }

        /** Label/hint of the focused input — feeds the safety gate's floor. */
        fun focusedLabel(): String? {
            val svc = instance ?: return null
            val root = try {
                svc.rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return null
            val focused = findFocusInput(root) ?: return null
            return focused.contentDescription?.toString()
                ?: focused.hintText?.toString()
                ?: focused.text?.toString()?.takeIf { it.length <= 40 }
        }

        // ------------------------------------------------------------ helpers

        private fun findFocusInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            return try {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            } catch (_: Exception) {
                null
            }
        }

        private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                findEditable(child)?.let { return it }
            }
            return null
        }
    }
}
