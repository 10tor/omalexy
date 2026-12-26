package com.omalexy.companion

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.omalexy.companion.ui.ClipboardHistoryScreen
import com.omalexy.companion.ui.ControlLandscapeHudDialog
import com.omalexy.companion.ui.ControlScreen
import com.omalexy.companion.ui.FloatingPillDock
import com.omalexy.companion.ui.FocusTimerScreen
import com.omalexy.companion.ui.HomeScreen
import com.omalexy.companion.ui.OmarchyLiveOutputSheet
import com.omalexy.companion.ui.OmarchyScreen
import com.omalexy.companion.ui.PairConnectScreen
import com.omalexy.companion.ui.PermissionStatusState
import com.omalexy.companion.ui.RemoteScreen
import com.omalexy.companion.ui.SettingsScreen
import com.omalexy.companion.ui.SetupPermissionsThemeScreen
import com.omalexy.companion.ui.TerminalScreen
import com.omalexy.companion.ui.UnlockGateBottomSheet
import com.omalexy.companion.ui.UnlockGateInline
import com.omalexy.companion.ui.VirtualMidiScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private enum class SubRoute {
    NONE,
    PAIR_CONNECT,
    SETUP_PERMS_THEME,
    CLIPBOARD_HISTORY,
    SETTINGS,
    MIDI_PAD,
    FOCUS_TIMER,
}

class MainActivity : AppCompatActivity() {

    private var appearanceModeState = mutableStateOf(ThemeAppearanceMode.DARK)
    private var themeSourceState = mutableStateOf(ThemeSource.DEFAULT)
    private var omarchyPresetIdState = mutableStateOf("tokyo_night")
    private var onboardingDoneState = mutableStateOf(false)

    private var currentTabState = mutableIntStateOf(0)
    private var subRouteState = mutableStateOf(SubRoute.NONE)
    private var showUnlockSheetState = mutableStateOf(false)
    private var unlockDefaultScreenState = mutableStateOf(false)

    // Manual pair form state (also filled by QR/discovery)
    private var manualIpState = mutableStateOf("")
    private var manualPortState = mutableStateOf("45921")
    private var manualCodeState = mutableStateOf("")

    // Control tab state
    private var liveFpsState = mutableIntStateOf(10)
    private var liveQualityIndexState = mutableIntStateOf(1)
    private var liveScale = 0.45
    private var liveQuality = 65
    private var selectedMonitorState = mutableStateOf("")
    private var touchClickEnabledState = mutableStateOf(true)
    private var fullscreenOverlayEnabledState = mutableStateOf(true)
    private var fullscreenOpenState = mutableStateOf(false)
    private var liveTypeEnabledState = mutableStateOf(false)
    private val activeModifiers = mutableStateListOf<String>()

    // Permissions state
    private var permState = mutableStateOf(
        PermissionStatusState(
            notificationSync = false,
            callAndCallerId = false,
            bluetoothAudio = false,
            fullFileAccess = false,
        )
    )

    // Focus timer & MIDI state
    private var focusRemainingSecState = mutableIntStateOf(25 * 60)
    private var focusTotalSecState = mutableIntStateOf(25 * 60)
    private var focusRunningState = mutableStateOf(false)
    private var focusModeLabelState = mutableStateOf("Focus")

    // Terminal grid dimensions
    private var terminalCols = 80
    private var terminalRows = 24
    private var focusAutoDndState = mutableStateOf(true)
    private var midiChannelState = mutableIntStateOf(0)

    private val menuHistory = ArrayDeque<String>()
    private val handler = Handler(Looper.getMainLooper())

    private val statsRefreshRunnable = object : Runnable {
        override fun run() {
            if (currentTabState.intValue == 2 && LinkState.unlocked.value && LinkState.connected.value) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                handler.postDelayed(this, 2500)
            }
        }
    }

    private val mediaRefreshRunnable = object : Runnable {
        override fun run() {
            val media = LinkState.mediaState.value
            val playing = media != null && media.optBoolean("valid", false) &&
                media.optString("status").equals("Playing", true)
            if (currentTabState.intValue == 2 && LinkState.unlocked.value && LinkState.connected.value && playing) {
                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "media.state_req"))
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val focusTickRunnable = object : Runnable {
        override fun run() {
            if (!focusRunningState.value) return
            if (focusRemainingSecState.intValue > 0) {
                focusRemainingSecState.intValue--
                handler.postDelayed(this, 1000)
            } else {
                focusRunningState.value = false
                Toast.makeText(this@MainActivity, "${focusModeLabelState.value} complete!", Toast.LENGTH_LONG).show()
                if (focusAutoDndState.value && LinkState.laptopStats.value?.optBoolean("dnd", false) == true) {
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
        refreshPermissionState()
        Toast.makeText(this, "Permissions updated", Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        appearanceModeState.value = ThemeEngine.loadAppearanceMode(this)
        themeSourceState.value = ThemeEngine.loadThemeSource(this)
        omarchyPresetIdState.value = ThemeEngine.loadOmarchyPresetId(this)
        onboardingDoneState.value = ThemeEngine.isOnboardingDone(this)
        fullscreenOverlayEnabledState.value = getSharedPreferences("omalexy_prefs", Context.MODE_PRIVATE)
            .getBoolean("fs_overlay_enabled", true)

        startForegroundService(Intent(this, LinkService::class.java))

        val savedTab = savedInstanceState?.getInt("active_tab", 0) ?: 0
        if (savedTab in 0..4) currentTabState.intValue = savedTab
        if (savedInstanceState?.getBoolean("fullscreen_open", false) == true) {
            fullscreenOpenState.value = true
        }

        // Initial onboarding route if never paired & not onboarded
        val hasSaved = LinkService.instance?.hasSavedLaptop() == true ||
            LinkState.savedHostHint.value.isNotBlank() ||
            LinkState.connected.value
        if (!onboardingDoneState.value && !hasSaved) {
            subRouteState.value = SubRoute.PAIR_CONNECT
        }

        observeStateFlows()
        refreshPermissionState()
        handleIncomingIntent(intent)
        requestMissingPermissions()

        setContent {
            OmalexyRootContent()
        }
    }

    @Composable
    private fun OmalexyRootContent() {
        val connected by LinkState.connected.collectAsState()
        val reconnecting by LinkState.reconnecting.collectAsState()
        val hostName by LinkState.pairedHostName.collectAsState()
        val savedHostHint by LinkState.savedHostHint.collectAsState()
        val pairedIp by LinkState.pairedIp.collectAsState()
        val pairedPort by LinkState.pairedPort.collectAsState()
        val laptopLocked by LinkState.laptopLocked.collectAsState()
        val statusText by LinkState.statusText.collectAsState()
        val discoveredHosts by LinkState.discoveredHosts.collectAsState()
        val unlocked by LinkState.unlocked.collectAsState()
        val authPending by LinkState.authPending.collectAsState()
        val authError by LinkState.authError.collectAsState()
        val ptyOpen by LinkState.ptyOpen.collectAsState()
        val ptyMode by LinkState.ptyMode.collectAsState()
        val ptyHerdrSession by LinkState.ptyHerdrSession.collectAsState()
        val herdrAvailable by LinkState.herdrAvailable.collectAsState()
        val herdrSessions by LinkState.herdrSessions.collectAsState()
        val omarchyTermVisible by LinkState.omarchyTermVisible.collectAsState()
        val omarchyTermTitle by LinkState.omarchyTermTitle.collectAsState()
        val omarchyHasOutputState = LinkState.omarchyTermHasOutput.collectAsState()
        val laptopTheme by LinkState.laptopTheme.collectAsState()
        val activeModifiersSet by remember { derivedStateOf { activeModifiers.toSet() } }
        val midiAvailable by LinkState.midiAvailable.collectAsState()
        val laptopScreenshot by LinkState.laptopScreenshot.collectAsState()
        val customCommands by LinkState.customCommands.collectAsState()
        val liveScreenActive by LinkState.liveScreenActive.collectAsState()
        val liveScreenBitmapState = LinkState.liveScreenBitmap.collectAsState()
        val liveScreenError by LinkState.liveScreenError.collectAsState()
        val watchConnected by LinkState.watchConnected.collectAsState()
        val watchName by LinkState.watchName.collectAsState()
        val watchBattery by LinkState.watchBattery.collectAsState()
        val watchBridgeEnabled by LinkState.watchBridgeEnabled.collectAsState()
        val watchScreenActive by LinkState.watchScreenActive.collectAsState()
        val watchScreenBitmapState = LinkState.watchScreenBitmap.collectAsState()
        val watchScreenError by LinkState.watchScreenError.collectAsState()
        val omarchyMenuItems by LinkState.omarchyMenuItems.collectAsState()
        val omarchyMenuParent by LinkState.omarchyMenuParent.collectAsState()
        val omarchyMenuNotice by LinkState.omarchyMenuNotice.collectAsState()
        val omarchyMenuError by LinkState.omarchyMenuError.collectAsState()
        val ringingAlarm by LinkState.ringingAlarm.collectAsState()
        val laptopHandoffUrl by LinkState.laptopHandoffUrl.collectAsState()
        val laptopHandoffTitle by LinkState.laptopHandoffTitle.collectAsState()
        val clipboardHistory by LinkState.clipboardHistory.collectAsState()

        val palette = remember(
            appearanceModeState.value,
            themeSourceState.value,
            omarchyPresetIdState.value,
            laptopTheme,
        ) {
            ThemeEngine.resolvePalette(
                context = this@MainActivity,
                appearanceMode = appearanceModeState.value,
                source = themeSourceState.value,
                omarchyPresetId = omarchyPresetIdState.value,
                laptopTheme = laptopTheme,
            )
        }

        val view = LocalView.current
        SideEffect {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = palette.isLight
            controller.isAppearanceLightNavigationBars = palette.isLight
        }

        // Handle Back Navigation cleanly: move to background from Home instead of destroying Activity
        BackHandler(enabled = true) {
            when {
                subRouteState.value == SubRoute.PAIR_CONNECT -> {
                    if (LinkState.connected.value || LinkService.instance?.hasSavedLaptop() == true || onboardingDoneState.value) {
                        subRouteState.value = SubRoute.NONE
                    }
                }
                subRouteState.value != SubRoute.NONE -> {
                    subRouteState.value = SubRoute.NONE
                }
                currentTabState.intValue == 4 && menuHistory.isNotEmpty() -> {
                    val prev = menuHistory.removeLast()
                    loadOmarchyMenu(prev)
                }
                currentTabState.intValue != 0 -> {
                    selectTab(0)
                }
                else -> {
                    moveTaskToBack(true)
                }
            }
        }

        val bioAvailable = remember { BiometricAuthHelper.isAvailable(this@MainActivity) }
        val bioSessionTrustedState by LinkState.bioSessionTrusted.collectAsState()
        val hostKey = currentHostKey()
        val bioSessionTrusted = remember(hostKey, bioSessionTrustedState, unlocked, connected) {
            bioSessionTrustedState || BiometricAuthHelper.isPasswordVerifiedForHost(this@MainActivity, hostKey)
        }
        val bioEnrolled = remember(hostKey, unlocked, connected) {
            bioAvailable && BiometricAuthHelper.isEnrolledForHost(this@MainActivity, hostKey)
        }

        val missingPermsCount = remember(permState.value) {
            listOf(
                permState.value.notificationSync,
                permState.value.callAndCallerId,
                permState.value.bluetoothAudio,
                permState.value.fullFileAccess,
            ).count { !it }
        }

        OmalexyTheme(palette = palette) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.canvasSoft),
            ) {
                when (subRouteState.value) {
                    SubRoute.PAIR_CONNECT -> {
                        PairConnectScreen(
                            discoveredHosts = discoveredHosts,
                            savedTokenProvider = { h -> LinkService.instance?.savedTokenFor(h.fingerprint, h.host) },
                            statusText = statusText,
                            manualIp = manualIpState.value,
                            onManualIpChange = { manualIpState.value = it },
                            manualPort = manualPortState.value,
                            onManualPortChange = { manualPortState.value = it },
                            manualCode = manualCodeState.value,
                            onManualCodeChange = { manualCodeState.value = it },
                            canCloseToHome = connected || LinkService.instance?.hasSavedLaptop() == true || onboardingDoneState.value,
                            onCloseToHome = { subRouteState.value = SubRoute.NONE },
                            onScanQr = { requestQrScan() },
                            onScanWifi = {
                                val svc = LinkService.instance
                                if (svc != null) svc.discoverOnLan()
                                else startForegroundService(Intent(this@MainActivity, LinkService::class.java).apply { action = LinkService.ACTION_DISCOVER })
                            },
                            onConnectDiscovered = { h ->
                                val savedTok = LinkService.instance?.savedTokenFor(h.fingerprint, h.host)
                                if (!savedTok.isNullOrBlank()) {
                                    LinkService.instance?.connectAndPair(h.ip, h.tlsPort, "", h.fingerprint, savedTok)
                                } else {
                                    manualIpState.value = h.ip
                                    manualPortState.value = h.tlsPort.toString()
                                    Toast.makeText(this@MainActivity, "Enter 6-digit code shown on ${h.host}", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onManualPair = {
                                val ip = manualIpState.value.trim()
                                val port = manualPortState.value.toIntOrNull() ?: 45921
                                val code = manualCodeState.value.trim()
                                val svc = LinkService.instance
                                if (svc != null) svc.connectAndPair(ip, port, code)
                                else {
                                    startForegroundService(
                                        Intent(this@MainActivity, LinkService::class.java).apply {
                                            action = LinkService.ACTION_CONNECT
                                            putExtra(LinkService.EXTRA_IP, ip)
                                            putExtra(LinkService.EXTRA_PORT, port)
                                            putExtra(LinkService.EXTRA_CODE, code)
                                        }
                                    )
                                }
                            },
                        )
                    }

                    SubRoute.SETUP_PERMS_THEME -> {
                        SetupPermissionsThemeScreen(
                            pairedHostName = hostName,
                            permState = permState.value,
                            onAllowNotifications = {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onAllowCalls = { requestCallPermissions() },
                            onAllowBluetooth = { requestBluetoothAudio() },
                            onAllowStorage = { requestStoragePermission() },
                            appearanceMode = appearanceModeState.value,
                            onAppearanceModeChange = {
                                appearanceModeState.value = it
                                ThemeEngine.saveAppearanceMode(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            themeSource = themeSourceState.value,
                            onThemeSourceChange = {
                                themeSourceState.value = it
                                ThemeEngine.saveThemeSource(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            selectedOmarchyPresetId = omarchyPresetIdState.value,
                            onSelectOmarchyPreset = {
                                omarchyPresetIdState.value = it
                                ThemeEngine.saveOmarchyPresetId(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            onContinue = {
                                onboardingDoneState.value = true
                                ThemeEngine.setOnboardingDone(this@MainActivity, true)
                                subRouteState.value = SubRoute.NONE
                            },
                        )
                    }

                    SubRoute.CLIPBOARD_HISTORY -> {
                        ClipboardHistoryScreen(
                            items = clipboardHistory,
                            onBack = { subRouteState.value = SubRoute.NONE },
                            onRefresh = {
                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
                            },
                            onPushToLaptop = { entry ->
                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", entry))
                                Toast.makeText(this@MainActivity, "Typed onto laptop", Toast.LENGTH_SHORT).show()
                            },
                            onCopyToPhone = { entry ->
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Omalexy", entry))
                                Toast.makeText(this@MainActivity, "Copied to phone clipboard", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }

                    SubRoute.SETTINGS -> {
                        var filePwEnabled by remember {
                            mutableStateOf(PhoneHelpers.isFilePasswordEnabled(this@MainActivity))
                        }
                        SettingsScreen(
                            connected = connected,
                            hostName = hostName.ifBlank { savedHostHint },
                            ip = pairedIp,
                            port = pairedPort,
                            appearanceMode = appearanceModeState.value,
                            onAppearanceModeChange = {
                                appearanceModeState.value = it
                                ThemeEngine.saveAppearanceMode(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            themeSource = themeSourceState.value,
                            onThemeSourceChange = {
                                themeSourceState.value = it
                                ThemeEngine.saveThemeSource(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            selectedOmarchyPresetId = omarchyPresetIdState.value,
                            onSelectOmarchyPreset = {
                                omarchyPresetIdState.value = it
                                ThemeEngine.saveOmarchyPresetId(this@MainActivity, it)
                                OmalexyWidgetUpdater.refreshAll(this@MainActivity)
                            },
                            permState = permState.value,
                            onAllowNotifications = {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onAllowCalls = { requestCallPermissions() },
                            onAllowBluetooth = { requestBluetoothAudio() },
                            onAllowStorage = { requestStoragePermission() },
                            filePasswordEnabled = filePwEnabled,
                            onSetFilePassword = { pw ->
                                Thread {
                                    val saved = runCatching {
                                        PhoneHelpers.setFilePassword(this@MainActivity, pw)
                                    }
                                    LinkState.fileAccessUnlocked.value = false
                                    runOnUiThread {
                                        filePwEnabled = PhoneHelpers.isFilePasswordEnabled(this@MainActivity)
                                        val msg = if (saved.isSuccess) "Device file password saved"
                                        else "Failed to save password: ${saved.exceptionOrNull()?.message ?: "error"}"
                                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }.start()
                            },
                            onDisableFilePassword = {
                                PhoneHelpers.disableFilePassword(this@MainActivity)
                                LinkState.fileAccessUnlocked.value = false
                                filePwEnabled = false
                                Toast.makeText(this@MainActivity, "Device file password disabled", Toast.LENGTH_SHORT).show()
                            },
                            onSwitchLaptop = { subRouteState.value = SubRoute.PAIR_CONNECT },
                            onForgetLaptop = {
                                BiometricAuthHelper.clearEnrollment(this@MainActivity, currentHostKey())
                                LinkState.bioSessionTrusted.value = false
                                val svc = LinkService.instance
                                svc?.disconnect()
                                if (svc != null) {
                                    svc.forgetAllLaptops()
                                } else {
                                    getSharedPreferences("omalexy_prefs", Context.MODE_PRIVATE)
                                        .edit()
                                        .remove("saved_laptops")
                                        .remove("device_token")
                                        .remove("last_ip")
                                        .remove("last_host")
                                        .remove("last_port")
                                        .remove("fingerprint")
                                        .apply()
                                    LinkState.savedHostHint.value = ""
                                }
                                onboardingDoneState.value = false
                                ThemeEngine.setOnboardingDone(this@MainActivity, false)
                                subRouteState.value = SubRoute.PAIR_CONNECT
                            },
                            onBack = { subRouteState.value = SubRoute.NONE },
                        )
                    }

                    SubRoute.MIDI_PAD -> {
                        VirtualMidiScreen(
                            midiAvailable = midiAvailable,
                            channel = midiChannelState.intValue,
                            onSelectChannel = { ch ->
                                midiChannelState.intValue = ch
                                Toast.makeText(this@MainActivity, "MIDI Channel ${ch + 1}", Toast.LENGTH_SHORT).show()
                            },
                            onSendMidi = { kind, d1, d2 -> sendMidi(kind, d1, d2) },
                            onBack = { subRouteState.value = SubRoute.NONE },
                        )
                    }

                    SubRoute.FOCUS_TIMER -> {
                        FocusTimerScreen(
                            remainingSec = focusRemainingSecState.intValue,
                            totalSec = focusTotalSecState.intValue,
                            running = focusRunningState.value,
                            modeLabel = focusModeLabelState.value,
                            autoDnd = focusAutoDndState.value,
                            onSelectMode = { secs, label ->
                                startFocusTimer(secs, label)
                            },
                            onToggleStartPause = {
                                if (focusRunningState.value) {
                                    handler.removeCallbacks(focusTickRunnable)
                                    focusRunningState.value = false
                                } else {
                                    if (focusRemainingSecState.intValue <= 0) {
                                        focusRemainingSecState.intValue = focusTotalSecState.intValue
                                    }
                                    focusRunningState.value = true
                                    if (focusModeLabelState.value == "Focus" && focusAutoDndState.value &&
                                        LinkState.laptopStats.value?.optBoolean("dnd", false) != true
                                    ) {
                                        sendQuickToggle("dnd")
                                    }
                                    handler.postDelayed(focusTickRunnable, 1000)
                                }
                            },
                            onReset = { stopFocusTimer() },
                            onToggleAutoDnd = { focusAutoDndState.value = it },
                            onBack = { subRouteState.value = SubRoute.NONE },
                        )
                    }

                    SubRoute.NONE -> {
                        // Main 5-Tab Shell + Floating Translucent Pill Dock
                        Box(modifier = Modifier.fillMaxSize()) {
                            Crossfade(targetState = currentTabState.intValue, label = "tabCrossfade") { tab ->
                                when (tab) {
                                    0 -> HomeScreen(
                                        connected = connected,
                                        reconnecting = reconnecting,
                                        unlocked = unlocked,
                                        laptopLocked = laptopLocked,
                                        hostName = hostName,
                                        savedHostHint = savedHostHint,
                                        ip = pairedIp,
                                        port = pairedPort,
                                        ringingAlarm = ringingAlarm,
                                        clipboardItems = clipboardHistory,
                                        missingPermsCount = missingPermsCount,
                                        handoffUrl = laptopHandoffUrl,
                                        handoffTitle = laptopHandoffTitle,
                                        onOpenHandoff = { url ->
                                            try {
                                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                            } catch (_: Exception) {
                                            }
                                        },
                                        onStopAlarm = { PhoneHelpers.stopFindPhoneAlarm(this@MainActivity) },
                                        onOpenSettings = { subRouteState.value = SubRoute.SETTINGS },
                                        onLockOrUnlockClick = {
                                            when {
                                                !connected -> Toast.makeText(this@MainActivity, "Connect to your laptop first", Toast.LENGTH_SHORT).show()
                                                laptopLocked -> {
                                                    unlockDefaultScreenState.value = true
                                                    showUnlockSheetState.value = true
                                                }
                                                unlocked -> LinkService.instance?.lockLaptopControl()
                                                else -> {
                                                    unlockDefaultScreenState.value = false
                                                    showUnlockSheetState.value = true
                                                }
                                            }
                                        },
                                        onSwitchLaptop = { subRouteState.value = SubRoute.PAIR_CONNECT },
                                        onDisconnect = { LinkService.instance?.disconnect() },
                                        onReconnect = { LinkService.instance?.triggerReconnectNow() },
                                        onSendFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
                                        onPushClipboard = { pushCurrentPhoneClipboard() },
                                        onSendUrl = { url ->
                                            LinkService.instance?.sendPacket(JSONObject().put("type", "share.url").put("url", url))
                                            Toast.makeText(this@MainActivity, "Opening URL on laptop...", Toast.LENGTH_SHORT).show()
                                        },
                                        onRingLaptop = { LinkService.instance?.sendPacket(JSONObject().put("type", "find.laptop")) },
                                        onOpenClipboardHistory = {
                                            if (unlocked) {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
                                            }
                                            subRouteState.value = SubRoute.CLIPBOARD_HISTORY
                                        },
                                        onSendClipboardItem = { entry ->
                                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", entry))
                                            Toast.makeText(this@MainActivity, "Typed onto laptop", Toast.LENGTH_SHORT).show()
                                        },
                                        onLaunchApp = { id, label ->
                                            if (!unlocked) {
                                                unlockDefaultScreenState.value = false
                                                showUnlockSheetState.value = true
                                            } else {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.launch_app").put("id", id))
                                                Toast.makeText(this@MainActivity, "Launching $label...", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onPowerAction = { action ->
                                            if (!unlocked) {
                                                unlockDefaultScreenState.value = false
                                                showUnlockSheetState.value = true
                                            } else {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.power").put("action", action))
                                            }
                                        },
                                        onOpenPermissionsSetup = { subRouteState.value = SubRoute.SETUP_PERMS_THEME },
                                    )

                                    1 -> if (!unlocked) {
                                        UnlockGateInline(
                                            hostName = hostName.ifBlank { savedHostHint },
                                            connected = connected,
                                            laptopLocked = laptopLocked,
                                            unlocked = unlocked,
                                            authPending = authPending,
                                            authError = authError,
                                            bioAvailable = bioAvailable,
                                            bioEnrolled = bioEnrolled,
                                            bioSessionTrusted = bioSessionTrusted,
                                            onUnlockFingerprint = { alsoScreen -> unlockWithFingerprint(alsoScreen) },
                                            onUnlockPassword = { pw, enroll, alsoScreen -> submitPasswordUnlock(pw, enroll, alsoScreen) },
                                        )
                                    } else {
                                        ControlStatsHost { monitors ->
                                        ControlScreen(
                                            monitors = monitors,
                                            selectedMonitor = selectedMonitorState.value,
                                            onSelectMonitor = { mon ->
                                                selectedMonitorState.value = mon
                                                if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
                                            },
                                            liveFps = liveFpsState.intValue,
                                            onSelectFps = { fps ->
                                                liveFpsState.intValue = fps
                                                if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
                                            },
                                            liveQualityIndex = liveQualityIndexState.intValue,
                                            onSelectQualityIndex = { idx ->
                                                val presets = listOf(0.35 to 50, 0.45 to 65, 0.65 to 80, 0.85 to 88)
                                                liveQualityIndexState.intValue = idx
                                                liveScale = presets[idx].first
                                                liveQuality = presets[idx].second
                                                if (LinkState.liveScreenActive.value) toggleLiveScreen(true)
                                            },
                                            touchClickEnabled = touchClickEnabledState.value,
                                            onToggleTouchClick = { touchClickEnabledState.value = !touchClickEnabledState.value },
                                            liveScreenActive = liveScreenActive,
                                            liveScreenError = liveScreenError,
                                            liveScreenBitmapState = liveScreenBitmapState,
                                            onToggleLiveScreen = { toggleLiveScreen(!liveScreenActive) },
                                            onScreenTap = { nx, ny, btn, moveOnly ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject()
                                                        .put("type", "screen.tap")
                                                        .put("normX", nx)
                                                        .put("normY", ny)
                                                        .put("monitor", selectedMonitorState.value)
                                                        .put("button", btn)
                                                        .put("moveOnly", moveOnly)
                                                )
                                            },
                                            onTouchpadMove = { dx, dy ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "input.mouse_move").put("dx", dx.toDouble()).put("dy", dy.toDouble())
                                                )
                                            },
                                            onTouchpadScroll = { dx, dy ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "input.scroll").put("dx", dx.toDouble()).put("dy", dy.toDouble())
                                                )
                                            },
                                            onMouseClick = { btn ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "input.mouse_click").put("button", btn).put("down", true).put("up", true)
                                                )
                                            },
                                            activeModifiers = activeModifiersSet,
                                            onToggleModifier = { mod ->
                                                if (activeModifiers.contains(mod)) activeModifiers.remove(mod) else activeModifiers.add(mod)
                                            },
                                            onSendKey = { key, explicitMods ->
                                                if (explicitMods != null) {
                                                    LinkService.instance?.sendPrivilegedPacket(
                                                        JSONObject().put("type", "input.key").put("key", key).put("modifiers", JSONArray(explicitMods))
                                                    )
                                                } else {
                                                    sendKeyWithModifiers(key)
                                                }
                                            },
                                            onSendText = { txt ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", txt))
                                            },
                                            liveTypeEnabled = liveTypeEnabledState.value,
                                            onToggleLiveType = { liveTypeEnabledState.value = !liveTypeEnabledState.value },
                                            onOpenFullscreen = { fullscreenOpenState.value = true },
                                            watchConnected = watchConnected,
                                            watchName = watchName,
                                            watchBattery = watchBattery,
                                            watchBridgeEnabled = watchBridgeEnabled,
                                            watchScreenActive = watchScreenActive,
                                            watchScreenBitmapState = watchScreenBitmapState,
                                            watchScreenError = watchScreenError,
                                            onToggleWatchScreen = {
                                                val next = !watchScreenActive
                                                LinkState.watchScreenActive.value = next
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject()
                                                        .put("type", "watch.screen_stream")
                                                        .put("active", next)
                                                        .put("fps", 10)
                                                        .put("quality", 55)
                                                )
                                            },
                                            onWatchTap = { nx, ny ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "watch.tap").put("normX", nx).put("normY", ny)
                                                )
                                            },
                                            onWatchSwipe = { sx, sy, ex, ey ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject()
                                                        .put("type", "watch.swipe")
                                                        .put("startX", sx)
                                                        .put("startY", sy)
                                                        .put("endX", ex)
                                                        .put("endY", ey)
                                                )
                                            },
                                            onWatchAction = { act ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "watch.action").put("action", act)
                                                )
                                            },
                                            onWatchText = { txt ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "watch.text").put("text", txt)
                                                )
                                            },
                                            onToggleWatchBridge = {
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "watch.bridge_set").put("enabled", !watchBridgeEnabled)
                                                )
                                            },
                                            onRingWatch = {
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "watch.ring").put("active", true)
                                                )
                                            },
                                            onTriggerWatchVoice = { enrollOnly ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject()
                                                        .put("type", "watch.voice_record")
                                                        .put("active", true)
                                                        .put("enrollOnly", enrollOnly)
                                                )
                                            },
                                            onProvisionWatchBle = { ssid, psk, ip, code, pw, onStatus ->
                                                WatchProvisioner.provisionViaBle(
                                                    context = this@MainActivity,
                                                    ssid = ssid,
                                                    psk = psk,
                                                    laptopIp = ip,
                                                    pairCode = code,
                                                    laptopPassword = pw,
                                                    onStatus = { msg -> runOnUiThread { onStatus(msg) } },
                                                )
                                            },
                                        )
                                        }
                                    }

                                    2 -> if (!unlocked) {
                                        UnlockGateInline(
                                            hostName = hostName.ifBlank { savedHostHint },
                                            connected = connected,
                                            laptopLocked = laptopLocked,
                                            unlocked = unlocked,
                                            authPending = authPending,
                                            authError = authError,
                                            bioAvailable = bioAvailable,
                                            bioEnrolled = bioEnrolled,
                                            bioSessionTrusted = bioSessionTrusted,
                                            onUnlockFingerprint = { alsoScreen -> unlockWithFingerprint(alsoScreen) },
                                            onUnlockPassword = { pw, enroll, alsoScreen -> submitPasswordUnlock(pw, enroll, alsoScreen) },
                                        )
                                    } else {
                                        RemoteStatsHost { remoteStats, remoteMedia ->
                                        RemoteScreen(
                                            stats = remoteStats,
                                            media = remoteMedia,
                                            screenshot = laptopScreenshot,
                                            customCommands = customCommands,
                                            onRefreshStats = {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                            },
                                            onVolumeChange = { vol ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", vol))
                                            },
                                            onToggleMute = {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("muteToggle", true))
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 250)
                                            },
                                            onBrightnessChange = { b ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.brightness").put("percent", b))
                                            },
                                            onMediaAction = { act ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", act))
                                            },
                                            onMediaSeekTo = { posMs ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "system.media").put("action", "seek_to").put("positionMs", posMs)
                                                )
                                            },
                                            onQuickToggle = { id -> sendQuickToggle(id) },
                                            onTakeScreenshot = {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.screenshot"))
                                            },
                                            onSaveScreenshot = { bmp ->
                                                val saved = LinkService.instance?.saveBitmapToDownloads(bmp)
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    if (saved != null) "Saved $saved" else "Failed to save screenshot",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            },
                                            onSwitchWorkspace = { wsId ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.workspace").put("id", wsId))
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 120)
                                            },
                                            onFocusWindow = { addr ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.window_focus").put("address", addr))
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 120)
                                            },
                                            onMoveWindow = { addr, targetWs ->
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "system.window_move").put("address", addr).put("workspaceId", targetWs)
                                                )
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 150)
                                            },
                                            onFullscreenWindow = {
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.window_action").put("action", "fullscreen"))
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 150)
                                            },
                                            onCloseWindow = { addr ->
                                                val pkt = JSONObject().put("type", "system.window_action").put("action", "close").put("force", true)
                                                if (addr.isNotEmpty()) pkt.put("address", addr)
                                                LinkService.instance?.sendPrivilegedPacket(pkt)
                                                handler.postDelayed({
                                                    LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                                                }, 150)
                                            },
                                            onRunCustomCommand = { cmd ->
                                                LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.command_run").put("id", cmd.id))
                                                Toast.makeText(this@MainActivity, "Ran ${cmd.label}", Toast.LENGTH_SHORT).show()
                                            },
                                            onLockRemoteSession = { LinkService.instance?.lockLaptopControl() },
                                        )
                                        }
                                    }

                                    3 -> if (!unlocked) {
                                        UnlockGateInline(
                                            hostName = hostName.ifBlank { savedHostHint },
                                            connected = connected,
                                            laptopLocked = laptopLocked,
                                            unlocked = unlocked,
                                            authPending = authPending,
                                            authError = authError,
                                            bioAvailable = bioAvailable,
                                            bioEnrolled = bioEnrolled,
                                            bioSessionTrusted = bioSessionTrusted,
                                            onUnlockFingerprint = { alsoScreen -> unlockWithFingerprint(alsoScreen) },
                                            onUnlockPassword = { pw, enroll, alsoScreen -> submitPasswordUnlock(pw, enroll, alsoScreen) },
                                        )
                                    } else {
                                        TerminalScreen(
                                            ptyOpen = ptyOpen,
                                            ptyMode = ptyMode,
                                            ptyHerdrSession = ptyHerdrSession,
                                            herdrAvailable = herdrAvailable,
                                            herdrSessions = herdrSessions,
                                            terminalBuffer = LinkState.terminalBuffer,
                                            onOpenSession = { mode, herdrSess ->
                                                LinkState.clearTerminal()
                                                openPtySession(mode = mode, herdrSession = herdrSess)
                                            },
                                            onRefreshHerdrSessions = {
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "herdr.sessions_req")
                                                )
                                            },
                                            onResizePty = { cols, rows -> resizePtySession(cols, rows) },
                                            onClearTerminal = { LinkState.clearTerminal() },
                                            onSendBytes = { bytes -> sendPtyBytes(bytes, "device") },
                                            onSendCommandLine = { line ->
                                                sendPtyBytes((line + "\r").toByteArray(Charsets.UTF_8), "device")
                                            },
                                        )
                                    }

                                    4 -> if (!unlocked) {
                                        UnlockGateInline(
                                            hostName = hostName.ifBlank { savedHostHint },
                                            connected = connected,
                                            laptopLocked = laptopLocked,
                                            unlocked = unlocked,
                                            authPending = authPending,
                                            authError = authError,
                                            bioAvailable = bioAvailable,
                                            bioEnrolled = bioEnrolled,
                                            bioSessionTrusted = bioSessionTrusted,
                                            onUnlockFingerprint = { alsoScreen -> unlockWithFingerprint(alsoScreen) },
                                            onUnlockPassword = { pw, enroll, alsoScreen -> submitPasswordUnlock(pw, enroll, alsoScreen) },
                                        )
                                    } else {
                                        OmarchyScreen(
                                            parentRoute = omarchyMenuParent,
                                            canGoBack = menuHistory.isNotEmpty() || (omarchyMenuParent.isNotBlank() && omarchyMenuParent != "root"),
                                            menuItems = omarchyMenuItems,
                                            noticeText = omarchyMenuNotice,
                                            errorText = omarchyMenuError,
                                            midiAvailable = midiAvailable,
                                            hasActivePtyTask = { omarchyHasOutputState.value },
                                            onToggleLaptopMenu = {
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "omarchy.menu_laptop").put("verb", "toggle").put("route", "root")
                                                )
                                            },
                                            onCloseLaptopMenu = {
                                                LinkService.instance?.sendPrivilegedPacket(
                                                    JSONObject().put("type", "omarchy.menu_laptop").put("verb", "close")
                                                )
                                            },
                                            onSelectCategory = { route ->
                                                menuHistory.clear()
                                                loadOmarchyMenu(route)
                                            },
                                            onSearchQuery = { q -> loadOmarchyMenu(omarchyMenuParent, q) },
                                            onBackRoute = {
                                                val prev = if (menuHistory.isNotEmpty()) menuHistory.removeLast() else "root"
                                                loadOmarchyMenu(prev)
                                            },
                                            onClickMenuItem = { entry ->
                                                if (entry.hasChildren && entry.kind == "menu") {
                                                    menuHistory.addLast(omarchyMenuParent)
                                                    loadOmarchyMenu(entry.id)
                                                } else {
                                                    LinkService.instance?.sendPrivilegedPacket(
                                                        JSONObject().put("type", "omarchy.menu_exec").put("id", entry.id)
                                                    )
                                                    Toast.makeText(this@MainActivity, "Running: ${entry.label}", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onOpenLiveOutputSheet = { LinkState.omarchyTermVisible.value = true },
                                            onOpenMidiPad = { subRouteState.value = SubRoute.MIDI_PAD },
                                            onOpenFocusTimer = { subRouteState.value = SubRoute.FOCUS_TIMER },
                                        )
                                    }
                                }
                            }

                            // Floating Translucent Pill 5-Tab Dock
                            FloatingPillDock(
                                selectedTab = currentTabState.intValue,
                                onSelectTab = { selectTab(it) },
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }

                // Unlock Gate Bottom Sheet (Screen 9)
                if (showUnlockSheetState.value) {
                    LaunchedEffect(unlocked, laptopLocked) {
                        if (unlocked && !unlockDefaultScreenState.value) {
                            showUnlockSheetState.value = false
                        }
                    }
                    UnlockGateBottomSheet(
                        hostName = hostName.ifBlank { savedHostHint },
                        connected = connected,
                        laptopLocked = laptopLocked,
                        unlocked = unlocked,
                        authPending = authPending,
                        authError = authError,
                        bioAvailable = bioAvailable,
                        bioEnrolled = bioEnrolled,
                        bioSessionTrusted = bioSessionTrusted,
                        defaultUnlockScreen = unlockDefaultScreenState.value,
                        onUnlockFingerprint = { alsoScreen -> unlockWithFingerprint(alsoScreen) },
                        onUnlockPassword = { pw, enroll, alsoScreen ->
                            submitPasswordUnlock(pw, enroll, alsoScreen)
                        },
                        onDismiss = { showUnlockSheetState.value = false },
                    )
                }

                // Fullscreen Landscape Stream HUD (Screen 4b)
                if (fullscreenOpenState.value) {
                    ControlLandscapeHudDialog(
                        selectedMonitor = selectedMonitorState.value,
                        liveFps = liveFpsState.intValue,
                        touchClickEnabled = touchClickEnabledState.value,
                        onToggleTouchClick = { touchClickEnabledState.value = !touchClickEnabledState.value },
                        overlayEnabled = fullscreenOverlayEnabledState.value,
                        onToggleOverlay = {
                            val next = !fullscreenOverlayEnabledState.value
                            fullscreenOverlayEnabledState.value = next
                            getSharedPreferences("omalexy_prefs", Context.MODE_PRIVATE)
                                .edit().putBoolean("fs_overlay_enabled", next).apply()
                        },
                        liveScreenBitmapState = liveScreenBitmapState,
                        activeModifiers = activeModifiersSet,
                        onToggleModifier = { mod ->
                            if (activeModifiers.contains(mod)) activeModifiers.remove(mod) else activeModifiers.add(mod)
                        },
                        onScreenTap = { nx, ny, btn, moveOnly ->
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject()
                                    .put("type", "screen.tap")
                                    .put("normX", nx)
                                    .put("normY", ny)
                                    .put("monitor", selectedMonitorState.value)
                                    .put("button", btn)
                                    .put("moveOnly", moveOnly)
                            )
                        },
                        onTouchpadMove = { dx, dy ->
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject().put("type", "input.mouse_move").put("dx", dx.toDouble()).put("dy", dy.toDouble())
                            )
                        },
                        onMouseClick = { btn ->
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject().put("type", "input.mouse_click").put("button", btn).put("down", true).put("up", true)
                            )
                        },
                        onScroll = { dy ->
                            LinkService.instance?.sendPrivilegedPacket(
                                JSONObject().put("type", "input.scroll").put("dx", 0.0).put("dy", dy)
                            )
                        },
                        onVolumeDelta = { delta ->
                            val cur = LinkState.laptopStats.value?.optInt("volumePercent", 50) ?: 50
                            val next = (cur + delta).coerceIn(0, 150)
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.volume").put("percent", next))
                        },
                        onMediaPlayPause = {
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.media").put("action", "play_pause"))
                        },
                        onSendKey = { key, explicitMods ->
                            if (explicitMods != null) {
                                LinkService.instance?.sendPrivilegedPacket(
                                    JSONObject().put("type", "input.key").put("key", key).put("modifiers", JSONArray(explicitMods))
                                )
                            } else {
                                sendKeyWithModifiers(key)
                            }
                        },
                        onSendText = { txt ->
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "input.text").put("text", txt))
                        },
                        onDismiss = { fullscreenOpenState.value = false },
                    )
                }

                // Omarchy Live Output PTY Sheet (Screen 7b)
                if (omarchyTermVisible) {
                    OmarchyTermSheetHost(
                        title = omarchyTermTitle,
                        onSendInput = { txt -> sendPtyBytes(txt.toByteArray(Charsets.UTF_8), "omarchy") },
                        onSendCtrlC = { sendPtyBytes(byteArrayOf(0x03), "omarchy") },
                        onClose = { LinkState.omarchyTermVisible.value = false },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("active_tab", currentTabState.intValue)
        outState.putBoolean("fullscreen_open", fullscreenOpenState.value)
    }

    override fun onResume() {
        super.onResume()
        LinkService.instance?.triggerReconnectNow()
        refreshPermissionState()
        if (currentTabState.intValue == 2 && LinkState.unlocked.value) {
            startStatsPolling()
        }
        if (LinkState.pendingAuthNonce.value.isNotEmpty() && LinkState.biometricUnlockPromptSeq.value > 0L) {
            handler.post { handleBiometricPromptTrigger() }
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(statsRefreshRunnable)
        handler.removeCallbacks(mediaRefreshRunnable)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun observeStateFlows() {
        lifecycleScope.launch {
            LinkState.connected.collectLatest { ok ->
                if (ok && subRouteState.value == SubRoute.PAIR_CONNECT) {
                    subRouteState.value = if (!onboardingDoneState.value) {
                        SubRoute.SETUP_PERMS_THEME
                    } else {
                        SubRoute.NONE
                    }
                }
            }
        }
        lifecycleScope.launch {
            var lastBtAddr = ""
            LinkState.laptopBtAddress.collectLatest { addr ->
                if (addr != lastBtAddr) {
                    lastBtAddr = addr
                    refreshPermissionState()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.unlocked.collectLatest { unlocked ->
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
                        }
                    }
                    if (currentTabState.intValue == 3 && !LinkState.ptyOpen.value) {
                        openPtySession()
                    }
                    if (currentTabState.intValue == 2) {
                        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
                        startStatsPolling()
                    }
                    if (currentTabState.intValue == 4 && LinkState.omarchyMenuItems.value.isEmpty()) {
                        loadOmarchyMenu("root")
                    }
                } else {
                    handler.removeCallbacks(statsRefreshRunnable)
                    handler.removeCallbacks(mediaRefreshRunnable)
                }
            }
        }
        lifecycleScope.launch {
            LinkState.authError.collectLatest { err ->
                if (err.isNotBlank()) {
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_LONG).show()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.biometricUnlockPromptSeq.collectLatest { seq ->
                if (seq > 0L && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    handleBiometricPromptTrigger()
                }
            }
        }
        lifecycleScope.launch {
            LinkState.cameraApprovalSeq.collectLatest { seq ->
                if (seq > 0L &&
                    !LinkState.cameraAccessUnlocked.value &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                ) {
                    promptCameraBiometricApproval()
                }
            }
        }
    }

    private fun selectTab(idx: Int) {
        currentTabState.intValue = idx
        if (idx != 2) {
            handler.removeCallbacks(statsRefreshRunnable)
            handler.removeCallbacks(mediaRefreshRunnable)
        }
        if (idx == 0 && LinkState.unlocked.value) {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
        }
        if (idx == 2 && LinkState.unlocked.value) {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.commands_req"))
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "clipboard.history_req"))
            startStatsPolling()
        }
        if (idx == 3 && LinkState.unlocked.value) {
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "herdr.sessions_req"))
            if (!LinkState.ptyOpen.value) {
                openPtySession()
            }
        }
        if (idx == 4 && LinkState.unlocked.value && LinkState.omarchyMenuItems.value.isEmpty()) {
            loadOmarchyMenu("root")
        }
    }

    private fun startStatsPolling() {
        handler.removeCallbacks(statsRefreshRunnable)
        handler.postDelayed(statsRefreshRunnable, 2500)
        handler.removeCallbacks(mediaRefreshRunnable)
        val media = LinkState.mediaState.value
        val playing = media != null && media.optBoolean("valid", false) && media.optString("status").equals("Playing", true)
        if (playing) {
            handler.postDelayed(mediaRefreshRunnable, 1000)
        }
    }

    private fun currentHostKey(): String =
        LinkState.pairedFingerprint.value.ifBlank {
            LinkState.pairedHostName.value.ifBlank {
                LinkState.savedHostHint.value.ifBlank { "default" }
            }
        }

    private fun submitPasswordUnlock(pw: String, enrollBio: Boolean, alsoUnlockScreen: Boolean) {
        if (enrollBio && pw.isNotEmpty()) {
            LinkState.pendingBioEnrollPassword.value = pw
        } else {
            LinkState.pendingBioEnrollPassword.value = null
        }
        if (LinkState.unlocked.value && alsoUnlockScreen) {
            LinkService.instance?.unlockLaptopScreen(pw)
            showUnlockSheetState.value = false
        } else {
            LinkState.pendingPasswordTrust.set(true)
            LinkService.instance?.authenticateLaptop(pw, unlockScreen = alsoUnlockScreen)
        }
    }

    private var activeBiometricNonce = ""

    private fun handleBiometricPromptTrigger() {
        val purpose = LinkState.pendingAuthPurpose.value
        val nonce = LinkState.pendingAuthNonce.value
        val isCmdApproval = (purpose == "sudo" || purpose == "voice_agent") && nonce.isNotEmpty()
        if (isCmdApproval && nonce == activeBiometricNonce)
            return
        if (isCmdApproval && BiometricAuthHelper.isAvailable(this)) {
            activeBiometricNonce = nonce
            unlockWithFingerprint(alsoUnlockLaptopScreen = false)
            return
        }
        if (BiometricAuthHelper.isAvailable(this) &&
            BiometricAuthHelper.isEnrolledForHost(this, currentHostKey()) &&
            (LinkState.bioSessionTrusted.value ||
                BiometricAuthHelper.isPasswordVerifiedForHost(this, currentHostKey()))
        ) {
            unlockWithFingerprint(alsoUnlockLaptopScreen = true)
        } else {
            unlockDefaultScreenState.value = true
            showUnlockSheetState.value = true
        }
    }

    private fun unlockWithFingerprint(alsoUnlockLaptopScreen: Boolean) {
        if (!LinkState.connected.value) {
            Toast.makeText(this, "Connect to your Omarchy laptop first", Toast.LENGTH_SHORT).show()
            return
        }
        val pendingPurpose = LinkState.pendingAuthPurpose.value
        val pendingNonce = LinkState.pendingAuthNonce.value
        val pendingCmd = LinkState.pendingAuthCommand.value
        val isCmdApproval = (pendingPurpose == "sudo" || pendingPurpose == "voice_agent") && pendingNonce.isNotEmpty()
        if (isCmdApproval) {
            BiometricAuthHelper.verifyDeviceOwner(
                activity = this,
                title = "Approve Laptop Command",
                subtitle = if (pendingCmd.isNotBlank()) "Authorize: $pendingCmd" else "Verify with fingerprint to approve command",
                onResult = { ok, err ->
                    activeBiometricNonce = ""
                    LinkState.pendingAuthNonce.value = ""
                    try { getSystemService(android.app.NotificationManager::class.java).cancel(1002) } catch (_: Exception) {}
                    LinkService.instance?.sendPacket(
                        JSONObject()
                            .put("type", "auth.challenge_resp")
                            .put("nonce", pendingNonce)
                            .put("purpose", pendingPurpose)
                            .put("command", pendingCmd)
                            .put("ok", ok)
                            .put("error", err ?: "")
                    )
                    Toast.makeText(this, if (ok) "Command approved" else (err ?: "Denied"), Toast.LENGTH_SHORT).show()
                },
            )
            return
        }
        val key = currentHostKey()
        val trusted = LinkState.bioSessionTrusted.value || BiometricAuthHelper.isPasswordVerifiedForHost(this, key)
        if (!trusted) {
            Toast.makeText(this, "Unlock once with your laptop password first to enable fingerprint", Toast.LENGTH_LONG).show()
            unlockDefaultScreenState.value = alsoUnlockLaptopScreen
            showUnlockSheetState.value = true
            return
        }
        BiometricAuthHelper.decryptPassword(
            activity = this,
            hostKey = key,
            title = if (alsoUnlockLaptopScreen) "Unlock Laptop Screen" else "Unlock Omalexy Remote",
            subtitle = "Use your phone fingerprint to verify your laptop account",
            onResult = { pw, err ->
                if (pw != null) {
                    if (pendingNonce.isNotEmpty()) {
                        LinkState.pendingAuthNonce.value = ""
                        LinkService.instance?.sendPacket(
                            JSONObject()
                                .put("type", "auth.challenge_resp")
                                .put("nonce", pendingNonce)
                                .put("purpose", pendingPurpose)
                                .put("ok", true)
                        )
                    }
                    if (LinkState.unlocked.value && alsoUnlockLaptopScreen) {
                        LinkService.instance?.unlockLaptopScreen(pw)
                        Toast.makeText(this, "Unlocking laptop screen...", Toast.LENGTH_SHORT).show()
                        handler.postDelayed({
                            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
                        }, 650)
                    } else {
                        LinkService.instance?.authenticateLaptop(pw, unlockScreen = alsoUnlockLaptopScreen)
                    }
                    showUnlockSheetState.value = false
                } else {
                    if (pendingNonce.isNotEmpty()) {
                        LinkState.pendingAuthNonce.value = ""
                        LinkService.instance?.sendPacket(
                            JSONObject()
                                .put("type", "auth.challenge_resp")
                                .put("nonce", pendingNonce)
                                .put("purpose", pendingPurpose)
                                .put("ok", false)
                                .put("error", err ?: "Cancelled")
                        )
                    }
                    if (!err.isNullOrBlank() && err != "Cancelled") {
                        Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
    }

    private fun promptCameraBiometricApproval() {
        val host = LinkState.pairedHostName.value.ifBlank { "Omarchy Laptop" }
        BiometricAuthHelper.verifyDeviceOwner(
            activity = this,
            title = "Allow $host Webcam Access",
            subtitle = "Verify with phone fingerprint or PIN to stream your camera",
            onResult = { ok, err ->
                if (ok) {
                    LinkService.instance?.approveCameraFromPhone()
                    Toast.makeText(this, "Phone webcam streaming approved", Toast.LENGTH_SHORT).show()
                } else {
                    val reason = err?.takeIf { it.isNotBlank() } ?: "Webcam verification cancelled"
                    LinkService.instance?.notifyCameraApprovalDenied(reason)
                    if (reason != "Cancelled") {
                        Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    private fun requestQrScan() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchQrScanner()
        } else {
            cameraPermForQrLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchQrScanner() {
        val opts = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan Pair QR or Web/APK QR on Omalexy")
            setOrientationLocked(false)
            setBeepEnabled(true)
            setCameraId(0)
        }
        qrLauncher.launch(opts)
    }

    private fun handleScannedText(raw: String) {
        val trimmed = raw.trim()
        val uri = Uri.parse(trimmed)
        if (uri.scheme == "omalexy" && uri.host == "pair") {
            handlePairUri(uri)
            return
        }
        if ((uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrEmpty()) {
            val host = uri.host.orEmpty()
            manualIpState.value = host
            manualPortState.value = "45921"
            LinkState.statusText.value = "Reading laptop info from $host..."
            LinkService.instance?.fetchHttpInfo(trimmed) { info ->
                if (info != null) {
                    val tlsP = info.optInt("tlsPort", 45921)
                    manualPortState.value = tlsP.toString()
                    LinkState.statusText.value = "Found ${info.optString("host", host)} — enter the 6-digit code or scan the left Pair QR"
                } else {
                    LinkState.statusText.value = "Filled IP $host — enter the 6-digit code"
                }
            }
            return
        }
        Toast.makeText(this, "Unrecognized QR code: $trimmed", Toast.LENGTH_SHORT).show()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val openTab = intent.getIntExtra(LinkService.EXTRA_OPEN_TAB, -1)
        if (openTab in 0..4) {
            intent.removeExtra(LinkService.EXTRA_OPEN_TAB)
            subRouteState.value = SubRoute.NONE
            selectTab(openTab)
        }
        if (intent.getBooleanExtra(LinkService.EXTRA_APPROVE_CAMERA, false)) {
            intent.removeExtra(LinkService.EXTRA_APPROVE_CAMERA)
            handler.post { promptCameraBiometricApproval() }
            return
        }
        if (intent.getBooleanExtra(LinkService.EXTRA_TRIGGER_BIO, false)) {
            intent.removeExtra(LinkService.EXTRA_TRIGGER_BIO)
            handler.post { handleBiometricPromptTrigger() }
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            val data = intent.data
            intent.data = null
            intent.action = null
            data?.let { handlePairUri(it, fromExternalIntent = true) }
        } else if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri != null) {
                if (isAllowedShareUri(uri)) {
                    LinkService.instance?.sendUriFiles(listOf(uri))
                } else {
                    Toast.makeText(this, "Blocked unsupported file URI", Toast.LENGTH_SHORT).show()
                }
            } else {
                val txt = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!txt.isNullOrEmpty()) {
                    val trimmed = txt.trim()
                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
                        LinkService.instance?.sendPacket(
                            JSONObject()
                                .put("type", "handoff.url")
                                .put("url", trimmed)
                                .put("title", subject)
                        )
                    }
                    LinkService.instance?.sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
                    Toast.makeText(this, "Sent shared text to laptop", Toast.LENGTH_SHORT).show()
                }
            }
        } else if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            val allowed = uris?.filter { isAllowedShareUri(it) }.orEmpty()
            if (allowed.isNotEmpty()) {
                LinkService.instance?.sendUriFiles(allowed)
            } else if (!uris.isNullOrEmpty()) {
                Toast.makeText(this, "Blocked unsupported file URI", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isAllowedShareUri(uri: Uri): Boolean {
        val scheme = uri.scheme.orEmpty()
        val authority = uri.authority.orEmpty()
        return !scheme.equals("file", ignoreCase = true) &&
            !authority.equals("$packageName.fileprovider", ignoreCase = true)
    }

    private fun handlePairUri(uri: Uri, fromExternalIntent: Boolean = false) {
        if (uri.scheme != "omalexy" || uri.host != "pair") return
        val ip = uri.getQueryParameter("ip").orEmpty().trim()
        val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 45921
        val code = uri.getQueryParameter("code").orEmpty().trim()
        val fp = uri.getQueryParameter("fp").orEmpty().trim()
        if (ip.isEmpty() || port !in 1..65535) {
            Toast.makeText(this, "Invalid pairing link", Toast.LENGTH_SHORT).show()
            return
        }
        if (fromExternalIntent && fp.isEmpty() && code.isEmpty()) {
            Toast.makeText(this, "Pairing link missing fingerprint and code", Toast.LENGTH_SHORT).show()
            return
        }
        val connect = {
            manualIpState.value = ip
            manualPortState.value = port.toString()
            manualCodeState.value = code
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
        if (!fromExternalIntent) {
            connect()
            return
        }
        val fpLine = if (fp.isNotEmpty()) {
            "Fingerprint:\n${fp.chunked(8).joinToString(" ")}"
        } else {
            "WARNING: No certificate fingerprint pinned!"
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Pair with Laptop?")
            .setMessage("Host: $ip:$port\n$fpLine\nPairing code: ${if (code.isNotEmpty()) "included" else "none"}")
            .setPositiveButton("Pair") { _, _ -> connect() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pushCurrentPhoneClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (txt.isNotEmpty()) {
            LinkService.instance?.sendPacket(JSONObject().put("type", "clipboard.push").put("text", txt))
            Toast.makeText(this, "Sent clipboard to laptop", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Phone clipboard is empty", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleLiveScreen(start: Boolean) {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "screen.stream")
                .put("active", start)
                .put("monitor", selectedMonitorState.value)
                .put("scale", liveScale)
                .put("quality", liveQuality)
                .put("fps", liveFpsState.intValue)
        )
    }

    private fun sendKeyWithModifiers(keyName: String) {
        val mods = activeModifiers.toList()
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "input.key")
                .put("key", keyName)
                .put("modifiers", JSONArray(mods))
        )
        activeModifiers.clear()
    }

    private fun openPtySession(
        mode: String = LinkState.ptyMode.value.ifBlank { "auto" },
        herdrSession: String = LinkState.ptyHerdrSession.value,
    ) {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "pty.open")
                .put("sessionId", "device")
                .put("cols", terminalCols)
                .put("rows", terminalRows)
                .put("mode", mode)
                .put("herdrSession", herdrSession)
        )
    }

    private fun resizePtySession(cols: Int, rows: Int) {
        val c = cols.coerceIn(20, 400)
        val r = rows.coerceIn(5, 200)
        if (c == terminalCols && r == terminalRows) return
        terminalCols = c
        terminalRows = r
        if (LinkState.ptyOpen.value) {
            LinkService.instance?.sendPrivilegedPacket(
                JSONObject()
                    .put("type", "pty.resize")
                    .put("sessionId", "device")
                    .put("cols", c)
                    .put("rows", r)
            )
        }
    }

    private fun sendPtyBytes(bytes: ByteArray, sessionId: String) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "pty.input").put("sessionId", sessionId).put("dataBase64", b64)
        )
    }

    private fun loadOmarchyMenu(parent: String, query: String = "") {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject().put("type", "omarchy.menu_list").put("parent", parent).put("query", query)
        )
    }

    private fun sendQuickToggle(id: String) {
        LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.quick_toggle").put("id", id))
        handler.postDelayed({
            LinkService.instance?.sendPrivilegedPacket(JSONObject().put("type", "system.stats_req"))
        }, if (id == "nightlight") 500 else 180)
    }

    private fun sendMidi(kind: String, d1: Int, d2: Int) {
        LinkService.instance?.sendPrivilegedPacket(
            JSONObject()
                .put("type", "midi.event")
                .put("kind", kind)
                .put("channel", midiChannelState.intValue)
                .put("data1", d1)
                .put("data2", d2)
        )
    }

    private fun startFocusTimer(seconds: Int, label: String) {
        handler.removeCallbacks(focusTickRunnable)
        focusTotalSecState.intValue = seconds
        focusRemainingSecState.intValue = seconds
        focusModeLabelState.value = label
        focusRunningState.value = true
        if (label == "Focus" && focusAutoDndState.value && LinkState.laptopStats.value?.optBoolean("dnd", false) != true) {
            sendQuickToggle("dnd")
        }
        handler.postDelayed(focusTickRunnable, 1000)
    }

    private fun stopFocusTimer() {
        handler.removeCallbacks(focusTickRunnable)
        focusRunningState.value = false
        focusTotalSecState.intValue = 25 * 60
        focusRemainingSecState.intValue = 25 * 60
        focusModeLabelState.value = "Focus"
    }

    private fun refreshPermissionState() {
        val canAnswer = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val canCall = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val hasPhoneState = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val hasCallLog = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val phoneOk = canAnswer && canCall && hasPhoneState && hasCallLog && hasContacts

        val notifOk = OmalexyNotificationListener.isListenerConnected ||
            Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
                ?.contains(packageName) == true

        val btPermOk = PhoneHelpers.hasBluetoothConnectPermission(this)
        val btAddr = LinkState.laptopBtAddress.value
        val btReady = btPermOk && (btAddr.isBlank() || PhoneHelpers.isBluetoothBonded(this, btAddr))

        val storageOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

        permState.value = PermissionStatusState(
            notificationSync = notifOk,
            callAndCallerId = phoneOk,
            bluetoothAudio = btReady,
            fullFileAccess = storageOk,
        )
    }

    private fun requestCallPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    private fun requestBluetoothAudio() {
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

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else {
                Toast.makeText(this, "Storage permission already granted", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun requestMissingPermissions() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.CALL_PHONE,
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

    @Composable
    private fun ControlStatsHost(content: @Composable (List<String>) -> Unit) {
        val statsState = LinkState.laptopStats.collectAsState()
        val monitors by remember {
            derivedStateOf {
                val list = mutableListOf<String>()
                val arr = statsState.value?.optJSONArray("monitors")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i)?.optString("name").orEmpty()
                        if (m.isNotBlank()) list.add(m)
                    }
                }
                list
            }
        }
        content(monitors)
    }

    @Composable
    private fun RemoteStatsHost(content: @Composable (JSONObject?, JSONObject?) -> Unit) {
        val statsState = LinkState.laptopStats.collectAsState()
        val mediaState = LinkState.mediaState.collectAsState()
        content(statsState.value, mediaState.value)
    }

    @Composable
    private fun OmarchyTermSheetHost(
        title: String,
        onSendInput: (String) -> Unit,
        onSendCtrlC: () -> Unit,
        onClose: () -> Unit,
    ) {
        val termLinesState = LinkState.omarchyTermLines.collectAsState()
        val termFinishedState = LinkState.omarchyTermFinished.collectAsState()
        val termSeqState = LinkState.omarchyTermSeq.collectAsState()
        val termFinalOutput = if (termFinishedState.value) {
            LinkState.omarchyTermOutput.collectAsState().value
        } else {
            ""
        }
        OmarchyLiveOutputSheet(
            title = title,
            output = { termFinalOutput },
            lines = { termLinesState.value },
            isFinished = { termFinishedState.value },
            outputSeq = { termSeqState.value },
            onSendInput = onSendInput,
            onSendCtrlC = onSendCtrlC,
            onClose = onClose,
        )
    }
}
