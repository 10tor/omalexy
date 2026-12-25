package com.omalexy.companion.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R
import com.omalexy.companion.RemoteCommand
import org.json.JSONObject

@Composable
fun RemoteScreen(
    stats: JSONObject?,
    media: JSONObject?,
    screenshot: Bitmap?,
    customCommands: List<RemoteCommand>,
    onRefreshStats: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onMediaAction: (String) -> Unit,
    onMediaSeekTo: (Long) -> Unit,
    onQuickToggle: (String) -> Unit,
    onTakeScreenshot: () -> Unit,
    onSaveScreenshot: (Bitmap) -> Unit,
    onSwitchWorkspace: (Int) -> Unit,
    onFocusWindow: (String) -> Unit,
    onMoveWindow: (address: String, workspaceId: Int) -> Unit,
    onFullscreenWindow: () -> Unit,
    onCloseWindow: (address: String) -> Unit,
    onRunCustomCommand: (RemoteCommand) -> Unit,
    onLockRemoteSession: () -> Unit,
) {
    val p = LocalOmalexyPalette.current

    // Parse telemetry
    val cpu = stats?.optInt("cpuPercent", 0) ?: 0
    val tempC = stats?.optInt("cpuTempC", -1) ?: -1
    val memUsedMb = stats?.optInt("memUsedMb", 0) ?: 0
    val memTotalMb = stats?.optInt("memTotalMb", 0) ?: 0
    val memStr = if (memUsedMb > 0) String.format("%.1fG", memUsedMb / 1024.0) else "${stats?.optInt("memPercent", 0) ?: 0}%"
    val bat = stats?.optInt("batteryPercent", -1) ?: -1
    val batStr = if (bat >= 0) "BAT $bat%" else if (stats?.optBoolean("acOnline", false) == true) "AC" else "PWR —"
    val tempSuffix = if (tempC > 0) " (${tempC}°C)" else ""
    val telemetryLine = if (stats != null) {
        "CPU $cpu%$tempSuffix · RAM $memStr · $batStr"
    } else {
        "Loading telemetry..."
    }

    val stayAwake = stats?.optBoolean("stayAwake", false) == true
    val dndOn = stats?.optBoolean("dnd", false) == true
    val nightLightOn = stats?.optBoolean("nightLight", false) == true

    val remoteVol = stats?.optInt("volumePercent", 50)?.coerceIn(0, 150) ?: 50
    val muted = stats?.optBoolean("muted", false) == true
    val remoteBright = stats?.optInt("brightnessPercent", 80)?.coerceIn(5, 100) ?: 80

    var draggingVol by remember { mutableStateOf(false) }
    var volSlider by remember { mutableFloatStateOf(remoteVol.toFloat()) }
    LaunchedEffect(remoteVol) {
        if (!draggingVol) volSlider = remoteVol.toFloat()
    }

    var draggingBright by remember { mutableStateOf(false) }
    var brightSlider by remember { mutableFloatStateOf(remoteBright.toFloat()) }
    LaunchedEffect(remoteBright) {
        if (!draggingBright) brightSlider = remoteBright.toFloat()
    }

    // Parse Media
    val validMedia = media != null && media.optBoolean("valid", false)
    val mediaTitle = if (validMedia) media!!.optString("title").ifBlank { media.optString("player", "Media") } else "No active media player"
    val mediaSub = if (validMedia) {
        listOf(media!!.optString("artist"), media.optString("player")).filter { it.isNotBlank() }.joinToString(" · ")
            .ifBlank { media.optString("status", "MPRIS") }
    } else {
        "Play music or video on your laptop (MPRIS)"
    }
    val mediaPlaying = validMedia && media!!.optString("status").equals("Playing", true)
    val durMs = if (validMedia) media!!.optLong("durationMs", 0L) else 0L
    val posMs = if (validMedia) media!!.optLong("positionMs", 0L) else 0L
    val durSec = (durMs / 1000L).toInt().coerceAtLeast(0)
    val posSec = (posMs / 1000L).toInt().coerceIn(0, durSec.coerceAtLeast(1))
    val canSeek = validMedia && media!!.optBoolean("canSeek", durMs > 0) && durMs > 0

    var draggingSeek by remember { mutableStateOf(false) }
    var seekSlider by remember { mutableFloatStateOf(posSec.toFloat()) }
    LaunchedEffect(posSec) {
        if (!draggingSeek) seekSlider = posSec.toFloat()
    }

    // Window move / close confirmation dialogs
    var moveTarget by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
    var closeConfirmTarget by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp)
            .padding(bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Editorial System Header + Optional Synced Theme Badge (Screen 12)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Remote",
                    style = OmalexyTypographyTokens.displayLg,
                    color = p.ink,
                )
                if (p.syncedThemeName != null) {
                    Row(
                        modifier = Modifier
                            .clip(OmalexyShapes.pill)
                            .background(p.tonal)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(color = p.success, size = 6.dp)
                        MonoEyebrow(p.syncedThemeName, color = p.ink)
                    }
                } else {
                    Text(
                        text = "Refresh",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.mute,
                        modifier = Modifier
                            .clip(OmalexyShapes.pill)
                            .clickable(onClick = onRefreshStats)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = telemetryLine,
                style = OmalexyTypographyTokens.captionMono,
                color = p.body,
            )
        }

        // Now Playing Media Spotlight
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = mediaTitle,
                    style = OmalexyTypographyTokens.titleSm,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = mediaSub,
                    style = OmalexyTypographyTokens.bodySm,
                    color = p.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Slider(
                    value = if (canSeek) seekSlider else 0f,
                    onValueChange = {
                        draggingSeek = true
                        seekSlider = it
                    },
                    onValueChangeFinished = {
                        draggingSeek = false
                        if (canSeek) {
                            onMediaSeekTo(seekSlider.toLong() * 1000L)
                        }
                    },
                    enabled = canSeek,
                    valueRange = 0f..(durSec.coerceAtLeast(1).toFloat()),
                    colors = SliderDefaults.colors(
                        thumbColor = p.primary,
                        activeTrackColor = p.primary,
                        inactiveTrackColor = p.tonal,
                    ),
                    modifier = Modifier.fillMaxWidth().height(26.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = formatSeconds(if (draggingSeek) seekSlider.toInt() else posSec),
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.mute,
                    )
                    Text(
                        text = if (durSec > 0) formatSeconds(durSec) else if (validMedia) "Live" else "0:00",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.mute,
                    )
                }
            }

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "-10s",
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.mute,
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .clickable { onMediaAction("seek_backward") }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable { onMediaAction("previous") },
                    contentAlignment = Alignment.Center,
                ) {
                    PhIcon(R.drawable.ic_ph_skip_back, contentDescription = "Previous", tint = p.body, size = 20.dp)
                }
                Spacer(modifier = Modifier.size(12.dp))
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(p.primary)
                        .clickable { onMediaAction("play_pause") },
                    contentAlignment = Alignment.Center,
                ) {
                    PhIcon(
                        resId = if (mediaPlaying) R.drawable.ic_ph_pause else R.drawable.ic_ph_play,
                        contentDescription = if (mediaPlaying) "Pause" else "Play",
                        tint = p.onPrimary,
                        size = 20.dp,
                    )
                }
                Spacer(modifier = Modifier.size(12.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable { onMediaAction("next") },
                    contentAlignment = Alignment.Center,
                ) {
                    PhIcon(R.drawable.ic_ph_skip_forward, contentDescription = "Next", tint = p.body, size = 20.dp)
                }
                Text(
                    text = "+10s",
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.mute,
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .clickable { onMediaAction("seek_forward") }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            HairlineDivider(modifier = Modifier.padding(top = 4.dp))
        }

        // Volume & Brightness Sliders
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PhIcon(
                    resId = if (muted) R.drawable.ic_ph_speaker_slash else R.drawable.ic_ph_speaker_high,
                    tint = if (muted) p.error else p.ink,
                    size = 20.dp,
                )
                Slider(
                    value = volSlider,
                    onValueChange = {
                        draggingVol = true
                        volSlider = it
                    },
                    onValueChangeFinished = {
                        draggingVol = false
                        onVolumeChange(volSlider.toInt())
                    },
                    valueRange = 0f..150f,
                    colors = SliderDefaults.colors(
                        thumbColor = p.primary,
                        activeTrackColor = p.primary,
                        inactiveTrackColor = p.tonal,
                    ),
                    modifier = Modifier.weight(1f).height(28.dp),
                )
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(if (muted) p.errorSoft else p.tonal)
                        .clickable(onClick = onToggleMute)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (muted) "Muted" else "${volSlider.toInt()}%",
                        style = OmalexyTypographyTokens.captionMono,
                        color = if (muted) p.error else p.body,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PhIcon(R.drawable.ic_ph_sun, tint = p.ink, size = 20.dp)
                Slider(
                    value = brightSlider,
                    onValueChange = {
                        draggingBright = true
                        brightSlider = it
                    },
                    onValueChangeFinished = {
                        draggingBright = false
                        onBrightnessChange(brightSlider.toInt().coerceAtLeast(5))
                    },
                    valueRange = 5f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = p.primary,
                        activeTrackColor = p.primary,
                        inactiveTrackColor = p.tonal,
                    ),
                    modifier = Modifier.weight(1f).height(28.dp),
                )
                Text(
                    text = "${brightSlider.toInt()}%",
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.mute,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            HairlineDivider(modifier = Modifier.padding(top = 6.dp))
        }

        // Quick Toggles & Take Screenshot
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickTogglePill("Night Light", R.drawable.ic_ph_moon_stars, nightLightOn) {
                    onQuickToggle("nightlight")
                }
                QuickTogglePill("Stay Awake", R.drawable.ic_ph_coffee, stayAwake) {
                    onQuickToggle("idle")
                }
                QuickTogglePill("DND", R.drawable.ic_ph_bell_slash, dndOn) {
                    onQuickToggle("dnd")
                }
            }

            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onTakeScreenshot)
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PhIcon(R.drawable.ic_ph_camera, tint = p.ink, size = 20.dp)
                        Text(
                            text = "Take Screenshot",
                            style = OmalexyTypographyTokens.bodyMdStrong,
                            color = p.ink,
                        )
                    }
                    PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
                }
                HairlineDivider()
            }

            if (screenshot != null) {
                val screenshotBitmap = remember(screenshot) { screenshot.asImageBitmap() }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        bitmap = screenshotBitmap,
                        contentDescription = "Laptop Screenshot",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(OmalexyShapes.md)
                            .border(1.dp, p.divider, OmalexyShapes.md),
                    )
                    PillButton(
                        text = "Save Screenshot to Downloads",
                        role = PillRole.TONAL,
                        onClick = { onSaveScreenshot(screenshot) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Hyprland Workspaces & Windows
        val wsArr = stats?.optJSONArray("workspaces")
        val winsArr = stats?.optJSONArray("windows")
        val activeWs = stats?.optInt("workspaceId", 1) ?: 1
        val activeAddr = stats?.optString("activeAddress", "").orEmpty()

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MonoEyebrow("HYPRLAND WORKSPACES", color = p.mute)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Fullscreen",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.link,
                        modifier = Modifier
                            .clip(OmalexyShapes.sm)
                            .clickable(onClick = onFullscreenWindow)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    Text(
                        text = "Close Active",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.error,
                        modifier = Modifier
                            .clip(OmalexyShapes.sm)
                            .clickable {
                                val activeTitle = stats?.optString("activeWindow", "Active Window").orEmpty().ifBlank { "Active Window" }
                                var activeBusy = false
                                var busyReason = ""
                                if (winsArr != null && activeAddr.isNotEmpty()) {
                                    for (i in 0 until winsArr.length()) {
                                        val w = winsArr.optJSONObject(i) ?: continue
                                        if (w.optString("address") == activeAddr) {
                                            activeBusy = w.optBoolean("busy", false)
                                            busyReason = w.optString("busyReason", "")
                                            break
                                        }
                                    }
                                }
                                if (activeBusy) {
                                    closeConfirmTarget = Triple(activeAddr, activeTitle, busyReason)
                                } else {
                                    onCloseWindow(activeAddr)
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (wsArr != null && wsArr.length() > 0) {
                    for (i in 0 until wsArr.length()) {
                        val w = wsArr.optJSONObject(i) ?: continue
                        val id = w.optInt("id")
                        val slot = w.optInt("slot", id)
                        val winCount = w.optInt("windows", 0)
                        val active = w.optBoolean("active", id == activeWs)
                        val label = if (winCount > 0 && !active) "$slot·$winCount" else "$slot"
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(if (active) p.primary else p.tonal)
                                .clickable { onSwitchWorkspace(id) }
                                .padding(horizontal = 11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = OmalexyTypographyTokens.captionMono,
                                color = if (active) p.onPrimary else p.body,
                            )
                        }
                    }
                } else {
                    for (id in 1..6) {
                        val active = id == activeWs
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(if (active) p.primary else p.tonal)
                                .clickable { onSwitchWorkspace(id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$id",
                                style = OmalexyTypographyTokens.captionMono,
                                color = if (active) p.onPrimary else p.body,
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (winsArr == null || winsArr.length() == 0) {
                    Text(
                        text = "No open windows reported on Hyprland",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.mute,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    val maxShow = minOf(winsArr.length(), 12)
                    for (i in 0 until maxShow) {
                        val winObj = winsArr.optJSONObject(i) ?: continue
                        val addr = winObj.optString("address")
                        val title = winObj.optString("title")
                        val cls = winObj.optString("appClass")
                        val wsSlot = winObj.optInt("slot", winObj.optInt("workspaceId"))
                        val wsRaw = winObj.optInt("workspaceId")
                        val isActive = winObj.optBoolean("active", activeAddr.isNotEmpty() && addr == activeAddr)
                        val isBusy = winObj.optBoolean("busy", false)
                        val busyReason = winObj.optString("busyReason", "")
                        val label = buildString {
                            if (cls.isNotBlank()) append("$cls — ")
                            append(title)
                            if (isBusy && busyReason.isNotBlank()) append(" ($busyReason)")
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onFocusWindow(addr) }
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = label,
                                style = if (isActive) OmalexyTypographyTokens.bodyMdStrong else OmalexyTypographyTokens.bodySm,
                                color = if (isActive) p.ink else p.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "WS $wsSlot",
                                style = OmalexyTypographyTokens.captionMono,
                                color = if (isActive) p.success else p.mute,
                            )
                            Text(
                                text = "Move",
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.link,
                                modifier = Modifier
                                    .clip(OmalexyShapes.sm)
                                    .clickable { moveTarget = Triple(addr, title, wsRaw) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                            Text(
                                text = "✕",
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.error,
                                modifier = Modifier
                                    .clip(OmalexyShapes.sm)
                                    .clickable {
                                        if (isBusy) closeConfirmTarget = Triple(addr, title, busyReason)
                                        else onCloseWindow(addr)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        HairlineDivider()
                    }
                }
            }
        }

        // Custom Commands
        if (customCommands.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MonoEyebrow("CUSTOM COMMANDS", color = p.mute, modifier = Modifier.padding(bottom = 4.dp))
                customCommands.forEach { cmd ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRunCustomCommand(cmd) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = cmd.label,
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Run",
                            style = OmalexyTypographyTokens.captionMono,
                            color = if (p.syncedThemeName != null) p.primary else p.mute,
                        )
                    }
                    HairlineDivider()
                }
            }
        }

        // Lock Remote Session row
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onLockRemoteSession)
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PhIcon(R.drawable.ic_ph_lock_simple, tint = p.error, size = 18.dp)
                    Text(
                        text = "Lock Remote Session Now",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.error,
                    )
                }
                PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
            }
            HairlineDivider()
        }
    }

    // Move Window Dialog
    moveTarget?.let { (addr, title, currentWsId) ->
        val choices = remember(stats, currentWsId) {
            val out = mutableListOf<Pair<Int, String>>()
            val arr = stats?.optJSONArray("workspaces")
            if (arr != null && arr.length() > 0) {
                for (i in 0 until arr.length()) {
                    val w = arr.optJSONObject(i) ?: continue
                    val id = w.optInt("id")
                    val slot = w.optInt("slot", id)
                    if (id > 0 && id != currentWsId) out.add(id to "Workspace $slot")
                }
            }
            if (out.isEmpty()) {
                val base = stats?.optInt("workspaceBase", 0) ?: 0
                for (slot in 1..6) {
                    val id = base + slot
                    if (id != currentWsId) out.add(id to "Workspace $slot")
                }
            }
            out
        }
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            containerColor = p.canvas,
            titleContentColor = p.ink,
            textContentColor = p.body,
            title = { Text("Move \"$title\"", style = OmalexyTypographyTokens.titleSm) },
            text = {
                Column {
                    choices.forEach { (id, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onMoveWindow(addr, id)
                                    moveTarget = null
                                }
                                .padding(vertical = 10.dp),
                        ) {
                            Text(label, style = OmalexyTypographyTokens.bodyMd, color = p.ink)
                        }
                        HairlineDivider()
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { moveTarget = null }) {
                    Text("Cancel", color = p.body)
                }
            },
        )
    }

    // Busy Window Close Confirmation
    closeConfirmTarget?.let { (addr, title, reason) ->
        val detail = reason.ifBlank { "Active work may be running" }
        AlertDialog(
            onDismissRequest = { closeConfirmTarget = null },
            containerColor = p.canvas,
            titleContentColor = p.ink,
            textContentColor = p.body,
            title = { Text("Close Active Window?", style = OmalexyTypographyTokens.titleSm) },
            text = {
                Text(
                    "\"$title\" has ongoing activity ($detail). Are you sure you want to close it?",
                    style = OmalexyTypographyTokens.bodySm,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCloseWindow(addr)
                    closeConfirmTarget = null
                }) {
                    Text("Close Window", color = p.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { closeConfirmTarget = null }) {
                    Text("Keep Open", color = p.body)
                }
            },
        )
    }
}

@Composable
private fun QuickTogglePill(
    label: String,
    iconRes: Int,
    active: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Row(
        modifier = Modifier
            .clip(OmalexyShapes.pill)
            .background(if (active) p.primary else p.tonal)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PhIcon(
            resId = iconRes,
            tint = if (active) p.onPrimary else p.body,
            size = 15.dp,
        )
        Text(
            text = label,
            style = OmalexyTypographyTokens.buttonSm,
            color = if (active) p.onPrimary else p.body,
        )
    }
}

private fun formatSeconds(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    val hrs = s / 3600
    val mins = (s % 3600) / 60
    val rem = s % 60
    return if (hrs > 0) String.format("%d:%02d:%02d", hrs, mins, rem) else String.format("%02d:%02d", mins, rem)
}
