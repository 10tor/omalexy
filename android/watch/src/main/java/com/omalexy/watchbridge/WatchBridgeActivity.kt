package com.omalexy.watchbridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONObject

class WatchBridgeActivity : Activity() {

    companion object {
        const val EXTRA_REQUEST_PROJECTION = "request_projection"
        private const val REQ_PROJECTION = 4501
    }

    private lateinit var rootScroll: ScrollView
    private lateinit var badgeView: TextView
    private lateinit var statusView: TextView
    private lateinit var metaView: TextView
    private lateinit var lastKeyView: TextView
    private lateinit var voiceBtn: Button
    private lateinit var pairPanel: LinearLayout
    private lateinit var pairToggleBtn: Button
    private lateinit var ipInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var bridgeBtn: Button

    private var showPairPanel = false
    private var lastMouseX = Float.NaN
    private var lastMouseY = Float.NaN
    private var lastButtons = 0

    private val stateListener: () -> Unit = {
        runOnUiThread { refreshUi() }
    }

    private fun roundedBox(fillHex: String, strokeHex: String? = null, radiusPx: Float = 20f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) {
                setStroke(2, Color.parseColor(strokeHex))
            }
        }

    private fun pillButton(label: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val bg = if (primary) "#EDEDED" else "#1C1C1C"
        val fg = if (primary) "#0A0A0A" else "#EDEDED"
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor(fg))
            background = roundedBox(bg, if (primary) null else "#2A2A2A", 999f)
            setPadding(24, 14, 24, 14)
            minimumHeight = 0
            minHeight = 0
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 10
            }
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ContextCompat.startForegroundService(this, Intent(this, WatchBridgeService::class.java))

        val prefs = getSharedPreferences("omalexy_watch_prefs", Context.MODE_PRIVATE)
        val hasSavedPair = !prefs.getString("ip", "").isNullOrEmpty() &&
            !prefs.getString("device_token", "").isNullOrEmpty()
        showPairPanel = !hasSavedPair

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0A0A"))
            isFillViewport = true
            isFocusable = true
            isFocusableInTouchMode = true
        }
        rootScroll = root
        root.setOnCapturedPointerListener { _, ev ->
            handleCapturedPointer(ev)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 28)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "OMALEXY"
            setTextColor(Color.parseColor("#EDEDED"))
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        badgeView = TextView(this).apply {
            text = "OFFLINE"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#0A0A0A"))
            background = roundedBox("#F5A623", null, 999f)
            setPadding(16, 6, 16, 6)
        }
        headerRow.addView(title)
        headerRow.addView(badgeView)

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox("#141414", "#262626", 22f)
            setPadding(20, 18, 20, 18)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 14
            }
        }
        statusView = TextView(this).apply {
            setTextColor(Color.parseColor("#EDEDED"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        metaView = TextView(this).apply {
            setTextColor(Color.parseColor("#A1A1A1"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, 8, 0, 0)
        }
        lastKeyView = TextView(this).apply {
            setTextColor(Color.parseColor("#3291FF"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, 8, 0, 0)
            text = "Mouse & Keyboard Bridge Ready"
        }
        statusCard.addView(statusView)
        statusCard.addView(metaView)
        statusCard.addView(lastKeyView)

        voiceBtn = pillButton("Ask AI (Mic / F2)", primary = true) {
            WatchBridgeService.instance?.toggleVoiceRecord(enrollOnly = false)
        }

        val enrollBtn = pillButton("Enroll My Voice (Sample)") {
            WatchBridgeService.instance?.toggleVoiceRecord(enrollOnly = true)
        }

        bridgeBtn = pillButton("BT Passthrough: ON", primary = false) {
            WatchBridgeService.instance?.setBridgeEnabled(!WatchState.bridgeEnabled, notifyServer = true)
        }

        val btBtn = pillButton("Reconnect BT Mouse / Keyboard") {
            startService(Intent(this, WatchBridgeService::class.java).apply {
                action = WatchBridgeService.ACTION_RECONNECT_BT
            })
        }

        val projBtn = pillButton("Allow Screen Mirror") {
            requestProjectionPermission()
        }

        pairToggleBtn = pillButton(if (showPairPanel) "Hide Pairing Setup" else "Pairing Setup") {
            showPairPanel = !showPairPanel
            refreshUi()
        }

        pairPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox("#141414", "#262626", 22f)
            setPadding(18, 16, 18, 18)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 12
            }
        }
        ipInput = EditText(this).apply {
            hint = "Laptop IP (e.g. 192.168.1.16)"
            setHintTextColor(Color.parseColor("#666666"))
            setTextColor(Color.WHITE)
            setText(prefs.getString("ip", "").orEmpty())
            background = roundedBox("#1C1C1C", "#2A2A2A", 14f)
            setPadding(16, 14, 16, 14)
            textSize = 12f
            isFocusableInTouchMode = true
        }
        codeInput = EditText(this).apply {
            hint = "6-digit pairing code"
            setHintTextColor(Color.parseColor("#666666"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
            background = roundedBox("#1C1C1C", "#2A2A2A", 14f)
            setPadding(16, 14, 16, 14)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8 }
        }
        val discoverBtn = pillButton("Discover Laptop") {
            startService(Intent(this, WatchBridgeService::class.java).apply {
                action = WatchBridgeService.ACTION_DISCOVER
            })
        }
        val connectBtn = pillButton("Connect & Pair", primary = true) {
            val ip = ipInput.text.toString().trim().ifEmpty { WatchState.discoveredIp }
            val code = codeInput.text.toString().trim()
            val fp = if (ip == WatchState.discoveredIp) WatchState.discoveredFp else ""
            if (ip.isEmpty()) return@pillButton
            if (fp.isEmpty() && code.isEmpty()) {
                WatchState.statusText = "Enter the 6-digit pairing code first"
                WatchState.notifyChanged()
                return@pillButton
            }
            startService(Intent(this, WatchBridgeService::class.java).apply {
                action = WatchBridgeService.ACTION_CONNECT
                putExtra(WatchBridgeService.EXTRA_IP, ip)
                putExtra(WatchBridgeService.EXTRA_PORT, 45921)
                putExtra(WatchBridgeService.EXTRA_CODE, code)
                putExtra(WatchBridgeService.EXTRA_FP, fp)
            })
            showPairPanel = false
            refreshUi()
        }
        val accBtn = pillButton("Accessibility Settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        pairPanel.addView(ipInput)
        pairPanel.addView(codeInput)
        pairPanel.addView(discoverBtn)
        pairPanel.addView(connectBtn)
        pairPanel.addView(accBtn)

        col.addView(headerRow)
        col.addView(statusCard)
        col.addView(voiceBtn)
        col.addView(enrollBtn)
        col.addView(bridgeBtn)
        col.addView(btBtn)
        col.addView(projBtn)
        col.addView(pairToggleBtn)
        col.addView(pairPanel)
        root.addView(col)
        setContentView(root)

        if (intent?.getBooleanExtra(EXTRA_REQUEST_PROJECTION, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_PROJECTION)
            confirmAndRequestProjection()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_REQUEST_PROJECTION, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_PROJECTION)
            confirmAndRequestProjection()
        }
    }

    private fun confirmAndRequestProjection() {
        if (WatchState.projectionReady || !WatchState.connected || !WatchState.unlocked) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Allow Screen Mirror?")
            .setMessage("Share the watch screen with ${WatchState.hostName.ifBlank { "your laptop" }}?")
            .setPositiveButton("Allow") { _, _ -> requestProjectionPermission() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        WatchState.addListener(stateListener)
        refreshUi()
        updatePointerCapture()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            updatePointerCapture()
        }
    }

    override fun onPause() {
        WatchState.removeListener(stateListener)
        try { rootScroll.releasePointerCapture() } catch (_: Exception) {}
        super.onPause()
    }

    private var lastBadgeState = -1
    private val colorDarkText by lazy { Color.parseColor("#0A0A0A") }
    private val colorLightText by lazy { Color.parseColor("#EDEDED") }

    private fun refreshUi() {
        if (ipInput.text.isNullOrBlank() && WatchState.discoveredIp.isNotEmpty()) {
            ipInput.setText(WatchState.discoveredIp)
        }
        val live = WatchState.connected && WatchState.unlocked
        val badgeState = when {
            live -> 2
            WatchState.connected -> 1
            else -> 0
        }
        if (badgeState != lastBadgeState) {
            lastBadgeState = badgeState
            badgeView.text = when (badgeState) {
                2 -> "LIVE"
                1 -> "PAIRED"
                else -> "OFFLINE"
            }
            badgeView.background = roundedBox(
                when (badgeState) {
                    2 -> "#3291FF"
                    1 -> "#F5A623"
                    else -> "#525252"
                },
                null,
                999f
            )
            badgeView.setTextColor(if (badgeState > 0) colorDarkText else colorLightText)
        }

        statusView.text = WatchState.statusText
        metaView.text = buildString {
            append("Host: ").append(if (WatchState.hostIp.isNotEmpty()) WatchState.hostIp else "Not linked")
            append(" · Input: ").append(if (WatchState.unlocked) "OK" else "Locked")
            if (WatchState.watchIp.isNotEmpty() && !WatchState.connected) {
                append("\nSetup: http://").append(WatchState.watchIp).append(":45925/")
                if (WatchState.setupPin.isNotEmpty()) {
                    append("\nPIN: ").append(WatchState.setupPin)
                }
            }
            append("\nAcc: ").append(if (WatchState.accessibilityReady) "OK" else "OFF")
            append(" · Mirror: ").append(if (WatchState.projectionReady) "OK" else "Tap Allow")
        }
        voiceBtn.text = if (WatchState.recordingVoice) "Stop Listening (Sending...)" else "Ask AI (Mic / F2)"
        lastKeyView.text = if (WatchState.lastKey.isNotEmpty()) "Last: ${WatchState.lastKey}" else "Bridge ready"
        bridgeBtn.text = if (WatchState.bridgeEnabled) "BT Passthrough: ON" else "BT Passthrough: OFF"
        pairPanel.visibility = if (showPairPanel) View.VISIBLE else View.GONE
        pairToggleBtn.text = if (showPairPanel) "Hide Pairing Setup" else "Pairing Setup"
        updatePointerCapture()
    }

    private fun updatePointerCapture() {
        if (!::rootScroll.isInitialized) return
        val wantCapture = WatchState.bridgeEnabled && WatchState.connected && WatchState.unlocked && !showPairPanel
        try {
            if (wantCapture) {
                if (!rootScroll.hasPointerCapture() && hasWindowFocus()) {
                    rootScroll.requestFocus()
                    rootScroll.requestPointerCapture()
                }
            } else if (rootScroll.hasPointerCapture()) {
                rootScroll.releasePointerCapture()
            }
        } catch (_: Exception) {
        }
    }

    private fun handleCapturedPointer(ev: MotionEvent): Boolean {
        if (!WatchState.bridgeEnabled || !WatchState.connected || !WatchState.unlocked) {
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                var dx = 0.0
                var dy = 0.0
                for (i in 0 until ev.historySize) {
                    var hx = ev.getHistoricalX(i)
                    var hy = ev.getHistoricalY(i)
                    if (hx == 0f && hy == 0f) {
                        hx = ev.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, 0, i)
                        hy = ev.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, 0, i)
                    }
                    dx += hx
                    dy += hy
                }
                var cx = ev.x
                var cy = ev.y
                if (cx == 0f && cy == 0f) {
                    cx = ev.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
                    cy = ev.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
                }
                dx += cx
                dy += cy
                if (kotlin.math.abs(dx) > 0.01 || kotlin.math.abs(dy) > 0.01) {
                    WatchBridgeService.instance?.queueMouseMove(dx * 1.35, dy * 1.35)
                }
                return true
            }
            MotionEvent.ACTION_SCROLL -> {
                val v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val h = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
                WatchBridgeService.instance?.sendPacket(
                    JSONObject().put("type", "input.scroll").put("dx", -h * 15.0).put("dy", -v * 15.0)
                )
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE,
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> {
                var mask = ev.buttonState
                if (mask == 0 && ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    mask = MotionEvent.BUTTON_PRIMARY
                }
                syncMouseButtons(mask)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                syncMouseButtons(0)
                return true
            }
        }
        return true
    }

    private fun requestProjectionPermission() {
        if (WatchState.projectionReady) return
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        } catch (_: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION) {
            WatchBridgeService.instance?.setProjectionResult(resultCode, data)
        }
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (!rootScroll.hasPointerCapture() && handleMouseMotion(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!rootScroll.hasPointerCapture() && handleMouseMotion(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun handleMouseMotion(ev: MotionEvent): Boolean {
        if (!WatchState.bridgeEnabled || !WatchState.connected || !WatchState.unlocked) {
            return false
        }
        if (!ev.isFromSource(InputDevice.SOURCE_MOUSE)) {
            return false
        }

        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_HOVER_EXIT || action == MotionEvent.ACTION_CANCEL) {
            lastMouseX = Float.NaN
            lastMouseY = Float.NaN
            syncMouseButtons(0)
            return true
        }

        if (action == MotionEvent.ACTION_SCROLL) {
            val v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val h = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
            WatchBridgeService.instance?.sendPacket(
                JSONObject().put("type", "input.scroll").put("dx", -h * 15.0).put("dy", -v * 15.0)
            )
            return true
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_HOVER_ENTER) {
            lastMouseX = ev.x
            lastMouseY = ev.y
        }

        if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_MOVE) {
            val x = ev.x
            val y = ev.y
            if (!lastMouseX.isNaN()) {
                val dx = (x - lastMouseX).toDouble()
                val dy = (y - lastMouseY).toDouble()
                if (kotlin.math.abs(dx) > 0.2 || kotlin.math.abs(dy) > 0.2) {
                    WatchBridgeService.instance?.queueMouseMove(dx * 1.6, dy * 1.6)
                }
            }
            lastMouseX = x
            lastMouseY = y
        }

        var btnMask = ev.buttonState
        if (btnMask == 0 && action == MotionEvent.ACTION_DOWN) {
            btnMask = MotionEvent.BUTTON_PRIMARY
        }
        if (action == MotionEvent.ACTION_UP) {
            btnMask = btnMask and MotionEvent.BUTTON_PRIMARY.inv()
        }
        syncMouseButtons(btnMask)
        return true
    }

    private fun syncMouseButtons(cur: Int) {
        val changed = cur xor lastButtons
        if (changed == 0) return
        if ((changed and MotionEvent.BUTTON_PRIMARY) != 0) {
            val down = (cur and MotionEvent.BUTTON_PRIMARY) != 0
            WatchBridgeService.instance?.sendPacket(
                JSONObject().put("type", "input.mouse_click").put("button", "left").put("down", down).put("up", !down)
            )
        }
        if ((changed and MotionEvent.BUTTON_SECONDARY) != 0) {
            val down = (cur and MotionEvent.BUTTON_SECONDARY) != 0
            WatchBridgeService.instance?.sendPacket(
                JSONObject().put("type", "input.mouse_click").put("button", "right").put("down", down).put("up", !down)
            )
        }
        if ((changed and MotionEvent.BUTTON_TERTIARY) != 0) {
            val down = (cur and MotionEvent.BUTTON_TERTIARY) != 0
            WatchBridgeService.instance?.sendPacket(
                JSONObject().put("type", "input.mouse_click").put("button", "middle").put("down", down).put("up", !down)
            )
        }
        lastButtons = cur
    }
}
