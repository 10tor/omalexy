package com.omalexy.companion.ui

import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R
import com.omalexy.companion.TouchpadView
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ControlScreen(
    monitors: List<String>,
    selectedMonitor: String,
    onSelectMonitor: (String) -> Unit,
    liveFps: Int,
    onSelectFps: (Int) -> Unit,
    liveQualityIndex: Int,
    onSelectQualityIndex: (Int) -> Unit,
    touchClickEnabled: Boolean,
    onToggleTouchClick: () -> Unit,
    liveScreenActive: Boolean,
    liveScreenError: String,
    liveScreenBitmapState: State<Bitmap?>,
    onToggleLiveScreen: () -> Unit,
    onScreenTap: (normX: Double, normY: Double, button: String, moveOnly: Boolean) -> Unit,
    onTouchpadMove: (Float, Float) -> Unit,
    onTouchpadScroll: (Float, Float) -> Unit,
    onMouseClick: (String) -> Unit,
    activeModifiers: Set<String>,
    onToggleModifier: (String) -> Unit,
    onSendKey: (key: String, modifiers: List<String>?) -> Unit,
    onSendText: (String) -> Unit,
    liveTypeEnabled: Boolean,
    onToggleLiveType: () -> Unit,
    onOpenFullscreen: () -> Unit,
    watchConnected: Boolean = false,
    watchName: String = "",
    watchBattery: Int = -1,
    watchBridgeEnabled: Boolean = true,
    watchScreenActive: Boolean = false,
    watchScreenBitmapState: State<Bitmap?>? = null,
    watchScreenError: String = "",
    onToggleWatchScreen: () -> Unit = {},
    onWatchTap: (Double, Double) -> Unit = { _, _ -> },
    onWatchSwipe: (Double, Double, Double, Double) -> Unit = { _, _, _, _ -> },
    onWatchAction: (String) -> Unit = {},
    onWatchText: (String) -> Unit = {},
    onToggleWatchBridge: () -> Unit = {},
    onRingWatch: () -> Unit = {},
    onTriggerWatchVoice: (Boolean) -> Unit = {},
    onProvisionWatchBle: (ssid: String, psk: String, ip: String, code: String, pw: String, onStatus: (String) -> Unit) -> Unit = { _, _, _, _, _, _ -> },
) {
    val p = LocalOmalexyPalette.current
    val resolvedPalette = remember(p) { p.toResolvedPalette() }
    val hasWatchFrame by remember(watchScreenBitmapState) {
        derivedStateOf { watchScreenBitmapState?.value != null }
    }
    val qualityShortNames = listOf("Eco", "Med", "Sharp", "Ultra")
    val qualityFullNames = listOf("Data Saver (35%)", "Balanced (45%)", "Sharp (65%)", "Ultra (85%)")
    var showStreamSettingsSheet by remember { mutableStateOf(false) }
    var keyboardVisible by remember { mutableStateOf(false) }
    var wirelessText by remember { mutableStateOf("") }
    var liveSnapshot by remember { mutableStateOf("") }
    var watchText by remember { mutableStateOf("") }
    var showBleSetup by remember { mutableStateOf(false) }
    var bleSsid by remember { mutableStateOf("") }
    var blePsk by remember { mutableStateOf("") }
    var bleIp by remember { mutableStateOf("") }
    var bleCode by remember { mutableStateOf("") }
    var blePw by remember { mutableStateOf("") }
    var bleStatus by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 104.dp),
    ) {
        // Minimal Top Header & Monitor Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (monitors.isEmpty()) {
                    CompactChip(
                        text = "All",
                        selected = selectedMonitor.isEmpty(),
                        onClick = { onSelectMonitor("") },
                    )
                } else {
                    CompactChip(
                        text = "All",
                        selected = selectedMonitor.isEmpty(),
                        onClick = { onSelectMonitor("") },
                    )
                    monitors.forEach { mon ->
                        CompactChip(
                            text = mon,
                            selected = selectedMonitor == mon,
                            onClick = { onSelectMonitor(mon) },
                        )
                    }
                }
                CompactChip(
                    text = "$liveFps FPS · ${qualityShortNames.getOrElse(liveQualityIndex) { "Med" }}",
                    selected = false,
                    onClick = { showStreamSettingsSheet = true },
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(start = 8.dp),
            ) {
                CompactChip(
                    text = "Touch-Click",
                    selected = touchClickEnabled,
                    accentSoft = true,
                    onClick = onToggleTouchClick,
                )
                IconButton(
                    onClick = onOpenFullscreen,
                    modifier = Modifier.size(34.dp),
                ) {
                    PhIcon(
                        resId = R.drawable.ic_ph_arrows_out_simple,
                        contentDescription = "Fullscreen stream",
                        tint = p.body,
                        size = 18.dp,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 16:10 Live Laptop Screen Preview
            var screenSize by remember { mutableStateOf(IntSize.Zero) }
            var downX by remember { mutableStateOf(0f) }
            var downY by remember { mutableStateOf(0f) }
            var downMs by remember { mutableStateOf(0L) }
            var lastMoveSendMs by remember { mutableStateOf(0L) }
            var lastMoveNx by remember { mutableStateOf(0.0) }
            var lastMoveNy by remember { mutableStateOf(0.0) }
            var hasPendingMove by remember { mutableStateOf(false) }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(OmalexyShapes.lg)
                    .background(p.canvas)
                    .border(1.dp, p.divider, OmalexyShapes.lg),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { screenSize = it }
                        .pointerInteropFilter { ev ->
                            if (!touchClickEnabled || screenSize.width <= 0 || screenSize.height <= 0) {
                                return@pointerInteropFilter false
                            }
                            val nx = (ev.x / screenSize.width.toFloat()).coerceIn(0f, 1f).toDouble()
                            val ny = (ev.y / screenSize.height.toFloat()).coerceIn(0f, 1f).toDouble()
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = ev.x
                                    downY = ev.y
                                    downMs = System.currentTimeMillis()
                                    lastMoveSendMs = 0L
                                    hasPendingMove = false
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (abs(ev.x - downX) + abs(ev.y - downY) > 16f) {
                                        val now = android.os.SystemClock.uptimeMillis()
                                        if (now - lastMoveSendMs >= 16L) {
                                            lastMoveSendMs = now
                                            hasPendingMove = false
                                            onScreenTap(nx, ny, "left", true)
                                        } else {
                                            lastMoveNx = nx
                                            lastMoveNy = ny
                                            hasPendingMove = true
                                        }
                                    }
                                }
                                MotionEvent.ACTION_UP -> {
                                    val elapsed = System.currentTimeMillis() - downMs
                                    val moved = abs(ev.x - downX) + abs(ev.y - downY)
                                    if (moved < 24f) {
                                        val btn = if (elapsed >= 450) "right" else "left"
                                        onScreenTap(nx, ny, btn, false)
                                    } else if (hasPendingMove) {
                                        onScreenTap(lastMoveNx, lastMoveNy, "left", true)
                                    }
                                    hasPendingMove = false
                                }
                            }
                            true
                        },
                ) {
                    LiveScreenPreview(
                        bitmapState = liveScreenBitmapState,
                        contentDescription = "Live Laptop Screen",
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            PhIcon(R.drawable.ic_ph_laptop, tint = p.mute, size = 32.dp)
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (liveScreenActive) "Waiting for frame..." else liveScreenError.ifBlank { "Live screen stream paused" },
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.mute,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                // Bottom Overlay Status + Streaming Pill (kept outside touch-click pointerInteropFilter)
                val overlayTapSink = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(p.canvasSoft.copy(alpha = 0.65f))
                        .clickable(
                            interactionSource = overlayTapSink,
                            indication = null,
                            onClick = {},
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    MonoEyebrow(
                        text = if (liveScreenActive) "LIVE STREAM · ${selectedMonitor.ifBlank { "ALL" }}" else "STREAM PAUSED",
                        color = p.body,
                    )
                    PillButton(
                        text = if (liveScreenActive) "Streaming" else "Start Stream",
                        iconRes = if (liveScreenActive) R.drawable.ic_ph_pause else R.drawable.ic_ph_play,
                        role = if (liveScreenActive) PillRole.PRIMARY else PillRole.TONAL,
                        onClick = onToggleLiveScreen,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Wireless Touchpad Area (keeping edge inset padding for back-gesture safety)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OmalexyShapes.lg)
                    .background(p.canvas)
                    .border(1.dp, p.divider, OmalexyShapes.lg),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(196.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    AndroidView(
                        factory = { ctx ->
                            TouchpadView(ctx).apply {
                                applyPalette(resolvedPalette)
                                onMove = onTouchpadMove
                                onScroll = onTouchpadScroll
                                onClick = onMouseClick
                            }
                        },
                        update = { view ->
                            view.applyPalette(resolvedPalette)
                            view.onMove = onTouchpadMove
                            view.onScroll = onTouchpadScroll
                            view.onClick = onMouseClick
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                HairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable { onMouseClick("left") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Left Click", style = OmalexyTypographyTokens.buttonSm, color = p.body)
                    }
                    VerticalDivider(thickness = 1.dp, color = p.divider)
                    Box(
                        modifier = Modifier
                            .weight(0.7f)
                            .fillMaxSize()
                            .clickable { onMouseClick("middle") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Middle", style = OmalexyTypographyTokens.buttonSm, color = p.mute)
                    }
                    VerticalDivider(thickness = 1.dp, color = p.divider)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable { onMouseClick("right") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Right Click", style = OmalexyTypographyTokens.buttonSm, color = p.body)
                    }
                }
            }

            // Compact Keyboard Toggle & Expandable Modifier / QWERTY Drawer
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(OmalexyShapes.pill)
                            .background(if (keyboardVisible) p.primary else p.tonal)
                            .clickable { keyboardVisible = !keyboardVisible }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PhIcon(
                            resId = R.drawable.ic_ph_keyboard,
                            tint = if (keyboardVisible) p.onPrimary else p.ink,
                            size = 16.dp,
                        )
                        Text(
                            text = if (keyboardVisible) "Hide Keyboard" else "Keyboard",
                            style = OmalexyTypographyTokens.buttonSm,
                            color = if (keyboardVisible) p.onPrimary else p.ink,
                        )
                    }
                    MonoEyebrow(
                        text = if (activeModifiers.isEmpty()) "MODIFIERS READY" else activeModifiers.joinToString("+"),
                        color = if (activeModifiers.isEmpty()) p.mute else p.link,
                    )
                }

                // Always-handy modifier & nav chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("ctrl" to "Ctrl", "alt" to "Alt", "super" to "Super", "shift" to "Shift").forEach { (id, label) ->
                        val active = activeModifiers.contains(id)
                        Box(
                            modifier = Modifier
                                .clip(OmalexyShapes.sm)
                                .background(if (active) p.primary else p.tonal)
                                .clickable { onToggleModifier(id) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                style = OmalexyTypographyTokens.captionMono,
                                color = if (active) p.onPrimary else p.ink,
                            )
                        }
                    }
                    listOf("Esc" to "escape", "Tab" to "tab", "←" to "left", "↑" to "up", "↓" to "down", "→" to "right").forEach { (label, keyName) ->
                        Box(
                            modifier = Modifier
                                .clip(OmalexyShapes.sm)
                                .background(p.tonal)
                                .clickable { onSendKey(keyName, null) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(label, style = OmalexyTypographyTokens.captionMono, color = p.body)
                        }
                    }
                }

                AnimatedVisibility(visible = keyboardVisible) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HairlineDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MonoInputBox(
                                value = wirelessText,
                                onValueChange = { cur ->
                                    if (liveTypeEnabled) {
                                        val prev = liveSnapshot
                                        var k = 0
                                        while (k < prev.length && k < cur.length && prev[k] == cur[k]) k++
                                        val deletes = prev.length - k
                                        repeat(deletes) { onSendKey("backspace", emptyList()) }
                                        val added = cur.substring(k)
                                        if (added.isNotEmpty()) {
                                            if (activeModifiers.isEmpty()) onSendText(added)
                                            else added.forEach { ch -> onSendKey(ch.toString(), null) }
                                        }
                                        if (cur.length > 80) {
                                            wirelessText = ""
                                            liveSnapshot = ""
                                        } else {
                                            wirelessText = cur
                                            liveSnapshot = cur
                                        }
                                    } else {
                                        wirelessText = cur
                                    }
                                },
                                placeholder = if (liveTypeEnabled) "Live typing to laptop..." else "Type text to send...",
                                modifier = Modifier.weight(1f),
                            )
                            CompactChip(
                                text = if (liveTypeEnabled) "Live: ON" else "Live",
                                selected = liveTypeEnabled,
                                onClick = {
                                    liveSnapshot = ""
                                    wirelessText = ""
                                    onToggleLiveType()
                                },
                            )
                            PillButton(
                                text = "Send",
                                role = PillRole.PRIMARY,
                                onClick = {
                                    if (wirelessText.isNotEmpty()) {
                                        onSendText(wirelessText)
                                        wirelessText = ""
                                        liveSnapshot = ""
                                    }
                                },
                            )
                        }

                        // Fn & shortcut bar
                        val fnKeys = remember {
                            listOf(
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
                                "PrtSc" to ("print" to emptyList()),
                                "Super+Space" to ("space" to listOf("super")),
                                "Alt+Tab" to ("tab" to listOf("alt")),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            fnKeys.forEach { (cap, spec) ->
                                Box(
                                    modifier = Modifier
                                        .clip(OmalexyShapes.xs)
                                        .background(p.tonal)
                                        .clickable {
                                            if (spec.second.isNotEmpty()) onSendKey(spec.first, spec.second)
                                            else onSendKey(spec.first, null)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(cap, style = OmalexyTypographyTokens.captionMono, color = p.ink)
                                }
                            }
                        }

                        // Compact QWERTY rows
                        val qwertyRows = remember {
                            listOf(
                                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "=").map { Triple(it, it, 1f) },
                                listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").map { Triple(it, it.lowercase(), 1f) },
                                listOf("A", "S", "D", "F", "G", "H", "J", "K", "L", ";", "'").map { Triple(it, it.lowercase(), 1f) },
                                listOf("Z", "X", "C", "V", "B", "N", "M", ",", ".", "/").map { Triple(it, it.lowercase(), 1f) } +
                                    listOf(Triple("⌫", "backspace", 1.4f)),
                                listOf(
                                    Triple("C+C", "ctrl_c", 1.2f),
                                    Triple("C+V", "ctrl_v", 1.2f),
                                    Triple("Space", "space", 2.8f),
                                    Triple("↵", "enter", 1.4f),
                                ),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            qwertyRows.forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    row.forEach { (cap, keyName, weight) ->
                                        val isEnter = keyName == "enter"
                                        Box(
                                            modifier = Modifier
                                                .weight(weight)
                                                .height(38.dp)
                                                .clip(OmalexyShapes.xs)
                                                .background(if (isEnter) p.primary else p.tonal)
                                                .clickable {
                                                    when (keyName) {
                                                        "ctrl_c" -> onSendKey("c", listOf("ctrl"))
                                                        "ctrl_v" -> onSendKey("v", listOf("ctrl"))
                                                        else -> {
                                                            if (activeModifiers.isEmpty() && keyName.length == 1) {
                                                                onSendText(keyName)
                                                            } else {
                                                                onSendKey(keyName, null)
                                                            }
                                                        }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = cap,
                                                style = OmalexyTypographyTokens.captionMono,
                                                color = if (isEnter) p.onPrimary else p.ink,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (watchConnected) {
                HairlineDivider(modifier = Modifier.padding(top = 8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            MonoEyebrow("WATCH DISPLAY & BRIDGE", color = p.mute)
                            Text(
                                text = "${watchName.ifBlank { "Watch" }} · ${if (watchBattery >= 0) "$watchBattery%" else "—"} · BT ${if (watchBridgeEnabled) "ON" else "OFF"}",
                                style = OmalexyTypographyTokens.bodySm,
                                color = p.body,
                            )
                        }
                        CompactChip(
                            text = if (watchScreenActive) "Stop Watch" else "View Watch",
                            selected = watchScreenActive,
                            onClick = onToggleWatchScreen,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CompactChip(
                            text = if (watchBridgeEnabled) "BT Keys: ON" else "BT Keys: OFF",
                            selected = watchBridgeEnabled,
                            onClick = onToggleWatchBridge,
                        )
                        CompactChip(text = "Back", selected = false, onClick = { onWatchAction("back") })
                        CompactChip(text = "Home", selected = false, onClick = { onWatchAction("home") })
                        CompactChip(text = "Recents", selected = false, onClick = { onWatchAction("recents") })
                        CompactChip(text = "Wake", selected = false, onClick = { onWatchAction("wake") })
                        CompactChip(text = "Ring", selected = false, onClick = onRingWatch)
                        CompactChip(text = "Ask AI (Mic)", selected = false, onClick = { onTriggerWatchVoice(false) })
                        CompactChip(text = "Enroll Voice", selected = false, onClick = { onTriggerWatchVoice(true) })
                    }

                    if (watchScreenError.isNotEmpty()) {
                        Text(
                            text = watchScreenError,
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.error,
                        )
                    }

                    if (watchScreenActive || hasWatchFrame) {
                        var watchImgSize by remember { mutableStateOf(IntSize.Zero) }
                        var downX by remember { mutableStateOf(0.5) }
                        var downY by remember { mutableStateOf(0.5) }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(300.dp)
                                .clip(OmalexyShapes.md)
                                .background(Color.Black)
                                .border(1.dp, p.hairline, OmalexyShapes.md),
                            contentAlignment = Alignment.Center,
                        ) {
                            WatchScreenPreview(
                                bitmapState = watchScreenBitmapState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onSizeChanged { watchImgSize = it }
                                    .pointerInteropFilter { ev ->
                                        val w = watchImgSize.width.coerceAtLeast(1)
                                        val h = watchImgSize.height.coerceAtLeast(1)
                                        val nx = (ev.x / w).toDouble().coerceIn(0.0, 1.0)
                                        val ny = (ev.y / h).toDouble().coerceIn(0.0, 1.0)
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN -> {
                                                downX = nx
                                                downY = ny
                                                true
                                            }
                                            MotionEvent.ACTION_UP -> {
                                                val dx = (nx - downX) * w
                                                val dy = (ny - downY) * h
                                                if (kotlin.math.hypot(dx, dy) >= 24.0) {
                                                    onWatchSwipe(downX, downY, nx, ny)
                                                } else {
                                                    onWatchTap(nx, ny)
                                                }
                                                true
                                            }
                                            else -> false
                                        }
                                    },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MonoInputBox(
                            value = watchText,
                            onValueChange = { watchText = it },
                            placeholder = "Type text into watch...",
                            modifier = Modifier.weight(1f),
                        )
                        PillButton(
                            text = "Send",
                            role = PillRole.PRIMARY,
                            onClick = {
                                if (watchText.isNotEmpty()) {
                                    onWatchText(watchText)
                                    watchText = ""
                                }
                            },
                        )
                    }
                }
            }

            HairlineDivider(modifier = Modifier.padding(top = 8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoEyebrow("WATCH BLE PROVISIONING", color = p.mute)
                    CompactChip(
                        text = if (showBleSetup) "Hide" else "Setup New Wi-Fi / PC",
                        selected = showBleSetup,
                        onClick = { showBleSetup = !showBleSetup },
                    )
                }
                if (showBleSetup) {
                    MonoInputBox(value = bleSsid, onValueChange = { bleSsid = it }, placeholder = "Wi-Fi SSID (optional)", modifier = Modifier.fillMaxWidth())
                    MonoInputBox(
                        value = blePsk,
                        onValueChange = { blePsk = it },
                        placeholder = "Wi-Fi Password",
                        modifier = Modifier.fillMaxWidth(),
                        keyboardType = KeyboardType.Password,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    MonoInputBox(value = bleIp, onValueChange = { bleIp = it }, placeholder = "Laptop IP (e.g. 192.168.1.16)", modifier = Modifier.fillMaxWidth())
                    MonoInputBox(value = bleCode, onValueChange = { bleCode = it }, placeholder = "6-digit Pairing Code", modifier = Modifier.fillMaxWidth())
                    MonoInputBox(
                        value = blePw,
                        onValueChange = { blePw = it },
                        placeholder = "Laptop Password (1-time unlock, optional)",
                        modifier = Modifier.fillMaxWidth(),
                        keyboardType = KeyboardType.Password,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (bleStatus.isNotEmpty()) {
                        Text(text = bleStatus, style = OmalexyTypographyTokens.bodySm, color = p.link)
                    }
                    PillButton(
                        text = "Send Setup to Watch over BLE",
                        role = PillRole.PRIMARY,
                        onClick = {
                            onProvisionWatchBle(bleSsid, blePsk, bleIp, bleCode, blePw) { msg ->
                                bleStatus = msg
                            }
                        },
                    )
                }
            }
        }
    }

    if (showStreamSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showStreamSettingsSheet = false },
            containerColor = p.canvas,
            contentColor = p.ink,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MonoEyebrow("FRAME RATE", color = p.mute)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(5, 10, 15, 24, 30, 45, 60).forEach { fps ->
                        CompactChip(
                            text = "$fps FPS",
                            selected = liveFps == fps,
                            onClick = { onSelectFps(fps) },
                        )
                    }
                }

                MonoEyebrow("QUALITY PRESET", color = p.mute)
                Column {
                    qualityFullNames.forEachIndexed { idx, label ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectQualityIndex(idx)
                                    showStreamSettingsSheet = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = label,
                                style = if (liveQualityIndex == idx) OmalexyTypographyTokens.bodyMdStrong else OmalexyTypographyTokens.bodyMd,
                                color = if (liveQualityIndex == idx) p.ink else p.body,
                            )
                            if (liveQualityIndex == idx) {
                                PhIcon(R.drawable.ic_ph_check, tint = p.link, size = 16.dp)
                            }
                        }
                        HairlineDivider()
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ControlLandscapeHudDialog(
    selectedMonitor: String,
    liveFps: Int,
    touchClickEnabled: Boolean,
    onToggleTouchClick: () -> Unit,
    overlayEnabled: Boolean,
    onToggleOverlay: () -> Unit,
    liveScreenBitmapState: State<Bitmap?>,
    activeModifiers: Set<String>,
    onToggleModifier: (String) -> Unit,
    onScreenTap: (normX: Double, normY: Double, button: String, moveOnly: Boolean) -> Unit,
    onTouchpadMove: (Float, Float) -> Unit,
    onMouseClick: (String) -> Unit,
    onScroll: (Double) -> Unit,
    onVolumeDelta: (Int) -> Unit,
    onMediaPlayPause: () -> Unit,
    onSendKey: (key: String, modifiers: List<String>?) -> Unit,
    onSendText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    var padMode by remember { mutableStateOf(false) }
    var keysVisible by remember { mutableStateOf(false) }
    var inlineText by remember { mutableStateOf("") }
    var screenSize by remember { mutableStateOf(IntSize.Zero) }
    var downX by remember { mutableStateOf(0f) }
    var downY by remember { mutableStateOf(0f) }
    var prevX by remember { mutableStateOf(0f) }
    var prevY by remember { mutableStateOf(0f) }
    var downMs by remember { mutableStateOf(0L) }
    var lastMoveSendMs by remember { mutableStateOf(0L) }
    var pendingDx by remember { mutableStateOf(0f) }
    var pendingDy by remember { mutableStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .imePadding(),
        ) {
            // Full-bleed Live Screen
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { screenSize = it }
                    .pointerInteropFilter { ev ->
                        if (!touchClickEnabled || screenSize.width <= 0 || screenSize.height <= 0) {
                            return@pointerInteropFilter false
                        }
                        val nx = (ev.x / screenSize.width.toFloat()).coerceIn(0f, 1f).toDouble()
                        val ny = (ev.y / screenSize.height.toFloat()).coerceIn(0f, 1f).toDouble()
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downX = ev.x
                                downY = ev.y
                                prevX = ev.x
                                prevY = ev.y
                                downMs = System.currentTimeMillis()
                                lastMoveSendMs = 0L
                                pendingDx = 0f
                                pendingDy = 0f
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val now = android.os.SystemClock.uptimeMillis()
                                if (padMode) {
                                    pendingDx += (ev.x - prevX) * 1.4f
                                    pendingDy += (ev.y - prevY) * 1.4f
                                    prevX = ev.x
                                    prevY = ev.y
                                    if (now - lastMoveSendMs >= 16L && (abs(pendingDx) > 0.4f || abs(pendingDy) > 0.4f)) {
                                        lastMoveSendMs = now
                                        onTouchpadMove(pendingDx, pendingDy)
                                        pendingDx = 0f
                                        pendingDy = 0f
                                    }
                                } else if (abs(ev.x - downX) + abs(ev.y - downY) > 16f && now - lastMoveSendMs >= 16L) {
                                    lastMoveSendMs = now
                                    onScreenTap(nx, ny, "left", true)
                                }
                            }
                            MotionEvent.ACTION_UP -> {
                                if (padMode && (abs(pendingDx) > 0.4f || abs(pendingDy) > 0.4f)) {
                                    onTouchpadMove(pendingDx, pendingDy)
                                    pendingDx = 0f
                                    pendingDy = 0f
                                }
                                val elapsed = System.currentTimeMillis() - downMs
                                val moved = abs(ev.x - downX) + abs(ev.y - downY)
                                if (moved < 24f) {
                                    val btn = if (elapsed >= 450) "right" else "left"
                                    if (padMode) onMouseClick(btn)
                                    else onScreenTap(nx, ny, btn, false)
                                }
                            }
                        }
                        true
                    },
                contentAlignment = Alignment.Center,
            ) {
                FullscreenLiveScreen(liveScreenBitmapState)
            }

            // Top Floating Translucent HUD Pill Bar
            val topHudTapSink = remember { MutableInteractionSource() }
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp)
                    .clip(OmalexyShapes.pill)
                    .background(p.dock)
                    .border(1.dp, p.dockRim, OmalexyShapes.pill)
                    .clickable(interactionSource = topHudTapSink, indication = null, onClick = {})
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.tonal)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "${selectedMonitor.ifBlank { "All" }} · $liveFps FPS",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.ink,
                    )
                }
                CompactChip(
                    text = if (padMode) "Pad" else "Touch",
                    selected = padMode,
                    onClick = { padMode = !padMode },
                )
                CompactChip(
                    text = if (touchClickEnabled) "Touch-Click: ON" else "Touch-Click: OFF",
                    selected = touchClickEnabled,
                    accentSoft = true,
                    onClick = onToggleTouchClick,
                )
                CompactChip(
                    text = if (overlayEnabled) "Overlay: ON" else "Overlay: OFF",
                    selected = overlayEnabled,
                    onClick = onToggleOverlay,
                )
                Row(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.primary)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PhIcon(R.drawable.ic_ph_arrow_left, tint = p.onPrimary, size = 14.dp)
                    Text("Exit", style = OmalexyTypographyTokens.captionMono, color = p.onPrimary)
                }
            }

            // Bottom Floating Translucent HUD Control Strip + Inline Sticky Modifiers
            if (overlayEnabled) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 10.dp, start = 12.dp, end = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AnimatedVisibility(visible = keysVisible) {
                        Column(
                            modifier = Modifier
                                .clip(OmalexyShapes.lg)
                                .background(p.dock)
                                .border(1.dp, p.dockRim, OmalexyShapes.lg)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(OmalexyShapes.pill)
                                        .background(p.tonal)
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    if (inlineText.isEmpty()) {
                                        Text("Type to laptop...", style = OmalexyTypographyTokens.bodySm, color = p.mute)
                                    }
                                    BasicTextField(
                                        value = inlineText,
                                        onValueChange = { inlineText = it },
                                        singleLine = true,
                                        textStyle = OmalexyTypographyTokens.bodySm.copy(color = p.ink),
                                        cursorBrush = SolidColor(p.ink),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                CompactChip(
                                    text = "Send",
                                    selected = true,
                                    onClick = {
                                        if (inlineText.isNotEmpty()) {
                                            onSendText(inlineText)
                                            inlineText = ""
                                        }
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf("ctrl" to "Ctrl", "alt" to "Alt", "super" to "Super", "shift" to "Shift").forEach { (id, cap) ->
                                    CompactChip(
                                        text = cap,
                                        selected = activeModifiers.contains(id),
                                        onClick = { onToggleModifier(id) },
                                    )
                                }
                                listOf(
                                    "Esc" to ("escape" to emptyList()),
                                    "Tab" to ("tab" to emptyList()),
                                    "⌫" to ("backspace" to emptyList()),
                                    "↵" to ("enter" to emptyList()),
                                    "←" to ("left" to emptyList()),
                                    "↑" to ("up" to emptyList()),
                                    "↓" to ("down" to emptyList()),
                                    "→" to ("right" to emptyList()),
                                    "C+C" to ("c" to listOf("ctrl")),
                                    "C+V" to ("v" to listOf("ctrl")),
                                ).forEach { (cap, spec) ->
                                    CompactChip(
                                        text = cap,
                                        selected = false,
                                        onClick = {
                                            if (spec.second.isNotEmpty()) onSendKey(spec.first, spec.second)
                                            else onSendKey(spec.first, null)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(OmalexyShapes.pill)
                            .background(p.dock)
                            .border(1.dp, p.dockRim, OmalexyShapes.pill)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CompactChip(text = "L-Click", onClick = { onMouseClick("left") })
                        CompactChip(text = "R-Click", onClick = { onMouseClick("right") })
                        CompactChip(text = "Scroll ↑", onClick = { onScroll(-15.0) })
                        CompactChip(text = "Scroll ↓", onClick = { onScroll(15.0) })
                        CompactChip(text = "Vol -", onClick = { onVolumeDelta(-5) })
                        CompactChip(text = "Vol +", onClick = { onVolumeDelta(5) })
                        CompactChip(text = "⏯ Play", onClick = onMediaPlayPause)
                        CompactChip(
                            text = "Keyboard",
                            selected = keysVisible,
                            onClick = { keysVisible = !keysVisible },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveScreenPreview(
    bitmapState: State<Bitmap?>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
) {
    val bitmap = bitmapState.value
    if (bitmap != null) {
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = imageBitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier,
        )
    } else {
        fallback()
    }
}

@Composable
private fun WatchScreenPreview(
    bitmapState: State<Bitmap?>?,
    modifier: Modifier = Modifier,
) {
    val bitmap = bitmapState?.value
    if (bitmap != null) {
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = imageBitmap,
            contentDescription = "Watch display",
            contentScale = ContentScale.Fit,
            modifier = modifier,
        )
    } else {
        Text(
            text = "Waiting for watch frames...",
            style = OmalexyTypographyTokens.captionMono,
            color = Color.White.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun FullscreenLiveScreen(bitmapState: State<Bitmap?>) {
    val p = LocalOmalexyPalette.current
    val bitmap = bitmapState.value
    if (bitmap != null) {
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = imageBitmap,
            contentDescription = "Fullscreen Live Stream",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Text(
            text = "Waiting for live stream frame...",
            style = OmalexyTypographyTokens.captionMono,
            color = p.mute,
        )
    }
}
