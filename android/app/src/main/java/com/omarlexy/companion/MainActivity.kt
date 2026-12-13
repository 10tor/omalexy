package com.omarlexy.companion

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var statusHeader: TextView
    private lateinit var pageContainer: FrameLayout
    private lateinit var pages: List<View>
    private var currentTab = 0

    // Page 0: Link & Share
    private lateinit var linkStatusCard: TextView
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var discoveredBox: LinearLayout
    private lateinit var stopAlarmBtn: Button

    // Page 1: Touchpad & Keys
    private lateinit var touchpadLockNotice: LinearLayout
    private lateinit var touchpadContent: LinearLayout

    // Page 2: Terminal (PTY)
    private lateinit var termLockNotice: LinearLayout
    private lateinit var termContent: LinearLayout
    private lateinit var termOutput: TextView
    private lateinit var termScroll: ScrollView
    private lateinit var termInput: EditText

    // Page 3: Laptop Remote
    private lateinit var remoteLockNotice: LinearLayout
    private lateinit var remoteContent: LinearLayout
    private lateinit var statsText: TextView
    private lateinit var screenshotView: ImageView
    private lateinit var customCmdsBox: LinearLayout

    private val qrLauncher = registerForActivityResult(ScanContract()) { res ->
        val raw = res.contents ?: return@registerForActivityResult
        handleScannedText(raw)
    }

    private val cameraPermForQrLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchQrScanner()
        } else {
            Toast.makeText(this, "Camera permission is needed to scan the QR code", Toast.LENGTH_LONG).show()
        }
    }

    private fun launchQrScanner() {
        val opts = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan the LEFT 'Pair Device QR' on Omarlexy")
            setOrientationLocked(false)
            setBeepEnabled(true)
            setCameraId(0)
        }
        qrLauncher.launch(opts)
    }

    private fun handleScannedText(raw: String) {
        val uri = Uri.parse(raw.trim())
        if (uri.scheme == "omarlexy" && uri.host == "pair") {
            handlePairUri(uri)
            return
        }
        if ((uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrEmpty()) {
            ipInput.setText(uri.host)
            portInput.setText("45921")
            codeInput.requestFocus()
            LinkState.statusText.value = "Scanned laptop IP (${uri.host}). Now scan the LEFT Pair QR or enter the 6-digit code."
            Toast.makeText(this, "Filled IP ${uri.host} — enter the 6-digit code or scan the left Pair QR", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Unrecognized QR code: $raw", Toast.LENGTH_SHORT).show()
    }

    private val pickFilesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            LinkService.instance?.sendUriFiles(uris)
            Toast.makeText(this, "Sending ${uris.size} file(s)...", Toast.LENGTH_SHORT).show()
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        Toast.makeText(this, "Permissions updated", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startForegroundService(Intent(this, LinkService::class.java))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#161822"), Color.parseColor("#0A0B0F"))
            )
            setPadding(dp(12), dp(34), dp(12), dp(10))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        val title = TextView(this).apply {
            text = "Omarlexy"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusHeader = TextView(this).apply {
            text = "Disconnected"
            textSize = 11f
            setTextColor(Color.parseColor("#D4D4D8"))
            background = glassPill("#1EFFFFFF", "#38FFFFFF")
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        headerRow.addView(title)
        headerRow.addView(statusHeader)
        root.addView(headerRow)

        val tabs = TabLayout(this).apply {
            background = glassPill("#18FFFFFF", "#30FFFFFF")
            setTabTextColors(Color.parseColor("#A1A1AA"), Color.parseColor("#111111"))
            setSelectedTabIndicator(glassPill("#FFD60A", "#66FFFFFF"))
            setSelectedTabIndicatorGravity(TabLayout.INDICATOR_GRAVITY_STRETCH)
            tabMode = TabLayout.MODE_FIXED
            addTab(newTab().setText("Link"))
            addTab(newTab().setText("Touchpad"))
            addTab(newTab().setText("Terminal"))
            addTab(newTab().setText("Remote"))
        }
        root.addView(tabs)

        pageContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        pages = listOf(buildLinkPage(), buildTouchpadPage(), buildTerminalPage(), buildRemotePage())
        pages.forEachIndexed { idx, v ->
            v.visibility = if (idx == 0) View.VISIBLE else View.GONE
            pageContainer.addView(v)
        }
        root.addView(pageContainer)
        setContentView(root)

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                pages.forEachIndexed { idx, v -> v.visibility = if (idx == currentTab) View.VISIBLE else View.GONE }
                if (currentTab == 2 && LinkState.unlocked.value && !LinkState.ptyOpen.value) {
                    openPtySession()
                }
                if (currentTab == 3 && LinkState.unlocked.value) {
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        observeState()
        handleIncomingIntent(intent)
        requestMissingPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.let { handlePairUri(it) }
        } else if (intent.action == Intent.ACTION_SEND) {
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri != null) {
                LinkService.instance?.sendUriFiles(listOf(uri))
            } else {
                val txt = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!txt.isNullOrEmpty()) {
                    LinkService.instance?.sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
                    Toast.makeText(this, "Sent shared text to laptop", Toast.LENGTH_SHORT).show()
                }
            }
        } else if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            if (!uris.isNullOrEmpty()) {
                LinkService.instance?.sendUriFiles(uris)
            }
        }
    }

    private fun handlePairUri(uri: Uri) {
        if (uri.scheme != "omarlexy" || uri.host != "pair") return
        val ip = uri.getQueryParameter("ip").orEmpty()
        val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 45921
        val code = uri.getQueryParameter("code").orEmpty()
        val fp = uri.getQueryParameter("fp").orEmpty()
        ipInput.setText(ip)
        portInput.setText(port.toString())
        codeInput.setText(code)
        val svc = LinkService.instance
        if (svc != null) {
            svc.connectAndPair(ip, port, code, fp)
        } else {
            startForegroundService(
                Intent(this, LinkService::class.java).apply {
                    action = LinkService.ACTION_CONNECT
                    putExtra(LinkService.EXTRA_IP, ip)
                    putExtra(LinkService.EXTRA_PORT, port)
                    putExtra(LinkService.EXTRA_CODE, code)
                    putExtra(LinkService.EXTRA_FP, fp)
                }
            )
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            LinkState.statusText.collectLatest { st ->
                statusHeader.text = st
                linkStatusCard.text = st
            }
        }
        lifecycleScope.launch {
            LinkState.connected.collectLatest { ok ->
                statusHeader.setTextColor(
                    Color.parseColor(if (ok) "#30D158" else "#A1A1AA")
                )
            }
        }
        lifecycleScope.launch {
            LinkState.discoveredHosts.collectLatest { hosts ->
                discoveredBox.removeAllViews()
                if (hosts.isEmpty()) {
                    discoveredBox.addView(label("No laptops found yet — tap Scan Wi-Fi", "#71717A"))
                } else {
                    for (h in hosts) {
                        val b = actionButton("${h.host} (${h.ip}:${h.tlsPort})") {
                            ipInput.setText(h.ip)
                            portInput.setText(h.tlsPort.toString())
                            codeInput.requestFocus()
                            Toast.makeText(this@MainActivity, "Enter 6-digit code shown on ${h.host}", Toast.LENGTH_SHORT).show()
                        }
                        discoveredBox.addView(b)
                    }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.unlocked.collectLatest { unlocked ->
                val lockVis = if (unlocked) View.GONE else View.VISIBLE
                val bodyVis = if (unlocked) View.VISIBLE else View.GONE
                touchpadLockNotice.visibility = lockVis
                touchpadContent.visibility = bodyVis
                termLockNotice.visibility = lockVis
                termContent.visibility = bodyVis
                remoteLockNotice.visibility = lockVis
                remoteContent.visibility = bodyVis
                if (unlocked && currentTab == 2 && !LinkState.ptyOpen.value) {
                    openPtySession()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.terminalText.collectLatest { text ->
                termOutput.text = text
                termScroll.post { termScroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
        lifecycleScope.launch {
            LinkState.laptopStats.collectLatest { stats ->
                if (stats == null) return@collectLatest
                val cpu = stats.optInt("cpuPercent", 0)
                val mem = stats.optInt("memPercent", 0)
                val bat = stats.optInt("batteryPercent", -1)
                val winTitle = stats.optString("activeWindow", "—")
                val ws = stats.optInt("workspaceId", 1)
                val batStr = if (bat >= 0) "$bat%" else "AC"
                statsText.text = "CPU $cpu% · RAM $mem% · Bat $batStr · WS $ws\n$winTitle"
            }
        }
        lifecycleScope.launch {
            LinkState.laptopScreenshot.collectLatest { bmp ->
                if (bmp != null) {
                    screenshotView.visibility = View.VISIBLE
                    screenshotView.setImageBitmap(bmp)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.customCommands.collectLatest { cmds ->
                customCmdsBox.removeAllViews()
                for (c in cmds) {
                    customCmdsBox.addView(actionButton(c.label) {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "system.command_run").put("id", c.id)
                        )
                    })
                }
            }
        }
        lifecycleScope.launch {
            LinkState.ringingAlarm.collectLatest { ringing ->
                stopAlarmBtn.visibility = if (ringing) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showPasswordPrompt() {
        if (!LinkState.connected.value) {
            Toast.makeText(this, "Connect to your Omarchy laptop first", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Omarchy laptop login password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("Unlock Laptop Control & Terminal")
            .setMessage("Verified directly against your Omarchy laptop's PAM password.")
            .setView(input)
            .setPositiveButton("Unlock") { _, _ ->
                LinkService.instance?.authenticateLaptop(input.text.toString())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildUnlockGate(): Pair<LinearLayout, Button> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        box.addView(label("Protected by Omarchy Laptop Password (PAM)", "#F4F4F5", 16f).apply {
            gravity = Gravity.CENTER
        })
        box.addView(label("Enter your laptop password to unlock full terminal access, touchpad, keyboard, and laptop controls.", "#A1A1AA", 13f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(16))
        })
        val btn = primaryButton("Unlock with Laptop Password") { showPasswordPrompt() }
        box.addView(btn)
        return Pair(box, btn)
    }

    private fun buildLinkPage(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        stopAlarmBtn = primaryButton("STOP FIND-MY-PHONE ALARM") {
            PhoneHelpers.stopFindPhoneAlarm(this)
        }.apply { visibility = View.GONE }
        col.addView(stopAlarmBtn)

        linkStatusCard = label("Not connected", "#F4F4F5", 13f).apply {
            background = glassCard("#1CFFFFFF", "#36FFFFFF", 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        col.addView(linkStatusCard)

        val qrBtn = primaryButton("Scan Pairing QR on Laptop") {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchQrScanner()
            } else {
                cameraPermForQrLauncher.launch(Manifest.permission.CAMERA)
            }
        }
        col.addView(qrBtn)

        col.addView(actionButton("Scan Wi-Fi for Omarchy Laptops") {
            val svc = LinkService.instance
            if (svc != null) svc.discoverOnLan()
            else startForegroundService(Intent(this, LinkService::class.java).apply { action = LinkService.ACTION_DISCOVER })
        })

        discoveredBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(discoveredBox)

        col.addView(label("Manual Pair", "#FFD60A", 14f).apply { setPadding(0, dp(14), 0, dp(4)) })
        ipInput = editField("Laptop IP (e.g. 192.168.1.20)")
        portInput = editField("TLS Port (45921)").apply { setText("45921") }
        codeInput = editField("6-digit Pairing Code").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        col.addView(ipInput)
        col.addView(portInput)
        col.addView(codeInput)
        col.addView(actionButton("Connect & Pair") {
            val ip = ipInput.text.toString().trim()
            val port = portInput.text.toString().toIntOrNull() ?: 45921
            val code = codeInput.text.toString().trim()
            val svc = LinkService.instance
            if (svc != null) {
                svc.connectAndPair(ip, port, code)
            } else {
                startForegroundService(
                    Intent(this, LinkService::class.java).apply {
                        action = LinkService.ACTION_CONNECT
                        putExtra(LinkService.EXTRA_IP, ip)
                        putExtra(LinkService.EXTRA_PORT, port)
                        putExtra(LinkService.EXTRA_CODE, code)
                    }
                )
            }
        })

        col.addView(label("Quick Actions", "#FFD60A", 14f).apply { setPadding(0, dp(14), 0, dp(4)) })
        col.addView(primaryButton("Send Files / Photos to Laptop") {
            pickFilesLauncher.launch(arrayOf("*/*"))
        })
        col.addView(actionButton("Push S25 Clipboard to Laptop") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (txt.isNotEmpty()) {
                LinkService.instance?.sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
                Toast.makeText(this, "Sent clipboard", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(actionButton("Find My Laptop (Ring)") {
            LinkService.instance?.sendPacket(JSONObject().put("type", "find.laptop"))
        })

        col.addView(label("Android Permissions", "#FFD60A", 14f).apply { setPadding(0, dp(14), 0, dp(4)) })
        col.addView(actionButton("Enable Notification Sync") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            col.addView(actionButton("Allow Full Phone Storage Browsing") {
                if (!Environment.isExternalStorageManager()) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName"))
                    )
                } else {
                    Toast.makeText(this, "Storage permission already granted", Toast.LENGTH_SHORT).show()
                }
            })
        }

        scroll.addView(col)
        return scroll
    }

    private fun buildTouchpadPage(): View {
        val frame = FrameLayout(this)
        touchpadLockNotice = buildUnlockGate().first
        touchpadContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
        }

        val pad = TouchpadView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            onMove = { dx, dy ->
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.mouse_move").put("dx", dx.toDouble()).put("dy", dy.toDouble())
                )
            }
            onScroll = { dx, dy ->
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.scroll").put("dx", dx.toDouble()).put("dy", dy.toDouble())
                )
            }
            onClick = { btn ->
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.mouse_click").put("button", btn).put("down", true).put("up", true)
                )
            }
        }
        touchpadContent.addView(pad)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        listOf("left" to "Left Click", "middle" to "Middle", "right" to "Right Click").forEach { (id, cap) ->
            btnRow.addView(actionButton(cap) {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.mouse_click").put("button", id).put("down", true).put("up", true)
                )
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        touchpadContent.addView(btnRow)

        val keyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val textField = editField("Type text to send to laptop...").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        keyRow.addView(textField)
        keyRow.addView(primaryButton("Send") {
            val t = textField.text.toString()
            if (t.isNotEmpty()) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", t))
                textField.setText("")
            }
        })
        touchpadContent.addView(keyRow)

        val chipRow = HorizontalScrollView(this)
        val chipInner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val keys = listOf(
            "Enter" to ("enter" to emptyList()),
            "Back" to ("backspace" to emptyList()),
            "Tab" to ("tab" to emptyList()),
            "Esc" to ("escape" to emptyList()),
            "Super" to ("super" to emptyList()),
            "Ctrl+C" to ("c" to listOf("ctrl")),
            "Ctrl+V" to ("v" to listOf("ctrl")),
            "Ctrl+Z" to ("z" to listOf("ctrl")),
            "←" to ("left" to emptyList()),
            "↑" to ("up" to emptyList()),
            "↓" to ("down" to emptyList()),
            "→" to ("right" to emptyList())
        )
        for ((cap, spec) in keys) {
            chipInner.addView(actionButton(cap) {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject()
                        .put("type", "input.key")
                        .put("key", spec.first)
                        .put("modifiers", JSONArray(spec.second))
                )
            })
        }
        chipRow.addView(chipInner)
        touchpadContent.addView(chipRow)

        frame.addView(touchpadLockNotice)
        frame.addView(touchpadContent)
        return frame
    }

    private fun openPtySession() {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "pty.open").put("sessionId", "s25").put("cols", 80).put("rows", 28)
        )
    }

    private fun sendPtyBytes(bytes: ByteArray) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "pty.input").put("sessionId", "s25").put("dataBase64", b64)
        )
    }

    private fun buildTerminalPage(): View {
        val frame = FrameLayout(this)
        termLockNotice = buildUnlockGate().first
        termContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }

        val topBar = HorizontalScrollView(this)
        val topBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        topBtns.addView(actionButton("Ctrl+C") { sendPtyBytes(byteArrayOf(0x03)) })
        topBtns.addView(actionButton("Ctrl+D") { sendPtyBytes(byteArrayOf(0x04)) })
        topBtns.addView(actionButton("Ctrl+Z") { sendPtyBytes(byteArrayOf(0x1A)) })
        topBtns.addView(actionButton("Tab") { sendPtyBytes(byteArrayOf(0x09)) })
        topBtns.addView(actionButton("Esc") { sendPtyBytes(byteArrayOf(0x1B)) })
        topBtns.addView(actionButton("↑") { sendPtyBytes("\u001B[A".toByteArray()) })
        topBtns.addView(actionButton("↓") { sendPtyBytes("\u001B[B".toByteArray()) })
        topBtns.addView(actionButton("Clear") { LinkState.clearTerminal() })
        topBtns.addView(actionButton("New Shell") { openPtySession() })
        topBtns.addView(actionButton("Lock") { LinkService.instance?.lockLaptopControl() })
        topBar.addView(topBtns)
        termContent.addView(topBar)

        termScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            background = glassCard("#CC08090D", "#33FFFFFF", 18)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        termOutput = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.parseColor("#E4E4E7"))
            setTextIsSelectable(true)
        }
        termScroll.addView(termOutput)
        termContent.addView(termScroll)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        termInput = editField("Command (e.g. ls -la)").apply {
            typeface = Typeface.MONOSPACE
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, _, _ ->
                sendTermLine()
                true
            }
        }
        inputRow.addView(termInput)
        inputRow.addView(primaryButton("Run") { sendTermLine() })
        termContent.addView(inputRow)

        frame.addView(termLockNotice)
        frame.addView(termContent)
        return frame
    }

    private fun sendTermLine() {
        val cmd = termInput.text.toString()
        sendPtyBytes((cmd + "\n").toByteArray(Charsets.UTF_8))
        termInput.setText("")
    }

    private fun buildRemotePage(): View {
        val frame = FrameLayout(this)
        remoteLockNotice = buildUnlockGate().first
        val scroll = ScrollView(this).apply { visibility = View.GONE }
        remoteContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
            visibility = View.GONE
        }

        statsText = label("Loading Omarchy telemetry...", "#E4E4E7", 14f)
        remoteContent.addView(statsText)
        remoteContent.addView(actionButton("Refresh Laptop Stats") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
        })

        remoteContent.addView(label("Volume", "#FFD60A", 13f).apply { setPadding(0, dp(10), 0, 0) })
        val volBar = SeekBar(this).apply {
            max = 100
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "system.volume").put("percent", p)
                        )
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        remoteContent.addView(volBar)
        remoteContent.addView(actionButton("Toggle Mute") {
            LinkService.instance?.sendPrivilegedPacket(
                JSONObject().put("type", "system.volume").put("muteToggle", true)
            )
        })

        remoteContent.addView(label("Media", "#FFD60A", 13f).apply { setPadding(0, dp(10), 0, 0) })
        val mediaRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("previous" to "Prev", "play_pause" to "Play/Pause", "next" to "Next").forEach { (act, cap) ->
            mediaRow.addView(actionButton(cap) {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "system.media").put("action", act)
                )
            }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        }
        remoteContent.addView(mediaRow)

        remoteContent.addView(label("Hyprland Workspaces", "#FFD60A", 13f).apply { setPadding(0, dp(10), 0, 0) })
        val wsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (ws in 1..6) {
            wsRow.addView(actionButton("$ws") {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "system.workspace").put("id", ws)
                )
            }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        }
        remoteContent.addView(wsRow)

        remoteContent.addView(primaryButton("Grab Laptop Screenshot") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.screenshot"))
        })
        screenshotView = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            setPadding(0, dp(8), 0, dp(8))
        }
        remoteContent.addView(screenshotView)

        remoteContent.addView(label("Custom Laptop Commands", "#FFD60A", 13f).apply { setPadding(0, dp(10), 0, 0) })
        customCmdsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        remoteContent.addView(customCmdsBox)

        remoteContent.addView(actionButton("Lock Laptop Screen") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.lock"))
        })
        remoteContent.addView(actionButton("Lock Remote Session Now") {
            LinkService.instance?.lockLaptopControl()
        })

        scroll.addView(remoteContent)
        // Mirror visibility of remoteContent onto scroll wrapper
        remoteContent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scroll.visibility = remoteContent.visibility
        }
        lifecycleScope.launch {
            LinkState.unlocked.collectLatest { ok -> scroll.visibility = if (ok) View.VISIBLE else View.GONE }
        }

        frame.addView(remoteLockNotice)
        frame.addView(scroll)
        return frame
    }

    private fun requestMissingPermissions() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
            needed.add(Manifest.permission.READ_MEDIA_IMAGES)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        }
    }

    private fun glassCard(fillHex: String, strokeHex: String, radiusDp: Int = 20) = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun glassPill(fillHex: String, strokeHex: String) = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
        cornerRadius = dp(999).toFloat()
    }

    private fun label(txt: String, colorHex: String = "#F4F4F5", sizeSp: Float = 14f) = TextView(this).apply {
        text = txt
        textSize = sizeSp
        setTextColor(Color.parseColor(colorHex))
    }

    private fun editField(hintText: String) = EditText(this).apply {
        hint = hintText
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#88A1A1AA"))
        background = glassCard("#16FFFFFF", "#2CFFFFFF", 16)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun primaryButton(title: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = title
        backgroundTintList = null
        background = glassPill("#FFD60A", "#88FFFFFF")
        setTextColor(Color.parseColor("#111111"))
        setOnClickListener { onClick() }
    }

    private fun actionButton(title: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = title
        backgroundTintList = null
        background = glassPill("#20FFFFFF", "#33FFFFFF")
        setTextColor(Color.parseColor("#F4F4F5"))
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
