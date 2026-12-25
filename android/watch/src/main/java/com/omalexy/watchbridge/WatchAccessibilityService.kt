package com.omalexy.watchbridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Bundle
import android.os.PowerManager
import android.util.SparseArray
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class WatchAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: WatchAccessibilityService? = null
    }

    private var lastF2PressMs = 0L
    // Accessed only from AccessibilityService.onKeyEvent on the main thread.
    private val keyLabelCache = SparseArray<String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        WatchState.accessibilityReady = true
        WatchState.notifyChanged()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        WatchState.accessibilityReady = false
        WatchState.notifyChanged()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No continuous polling needed.
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Physical watch side button (F2) triggers Push-to-Talk Voice AI anywhere.
        if (event.keyCode == KeyEvent.KEYCODE_F2) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val now = System.currentTimeMillis()
                if (now - lastF2PressMs >= 350L) {
                    lastF2PressMs = now
                    WatchBridgeService.instance?.toggleVoiceRecord(enrollOnly = false)
                }
            }
            return true
        }
        if (!WatchState.bridgeEnabled || !WatchState.connected || !WatchState.unlocked) {
            return super.onKeyEvent(event)
        }
        val dev = event.device ?: return super.onKeyEvent(event)
        if (event.deviceId <= 0 || dev.isVirtual) {
            return super.onKeyEvent(event)
        }
        // Only intercept real keyboard keys; let mouse/touch buttons pass through normally.
        if ((dev.sources and InputDevice.SOURCE_KEYBOARD) != InputDevice.SOURCE_KEYBOARD) {
            return super.onKeyEvent(event)
        }

        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return super.onKeyEvent(event)
        }

        // Safety toggle: Ctrl + Alt + Shift + W toggles passthrough locally.
        if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            event.keyCode == KeyEvent.KEYCODE_W &&
            event.isCtrlPressed && event.isAltPressed && event.isShiftPressed
        ) {
            WatchBridgeService.instance?.setBridgeEnabled(false, notifyServer = true)
            return true
        }

        // Wayland compositor handles key repeat; only forward initial press and release.
        if (action == KeyEvent.ACTION_DOWN && event.repeatCount > 0) {
            return true
        }

        val evdev = KeyMap.toEvdev(event)
        if (evdev <= 0) {
            return super.onKeyEvent(event)
        }

        val pressed = (action == KeyEvent.ACTION_DOWN) && ((event.flags and KeyEvent.FLAG_CANCELED) == 0)
        val label = keyLabelCache.get(event.keyCode) ?: KeyEvent.keyCodeToString(event.keyCode).also {
            keyLabelCache.put(event.keyCode, it)
        }
        WatchBridgeService.instance?.sendRawKey(evdev, pressed, label)
        return true
    }

    fun performTap(normX: Double, normY: Double) {
        if (!normX.isFinite() || !normY.isFinite()) return
        wakeScreen()
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - 1).coerceAtLeast(0).toDouble()
        val maxY = (dm.heightPixels - 1).coerceAtLeast(0).toDouble()
        val x = (normX.coerceIn(0.0, 1.0) * maxX).toFloat()
        val y = (normY.coerceIn(0.0, 1.0) * maxY).toFloat()
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        try {
            if (!dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)) {
                android.util.Log.w("WatchAcc", "dispatchGesture rejected for tap")
            }
        } catch (e: Exception) {
            android.util.Log.w("WatchAcc", "dispatchGesture failed for tap", e)
        }
    }

    fun performSwipe(startX: Double, startY: Double, endX: Double, endY: Double, durationMs: Int) {
        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite()) return
        wakeScreen()
        val dm = resources.displayMetrics
        val maxX = (dm.widthPixels - 1).coerceAtLeast(0).toDouble()
        val maxY = (dm.heightPixels - 1).coerceAtLeast(0).toDouble()
        val sx = (startX.coerceIn(0.0, 1.0) * maxX).toFloat()
        val sy = (startY.coerceIn(0.0, 1.0) * maxY).toFloat()
        val ex = (endX.coerceIn(0.0, 1.0) * maxX).toFloat()
        val ey = (endY.coerceIn(0.0, 1.0) * maxY).toFloat()
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.toLong().coerceIn(60L, 1500L))
        try {
            if (!dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)) {
                android.util.Log.w("WatchAcc", "dispatchGesture rejected for swipe")
            }
        } catch (e: Exception) {
            android.util.Log.w("WatchAcc", "dispatchGesture failed for swipe", e)
        }
    }

    fun performNavAction(action: String) {
        when (action) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "wake" -> wakeScreen()
        }
    }

    private fun truncateSafe(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
        return s.substring(0, end)
    }

    @Suppress("DEPRECATION")
    fun injectText(text: String) {
        if (text.isEmpty()) return
        val safeText = truncateSafe(text, 512)
        if (safeText.isEmpty()) return
        val root = rootInActiveWindow ?: return
        try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
            try {
                if (!focused.isEditable || focused.isPassword) return
                val current = if (focused.isShowingHintText) "" else focused.text?.toString().orEmpty()
                if (current.length >= 4096) return
                val combined = truncateSafe(current + safeText, 4096)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
                }
                focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } finally {
                focused.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    @Suppress("DEPRECATION")
    fun wakeScreen() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "omalexy:watch_wake"
                )
                wl.acquire(3000L)
            }
        } catch (_: Exception) {
        }
    }
}
