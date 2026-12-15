package com.omarlexy.companion

import android.Manifest
import android.animation.LayoutTransition
import android.annotation.SuppressLint
import android.app.Dialog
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
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class BtnRole { PRIMARY, TONAL, DANGER }

    private lateinit var palette: ResolvedPalette
    private var currentPreset: ThemePreset = ThemePreset.ANDROID_DYNAMIC

    private lateinit var rootLayout: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var statusHeader: TextView
    private lateinit var themeBtn: MaterialButton
    private lateinit var lockHeaderBtn: MaterialButton
    private lateinit var navBar: LinearLayout
    private val navTabs = ArrayList<TextView>()
    private lateinit var pageContainer: FrameLayout
    private lateinit var pages: List<View>
    private var currentTab = 0

    // Themeable widget registries for instant live re-theming
    private val themedCards = ArrayList<View>()
    private val themedInsetCards = ArrayList<View>()
    private val themedButtons = LinkedHashMap<MaterialButton, BtnRole>()
    private val themedEdits = ArrayList<EditText>()
    private val themedPrimaryTexts = ArrayList<TextView>()
    private val themedSecondaryTexts = ArrayList<TextView>()
    private val themedAccentTexts = ArrayList<TextView>()

    // Tab 0: Link & Share
    private lateinit var linkStatusCard: TextView
    private lateinit var reconnectCard: LinearLayout
    private lateinit var reconnectBtn: MaterialButton
    private lateinit var connectedActionsCard: LinearLayout
    private lateinit var connectedHostText: TextView
    private lateinit var showPairToggleBtn: MaterialButton
    private lateinit var pairCard: LinearLayout
    private lateinit var manualCard: LinearLayout
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var urlShareInput: EditText
    private lateinit var discoveredBox: LinearLayout
    private lateinit var stopAlarmBtn: MaterialButton
    private lateinit var permCard: LinearLayout
    private lateinit var callPermissionsStatusText: TextView
    private lateinit var permNotifBtn: MaterialButton
    private var permCallBtn: MaterialButton? = null
    private lateinit var permBtBtn: MaterialButton
    private var permStorageBtn: MaterialButton? = null
    private var forceShowPairing = false

    // Unlock gates
    private val lockNotices = ArrayList<LinearLayout>()
    private val unlockErrorLabels = ArrayList<TextView>()
    private val unlockButtons = ArrayList<MaterialButton>()
    private val bioUnlockButtons = ArrayList<MaterialButton>()
    private val bioScreenUnlockButtons = ArrayList<MaterialButton>()
    private lateinit var lockLaptopBtn: MaterialButton
    private lateinit var unlockLaptopScreenBtn: MaterialButton

    // Tab 1: Screen & Pad
    private lateinit var screenContent: ScrollView
    private lateinit var liveScreenImg: ImageView
    private lateinit var liveScreenStatus: TextView
    private lateinit var liveScreenToggleBtn: MaterialButton
    private lateinit var fpsPickerBtn: MaterialButton
    private lateinit var qualityPickerBtn: MaterialButton
    private lateinit var touchClickToggleBtn: MaterialButton
    private lateinit var fsOverlayToggleBtn: MaterialButton
    private lateinit var showKeyboardToggleBtn: MaterialButton
    private lateinit var wirelessKeyboardCard: LinearLayout
    private lateinit var liveTypeToggleBtn: MaterialButton
    private lateinit var keyboardTextField: EditText
    private lateinit var monitorChipsRow: LinearLayout
    private lateinit var touchpadView: TouchpadView
    private var liveFps = 10
    private var liveQualityIndex = 1
    private var liveScale = 0.45
    private var liveQuality = 65
    private var selectedMonitor = ""
    private var touchClickEnabled = true
    private var fullscreenOverlayEnabled = true
    private var wirelessKeyboardVisible = false
    private var liveTypeEnabled = false
    private var suppressLiveType = false
    private var lastLiveSnapshot = ""
    private val activeModifiers = LinkedHashSet<String>()
    private val modifierButtons = LinkedHashMap<String, MaterialButton>()
    private var fullscreenDialog: Dialog? = null
    private var fullscreenImage: ImageView? = null
    private var terminalPopupDialog: Dialog? = null
    private var popupTermOutputView: TextView? = null
    private var popupTermScrollView: ScrollView? = null
    private var popupTermTitleView: TextView? = null
    private var popupTermUsesOmarchy = false

    // Tab 2: Terminal
    private lateinit var termContent: LinearLayout
    private lateinit var termOutput: TextView
    private lateinit var termScroll: ScrollView
    private lateinit var termInput: EditText
    private var termFontSp = 12f

    // Tab 3: Remote
    private lateinit var remoteScroll: ScrollView
    private lateinit var statsSummaryText: TextView
    private lateinit var statsDetailText: TextView
    private lateinit var volLabel: TextView
    private lateinit var volBar: SeekBar
    private lateinit var muteBtn: MaterialButton
    private lateinit var brightLabel: TextView
    private lateinit var brightBar: SeekBar
    private lateinit var mediaTitleText: TextView
    private lateinit var mediaSubText: TextView
    private lateinit var mediaSeekBar: SeekBar
    private lateinit var mediaPosText: TextView
    private lateinit var mediaDurText: TextView
    private lateinit var mediaPlayBtn: MaterialButton
    private var draggingMediaSeek = false
    private var lastMediaSeekSentMs = 0L
    private var mediaDurationSec = 0
    private var mediaPlaying = false
    private lateinit var wsRow: LinearLayout
    private lateinit var windowsBox: LinearLayout
    private lateinit var nightLightBtn: MaterialButton
    private lateinit var stayAwakeBtn: MaterialButton
    private lateinit var dndBtn: MaterialButton
    private lateinit var screenshotView: ImageView
    private lateinit var saveShotBtn: MaterialButton
    private lateinit var customCmdsBox: LinearLayout
    private lateinit var clipboardHistoryBox: LinearLayout
    private lateinit var focusTimerText: TextView
    private lateinit var focusStatusText: TextView
    private lateinit var focusAutoDndCheck: CheckBox
    private var focusRemainingSec = 25 * 60
    private var focusRunning = false
    private var focusModeLabel = "Focus"
    private lateinit var midiStatusText: TextView
    private lateinit var midiPanelBody: LinearLayout
    private var midiChannel = 0
    private var midiExpanded = false
    private var updatingSliders = false
    private var draggingVol = false
    private var draggingBright = false
    private var lastHyprUiSig = ""
    private var lastVolSentMs = 0L
    private var lastBrightSentMs = 0L

    // Tab 4: Omarchy Menu + Live Terminal Preview
    private lateinit var omarchyScroll: LinearLayout
    private lateinit var omarchyBreadcrumb: TextView
    private lateinit var omarchyNoticeText: TextView
    private lateinit var omarchySearchInput: EditText
    private lateinit var omarchyListBox: LinearLayout
    private lateinit var omarchyTermCard: LinearLayout
    private lateinit var omarchyTermTitleView: TextView
    private lateinit var omarchyTermScroll: ScrollView
    private lateinit var omarchyTermOutputView: TextView
    private lateinit var omarchyTermInput: EditText
    private val menuHistory = ArrayDeque<String>()

    private val statsRefreshHandler = Handler(Looper.getMainLooper())
    private val statsRefreshRunnable = object : Runnable {
        override fun run() {
            if (currentTab == 3 && LinkState.unlocked.value && LinkState.connected.value) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                statsRefreshHandler.postDelayed(this, 2500)
            }
        }
    }
    private val mediaRefreshRunnable = object : Runnable {
        override fun run() {
            if (currentTab == 3 && LinkState.unlocked.value && LinkState.connected.value && mediaPlaying && !draggingMediaSeek) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "media.state_req"))
                statsRefreshHandler.postDelayed(this, 1000)
            }
        }
    }
    private val focusTickRunnable = object : Runnable {
        override fun run() {
            if (!focusRunning) return
            if (focusRemainingSec > 0) {
                focusRemainingSec--
                updateFocusUi()
                statsRefreshHandler.postDelayed(this, 1000)
            } else {
                focusRunning = false
                updateFocusUi()
                Toast.makeText(this@MainActivity, "$focusModeLabel complete!", Toast.LENGTH_LONG).show()
                if (focusAutoDndCheck.isChecked && LinkState.laptopStats.value?.optBoolean("dnd", false) == true) {
                    sendQuickToggle("dnd")
                }
            }
        }
    }

    private val qrLauncher = registerForActivityResult(ScanContract()) { res ->
        val raw = res.contents ?: return@registerForActivityResult
        handleScannedText(raw)
    }

    private val cameraPermForQrLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchQrScanner()
        else Toast.makeText(this, "Camera permission is needed to scan QR codes", Toast.LENGTH_LONG).show()
    }

    private val pickFilesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            LinkService.instance?.sendUriFiles(uris)
            Toast.makeText(this, "Sending ${uris.size} file(s)...", Toast.LENGTH_SHORT).show()
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        updateCallPermissionsStatus()
        Toast.makeText(this, "Permissions updated", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentPreset = ThemeEngine.loadPreset(this)
        palette = ThemeEngine.resolve(this, currentPreset, LinkState.laptopTheme.value)
        fullscreenOverlayEnabled = getSharedPreferences("omarlexy_prefs", Context.MODE_PRIVATE)
            .getBoolean("fs_overlay_enabled", true)

        startForegroundService(Intent(this, LinkService::class.java))

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(34), dp(12), dp(8))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = TextView(this).apply {
            text = "Omarlexy"
            textSize = 21f
            setTypeface(null, Typeface.BOLD)
        }
        statusHeader = TextView(this).apply {
            text = "Disconnected"
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(titleView)
        titleCol.addView(statusHeader)

        themeBtn = compactPillButton("Theme") { showThemePicker() }
        lockHeaderBtn = compactPillButton("Unlock") {
            if (LinkState.unlocked.value) LinkService.instance?.lockLaptopControl()
            else showPasswordPrompt()
        }
        headerRow.addView(titleCol)
        headerRow.addView(themeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(6)
        })
        headerRow.addView(lockHeaderBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        rootLayout.addView(headerRow)

        pageContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        pages = listOf(
            buildLinkPage(),
            buildScreenAndPadPage(),
            buildTerminalPage(),
            buildRemotePage(),
            buildOmarchyPage()
        )
        pages.forEachIndexed { idx, v ->
            v.visibility = if (idx == 0) View.VISIBLE else View.GONE
            pageContainer.addView(v)
        }
        rootLayout.addView(pageContainer)

        navBar = buildBottomNavBar()
        rootLayout.addView(navBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        setContentView(rootLayout)
        applyPaletteToUi()

        observeState()
        handleIncomingIntent(intent)
        requestMissingPermissions()

        val savedTab = savedInstanceState?.getInt("active_tab", 0) ?: 0
        if (savedTab in pages.indices) {
            selectTab(savedTab)
        }
        if (savedInstanceState?.getBoolean("fullscreen_open", false) == true) {
            rootLayout.post { openFullscreenScreenDialog() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("active_tab", currentTab)
        outState.putBoolean("fullscreen_open", fullscreenDialog?.isShowing == true)
    }

    override fun onResume() {
        super.onResume()
        LinkService.instance?.triggerReconnectNow()
        updatePairingCardsVisibility()
        updateBioButtonsVisibility()
        updateCallPermissionsStatus()
        if (currentTab == 3 && LinkState.unlocked.value) {
            startStatsPolling()
        }
    }

    override fun onPause() {
        super.onPause()
        statsRefreshHandler.removeCallbacks(statsRefreshRunnable)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun buildBottomNavBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val names = listOf("Link", "Screen", "Terminal", "Remote", "Omarchy")
        names.forEachIndexed { idx, name ->
            val tab = TextView(this).apply {
                text = name
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { selectTab(idx) }
            }
            navTabs.add(tab)
            bar.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return bar
    }

    private fun selectTab(idx: Int) {
        currentTab = idx
        pages.forEachIndexed { i, v ->
            if (i == idx) {
                v.visibility = View.VISIBLE
                v.alpha = 0f
                v.translationY = dp(8).toFloat()
                v.animate().alpha(1f).translationY(0f).setDuration(170)
                    .setInterpolator(DecelerateInterpolator()).start()
            } else {
                v.visibility = View.GONE
            }
        }
        updateNavHighlight()

        if (idx != 3) {
            statsRefreshHandler.removeCallbacks(statsRefreshRunnable)
            statsRefreshHandler.removeCallbacks(mediaRefreshRunnable)
        }

        if (idx == 2 && LinkState.unlocked.value && !LinkState.ptyOpen.value) {
            openPtySession()
        }
        if (idx == 3 && LinkState.unlocked.value) {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
            startStatsPolling()
        }
        if (idx == 4 && LinkState.unlocked.value && LinkState.omarchyMenuItems.value.isEmpty()) {
            loadOmarchyMenu("root")
        }
    }

    private fun startStatsPolling() {
        statsRefreshHandler.removeCallbacks(statsRefreshRunnable)
        statsRefreshHandler.postDelayed(statsRefreshRunnable, 2500)
        statsRefreshHandler.removeCallbacks(mediaRefreshRunnable)
        if (mediaPlaying) {
            statsRefreshHandler.postDelayed(mediaRefreshRunnable, 1000)
        }
    }

    private fun formatTimeSec(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val hrs = s / 3600
        val mins = (s % 3600) / 60
        val rem = s % 60
        return if (hrs > 0) String.format("%d:%02d:%02d", hrs, mins, rem) else String.format("%d:%02d", mins, rem)
    }

    private fun showThemePicker() {
        val presets = ThemePreset.entries
        val labels = presets.map { it.displayName }.toTypedArray()
        val checked = presets.indexOf(currentPreset).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("Android Color Scheme")
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                currentPreset = presets[which]
                ThemeEngine.savePreset(this, currentPreset)
                palette = ThemeEngine.resolve(this, currentPreset, LinkState.laptopTheme.value)
                applyPaletteToUi()
                dlg.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFpsPicker() {
        val options = listOf(2, 5, 8, 10, 12, 15, 20, 24)
        val labels = options.map { "$it FPS" }.toTypedArray()
        val checked = options.indexOf(liveFps).let { if (it >= 0) it else 3 }
        MaterialAlertDialogBuilder(this)
            .setTitle("Live Screen Frame Rate")
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                liveFps = options[which]
                fpsPickerBtn.text = "FPS: $liveFps ▾"
                if (LinkState.liveScreenActive.value) {
                    toggleLiveScreen(true)
                }
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showQualityPicker() {
        val presets = listOf(
            Triple("Data Saver (35%)", 0.35, 50),
            Triple("Balanced (45%)", 0.45, 65),
            Triple("Sharp (65%)", 0.65, 80),
            Triple("Ultra (85%)", 0.85, 88),
        )
        val shortNames = listOf("Eco", "Balanced", "Sharp", "Ultra")
        val labels = presets.map { it.first }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Live Screen Quality")
            .setSingleChoiceItems(labels, liveQualityIndex) { dlg, which ->
                liveQualityIndex = which
                liveScale = presets[which].second
                liveQuality = presets[which].third
                qualityPickerBtn.text = "Quality: ${shortNames[which]} ▾"
                if (LinkState.liveScreenActive.value) {
                    toggleLiveScreen(true)
                }
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun styleButton(b: MaterialButton, role: BtnRole) {
        val p = palette
        when (role) {
            BtnRole.PRIMARY -> {
                b.background = ThemeEngine.pillDrawable(p.accent, ColorUtils.setAlphaComponent(p.onAccent, 40))
                b.setTextColor(p.onAccent)
            }
            BtnRole.TONAL -> {
                b.background = ThemeEngine.pillDrawable(p.surfaceHigh, p.outline)
                b.setTextColor(p.textPrimary)
            }
            BtnRole.DANGER -> {
                b.background = ThemeEngine.pillDrawable(
                    ColorUtils.setAlphaComponent(p.danger, 42),
                    ColorUtils.setAlphaComponent(p.danger, 140)
                )
                b.setTextColor(p.danger)
            }
        }
    }

    private fun pruneDynamicButtons(container: ViewGroup) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is MaterialButton) {
                themedButtons.remove(child)
            } else if (child is ViewGroup) {
                pruneDynamicButtons(child)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyPaletteToUi() {
        val p = palette
        rootLayout.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(p.bgTop, p.bgBottom)
        )
        window.statusBarColor = p.bgTop
        window.navigationBarColor = p.bgBottom
        WindowCompat.getInsetsController(window, rootLayout).apply {
            isAppearanceLightStatusBars = p.isLight
            isAppearanceLightNavigationBars = p.isLight
        }

        titleView.setTextColor(p.textPrimary)
        statusHeader.setTextColor(if (LinkState.connected.value) p.success else p.textSecondary)

        themedCards.forEach { it.background = ThemeEngine.cardDrawable(p.surface, p.outline, dp(16).toFloat()) }
        themedInsetCards.forEach { it.background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(14).toFloat()) }
        themedButtons.forEach { (btn, role) -> styleButton(btn, role) }

        themedEdits.forEach { e ->
            e.setTextColor(p.textPrimary)
            e.setHintTextColor(ColorUtils.setAlphaComponent(p.textSecondary, 170))
            e.background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(12).toFloat())
        }

        themedPrimaryTexts.forEach { it.setTextColor(p.textPrimary) }
        themedSecondaryTexts.forEach { it.setTextColor(p.textSecondary) }
        themedAccentTexts.forEach { it.setTextColor(p.accent) }

        unlockErrorLabels.forEach { it.setTextColor(p.danger) }
        linkStatusCard.setTextColor(p.textPrimary)
        linkStatusCard.background = ThemeEngine.cardDrawable(p.surface, p.outline, dp(16).toFloat())
        termScroll.background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(14).toFloat())
        termOutput.setTextColor(p.textPrimary)
        omarchyTermScroll.background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(12).toFloat())
        omarchyTermOutputView.setTextColor(p.textPrimary)

        navBar.background = ThemeEngine.pillDrawable(p.surface, p.outline)
        updateNavHighlight()
        updateHeaderButtons()

        if (::touchpadView.isInitialized) touchpadView.applyPalette(p)
        val tint = android.content.res.ColorStateList.valueOf(p.accent)
        listOf(
            if (::volBar.isInitialized) volBar else null,
            if (::brightBar.isInitialized) brightBar else null,
            if (::mediaSeekBar.isInitialized) mediaSeekBar else null
        ).forEach { sb ->
            sb?.progressTintList = tint
            sb?.thumbTintList = tint
        }
        LinkState.laptopStats.value?.let { renderWorkspacesAndWindows(it) }
    }

    private fun updateNavHighlight() {
        val p = palette
        navTabs.forEachIndexed { idx, tv ->
            val active = idx == currentTab
            tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            tv.setTextColor(if (active) p.accent else p.textSecondary)
            tv.background = if (active) ThemeEngine.pillDrawable(p.accentSoft, Color.TRANSPARENT, 0) else null
        }
    }

    private fun updateHeaderButtons() {
        val p = palette
        themeBtn.background = ThemeEngine.pillDrawable(p.surfaceHigh, p.outline)
        themeBtn.setTextColor(p.textPrimary)
        if (LinkState.unlocked.value) {
            lockHeaderBtn.text = "Unlocked"
            lockHeaderBtn.background = ThemeEngine.pillDrawable(p.accentSoft, p.accent)
            lockHeaderBtn.setTextColor(p.accent)
        } else {
            lockHeaderBtn.text = "Unlock"
            lockHeaderBtn.background = ThemeEngine.pillDrawable(p.surfaceHigh, p.outline)
            lockHeaderBtn.setTextColor(p.textPrimary)
        }
    }

    private fun updatePairingCardsVisibility() {
        val connected = LinkState.connected.value
        if (!connected) {
            forceShowPairing = false
        }
        val savedHost = LinkState.savedHostHint.value.ifBlank { LinkService.instance?.lastSavedHost().orEmpty() }
        val hasSaved = !connected && (LinkService.instance?.hasSavedLaptop() == true || savedHost.isNotBlank())
        reconnectCard.visibility = if (hasSaved) View.VISIBLE else View.GONE
        reconnectBtn.text = if (savedHost.isNotBlank()) "Reconnect to $savedHost" else "Reconnect Now"

        connectedActionsCard.visibility = if (connected) View.VISIBLE else View.GONE
        val showPairForms = !connected || forceShowPairing
        pairCard.visibility = if (showPairForms) View.VISIBLE else View.GONE
        manualCard.visibility = if (showPairForms) View.VISIBLE else View.GONE
        showPairToggleBtn.text = if (forceShowPairing) "Hide Pair Options" else "Switch Laptop"
        val host = LinkState.pairedHostName.value.ifBlank { "Omarchy Laptop" }
        val ip = LinkState.pairedIp.value
        val port = LinkState.pairedPort.value
        connectedHostText.text = if (ip.isNotBlank()) "Connected to $host ($ip:$port)" else "Connected to $host"
    }

    private fun currentHostKey(): String =
        LinkState.pairedFingerprint.value.ifBlank {
            LinkState.pairedHostName.value.ifBlank {
                LinkState.savedHostHint.value.ifBlank { "default" }
            }
        }

    private fun updateBioButtonsVisibility() {
        val enrolled = BiometricAuthHelper.isAvailable(this) &&
            BiometricAuthHelper.isEnrolledForHost(this, currentHostKey())
        val laptopLocked = LinkState.laptopLocked.value
        val vis = if (enrolled) View.VISIBLE else View.GONE
        bioUnlockButtons.forEach { it.visibility = vis }
        // Only offer screen-unlock shortcut while the laptop itself is actually locked.
        bioScreenUnlockButtons.forEach { it.visibility = if (enrolled && laptopLocked) View.VISIBLE else View.GONE }
        if (::lockLaptopBtn.isInitialized) {
            lockLaptopBtn.visibility = if (laptopLocked) View.GONE else View.VISIBLE
        }
        if (::unlockLaptopScreenBtn.isInitialized) {
            unlockLaptopScreenBtn.visibility = if (laptopLocked) View.VISIBLE else View.GONE
            unlockLaptopScreenBtn.text = if (enrolled) {
                "Unlock Laptop Screen (Fingerprint)"
            } else {
                "Unlock Laptop Screen"
            }
        }
    }

    private fun unlockWithFingerprint(alsoUnlockLaptopScreen: Boolean) {
        if (!LinkState.connected.value) {
            Toast.makeText(this, "Connect to your Omarchy laptop first", Toast.LENGTH_SHORT).show()
            return
        }
        val key = currentHostKey()
        BiometricAuthHelper.decryptPassword(
            activity = this,
            hostKey = key,
            title = if (alsoUnlockLaptopScreen) "Unlock Laptop Screen" else "Unlock Omarlexy Remote",
            subtitle = "Use your phone fingerprint to verify your laptop account",
            onResult = { pw, err ->
                if (pw != null) {
                    if (LinkState.unlocked.value && alsoUnlockLaptopScreen) {
                        LinkService.instance?.unlockLaptopScreen(pw)
                        Toast.makeText(this, "Unlocking laptop screen...", Toast.LENGTH_SHORT).show()
                        statsRefreshHandler.postDelayed({
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                        }, 650)
                    } else {
                        LinkService.instance?.authenticateLaptop(pw, unlockScreen = alsoUnlockLaptopScreen)
                    }
                } else if (!err.isNullOrBlank() && err != "Cancelled") {
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    updateBioButtonsVisibility()
                }
            }
        )
    }

    private fun launchQrScanner() {
        val opts = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan Pair QR or Web/APK QR on Omarlexy")
            setOrientationLocked(false)
            setBeepEnabled(true)
            setCameraId(0)
        }
        qrLauncher.launch(opts)
    }

    private fun handleScannedText(raw: String) {
        val trimmed = raw.trim()
        val uri = Uri.parse(trimmed)
        if (uri.scheme == "omarlexy" && uri.host == "pair") {
            handlePairUri(uri)
            return
        }
        if ((uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrEmpty()) {
            val host = uri.host.orEmpty()
            ipInput.setText(host)
            portInput.setText("45921")
            LinkState.statusText.value = "Reading laptop info from $host..."
            LinkService.instance?.fetchHttpInfo(trimmed) { info ->
                if (info != null) {
                    val tlsP = info.optInt("tlsPort", 45921)
                    portInput.setText(tlsP.toString())
                    codeInput.requestFocus()
                    LinkState.statusText.value = "Found ${info.optString("host", host)} — enter the 6-digit code or scan the left Pair QR"
                } else {
                    codeInput.requestFocus()
                    LinkState.statusText.value = "Filled IP $host — enter the 6-digit code"
                }
            }
            return
        }
        Toast.makeText(this, "Unrecognized QR code: $trimmed", Toast.LENGTH_SHORT).show()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(LinkService.EXTRA_TRIGGER_BIO, false)) {
            intent.removeExtra(LinkService.EXTRA_TRIGGER_BIO)
            rootLayout.post {
                if (BiometricAuthHelper.isAvailable(this) && BiometricAuthHelper.isEnrolledForHost(this, currentHostKey())) {
                    unlockWithFingerprint(alsoUnlockLaptopScreen = true)
                } else {
                    showPasswordPrompt(defaultUnlockScreen = true)
                }
            }
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.let { handlePairUri(it) }
        } else if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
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
            @Suppress("DEPRECATION")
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
                statusHeader.setTextColor(if (ok) palette.success else palette.textSecondary)
                updatePairingCardsVisibility()
                updateBioButtonsVisibility()
            }
        }
        lifecycleScope.launch {
            LinkState.savedHostHint.collectLatest {
                updatePairingCardsVisibility()
            }
        }
        lifecycleScope.launch {
            LinkState.laptopLocked.collectLatest {
                updateBioButtonsVisibility()
            }
        }
        lifecycleScope.launch {
            LinkState.laptopBtAddress.collectLatest {
                updateCallPermissionsStatus()
            }
        }
        lifecycleScope.launch {
            LinkState.laptopTheme.collectLatest {
                if (currentPreset == ThemePreset.OMARCHY_SYNC) {
                    palette = ThemeEngine.resolve(this@MainActivity, currentPreset, it)
                    applyPaletteToUi()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.discoveredHosts.collectLatest { hosts ->
                pruneDynamicButtons(discoveredBox)
                discoveredBox.removeAllViews()
                if (hosts.isEmpty()) {
                    discoveredBox.addView(secondaryLabel("No laptops found yet — tap Scan Wi-Fi", 13f))
                } else {
                    for (h in hosts) {
                        val savedTok = LinkService.instance?.savedTokenFor(h.fingerprint, h.host)
                        val title = if (!savedTok.isNullOrBlank()) {
                            "Reconnect: ${h.host} (${h.ip})"
                        } else {
                            "${h.host} (${h.ip}:${h.tlsPort})"
                        }
                        val b = tonalButton(title) {
                            if (!savedTok.isNullOrBlank()) {
                                LinkService.instance?.connectAndPair(h.ip, h.tlsPort, "", h.fingerprint, savedTok)
                            } else {
                                ipInput.setText(h.ip)
                                portInput.setText(h.tlsPort.toString())
                                codeInput.requestFocus()
                                Toast.makeText(this@MainActivity, "Enter 6-digit code shown on ${h.host}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        discoveredBox.addView(b, fullWidthBtnParams(top = 6))
                    }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.unlocked.collectLatest { unlocked ->
                val lockVis = if (unlocked) View.GONE else View.VISIBLE
                val bodyVis = if (unlocked) View.VISIBLE else View.GONE
                lockNotices.forEach { it.visibility = lockVis }
                screenContent.visibility = bodyVis
                termContent.visibility = bodyVis
                remoteScroll.visibility = bodyVis
                omarchyScroll.visibility = bodyVis
                updateHeaderButtons()
                updateBioButtonsVisibility()

                if (unlocked) {
                    val enrollPw = LinkState.pendingBioEnrollPassword.value
                    if (!enrollPw.isNullOrEmpty()) {
                        LinkState.pendingBioEnrollPassword.value = null
                        BiometricAuthHelper.enrollPassword(this@MainActivity, currentHostKey(), enrollPw) { ok, msg ->
                            if (ok) {
                                Toast.makeText(this@MainActivity, "Phone Fingerprint Unlock enabled", Toast.LENGTH_SHORT).show()
                                LinkService.instance?.notifyBiometricEnrolledChanged()
                            } else if (!msg.isNullOrBlank() && msg != "Cancelled") {
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                            }
                            updateBioButtonsVisibility()
                        }
                    }
                }

                if (unlocked && currentTab == 2 && !LinkState.ptyOpen.value) {
                    openPtySession()
                }
                if (unlocked && currentTab == 3) {
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
                    startStatsPolling()
                } else if (!unlocked) {
                    statsRefreshHandler.removeCallbacks(statsRefreshRunnable)
                }
                if (unlocked && currentTab == 4 && LinkState.omarchyMenuItems.value.isEmpty()) {
                    loadOmarchyMenu("root")
                }
            }
        }
        lifecycleScope.launch {
            LinkState.authPending.collectLatest { pending ->
                unlockButtons.forEach { b ->
                    b.isEnabled = !pending
                    b.text = if (pending) "Verifying PAM password..." else "Unlock with Laptop Password"
                }
            }
        }
        lifecycleScope.launch {
            LinkState.authError.collectLatest { err ->
                unlockErrorLabels.forEach { tv ->
                    tv.text = err
                    tv.visibility = if (err.isBlank()) View.GONE else View.VISIBLE
                }
                if (err.isNotBlank()) {
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.liveScreenBitmap.collectLatest { bmp ->
                if (bmp != null) {
                    liveScreenImg.setImageBitmap(bmp)
                    fullscreenImage?.setImageBitmap(bmp)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.liveScreenActive.collectLatest { active ->
                liveScreenToggleBtn.text = if (active) "Stop Live Screen" else "Start Live Screen"
                liveScreenStatus.text = if (active) {
                    "Streaming ${if (selectedMonitor.isEmpty()) "All Displays" else selectedMonitor} · $liveFps FPS"
                } else {
                    LinkState.liveScreenError.value.ifBlank { "Live screen stream paused" }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.terminalText.collectLatest { text ->
                termOutput.text = text
                termScroll.post { termScroll.fullScroll(View.FOCUS_DOWN) }
                if (!popupTermUsesOmarchy) {
                    popupTermOutputView?.text = text
                    popupTermScrollView?.post { popupTermScrollView?.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyTermVisible.collectLatest { vis ->
                omarchyTermCard.visibility = if (vis) View.VISIBLE else View.GONE
                if (vis) {
                    openTerminalPopupDialog(useOmarchySession = true)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyTermTitle.collectLatest { title ->
                val txt = if (title.isBlank()) "Terminal Preview" else "Terminal · $title"
                omarchyTermTitleView.text = txt
                if (popupTermUsesOmarchy) popupTermTitleView?.text = txt
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyTermOutput.collectLatest { text ->
                omarchyTermOutputView.text = text
                omarchyTermScroll.post { omarchyTermScroll.fullScroll(View.FOCUS_DOWN) }
                if (popupTermUsesOmarchy) {
                    popupTermOutputView?.text = text
                    popupTermScrollView?.post { popupTermScrollView?.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.laptopStats.collectLatest { stats ->
                if (stats == null) return@collectLatest
                val cpu = stats.optInt("cpuPercent", 0)
                val tempC = stats.optInt("cpuTempC", -1)
                val load1m = stats.optDouble("load1m", -1.0)
                val uptimeSec = stats.optInt("uptimeSec", -1)
                val mem = stats.optInt("memPercent", 0)
                val usedMb = stats.optInt("memUsedMb", 0)
                val totalMb = stats.optInt("memTotalMb", 0)
                val bat = stats.optInt("batteryPercent", -1)
                val batSt = stats.optString("batteryStatus", "")
                val batW = stats.optDouble("batteryWatts", -1.0)
                val acOnline = stats.optBoolean("acOnline", false)
                val winTitle = stats.optString("activeWindow", "Desktop").ifBlank { "Desktop" }
                val ws = stats.optInt("workspaceSlot", stats.optInt("workspaceId", 1))

                val tempStr = if (tempC > 0) " (${tempC}°C)" else ""
                val batStr = when {
                    bat >= 0 -> {
                        val icon = if (batSt.equals("Charging", true) || acOnline) " ⚡" else ""
                        val wStr = if (batW > 0.2) " ${String.format("%.1f", batW)}W" else ""
                        "Bat $bat%$icon$wStr"
                    }
                    acOnline -> "AC"
                    else -> "Power —"
                }
                val upStr = if (uptimeSec >= 0) {
                    val hrs = uptimeSec / 3600
                    val mins = (uptimeSec % 3600) / 60
                    if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
                } else "—"
                val loadStr = if (load1m >= 0.0) String.format("%.2f", load1m) else "—"
                statsSummaryText.text = "CPU $cpu%$tempStr · RAM $mem% ($usedMb/$totalMb MB) · $batStr · WS $ws"
                statsDetailText.text = "Window: $winTitle · Load $loadStr · Up $upStr"

                val vol = stats.optInt("volumePercent", -1)
                val muted = stats.optBoolean("muted", false)
                if (vol >= 0 && !draggingVol) {
                    updatingSliders = true
                    volBar.progress = vol.coerceIn(0, 150)
                    updatingSliders = false
                    volLabel.text = if (muted) "Volume: $vol% (Muted)" else "Volume: $vol%"
                    muteBtn.text = if (muted) "Unmute" else "Mute"
                }

                val bright = stats.optInt("brightnessPercent", -1)
                if (bright >= 0 && !draggingBright) {
                    updatingSliders = true
                    brightBar.progress = bright.coerceIn(5, 100)
                    updatingSliders = false
                    brightLabel.text = "Brightness: $bright%"
                }

                renderWorkspacesAndWindows(stats)
                renderMonitors(stats)

                val stayAwake = stats.optBoolean("stayAwake", false)
                val dndOn = stats.optBoolean("dnd", false)
                if (::stayAwakeBtn.isInitialized) {
                    stayAwakeBtn.text = if (stayAwake) "Awake: ON" else "Stay Awake"
                    val role = if (stayAwake) BtnRole.PRIMARY else BtnRole.TONAL
                    themedButtons[stayAwakeBtn] = role
                    styleButton(stayAwakeBtn, role)
                }
                if (::dndBtn.isInitialized) {
                    dndBtn.text = if (dndOn) "DND: ON" else "DND"
                    val role = if (dndOn) BtnRole.PRIMARY else BtnRole.TONAL
                    themedButtons[dndBtn] = role
                    styleButton(dndBtn, role)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.mediaState.collectLatest { media ->
                if (media == null || !media.optBoolean("valid", false)) {
                    mediaPlaying = false
                    mediaDurationSec = 0
                    mediaTitleText.text = "No active media player"
                    mediaSubText.text = "Play music or video on your laptop (MPRIS)"
                    mediaPlayBtn.text = "▶ Play"
                    mediaSeekBar.isEnabled = false
                    mediaSeekBar.max = 100
                    mediaSeekBar.progress = 0
                    mediaPosText.text = "0:00"
                    mediaDurText.text = "0:00"
                    return@collectLatest
                }
                val title = media.optString("title", "").ifBlank { media.optString("player", "Media") }
                val artist = media.optString("artist", "")
                val player = media.optString("player", "")
                val status = media.optString("status", "")
                val wasPlaying = mediaPlaying
                mediaPlaying = status.equals("Playing", true)
                mediaTitleText.text = title
                mediaSubText.text = listOf(artist, player, status).filter { it.isNotBlank() }.joinToString(" · ")
                mediaPlayBtn.text = if (mediaPlaying) "⏸ Pause" else "▶ Play"

                val durMs = media.optLong("durationMs", 0L)
                val posMs = media.optLong("positionMs", 0L)
                val canSeek = media.optBoolean("canSeek", durMs > 0) && durMs > 0
                mediaDurationSec = (durMs / 1000L).toInt().coerceAtLeast(0)
                val posSec = (posMs / 1000L).toInt().coerceIn(0, mediaDurationSec.coerceAtLeast(1))
                mediaSeekBar.isEnabled = canSeek
                mediaSeekBar.max = mediaDurationSec.coerceAtLeast(1)
                if (!draggingMediaSeek) {
                    updatingSliders = true
                    mediaSeekBar.progress = posSec
                    updatingSliders = false
                    mediaPosText.text = formatTimeSec(posSec)
                }
                mediaDurText.text = if (mediaDurationSec > 0) formatTimeSec(mediaDurationSec) else "Live"

                if (mediaPlaying && !wasPlaying && currentTab == 3 && LinkState.unlocked.value) {
                    statsRefreshHandler.removeCallbacks(mediaRefreshRunnable)
                    statsRefreshHandler.postDelayed(mediaRefreshRunnable, 1000)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.midiAvailable.collectLatest { ok ->
                midiStatusText.text = if (ok) {
                    "Virtual ALSA MIDI port active (Omarlexy MIDI)"
                } else {
                    "Virtual MIDI unavailable on laptop"
                }
            }
        }
        lifecycleScope.launch {
            LinkState.laptopScreenshot.collectLatest { bmp ->
                if (bmp != null) {
                    screenshotView.visibility = View.VISIBLE
                    screenshotView.setImageBitmap(bmp)
                    saveShotBtn.visibility = View.VISIBLE
                }
            }
        }
        lifecycleScope.launch {
            LinkState.customCommands.collectLatest { cmds ->
                pruneDynamicButtons(customCmdsBox)
                customCmdsBox.removeAllViews()
                for (c in cmds) {
                    customCmdsBox.addView(tonalButton(c.label) {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "system.command_run").put("id", c.id)
                        )
                        Toast.makeText(this@MainActivity, "Ran ${c.label}", Toast.LENGTH_SHORT).show()
                    }, fullWidthBtnParams(top = 6))
                }
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyMenuItems.collectLatest { items ->
                renderOmarchyMenu(items)
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyMenuParent.collectLatest { parent ->
                omarchyBreadcrumb.text = if (parent == "root" || parent.isBlank()) "Omarchy Root Menu" else "Menu › $parent"
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyMenuNotice.collectLatest { msg ->
                if (msg.isNotBlank()) {
                    omarchyNoticeText.text = msg
                    omarchyNoticeText.visibility = View.VISIBLE
                }
            }
        }
        lifecycleScope.launch {
            LinkState.omarchyMenuError.collectLatest { err ->
                if (err.isNotBlank()) {
                    omarchyNoticeText.text = err
                    omarchyNoticeText.visibility = View.VISIBLE
                }
            }
        }
        lifecycleScope.launch {
            LinkState.ringingAlarm.collectLatest { ringing ->
                stopAlarmBtn.visibility = if (ringing) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            LinkState.biometricUnlockPromptSeq.collectLatest { seq ->
                if (seq > 0L && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    if (BiometricAuthHelper.isAvailable(this@MainActivity)
                        && BiometricAuthHelper.isEnrolledForHost(this@MainActivity, currentHostKey())
                    ) {
                        unlockWithFingerprint(alsoUnlockLaptopScreen = true)
                    } else {
                        showPasswordPrompt(defaultUnlockScreen = true)
                    }
                }
            }
        }
        lifecycleScope.launch {
            LinkState.clipboardHistory.collectLatest { items ->
                renderClipboardHistory(items)
            }
        }
    }

    private fun showPasswordPrompt(defaultUnlockScreen: Boolean = false) {
        if (!LinkState.connected.value) {
            Toast.makeText(this, "Connect to your Omarchy laptop first", Toast.LENGTH_SHORT).show()
            return
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val input = EditText(this).apply {
            hint = "Laptop login password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        wrap.addView(input)

        val bioAvailable = BiometricAuthHelper.isAvailable(this)
        val saveBioCheck = CheckBox(this).apply {
            text = "Enable Phone Fingerprint Unlock"
            isChecked = bioAvailable
            visibility = if (bioAvailable) View.VISIBLE else View.GONE
        }
        val unlockScreenCheck = CheckBox(this).apply {
            text = "Also unlock laptop lock screen"
            isChecked = defaultUnlockScreen || LinkState.laptopLocked.value
        }
        wrap.addView(saveBioCheck)
        wrap.addView(unlockScreenCheck)

        MaterialAlertDialogBuilder(this)
            .setTitle("Unlock Laptop Remote & Screen")
            .setMessage("Verified directly against your laptop's PAM password.")
            .setView(wrap)
            .setPositiveButton("Unlock") { _, _ ->
                val pw = input.text.toString()
                if (bioAvailable && saveBioCheck.isChecked && pw.isNotEmpty()) {
                    LinkState.pendingBioEnrollPassword.value = pw
                } else {
                    LinkState.pendingBioEnrollPassword.value = null
                }
                if (LinkState.unlocked.value && unlockScreenCheck.isChecked) {
                    LinkService.instance?.unlockLaptopScreen(pw)
                } else {
                    LinkService.instance?.authenticateLaptop(pw, unlockScreen = unlockScreenCheck.isChecked)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildUnlockGate(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(36), dp(20), dp(20))
        }
        val card = cardContainer().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        card.addView(primaryLabel("Protected by Laptop Password (PAM)", 16f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        card.addView(secondaryLabel("Unlock once to access live laptop screen, Omarchy Menu, terminal, touchpad, media, and system controls.", 13f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(14))
        })
        val errTv = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, dp(10))
        }
        unlockErrorLabels.add(errTv)
        card.addView(errTv)

        val bioBtn = primaryButton("Unlock with Phone Fingerprint") {
            unlockWithFingerprint(alsoUnlockLaptopScreen = false)
        }.apply { visibility = View.GONE }
        bioUnlockButtons.add(bioBtn)
        card.addView(bioBtn, fullWidthBtnParams(top = 4))

        val bioScreenBtn = tonalButton("Unlock Laptop Screen + Remote") {
            unlockWithFingerprint(alsoUnlockLaptopScreen = true)
        }.apply { visibility = View.GONE }
        bioScreenUnlockButtons.add(bioScreenBtn)
        card.addView(bioScreenBtn, fullWidthBtnParams(top = 8))

        val btn = primaryButton("Unlock with Laptop Password") { showPasswordPrompt() }
        unlockButtons.add(btn)
        card.addView(btn, fullWidthBtnParams(top = 8))
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        lockNotices.add(box)
        return box
    }

    private fun buildLinkPage(): View {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(16))
            layoutTransition = LayoutTransition().apply {
                enableTransitionType(LayoutTransition.CHANGING)
                setDuration(180)
            }
        }

        stopAlarmBtn = dangerButton("STOP FIND-MY-DEVICE ALARM") {
            PhoneHelpers.stopFindPhoneAlarm(this)
        }.apply { visibility = View.GONE }
        col.addView(stopAlarmBtn, fullWidthBtnParams(bottom = 10))

        linkStatusCard = TextView(this).apply {
            text = "Not connected"
            textSize = 14f
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        col.addView(linkStatusCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        // Shown when disconnected but previously paired (no rescan needed)
        reconnectCard = cardContainer().apply { visibility = View.GONE }
        reconnectCard.addView(accentLabel("Saved Laptop", 14f))
        reconnectCard.addView(secondaryLabel("Auto-reconnecting over Wi-Fi without rescanning QR.", 12f).apply {
            setPadding(0, dp(4), 0, dp(10))
        })
        reconnectBtn = primaryButton("Reconnect Now") {
            LinkService.instance?.triggerReconnectNow()
        }
        reconnectCard.addView(reconnectBtn, fullWidthBtnParams())
        col.addView(reconnectCard, cardParams())

        // Shown when already connected (replaces Pair/Manual cards unless user asks to switch)
        connectedActionsCard = cardContainer().apply { visibility = View.GONE }
        connectedActionsCard.addView(accentLabel("Active Connection", 14f))
        connectedHostText = primaryLabel("Connected to laptop", 13f).apply { setPadding(0, dp(6), 0, dp(10)) }
        connectedActionsCard.addView(connectedHostText)
        val connBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        showPairToggleBtn = tonalButton("Switch Laptop") {
            forceShowPairing = !forceShowPairing
            updatePairingCardsVisibility()
        }
        connBtns.addView(showPairToggleBtn, weightBtnParams(end = 6))
        connBtns.addView(dangerButton("Disconnect") {
            LinkService.instance?.disconnect()
        }, weightBtnParams(start = 6))
        connectedActionsCard.addView(connBtns)
        col.addView(connectedActionsCard, cardParams())

        pairCard = cardContainer()
        pairCard.addView(accentLabel("Connect & Pair", 14f))
        val pairBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        pairBtns.addView(primaryButton("Scan Pair QR") {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchQrScanner()
            } else {
                cameraPermForQrLauncher.launch(Manifest.permission.CAMERA)
            }
        }, weightBtnParams(end = 6))
        pairBtns.addView(tonalButton("Scan Wi-Fi") {
            val svc = LinkService.instance
            if (svc != null) svc.discoverOnLan()
            else startForegroundService(Intent(this, LinkService::class.java).apply { action = LinkService.ACTION_DISCOVER })
        }, weightBtnParams(start = 6))
        pairCard.addView(pairBtns)

        discoveredBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pairCard.addView(discoveredBox)
        col.addView(pairCard, cardParams())

        manualCard = cardContainer()
        manualCard.addView(accentLabel("Manual Pair", 14f))
        ipInput = editField("Laptop IP (e.g. 192.168.1.16)")
        portInput = editField("TLS Port (45921)").apply { setText("45921") }
        codeInput = editField("6-digit Pairing Code").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        manualCard.addView(ipInput, fullFieldParams(top = 10))
        manualCard.addView(portInput, fullFieldParams(top = 8))
        manualCard.addView(codeInput, fullFieldParams(top = 8))
        manualCard.addView(primaryButton("Connect & Pair") {
            val ip = ipInput.text.toString().trim()
            val port = portInput.text.toString().toIntOrNull() ?: 45921
            val code = codeInput.text.toString().trim()
            val svc = LinkService.instance
            if (svc != null) svc.connectAndPair(ip, port, code)
            else {
                startForegroundService(
                    Intent(this, LinkService::class.java).apply {
                        action = LinkService.ACTION_CONNECT
                        putExtra(LinkService.EXTRA_IP, ip)
                        putExtra(LinkService.EXTRA_PORT, port)
                        putExtra(LinkService.EXTRA_CODE, code)
                    }
                )
            }
        }, fullWidthBtnParams(top = 10))
        col.addView(manualCard, cardParams())

        val shareCard = cardContainer()
        shareCard.addView(accentLabel("Quick Share & Clipboard", 14f))
        shareCard.addView(primaryButton("Send Files / Photos to Laptop") {
            pickFilesLauncher.launch(arrayOf("*/*"))
        }, fullWidthBtnParams(top = 10))

        val clipRingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        clipRingRow.addView(tonalButton("Push Clipboard") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (txt.isNotEmpty()) {
                LinkService.instance?.sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
                Toast.makeText(this, "Sent clipboard to laptop", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Phone clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }, weightBtnParams(end = 6))
        clipRingRow.addView(tonalButton("Ring Laptop") {
            LinkService.instance?.sendPacket(JSONObject().put("type", "find.laptop"))
        }, weightBtnParams(start = 6))
        shareCard.addView(clipRingRow)

        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        urlShareInput = editField("Open URL on laptop...")
        urlRow.addView(urlShareInput, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        urlRow.addView(tonalButton("Open") {
            val u = urlShareInput.text.toString().trim()
            if (u.isNotEmpty()) {
                LinkService.instance?.sendPacket(JSONObject().put("type", "share.url").put("url", u))
                urlShareInput.setText("")
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        shareCard.addView(urlRow)
        col.addView(shareCard, cardParams())

        permCard = cardContainer()
        permCard.addView(accentLabel("Permissions Needed", 14f))
        callPermissionsStatusText = secondaryLabel("", 12f).apply {
            setPadding(0, dp(4), 0, 0)
        }
        permCard.addView(callPermissionsStatusText)
        permNotifBtn = tonalButton("Enable Notification Sync (Messenger & App Calls)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permCard.addView(permNotifBtn, fullWidthBtnParams(top = 10))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            permCallBtn = tonalButton("Allow Call Answer & Caller ID") {
                permLauncher.launch(
                    arrayOf(
                        Manifest.permission.ANSWER_PHONE_CALLS,
                        Manifest.permission.CALL_PHONE,
                        Manifest.permission.READ_PHONE_STATE,
                        Manifest.permission.READ_CALL_LOG,
                        Manifest.permission.READ_CONTACTS
                    )
                )
            }
            permCard.addView(permCallBtn, fullWidthBtnParams(top = 8))
        }
        permBtBtn = tonalButton("Pair Laptop Bluetooth Call Audio") {
            if (!PhoneHelpers.hasBluetoothConnectPermission(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                permLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            } else {
                val addr = LinkState.laptopBtAddress.value
                val (ok, msg) = if (addr.isNotBlank()) PhoneHelpers.startBluetoothBond(this, addr)
                else Pair(false, "Open Bluetooth settings and pair with your laptop")
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (!ok) {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
        }
        permCard.addView(permBtBtn, fullWidthBtnParams(top = 8))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            permStorageBtn = tonalButton("Allow Full Phone Storage Browsing") {
                if (!Environment.isExternalStorageManager()) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } else {
                    Toast.makeText(this, "Storage permission already granted", Toast.LENGTH_SHORT).show()
                }
            }
            permCard.addView(permStorageBtn, fullWidthBtnParams(top = 8))
        }
        col.addView(permCard, cardParams())
        updateCallPermissionsStatus()

        scroll.addView(col)
        return scroll
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildScreenAndPadPage(): View {
        val frame = FrameLayout(this)
        val gate = buildUnlockGate()

        screenContent = ScrollView(this).apply { visibility = View.GONE }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(16))
            layoutTransition = LayoutTransition().apply {
                enableTransitionType(LayoutTransition.CHANGING)
                setDuration(180)
            }
        }

        // Live Laptop Screen Card
        val screenCard = cardContainer()
        val scHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val scTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        scTitles.addView(accentLabel("Live Laptop Screen", 14f))
        liveScreenStatus = secondaryLabel("Tap Start to view & tap your laptop screen live", 12f)
        scTitles.addView(liveScreenStatus)
        scHeader.addView(scTitles)

        liveScreenToggleBtn = primaryButton("Start Live Screen") { toggleLiveScreen(!LinkState.liveScreenActive.value) }
        scHeader.addView(liveScreenToggleBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        screenCard.addView(scHeader)

        // Single clean FPS selector button + Quality selector button
        val pickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        fpsPickerBtn = tonalButton("FPS: $liveFps ▾") { showFpsPicker() }
        qualityPickerBtn = tonalButton("Quality: Balanced ▾") { showQualityPicker() }
        pickerRow.addView(fpsPickerBtn, weightBtnParams(end = 6))
        pickerRow.addView(qualityPickerBtn, weightBtnParams(start = 6))
        screenCard.addView(pickerRow)

        val monScroll = HorizontalScrollView(this)
        monitorChipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        monScroll.addView(monitorChipsRow)
        screenCard.addView(monScroll)

        liveScreenImg = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            minimumHeight = dp(180)
            setBackgroundColor(Color.BLACK)
        }
        attachScreenTouchListener(liveScreenImg)
        screenCard.addView(liveScreenImg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        val scFoot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        touchClickToggleBtn = tonalButton("Touch Click: ON") {
            touchClickEnabled = !touchClickEnabled
            touchClickToggleBtn.text = if (touchClickEnabled) "Touch Click: ON" else "Touch Click: OFF"
        }
        scFoot.addView(touchClickToggleBtn, weightBtnParams(end = 6))
        scFoot.addView(tonalButton("Fullscreen View") { openFullscreenScreenDialog() }, weightBtnParams(start = 6))
        screenCard.addView(scFoot)

        val scFoot2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        fsOverlayToggleBtn = tonalButton(if (fullscreenOverlayEnabled) "FS Controls: ON" else "FS Controls: OFF") {
            setFullscreenOverlayEnabled(!fullscreenOverlayEnabled)
        }
        scFoot2.addView(fsOverlayToggleBtn, weightBtnParams(end = 6))
        showKeyboardToggleBtn = primaryButton("Show Wireless Keyboard") {
            setWirelessKeyboardVisible(!wirelessKeyboardVisible)
        }
        scFoot2.addView(showKeyboardToggleBtn, weightBtnParams(start = 6))
        screenCard.addView(scFoot2)
        col.addView(screenCard, cardParams())

        // Touchpad Card
        val padCard = cardContainer()
        val padHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        padHead.addView(accentLabel("Wireless Touchpad", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        padHead.addView(compactPillButton("Keyboard") {
            setWirelessKeyboardVisible(!wirelessKeyboardVisible)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        padCard.addView(padHead)
        touchpadView = TouchpadView(this).apply {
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
        padCard.addView(touchpadView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)).apply {
            topMargin = dp(10)
        })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(4))
        }
        listOf("left" to "Left Click", "middle" to "Middle", "right" to "Right Click").forEachIndexed { idx, (id, cap) ->
            btnRow.addView(tonalButton(cap) {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.mouse_click").put("button", id).put("down", true).put("up", true)
                )
            }, weightBtnParams(start = if (idx > 0) 4 else 0, end = if (idx < 2) 4 else 0))
        }
        padCard.addView(btnRow)
        col.addView(padCard, cardParams())

        // Expandable Wireless Keyboard Section
        wirelessKeyboardCard = cardContainer().apply { visibility = View.GONE }
        val kbHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        kbHead.addView(accentLabel("Wireless Keyboard", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        liveTypeToggleBtn = compactPillButton("Live Type: OFF") {
            liveTypeEnabled = !liveTypeEnabled
            liveTypeToggleBtn.text = if (liveTypeEnabled) "Live Type: ON" else "Live Type: OFF"
            themedButtons[liveTypeToggleBtn] = if (liveTypeEnabled) BtnRole.PRIMARY else BtnRole.TONAL
            styleButton(liveTypeToggleBtn, if (liveTypeEnabled) BtnRole.PRIMARY else BtnRole.TONAL)
            if (liveTypeEnabled) {
                suppressLiveType = true
                keyboardTextField.setText("")
                lastLiveSnapshot = ""
                suppressLiveType = false
                keyboardTextField.requestFocus()
            }
        }
        kbHead.addView(liveTypeToggleBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        kbHead.addView(compactPillButton("Hide") { setWirelessKeyboardVisible(false) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        wirelessKeyboardCard.addView(kbHead)

        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        keyboardTextField = editField("Type to laptop (or enable Live Type)...").apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendWirelessTextField()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (!liveTypeEnabled || suppressLiveType) return
                    val cur = s?.toString().orEmpty()
                    val prev = lastLiveSnapshot
                    if (cur == prev) return
                    var k = 0
                    while (k < prev.length && k < cur.length && prev[k] == cur[k]) k++
                    val deletes = prev.length - k
                    repeat(deletes) { sendKeyWithModifiers("backspace", useSticky = false) }
                    val added = cur.substring(k)
                    if (added.isNotEmpty()) {
                        if (activeModifiers.isEmpty()) {
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", added))
                        } else {
                            added.forEach { ch -> sendKeyWithModifiers(ch.toString()) }
                        }
                    }
                    lastLiveSnapshot = cur
                    if (cur.length > 80) {
                        suppressLiveType = true
                        setText("")
                        lastLiveSnapshot = ""
                        suppressLiveType = false
                    }
                }
            })
        }
        keyRow.addView(keyboardTextField, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        keyRow.addView(primaryButton("Send") { sendWirelessTextField() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        wirelessKeyboardCard.addView(keyRow)

        // Sticky Modifier Keys
        val modRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(6))
        }
        modifierButtons.clear()
        listOf("ctrl" to "Ctrl", "alt" to "Alt", "shift" to "Shift", "super" to "Super").forEachIndexed { idx, (id, label) ->
            val b = tonalButton(label) { toggleStickyModifier(id) }
            modifierButtons[id] = b
            modRow.addView(b, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                if (idx > 0) marginStart = dp(4)
                if (idx < 3) marginEnd = dp(4)
            })
        }
        wirelessKeyboardCard.addView(modRow)

        // Function & Navigation Bar
        val fnScroll = HorizontalScrollView(this).apply { setPadding(0, dp(2), 0, dp(6)) }
        val fnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val fnKeys = listOf(
            "Esc" to ("escape" to emptyList()),
            "Tab" to ("tab" to emptyList()),
            "F1" to ("f1" to emptyList()),
            "F2" to ("f2" to emptyList()),
            "F3" to ("f3" to emptyList()),
            "F4" to ("f4" to emptyList()),
            "F5" to ("f5" to emptyList()),
            "F6" to ("f6" to emptyList()),
            "F7" to ("f7" to emptyList()),
            "F8" to ("f8" to emptyList()),
            "F9" to ("f9" to emptyList()),
            "F10" to ("f10" to emptyList()),
            "F11" to ("f11" to emptyList()),
            "F12" to ("f12" to emptyList()),
            "Home" to ("home" to emptyList()),
            "End" to ("end" to emptyList()),
            "PgUp" to ("pageup" to emptyList()),
            "PgDn" to ("pagedown" to emptyList()),
            "Del" to ("delete" to emptyList()),
            "Ins" to ("insert" to emptyList()),
            "PrtSc" to ("print" to emptyList()),
            "Super+Space" to ("space" to listOf("super")),
            "Alt+Tab" to ("tab" to listOf("alt"))
        )
        for ((cap, spec) in fnKeys) {
            fnRow.addView(compactPillButton(cap) {
                if (spec.second.isNotEmpty()) {
                    LinkService.instance?.sendPrivilegedPacket(
                        JSONObject().put("type", "input.key").put("key", spec.first).put("modifiers", JSONArray(spec.second))
                    )
                } else {
                    sendKeyWithModifiers(spec.first)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        }
        fnScroll.addView(fnRow)
        wirelessKeyboardCard.addView(fnScroll)

        // Compact Full QWERTY Virtual Keyboard
        val qwertyRows: List<List<Triple<String, String?, Float>>> = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "=").map { Triple(it, it, 1f) },
            listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").map { Triple(it, it.lowercase(), 1f) },
            listOf("A", "S", "D", "F", "G", "H", "J", "K", "L", ";", "'").map { Triple(it, it.lowercase(), 1f) },
            listOf("Z", "X", "C", "V", "B", "N", "M", ",", ".", "/").map { Triple(it, it.lowercase(), 1f) } +
                listOf(Triple("⌫", "backspace", 1.4f)),
            listOf(
                Triple("C+C", null, 1.2f),
                Triple("C+V", null, 1.2f),
                Triple("Space", "space", 2.8f),
                Triple("←", "left", 1f),
                Triple("↑", "up", 1f),
                Triple("↓", "down", 1f),
                Triple("→", "right", 1f),
                Triple("↵", "enter", 1.4f)
            )
        )
        for (r in qwertyRows) {
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(3), 0, dp(3))
            }
            r.forEachIndexed { idx, (label, keyName, weight) ->
                val b = baseButton(label, 38, if (keyName == "enter") BtnRole.PRIMARY else BtnRole.TONAL) {
                    when (label) {
                        "C+C" -> LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "input.key").put("key", "c").put("modifiers", JSONArray(listOf("ctrl")))
                        )
                        "C+V" -> LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "input.key").put("key", "v").put("modifiers", JSONArray(listOf("ctrl")))
                        )
                        else -> if (keyName != null) {
                            if (activeModifiers.isEmpty() && keyName.length == 1) {
                                LinkService.instance?.sendPrivilegedPacket(
                                    JSONObject().put("type", "input.text").put("text", keyName)
                                )
                            } else {
                                sendKeyWithModifiers(keyName)
                            }
                        }
                    }
                }.apply {
                    textSize = 12f
                    setPadding(dp(2), 0, dp(2), 0)
                }
                rowView.addView(b, LinearLayout.LayoutParams(0, dp(38), weight).apply {
                    if (idx > 0) marginStart = dp(3)
                })
            }
            wirelessKeyboardCard.addView(rowView)
        }
        col.addView(wirelessKeyboardCard, cardParams())

        screenContent.addView(col)
        frame.addView(gate)
        frame.addView(screenContent)
        return frame
    }

    private fun setWirelessKeyboardVisible(visible: Boolean) {
        wirelessKeyboardVisible = visible
        wirelessKeyboardCard.visibility = if (visible) View.VISIBLE else View.GONE
        showKeyboardToggleBtn.text = if (visible) "Hide Wireless Keyboard" else "Show Wireless Keyboard"
        if (visible) {
            screenContent.post {
                screenContent.smoothScrollTo(0, wirelessKeyboardCard.top)
            }
        }
    }

    private fun setFullscreenOverlayEnabled(enabled: Boolean) {
        fullscreenOverlayEnabled = enabled
        getSharedPreferences("omarlexy_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("fs_overlay_enabled", enabled).apply()
        if (::fsOverlayToggleBtn.isInitialized) {
            fsOverlayToggleBtn.text = if (enabled) "FS Controls: ON" else "FS Controls: OFF"
        }
    }

    private fun toggleStickyModifier(mod: String) {
        if (activeModifiers.contains(mod)) activeModifiers.remove(mod) else activeModifiers.add(mod)
        modifierButtons[mod]?.let { b ->
            val role = if (activeModifiers.contains(mod)) BtnRole.PRIMARY else BtnRole.TONAL
            themedButtons[b] = role
            styleButton(b, role)
        }
    }

    private fun clearStickyModifiers() {
        if (activeModifiers.isEmpty()) return
        val copy = activeModifiers.toList()
        activeModifiers.clear()
        copy.forEach { mod ->
            modifierButtons[mod]?.let { b ->
                themedButtons[b] = BtnRole.TONAL
                styleButton(b, BtnRole.TONAL)
            }
        }
    }

    private fun sendKeyWithModifiers(keyName: String, useSticky: Boolean = true) {
        val mods = if (useSticky) activeModifiers.toList() else emptyList()
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "input.key")
                .put("key", keyName)
                .put("modifiers", JSONArray(mods))
        )
        if (useSticky) clearStickyModifiers()
    }

    private fun sendWirelessTextField() {
        val t = keyboardTextField.text.toString()
        if (t.isEmpty()) return
        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", t))
        suppressLiveType = true
        keyboardTextField.setText("")
        lastLiveSnapshot = ""
        suppressLiveType = false
    }

    private fun toggleLiveScreen(start: Boolean) {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "screen.stream")
                .put("active", start)
                .put("monitor", selectedMonitor)
                .put("scale", liveScale)
                .put("quality", liveQuality)
                .put("fps", liveFps)
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachScreenTouchListener(iv: ImageView, trackpadModeProvider: () -> Boolean = { false }) {
        var downX = 0f
        var downY = 0f
        var prevX = 0f
        var prevY = 0f
        var downMs = 0L
        iv.setOnTouchListener { v, ev ->
            if (!touchClickEnabled || v.width <= 0 || v.height <= 0) return@setOnTouchListener false
            v.parent?.requestDisallowInterceptTouchEvent(true)
            val padMode = trackpadModeProvider()
            val nx = (ev.x / v.width.toFloat()).coerceIn(0f, 1f).toDouble()
            val ny = (ev.y / v.height.toFloat()).coerceIn(0f, 1f).toDouble()
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    prevX = ev.x
                    prevY = ev.y
                    downMs = System.currentTimeMillis()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (padMode) {
                        val dx = (ev.x - prevX).toDouble() * 1.4
                        val dy = (ev.y - prevY).toDouble() * 1.4
                        prevX = ev.x
                        prevY = ev.y
                        if (abs(dx) > 0.4 || abs(dy) > 0.4) {
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject().put("type", "input.mouse_move").put("dx", dx).put("dy", dy)
                            )
                        }
                    } else if (abs(ev.x - downX) + abs(ev.y - downY) > 16f) {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject()
                                .put("type", "screen.tap")
                                .put("normX", nx)
                                .put("normY", ny)
                                .put("monitor", selectedMonitor)
                                .put("moveOnly", true)
                        )
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val elapsed = System.currentTimeMillis() - downMs
                    val moved = abs(ev.x - downX) + abs(ev.y - downY)
                    if (moved < 24f) {
                        val btn = if (elapsed >= 450) "right" else "left"
                        if (padMode) {
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject().put("type", "input.mouse_click").put("button", btn).put("down", true).put("up", true)
                            )
                        } else {
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject()
                                    .put("type", "screen.tap")
                                    .put("normX", nx)
                                    .put("normY", ny)
                                    .put("monitor", selectedMonitor)
                                    .put("button", btn)
                                    .put("moveOnly", false)
                            )
                        }
                    }
                }
            }
            true
        }
    }

    private fun openFullscreenScreenDialog() {
        if (fullscreenDialog?.isShowing == true) return
        val dlg = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        val box = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        var fsPadMode = false
        var fsKeysVisible = false

        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(LinkState.liveScreenBitmap.value)
        }
        fullscreenImage = iv
        attachScreenTouchListener(iv) { fsPadMode }
        box.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fun hudChip(title: String, active: Boolean = false, onClick: () -> Unit): MaterialButton {
            return MaterialButton(this).apply {
                text = title
                isAllCaps = false
                textSize = 11.5f
                isSingleLine = true
                backgroundTintList = null
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(32)
                minimumHeight = dp(32)
                setPadding(dp(10), 0, dp(10), 0)
                setTextColor(if (active) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(if (active) Color.argb(220, 235, 240, 250) else Color.argb(145, 28, 34, 44))
                    setStroke(1, Color.argb(95, 255, 255, 255))
                }
                setOnClickListener { onClick() }
            }
        }

        fun restyleHudChip(b: MaterialButton, active: Boolean) {
            b.setTextColor(if (active) Color.BLACK else Color.WHITE)
            b.background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (active) Color.argb(220, 235, 240, 250) else Color.argb(145, 28, 34, 44))
                setStroke(1, Color.argb(95, 255, 255, 255))
            }
        }

        // Translucent Top HUD Bar
        val topHud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(155, 12, 16, 22))
                setStroke(1, Color.argb(75, 255, 255, 255))
            }
        }

        lateinit var modeHudBtn: MaterialButton
        modeHudBtn = hudChip("Touch") {
            fsPadMode = !fsPadMode
            modeHudBtn.text = if (fsPadMode) "Pad" else "Touch"
            restyleHudChip(modeHudBtn, fsPadMode)
        }
        lateinit var hudToggleBtn: MaterialButton
        val bottomDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(150, 12, 16, 22))
                setStroke(1, Color.argb(75, 255, 255, 255))
            }
            visibility = if (fullscreenOverlayEnabled) View.VISIBLE else View.GONE
        }

        hudToggleBtn = hudChip(if (fullscreenOverlayEnabled) "Overlay: ON" else "Overlay: OFF", fullscreenOverlayEnabled) {
            val next = !fullscreenOverlayEnabled
            setFullscreenOverlayEnabled(next)
            hudToggleBtn.text = if (next) "Overlay: ON" else "Overlay: OFF"
            restyleHudChip(hudToggleBtn, next)
            bottomDock.visibility = if (next) View.VISIBLE else View.GONE
        }

        topHud.addView(modeHudBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        topHud.addView(hudToggleBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        topHud.addView(hudChip("Close") { dlg.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))

        box.addView(topHud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(14)
            marginEnd = dp(14)
        })

        // Inline Translucent Keyboard Drawer (inside Bottom HUD)
        val inlineKeyDrawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(8))
        }
        val inlineInputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        val inlineEdit = EditText(this).apply {
            hint = "Type to laptop..."
            setHintTextColor(Color.argb(165, 220, 225, 235))
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(150, 25, 30, 40))
                setStroke(1, Color.argb(85, 255, 255, 255))
            }
        }
        inlineInputRow.addView(inlineEdit, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(6) })
        inlineInputRow.addView(hudChip("Send", active = true) {
            val txt = inlineEdit.text.toString()
            if (txt.isNotEmpty()) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", txt))
                inlineEdit.setText("")
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        inlineKeyDrawer.addView(inlineInputRow)

        val inlineKeyScroll = HorizontalScrollView(this)
        val inlineKeyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "Esc" to ("escape" to emptyList()),
            "Tab" to ("tab" to emptyList()),
            "Super" to ("super" to emptyList()),
            "⌫" to ("backspace" to emptyList()),
            "↵" to ("enter" to emptyList()),
            "←" to ("left" to emptyList()),
            "↑" to ("up" to emptyList()),
            "↓" to ("down" to emptyList()),
            "→" to ("right" to emptyList()),
            "C+C" to ("c" to listOf("ctrl")),
            "C+V" to ("v" to listOf("ctrl"))
        ).forEach { (cap, spec) ->
            inlineKeyRow.addView(hudChip(cap) {
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject().put("type", "input.key").put("key", spec.first).put("modifiers", JSONArray(spec.second))
                )
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        }
        inlineKeyScroll.addView(inlineKeyRow)
        inlineKeyDrawer.addView(inlineKeyScroll)
        bottomDock.addView(inlineKeyDrawer)

        // Bottom Translucent Quick Controls Row
        val dockScroll = HorizontalScrollView(this)
        val dockRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var keysBtn: MaterialButton
        keysBtn = hudChip("Keys") {
            fsKeysVisible = !fsKeysVisible
            inlineKeyDrawer.visibility = if (fsKeysVisible) View.VISIBLE else View.GONE
            restyleHudChip(keysBtn, fsKeysVisible)
        }
        val hudActions = listOf(
            "L-Click" to { LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.mouse_click").put("button", "left").put("down", true).put("up", true)) },
            "R-Click" to { LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.mouse_click").put("button", "right").put("down", true).put("up", true)) },
            "Scroll ↑" to { LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.scroll").put("dx", 0.0).put("dy", -15.0)) },
            "Scroll ↓" to { LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.scroll").put("dx", 0.0).put("dy", 15.0)) },
            "Vol -" to {
                val next = (volBar.progress - 5).coerceIn(0, 150)
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", next))
            },
            "Vol +" to {
                val next = (volBar.progress + 5).coerceIn(0, 150)
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", next))
            },
            "⏯ Play" to { sendMedia("play_pause") }
        )
        dockRow.addView(keysBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        for ((cap, act) in hudActions) {
            dockRow.addView(hudChip(cap) { act() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        }
        dockScroll.addView(dockRow)
        bottomDock.addView(dockScroll)

        box.addView(bottomDock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(14)
        })

        dlg.setOnDismissListener {
            fullscreenImage = null
            if (fullscreenDialog === dlg) fullscreenDialog = null
        }
        fullscreenDialog = dlg
        dlg.setContentView(box)
        dlg.show()
    }

    private fun renderMonitors(stats: JSONObject) {
        val mons = stats.optJSONArray("monitors") ?: return
        pruneDynamicButtons(monitorChipsRow)
        monitorChipsRow.removeAllViews()
        val allBtn = if (selectedMonitor.isEmpty()) primaryButton("All ✓") {
            selectedMonitor = ""
            if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
        } else compactPillButton("All") {
            selectedMonitor = ""
            if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
        }
        monitorChipsRow.addView(allBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        for (i in 0 until mons.length()) {
            val m = mons.optJSONObject(i) ?: continue
            val name = m.optString("name")
            val active = selectedMonitor == name
            val btn = if (active) primaryButton("$name ✓") {
                selectedMonitor = name
                if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
            } else compactPillButton(name) {
                selectedMonitor = name
                if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
            }
            monitorChipsRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        }
    }

    private fun openPtySession() {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "pty.open").put("sessionId", "device").put("cols", 80).put("rows", 28)
        )
    }

    private fun sendPtyBytes(bytes: ByteArray, sessionId: String = "device") {
        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "pty.input").put("sessionId", sessionId).put("dataBase64", b64)
        )
    }

    private fun buildTerminalPage(): View {
        val frame = FrameLayout(this)
        val gate = buildUnlockGate()

        termContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            visibility = View.GONE
        }

        val topBar = HorizontalScrollView(this).apply { setPadding(0, 0, 0, dp(6)) }
        val topBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val termActions = listOf(
            "Popup" to { openTerminalPopupDialog(useOmarchySession = false) },
            "Ctrl+C" to { sendPtyBytes(byteArrayOf(0x03)) },
            "Ctrl+D" to { sendPtyBytes(byteArrayOf(0x04)) },
            "Ctrl+Z" to { sendPtyBytes(byteArrayOf(0x1A)) },
            "Ctrl+L" to { sendPtyBytes(byteArrayOf(0x0C)) },
            "Tab" to { sendPtyBytes(byteArrayOf(0x09)) },
            "Esc" to { sendPtyBytes(byteArrayOf(0x1B)) },
            "↑" to { sendPtyBytes("\u001B[A".toByteArray()) },
            "↓" to { sendPtyBytes("\u001B[B".toByteArray()) },
            "A-" to { termFontSp = (termFontSp - 1.5f).coerceAtLeast(9f); termOutput.textSize = termFontSp },
            "A+" to { termFontSp = (termFontSp + 1.5f).coerceAtMost(20f); termOutput.textSize = termFontSp },
            "Clear" to { LinkState.clearTerminal() },
            "New Shell" to { openPtySession() },
        )
        for ((cap, act) in termActions) {
            topBtns.addView(compactPillButton(cap, act), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply {
                marginEnd = dp(6)
            })
        }
        topBar.addView(topBtns)
        termContent.addView(topBar)

        val snippetBar = HorizontalScrollView(this).apply { setPadding(0, 0, 0, dp(8)) }
        val snippetBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("ls -la", "git status", "htop", "free -h", "fastfetch").forEach { cmd ->
            snippetBtns.addView(compactPillButton(cmd) {
                sendPtyBytes((cmd + "\n").toByteArray(Charsets.UTF_8))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        }
        snippetBar.addView(snippetBtns)
        termContent.addView(snippetBar)

        termScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        termOutput = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = termFontSp
            setTextIsSelectable(true)
        }
        termScroll.addView(termOutput)
        termContent.addView(termScroll)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        termInput = editField("Command (e.g. ls -la)").apply {
            typeface = Typeface.MONOSPACE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> sendTermLine(); true }
        }
        inputRow.addView(termInput, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        inputRow.addView(primaryButton("Run") { sendTermLine() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        termContent.addView(inputRow)

        frame.addView(gate)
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
        val gate = buildUnlockGate()

        remoteScroll = ScrollView(this).apply { visibility = View.GONE }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(16))
            layoutTransition = LayoutTransition().apply {
                enableTransitionType(LayoutTransition.CHANGING)
                setDuration(180)
            }
        }

        // Telemetry Card
        val statsCard = cardContainer()
        val statsHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statsHead.addView(accentLabel("Laptop Telemetry", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        statsHead.addView(compactPillButton("Refresh") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        statsCard.addView(statsHead)
        statsSummaryText = primaryLabel("Loading Omarchy telemetry...", 14f, bold = true).apply { setPadding(0, dp(8), 0, dp(2)) }
        statsDetailText = secondaryLabel("Active Window: —", 12f)
        statsCard.addView(statsSummaryText)
        statsCard.addView(statsDetailText)
        col.addView(statsCard, cardParams())

        // Audio & Display Card
        val audioCard = cardContainer()
        audioCard.addView(accentLabel("Audio & Brightness", 14f))
        val volHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        volLabel = primaryLabel("Volume: 50%", 13f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        muteBtn = compactPillButton("Mute") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("muteToggle", true))
            statsRefreshHandler.postDelayed({
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            }, 250)
        }
        volHead.addView(volLabel)
        volHead.addView(muteBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        audioCard.addView(volHead)

        volBar = SeekBar(this).apply {
            max = 150
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !updatingSliders) {
                        volLabel.text = "Volume: $p%"
                        val now = System.currentTimeMillis()
                        if (now - lastVolSentMs > 70) {
                            lastVolSentMs = now
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", p))
                        }
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { draggingVol = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    draggingVol = false
                    sb?.let {
                        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", it.progress))
                    }
                }
            })
        }
        audioCard.addView(volBar, fullFieldParams(top = 4))

        brightLabel = primaryLabel("Brightness: 50%", 13f).apply { setPadding(0, dp(10), 0, 0) }
        audioCard.addView(brightLabel)
        brightBar = SeekBar(this).apply {
            max = 100
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !updatingSliders) {
                        val clamped = p.coerceAtLeast(5)
                        brightLabel.text = "Brightness: $clamped%"
                        val now = System.currentTimeMillis()
                        if (now - lastBrightSentMs > 70) {
                            lastBrightSentMs = now
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.brightness").put("percent", clamped))
                        }
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { draggingBright = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    draggingBright = false
                    sb?.let {
                        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.brightness").put("percent", it.progress.coerceAtLeast(5)))
                    }
                }
            })
        }
        audioCard.addView(brightBar, fullFieldParams(top = 4))
        col.addView(audioCard, cardParams())

        // Media Card — timeline scrubber + 2-row controls so no button text ever truncates
        val mediaCard = cardContainer()
        mediaCard.addView(accentLabel("Now Playing & Media", 14f))
        mediaTitleText = primaryLabel("No active media player", 14f, bold = true).apply { setPadding(0, dp(8), 0, dp(2)) }
        mediaSubText = secondaryLabel("Play music or video on your laptop (MPRIS)", 12f)
        mediaCard.addView(mediaTitleText)
        mediaCard.addView(mediaSubText)

        mediaSeekBar = SeekBar(this).apply {
            max = 100
            progress = 0
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !updatingSliders) {
                        mediaPosText.text = formatTimeSec(p)
                        val now = System.currentTimeMillis()
                        if (now - lastMediaSeekSentMs > 180) {
                            lastMediaSeekSentMs = now
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject()
                                    .put("type", "system.media")
                                    .put("action", "seek_to")
                                    .put("positionMs", p.toLong() * 1000L)
                            )
                        }
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { draggingMediaSeek = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    draggingMediaSeek = false
                    sb?.let {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject()
                                .put("type", "system.media")
                                .put("action", "seek_to")
                                .put("positionMs", it.progress.toLong() * 1000L)
                        )
                    }
                }
            })
        }
        mediaCard.addView(mediaSeekBar, fullFieldParams(top = 8))

        val mediaTimeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), 0, dp(4), dp(2))
        }
        mediaPosText = secondaryLabel("0:00", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mediaDurText = secondaryLabel("0:00", 11f)
        mediaTimeRow.addView(mediaPosText)
        mediaTimeRow.addView(mediaDurText)
        mediaCard.addView(mediaTimeRow)

        val mediaRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        mediaRow1.addView(tonalButton("⏮ Prev") { sendMedia("previous") }, weightBtnParams(end = 4))
        mediaPlayBtn = primaryButton("▶ Play") { sendMedia("play_pause") }
        mediaRow1.addView(mediaPlayBtn, weightBtnParams(start = 4, end = 4))
        mediaRow1.addView(tonalButton("Next ⏭") { sendMedia("next") }, weightBtnParams(start = 4))
        mediaCard.addView(mediaRow1)

        val mediaRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        mediaRow2.addView(tonalButton("↺ -10s") { sendMedia("seek_backward") }, weightBtnParams(end = 4))
        mediaRow2.addView(tonalButton("+10s ↻") { sendMedia("seek_forward") }, weightBtnParams(start = 4))
        mediaCard.addView(mediaRow2)
        col.addView(mediaCard, cardParams())

        // Hyprland Workspaces & Windows Card
        val hyprCard = cardContainer()
        hyprCard.addView(accentLabel("Hyprland Workspaces & Windows", 14f))
        val wsScroll = HorizontalScrollView(this).apply { setPadding(0, dp(10), 0, dp(8)) }
        wsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wsScroll.addView(wsRow)
        hyprCard.addView(wsScroll)

        val winActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        winActions.addView(tonalButton("Fullscreen") {
            lastHyprUiSig = ""
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.window_action").put("action", "fullscreen"))
            statsRefreshHandler.postDelayed({
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            }, 150)
        }, weightBtnParams(end = 6))
        winActions.addView(dangerButton("Close Window") {
            val stats = LinkState.laptopStats.value
            val activeAddr = stats?.optString("activeAddress", "").orEmpty()
            val activeTitle = stats?.optString("activeWindow", "Active Window").orEmpty().ifBlank { "Active Window" }
            var activeBusy = false
            var busyReason = ""
            val wins = stats?.optJSONArray("windows")
            if (wins != null && activeAddr.isNotEmpty()) {
                for (i in 0 until wins.length()) {
                    val w = wins.optJSONObject(i) ?: continue
                    if (w.optString("address") == activeAddr) {
                        activeBusy = w.optBoolean("busy", false)
                        busyReason = w.optString("busyReason", "")
                        break
                    }
                }
            }
            confirmAndCloseWindow(activeAddr, activeTitle, activeBusy, busyReason)
        }, weightBtnParams(start = 6))
        hyprCard.addView(winActions)

        windowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hyprCard.addView(windowsBox)
        col.addView(hyprCard, cardParams())

        // Quick Toggles & Screenshot Card
        val quickCard = cardContainer()
        quickCard.addView(accentLabel("Quick Controls & Screenshot", 14f))
        val qRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        nightLightBtn = tonalButton("Night Light") { sendQuickToggle("nightlight") }
        stayAwakeBtn = tonalButton("Stay Awake") { sendQuickToggle("idle") }
        dndBtn = tonalButton("DND") { sendQuickToggle("dnd") }
        qRow1.addView(nightLightBtn, weightBtnParams(end = 4))
        qRow1.addView(stayAwakeBtn, weightBtnParams(start = 4, end = 4))
        qRow1.addView(dndBtn, weightBtnParams(start = 4))
        quickCard.addView(qRow1)

        val qRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        qRow2.addView(primaryButton("Grab Screenshot") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.screenshot"))
        }, weightBtnParams(end = 6))
        lockLaptopBtn = tonalButton("Lock Laptop") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.lock"))
            statsRefreshHandler.postDelayed({
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            }, 450)
        }
        qRow2.addView(lockLaptopBtn, weightBtnParams(start = 6))
        quickCard.addView(qRow2)

        unlockLaptopScreenBtn = primaryButton("Unlock Laptop Screen (Fingerprint)") {
            if (BiometricAuthHelper.isAvailable(this) && BiometricAuthHelper.isEnrolledForHost(this, currentHostKey())) {
                unlockWithFingerprint(alsoUnlockLaptopScreen = true)
            } else {
                showPasswordPrompt(defaultUnlockScreen = true)
            }
        }.apply { visibility = View.GONE }
        quickCard.addView(unlockLaptopScreenBtn, fullWidthBtnParams(bottom = 8))

        screenshotView = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            setPadding(0, dp(6), 0, dp(6))
        }
        saveShotBtn = tonalButton("Save Screenshot to Downloads") {
            val bmp = LinkState.laptopScreenshot.value ?: return@tonalButton
            val saved = LinkService.instance?.saveBitmapToDownloads(bmp)
            Toast.makeText(this, if (saved != null) "Saved $saved" else "Failed to save screenshot", Toast.LENGTH_SHORT).show()
        }.apply { visibility = View.GONE }
        quickCard.addView(screenshotView)
        quickCard.addView(saveShotBtn, fullWidthBtnParams(top = 6))
        col.addView(quickCard, cardParams())

        // Pro MIDI Controller Card (collapsible)
        val midiCard = cardContainer()
        val midiHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val midiTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        midiTitles.addView(accentLabel("Pro MIDI Controller", 14f))
        midiStatusText = secondaryLabel("Virtual ALSA MIDI port", 12f)
        midiTitles.addView(midiStatusText)
        midiHead.addView(midiTitles)
        val midiExpandBtn = compactPillButton("Show Pads") {
            midiExpanded = !midiExpanded
            midiPanelBody.visibility = if (midiExpanded) View.VISIBLE else View.GONE
        }
        midiHead.addView(midiExpandBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        midiCard.addView(midiHead)

        midiPanelBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(10), 0, 0)
        }
        val chRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        (0..3).forEach { ch ->
            chRow.addView(compactPillButton("Ch ${ch + 1}") {
                midiChannel = ch
                Toast.makeText(this, "MIDI Channel ${ch + 1}", Toast.LENGTH_SHORT).show()
            }, weightBtnParams(start = if (ch > 0) 4 else 0, end = if (ch < 3) 4 else 0))
        }
        midiPanelBody.addView(chRow)

        val padNotes = listOf(
            "C3" to 48, "D3" to 50, "E3" to 52, "F3" to 53,
            "G3" to 55, "A3" to 57, "B3" to 59, "C4" to 60
        )
        for (rowIdx in 0..1) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            for (c in 0..3) {
                val (noteLabel, noteNum) = padNotes[rowIdx * 4 + c]
                val padBtn = tonalButton(noteLabel) {}
                padBtn.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.isPressed = true
                            sendMidi("note_on", noteNum, 110)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.isPressed = false
                            sendMidi("note_off", noteNum, 0)
                        }
                    }
                    true
                }
                row.addView(padBtn, weightBtnParams(start = if (c > 0) 4 else 0, end = if (c < 3) 4 else 0))
            }
            midiPanelBody.addView(row)
        }

        midiPanelBody.addView(secondaryLabel("CC 1 (Modulation)", 12f).apply { setPadding(0, dp(10), 0, 0) })
        midiPanelBody.addView(SeekBar(this).apply {
            max = 127
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) sendMidi("cc", 1, p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        midiPanelBody.addView(secondaryLabel("CC 74 (Filter Cutoff)", 12f).apply { setPadding(0, dp(6), 0, 0) })
        midiPanelBody.addView(SeekBar(this).apply {
            max = 127
            progress = 64
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) sendMidi("cc", 74, p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        midiCard.addView(midiPanelBody)
        col.addView(midiCard, cardParams())

        // Focus / Pomodoro Timer Card
        val focusCard = cardContainer()
        focusCard.addView(accentLabel("Focus & Pomodoro Timer", 14f))
        focusTimerText = primaryLabel("25:00", 26f, bold = true).apply { setPadding(0, dp(6), 0, dp(2)) }
        focusStatusText = secondaryLabel("Ready · Optional auto-DND on laptop", 12f)
        focusAutoDndCheck = CheckBox(this).apply {
            text = "Sync laptop Do Not Disturb while focusing"
            isChecked = true
            textSize = 12f
        }
        focusCard.addView(focusTimerText)
        focusCard.addView(focusStatusText)
        focusCard.addView(focusAutoDndCheck)
        val focusBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        focusBtnRow.addView(primaryButton("25m Focus") { startFocusTimer(25 * 60, "Focus") }, weightBtnParams(end = 4))
        focusBtnRow.addView(tonalButton("5m Break") { startFocusTimer(5 * 60, "Break") }, weightBtnParams(start = 4, end = 4))
        focusBtnRow.addView(tonalButton("Stop") { stopFocusTimer() }, weightBtnParams(start = 4))
        focusCard.addView(focusBtnRow)
        col.addView(focusCard, cardParams())

        // Clipboard History Card
        val clipHistCard = cardContainer()
        val chHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chHead.addView(accentLabel("Laptop Clipboard History", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        chHead.addView(compactPillButton("Refresh") {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        clipHistCard.addView(chHead)
        clipboardHistoryBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        clipHistCard.addView(clipboardHistoryBox)
        col.addView(clipHistCard, cardParams())

        // Quick App Launcher & Power Menu Card
        val powerCard = cardContainer()
        powerCard.addView(accentLabel("Quick Apps & Power Menu", 14f))
        val appRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        listOf("terminal" to "Terminal", "browser" to "Browser", "files" to "Files", "editor" to "Editor")
            .forEachIndexed { idx, (id, label) ->
                appRow.addView(tonalButton(label) {
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.launch_app").put("id", id))
                    Toast.makeText(this, "Launching $label...", Toast.LENGTH_SHORT).show()
                }, weightBtnParams(start = if (idx > 0) 3 else 0, end = if (idx < 3) 3 else 0))
            }
        powerCard.addView(appRow)

        val pwrRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        pwrRow.addView(tonalButton("Suspend") {
            confirmPowerAction("suspend", "Suspend Laptop", "Put your laptop to sleep?")
        }, weightBtnParams(end = 4))
        pwrRow.addView(dangerButton("Reboot") {
            confirmPowerAction("reboot", "Reboot Laptop", "Restart your laptop right now?")
        }, weightBtnParams(start = 4, end = 4))
        pwrRow.addView(dangerButton("Logout") {
            confirmPowerAction("logout", "Log Out Hyprland", "Exit the active desktop session?")
        }, weightBtnParams(start = 4))
        powerCard.addView(pwrRow)
        col.addView(powerCard, cardParams())

        // Custom Commands Card
        val cmdCard = cardContainer()
        cmdCard.addView(accentLabel("Custom Laptop Commands", 14f))
        customCmdsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cmdCard.addView(customCmdsBox)
        cmdCard.addView(dangerButton("Lock Remote Session Now") {
            LinkService.instance?.lockLaptopControl()
        }, fullWidthBtnParams(top = 10))
        col.addView(cmdCard, cardParams())

        remoteScroll.addView(col)
        frame.addView(gate)
        frame.addView(remoteScroll)
        return frame
    }

    private fun startFocusTimer(seconds: Int, label: String) {
        statsRefreshHandler.removeCallbacks(focusTickRunnable)
        focusRemainingSec = seconds
        focusModeLabel = label
        focusRunning = true
        updateFocusUi()
        if (label == "Focus" && focusAutoDndCheck.isChecked && LinkState.laptopStats.value?.optBoolean("dnd", false) != true) {
            sendQuickToggle("dnd")
        }
        statsRefreshHandler.postDelayed(focusTickRunnable, 1000)
    }

    private fun stopFocusTimer() {
        statsRefreshHandler.removeCallbacks(focusTickRunnable)
        focusRunning = false
        focusRemainingSec = 25 * 60
        focusModeLabel = "Focus"
        updateFocusUi()
    }

    private fun updateFocusUi() {
        if (!::focusTimerText.isInitialized) return
        val m = focusRemainingSec / 60
        val s = focusRemainingSec % 60
        focusTimerText.text = String.format("%02d:%02d", m, s)
        focusStatusText.text = if (focusRunning) "$focusModeLabel running..." else "Ready · Optional auto-DND on laptop"
    }

    private fun renderClipboardHistory(items: List<String>) {
        if (!::clipboardHistoryBox.isInitialized) return
        clipboardHistoryBox.removeAllViews()
        if (items.isEmpty()) {
            clipboardHistoryBox.addView(secondaryLabel("Tap Refresh to load recent laptop clipboard items.", 12f))
            return
        }
        val p = palette
        for (entry in items.take(8)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ThemeEngine.cardDrawable(p.surfaceHigh, p.outline, dp(10).toFloat())
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val tv = TextView(this).apply {
                text = entry.replace("\n", " ").trim()
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(p.textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val copyBtn = TextView(this).apply {
                text = "Copy"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.accent)
                background = ThemeEngine.pillDrawable(p.accentSoft, Color.TRANSPARENT, 0)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Omarlexy", entry))
                    Toast.makeText(this@MainActivity, "Copied to phone clipboard", Toast.LENGTH_SHORT).show()
                }
            }
            val pasteBtn = TextView(this).apply {
                text = "Type"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.onAccent)
                background = ThemeEngine.pillDrawable(p.accent, Color.TRANSPARENT, 0)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", entry))
                    Toast.makeText(this@MainActivity, "Typed onto laptop", Toast.LENGTH_SHORT).show()
                }
            }
            row.addView(tv)
            row.addView(copyBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
            row.addView(pasteBtn)
            clipboardHistoryBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
    }

    private fun confirmPowerAction(action: String, title: String, msg: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton(title) { _, _ ->
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.power").put("action", action))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderWorkspacesAndWindows(stats: JSONObject) {
        val p = palette
        val arr = stats.optJSONArray("workspaces")
        val wins = stats.optJSONArray("windows")
        val activeWs = stats.optInt("workspaceId", 1)
        val activeAddr = stats.optString("activeAddress", "")
        val sig = "${p.hashCode()}|$activeWs|$activeAddr|${arr?.toString().orEmpty()}|${wins?.toString().orEmpty()}"
        if (sig == lastHyprUiSig) return
        lastHyprUiSig = sig

        pruneDynamicButtons(wsRow)
        wsRow.removeAllViews()
        if (arr != null && arr.length() > 0) {
            for (i in 0 until arr.length()) {
                val w = arr.optJSONObject(i) ?: continue
                val id = w.optInt("id")
                val slot = w.optInt("slot", id)
                val winCount = w.optInt("windows", 0)
                val active = w.optBoolean("active", id == activeWs)
                val caption = if (winCount > 0 && !active) "$slot·$winCount" else "$slot"
                val btn = if (active) primaryButton(caption) { switchWs(id) } else tonalButton(caption) { switchWs(id) }
                btn.setPadding(dp(8), 0, dp(8), 0)
                wsRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply {
                    marginEnd = dp(6)
                })
            }
        } else {
            for (id in 1..6) {
                val btn = if (id == activeWs) primaryButton("$id") { switchWs(id) } else tonalButton("$id") { switchWs(id) }
                btn.setPadding(dp(10), 0, dp(10), 0)
                wsRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply {
                    marginEnd = dp(6)
                })
            }
        }

        windowsBox.removeAllViews()
        if (wins == null || wins.length() == 0) {
            windowsBox.addView(secondaryLabel("No open windows reported on Hyprland", 12f).apply {
                setPadding(dp(4), dp(6), dp(4), dp(4))
            })
            return
        }
        val maxShow = minOf(wins.length(), 12)
        for (i in 0 until maxShow) {
            val winObj = wins.optJSONObject(i) ?: continue
            val addr = winObj.optString("address")
            val title = winObj.optString("title")
            val cls = winObj.optString("appClass")
            val wsSlot = winObj.optInt("slot", winObj.optInt("workspaceId"))
            val wsRaw = winObj.optInt("workspaceId")
            val isActive = winObj.optBoolean("active", activeAddr.isNotEmpty() && addr == activeAddr)
            val isBusy = winObj.optBoolean("busy", false)
            val busyReason = winObj.optString("busyReason", "")

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                background = ThemeEngine.cardDrawable(
                    if (isActive) p.accentSoft else p.surfaceHigh,
                    if (isActive) p.accent else p.outline,
                    dp(12).toFloat()
                )
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setOnClickListener {
                    lastHyprUiSig = ""
                    LinkService.instance?.sendPrivilegedPacket(
                        JSONObject().put("type", "system.window_focus").put("address", addr)
                    )
                    statsRefreshHandler.postDelayed({
                        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                    }, 120)
                }
            }
            val wsBadge = TextView(this).apply {
                text = "WS $wsSlot"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isActive) p.onAccent else p.accent)
                background = ThemeEngine.pillDrawable(if (isActive) p.accent else p.accentSoft, Color.TRANSPARENT, 0)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            val labelTv = TextView(this).apply {
                val baseText = if (cls.isNotBlank()) "$cls · $title" else title
                text = if (isBusy && busyReason.isNotBlank()) "$baseText ($busyReason)" else baseText
                textSize = 12.5f
                if (isActive) setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(p.textPrimary)
                setPadding(dp(8), 0, dp(6), 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val moveWinBtn = TextView(this).apply {
                text = "Move"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.accent)
                background = ThemeEngine.pillDrawable(p.accentSoft, Color.TRANSPARENT, 0)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    showMoveWindowDialog(addr, title, wsRaw)
                }
            }
            val closeWinBtn = TextView(this).apply {
                text = "✕"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(p.danger)
                background = ThemeEngine.pillDrawable(ColorUtils.setAlphaComponent(p.danger, 36), Color.TRANSPARENT, 0)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    confirmAndCloseWindow(addr, title, isBusy, busyReason)
                }
            }
            row.addView(wsBadge)
            row.addView(labelTv)
            row.addView(moveWinBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            })
            row.addView(closeWinBtn)
            windowsBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
    }

    private fun showMoveWindowDialog(address: String, title: String, currentWsId: Int) {
        val arr = LinkState.laptopStats.value?.optJSONArray("workspaces")
        val choices = ArrayList<Pair<Int, String>>()
        if (arr != null && arr.length() > 0) {
            for (i in 0 until arr.length()) {
                val w = arr.optJSONObject(i) ?: continue
                val id = w.optInt("id")
                val slot = w.optInt("slot", id)
                if (id > 0 && id != currentWsId) {
                    choices.add(id to "Workspace $slot")
                }
            }
        }
        if (choices.isEmpty()) {
            val base = LinkState.laptopStats.value?.optInt("workspaceBase", 0) ?: 0
            for (slot in 1..6) {
                val id = base + slot
                if (id != currentWsId) choices.add(id to "Workspace $slot")
            }
        }
        val labels = choices.map { it.second }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Move \"$title\"")
            .setItems(labels) { _, idx ->
                val targetId = choices[idx].first
                lastHyprUiSig = ""
                LinkService.instance?.sendPrivilegedPacket(
                    JSONObject()
                        .put("type", "system.window_move")
                        .put("address", address)
                        .put("workspaceId", targetId)
                )
                statsRefreshHandler.postDelayed({
                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                }, 150)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmAndCloseWindow(address: String, title: String, isBusy: Boolean, busyReason: String) {
        val sendClose = {
            lastHyprUiSig = ""
            val pkt = JSONObject()
                .put("type", "system.window_action")
                .put("action", "close")
                .put("force", true)
            if (address.isNotEmpty()) pkt.put("address", address)
            LinkService.instance?.sendPrivilegedPacket(pkt)
            statsRefreshHandler.postDelayed({
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            }, 150)
            Unit
        }
        if (!isBusy) {
            sendClose()
            return
        }
        val detail = if (busyReason.isNotBlank()) busyReason else "Active work may be running"
        MaterialAlertDialogBuilder(this)
            .setTitle("Close Active Window?")
            .setMessage("\"$title\" has ongoing activity ($detail). Are you sure you want to close it?")
            .setPositiveButton("Close Window") { _, _ -> sendClose() }
            .setNegativeButton("Keep Open", null)
            .show()
    }

    private fun switchWs(id: Int) {
        lastHyprUiSig = ""
        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.workspace").put("id", id))
        statsRefreshHandler.postDelayed({
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
        }, 120)
    }

    private fun sendMedia(action: String) {
        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", action))
    }

    private fun sendQuickToggle(id: String) {
        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.quick_toggle").put("id", id))
        statsRefreshHandler.postDelayed({
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
        }, if (id == "nightlight") 500 else 180)
    }

    private fun sendMidi(kind: String, d1: Int, d2: Int) {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "midi.event")
                .put("kind", kind)
                .put("channel", midiChannel)
                .put("data1", d1)
                .put("data2", d2)
        )
    }

    private fun buildOmarchyPage(): View {
        val frame = FrameLayout(this)
        val gate = buildUnlockGate()

        omarchyScroll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            visibility = View.GONE
        }

        val laptopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        laptopBar.addView(primaryButton("Toggle Laptop Menu") {
            LinkService.instance?.sendPrivilegedPacket(
                JSONObject().put("type", "omarchy.menu_laptop").put("verb", "toggle").put("route", "root")
            )
        }, weightBtnParams(end = 6))
        laptopBar.addView(tonalButton("Close Laptop Menu") {
            LinkService.instance?.sendPrivilegedPacket(
                JSONObject().put("type", "omarchy.menu_laptop").put("verb", "close")
            )
        }, weightBtnParams(start = 6))
        omarchyScroll.addView(laptopBar)

        val quickCats = HorizontalScrollView(this).apply { setPadding(0, 0, 0, dp(8)) }
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "Root" to "root",
            "Apps" to "apps",
            "Install" to "install",
            "Remove" to "remove",
            "Appearance" to "appearance",
            "Themes" to "appearance.theme",
            "Trigger" to "trigger",
            "Setup" to "setup",
            "System" to "system"
        ).forEach { (label, route) ->
            catRow.addView(compactPillButton(label) {
                menuHistory.clear()
                omarchySearchInput.setText("")
                loadOmarchyMenu(route)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        }
        quickCats.addView(catRow)
        omarchyScroll.addView(quickCats)

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        omarchySearchInput = editField("Search apps, install, themes, settings...")
        omarchySearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                loadOmarchyMenu(LinkState.omarchyMenuParent.value, s?.toString().orEmpty())
            }
        })
        searchRow.addView(omarchySearchInput, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        searchRow.addView(compactPillButton("Back") {
            val prev = if (menuHistory.isNotEmpty()) menuHistory.removeLast() else "root"
            loadOmarchyMenu(prev)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)))
        omarchyScroll.addView(searchRow)

        omarchyBreadcrumb = accentLabel("Omarchy Root Menu", 13f).apply { setPadding(dp(4), 0, dp(4), dp(6)) }
        omarchyScroll.addView(omarchyBreadcrumb)

        omarchyNoticeText = secondaryLabel("", 12f).apply {
            visibility = View.GONE
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        omarchyScroll.addView(omarchyNoticeText)

        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        omarchyListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listScroll.addView(omarchyListBox)
        omarchyScroll.addView(listScroll)

        // Live Terminal Preview Card for Install / Update / Remove commands
        omarchyTermCard = cardContainer().apply {
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val otHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        omarchyTermTitleView = accentLabel("Terminal Preview", 13f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        otHead.addView(omarchyTermTitleView)
        otHead.addView(compactPillButton("Popup") {
            openTerminalPopupDialog(useOmarchySession = true)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        otHead.addView(compactPillButton("Ctrl+C") {
            sendPtyBytes(byteArrayOf(0x03), "omarchy")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        otHead.addView(compactPillButton("Hide") {
            LinkState.omarchyTermVisible.value = false
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        omarchyTermCard.addView(otHead)

        omarchyTermScroll = ScrollView(this).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        omarchyTermOutputView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        omarchyTermScroll.addView(omarchyTermOutputView)
        omarchyTermCard.addView(omarchyTermScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(165)).apply {
            topMargin = dp(8)
        })

        val otInputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        omarchyTermInput = editField("Reply (e.g. y, password)...").apply {
            typeface = Typeface.MONOSPACE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> sendOmarchyTermInput(); true }
        }
        otInputRow.addView(omarchyTermInput, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        otInputRow.addView(compactPillButton("y+↵") {
            sendPtyBytes("y\n".toByteArray(Charsets.UTF_8), "omarchy")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(6) })
        otInputRow.addView(primaryButton("Send") { sendOmarchyTermInput() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        omarchyTermCard.addView(otInputRow)

        omarchyScroll.addView(omarchyTermCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        frame.addView(gate)
        frame.addView(omarchyScroll)
        return frame
    }

    private fun sendOmarchyTermInput() {
        val txt = omarchyTermInput.text.toString()
        sendPtyBytes((txt + "\n").toByteArray(Charsets.UTF_8), "omarchy")
        omarchyTermInput.setText("")
    }

    private fun openTerminalPopupDialog(useOmarchySession: Boolean) {
        if (terminalPopupDialog?.isShowing == true) {
            if (popupTermUsesOmarchy != useOmarchySession) {
                terminalPopupDialog?.dismiss()
            } else {
                return
            }
        }
        val sessionId = if (useOmarchySession) "omarchy" else "device"
        if (!useOmarchySession && !LinkState.ptyOpen.value && LinkState.unlocked.value) {
            openPtySession()
        }
        popupTermUsesOmarchy = useOmarchySession
        val p = palette

        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeEngine.cardDrawable(p.surface, p.outline, dp(18).toFloat())
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = if (useOmarchySession) {
                LinkState.omarchyTermTitle.value.ifBlank { "Terminal Preview" }
            } else {
                "Laptop Terminal"
            }
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(p.accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        popupTermTitleView = titleTv

        fun dlgBtn(cap: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
            text = cap
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(if (primary) p.onAccent else p.textPrimary)
            background = ThemeEngine.pillDrawable(
                if (primary) p.accent else p.surfaceHigh,
                if (primary) p.accent else p.outline
            )
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { onClick() }
        }

        head.addView(titleTv)
        head.addView(dlgBtn("Ctrl+C") { sendPtyBytes(byteArrayOf(0x03), sessionId) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        head.addView(dlgBtn("Close") { dlg.dismiss() })
        root.addView(head)

        val keysScroll = HorizontalScrollView(this).apply { setPadding(0, dp(8), 0, dp(8)) }
        val keysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "Tab" to { sendPtyBytes(byteArrayOf(0x09), sessionId) },
            "Esc" to { sendPtyBytes(byteArrayOf(0x1B), sessionId) },
            "y+↵" to { sendPtyBytes("y\n".toByteArray(Charsets.UTF_8), sessionId) },
            "↵" to { sendPtyBytes("\n".toByteArray(Charsets.UTF_8), sessionId) },
            "↑" to { sendPtyBytes("\u001B[A".toByteArray(), sessionId) },
            "↓" to { sendPtyBytes("\u001B[B".toByteArray(), sessionId) }
        ).forEach { (cap, act) ->
            keysRow.addView(dlgBtn(cap, onClick = act), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        keysScroll.addView(keysRow)
        root.addView(keysScroll)

        val scroll = ScrollView(this).apply {
            background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(12).toFloat())
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val outTv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(p.textPrimary)
            setTextIsSelectable(true)
            text = if (useOmarchySession) LinkState.omarchyTermOutput.value else LinkState.terminalText.value
        }
        popupTermOutputView = outTv
        popupTermScrollView = scroll
        scroll.addView(outTv)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        val inRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val inputEt = EditText(this).apply {
            hint = if (useOmarchySession) "Type input (y, password)..." else "Enter shell command..."
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(p.textPrimary)
            setHintTextColor(ColorUtils.setAlphaComponent(p.textSecondary, 170))
            background = ThemeEngine.cardDrawable(p.surfaceInset, p.outline, dp(12).toFloat())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ ->
                val txt = text.toString()
                sendPtyBytes((txt + "\n").toByteArray(Charsets.UTF_8), sessionId)
                setText("")
                true
            }
        }
        inRow.addView(inputEt, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) })
        inRow.addView(dlgBtn("Send", primary = true) {
            val txt = inputEt.text.toString()
            sendPtyBytes((txt + "\n").toByteArray(Charsets.UTF_8), sessionId)
            inputEt.setText("")
        })
        root.addView(inRow)

        dlg.setOnDismissListener {
            popupTermOutputView = null
            popupTermScrollView = null
            popupTermTitleView = null
            if (terminalPopupDialog === dlg) terminalPopupDialog = null
        }
        terminalPopupDialog = dlg
        dlg.setContentView(root)
        val dm = resources.displayMetrics
        dlg.window?.setLayout((dm.widthPixels * 0.94).toInt(), (dm.heightPixels * 0.72).toInt())
        dlg.show()
    }

    private fun loadOmarchyMenu(parent: String, query: String = "") {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "omarchy.menu_list").put("parent", parent).put("query", query)
        )
    }

    private fun renderOmarchyMenu(items: List<OmarchyMenuEntry>) {
        omarchyListBox.removeAllViews()
        if (items.isEmpty()) {
            omarchyListBox.addView(secondaryLabel("No Omarchy menu entries here.", 13f).apply {
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
            return
        }
        val p = palette
        for (entry in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ThemeEngine.cardDrawable(p.surface, p.outline, dp(14).toFloat())
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    if (entry.hasChildren && entry.kind == "menu") {
                        menuHistory.addLast(LinkState.omarchyMenuParent.value)
                        loadOmarchyMenu(entry.id)
                    } else {
                        LinkService.instance?.sendPrivilegedPacket(
                            JSONObject().put("type", "omarchy.menu_exec").put("id", entry.id)
                        )
                        Toast.makeText(this@MainActivity, "Running: ${entry.label}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = entry.label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.textPrimary)
            })
            if (entry.description.isNotBlank()) {
                textCol.addView(TextView(this).apply {
                    text = entry.description
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(p.textSecondary)
                })
            }
            row.addView(textCol)
            row.addView(TextView(this).apply {
                text = if (entry.hasChildren && entry.kind == "menu") "›" else "Run"
                textSize = if (entry.hasChildren && entry.kind == "menu") 20f else 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(p.accent)
                setPadding(dp(10), 0, 0, 0)
            })
            omarchyListBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }
    }

    private fun updateCallPermissionsStatus() {
        if (!::callPermissionsStatusText.isInitialized) return
        val canAnswer = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val canCall = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val hasPhoneState = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val hasCallLog = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val phoneOk = canAnswer && canCall && hasPhoneState && hasCallLog && hasContacts

        val notifOk = OmarlexyNotificationListener.isListenerConnected ||
            Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
                ?.contains(packageName) == true

        val btPermOk = PhoneHelpers.hasBluetoothConnectPermission(this)
        val btAddr = LinkState.laptopBtAddress.value
        val btReady = btPermOk && (btAddr.isBlank() || PhoneHelpers.isBluetoothBonded(this, btAddr))

        val storageOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

        permNotifBtn.visibility = if (notifOk) View.GONE else View.VISIBLE
        permCallBtn?.visibility = if (phoneOk) View.GONE else View.VISIBLE
        permBtBtn.visibility = if (btReady) View.GONE else View.VISIBLE
        permStorageBtn?.visibility = if (storageOk) View.GONE else View.VISIBLE

        val allReady = notifOk && phoneOk && btReady && storageOk
        permCard.visibility = if (allReady) View.GONE else View.VISIBLE

        val missing = mutableListOf<String>()
        if (!phoneOk) missing.add("Phone/Calls")
        if (!notifOk) missing.add("Notification Sync")
        if (!btReady) missing.add("Bluetooth Audio")
        if (!storageOk) missing.add("Storage")
        callPermissionsStatusText.text = if (missing.isEmpty()) "" else "Remaining: ${missing.joinToString(" · ")}"
    }

    private fun requestMissingPermissions() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            needed.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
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

    private fun cardContainer() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        themedCards.add(this)
    }

    private fun primaryLabel(txt: String, sizeSp: Float = 14f, bold: Boolean = false) = TextView(this).apply {
        text = txt
        textSize = sizeSp
        if (bold) setTypeface(null, Typeface.BOLD)
        themedPrimaryTexts.add(this)
    }

    private fun secondaryLabel(txt: String, sizeSp: Float = 13f) = TextView(this).apply {
        text = txt
        textSize = sizeSp
        themedSecondaryTexts.add(this)
    }

    private fun accentLabel(txt: String, sizeSp: Float = 14f) = TextView(this).apply {
        text = txt
        textSize = sizeSp
        setTypeface(null, Typeface.BOLD)
        themedAccentTexts.add(this)
    }

    private fun editField(hintText: String) = EditText(this).apply {
        hint = hintText
        textSize = 14f
        minHeight = dp(46)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        themedEdits.add(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun baseButton(title: String, minH: Int, role: BtnRole, onClick: () -> Unit) = MaterialButton(this).apply {
        text = title
        isAllCaps = false
        textSize = 13f
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        backgroundTintList = null
        insetTop = 0
        insetBottom = 0
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(minH)
        minimumHeight = dp(minH)
        setPadding(dp(12), 0, dp(12), 0)
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(85).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170)
                        .setInterpolator(OvershootInterpolator(1.6f)).start()
            }
            false
        }
        setOnClickListener { onClick() }
        themedButtons[this] = role
        if (::palette.isInitialized) styleButton(this, role)
    }

    private fun primaryButton(title: String, onClick: () -> Unit) = baseButton(title, 44, BtnRole.PRIMARY, onClick).apply {
        setTypeface(null, Typeface.BOLD)
    }

    private fun tonalButton(title: String, onClick: () -> Unit) = baseButton(title, 44, BtnRole.TONAL, onClick)

    private fun dangerButton(title: String, onClick: () -> Unit) = baseButton(title, 44, BtnRole.DANGER, onClick).apply {
        setTypeface(null, Typeface.BOLD)
    }

    private fun compactPillButton(title: String, onClick: () -> Unit) = baseButton(title, 34, BtnRole.TONAL, onClick).apply {
        textSize = 12f
        setPadding(dp(12), 0, dp(12), 0)
    }

    private fun cardParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(12) }

    private fun fullFieldParams(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun fullWidthBtnParams(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
    ).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun weightBtnParams(start: Int = 0, end: Int = 0) = LinearLayout.LayoutParams(
        0, dp(44), 1f
    ).apply {
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
