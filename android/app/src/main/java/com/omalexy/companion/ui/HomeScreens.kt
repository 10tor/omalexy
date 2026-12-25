package com.omalexy.companion.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    connected: Boolean,
    reconnecting: Boolean,
    unlocked: Boolean,
    laptopLocked: Boolean,
    hostName: String,
    savedHostHint: String,
    ip: String,
    port: Int,
    ringingAlarm: Boolean,
    clipboardItems: List<String>,
    missingPermsCount: Int,
    handoffUrl: String = "",
    handoffTitle: String = "",
    onOpenHandoff: (String) -> Unit = {},
    onStopAlarm: () -> Unit,
    onOpenSettings: () -> Unit,
    onLockOrUnlockClick: () -> Unit,
    onSwitchLaptop: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onSendFiles: () -> Unit,
    onPushClipboard: () -> Unit,
    onSendUrl: (String) -> Unit,
    onRingLaptop: () -> Unit,
    onOpenClipboardHistory: () -> Unit,
    onSendClipboardItem: (String) -> Unit,
    onLaunchApp: (String, String) -> Unit,
    onPowerAction: (String) -> Unit,
    onOpenPermissionsSetup: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val effectiveHost = hostName.ifBlank { savedHostHint.ifBlank { "Omarchy Laptop" } }
    var showUrlSheet by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }
    var showPowerSheet by remember { mutableStateOf(false) }
    var pendingPowerAction by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    val statusColor by animateColorAsState(
        targetValue = when {
            connected -> p.link
            reconnecting -> p.body
            else -> p.warning
        },
        animationSpec = tween(260),
        label = "homeStatusColor",
    )
    val shareAlpha by animateFloatAsState(
        targetValue = if (connected) 1f else 0.4f,
        animationSpec = tween(240),
        label = "homeShareAlpha",
    )
    val clipAlpha by animateFloatAsState(
        targetValue = if (connected) 1f else 0.55f,
        animationSpec = tween(240),
        label = "homeClipAlpha",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 104.dp),
    ) {
        // 1. Minimal Open Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                PhIcon(
                    resId = R.drawable.ic_omalexy_mark,
                    contentDescription = "Omalexy",
                    tint = p.ink,
                    size = 22.dp,
                )
                StatusDot(color = statusColor, size = 6.dp)
                Text(
                    text = when {
                        connected -> "CONNECTED"
                        reconnecting -> "CONNECTING..."
                        else -> "OFFLINE"
                    },
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.body,
                    maxLines = 1,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = onLockOrUnlockClick,
                    enabled = connected,
                ) {
                    PhIcon(
                        resId = if (unlocked) R.drawable.ic_ph_lock_key else R.drawable.ic_ph_lock_simple,
                        contentDescription = if (unlocked) "Lock Laptop" else "Unlock Remote",
                        tint = if (!connected) p.mute.copy(alpha = 0.5f) else if (unlocked) p.link else p.body,
                        size = 20.dp,
                    )
                }
                IconButton(
                    onClick = { showPowerSheet = true },
                    enabled = connected,
                ) {
                    PhIcon(
                        resId = R.drawable.ic_ph_power,
                        contentDescription = "Power menu",
                        tint = if (connected) p.body else p.mute.copy(alpha = 0.5f),
                        size = 20.dp,
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    PhIcon(
                        resId = R.drawable.ic_ph_gear_six,
                        contentDescription = "Settings and Themes",
                        tint = p.body,
                        size = 20.dp,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            // Conditional Find-My-Device Alarm Banner (Screen 3c)
            if (ringingAlarm) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(OmalexyShapes.pill)
                        .background(p.error)
                        .clickable(onClick = onStopAlarm)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    PhIcon(
                        resId = R.drawable.ic_ph_bell_slash,
                        contentDescription = null,
                        tint = Color.White,
                        size = 16.dp,
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = "STOP FIND-MY-DEVICE ALARM",
                        style = OmalexyTypographyTokens.captionMono,
                        color = Color.White,
                    )
                }
            }

            // 2. Open Editorial Hero (fixed vertical rhythm so connect/reconnect never jitters)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusDot(color = statusColor, size = 7.dp)
                        MonoEyebrow(
                            text = when {
                                connected -> "LINKED · TLS PINNED"
                                reconnecting -> "RECONNECTING..."
                                savedHostHint.isNotBlank() -> "OFFLINE · SAVED"
                                else -> "OFFLINE · UNPAIRED"
                            },
                            color = statusColor,
                        )
                    }
                    Text(
                        text = effectiveHost,
                        style = OmalexyTypographyTokens.displayLg,
                        color = p.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            connected -> buildString {
                                append("omarchy")
                                if (ip.isNotBlank()) append(" · $ip")
                                append(" · ready")
                            }
                            reconnecting -> if (ip.isNotBlank()) "Reconnecting to $ip..." else "Searching Wi-Fi for laptop..."
                            ip.isNotBlank() -> "Last seen $ip · Wi-Fi auto-reconnect"
                            else -> "Pair over QR or LAN to start"
                        },
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val heroState = when {
                    connected -> 2
                    savedHostHint.isNotBlank() -> 1
                    else -> 0
                }
                AnimatedContent(
                    targetState = heroState,
                    transitionSpec = {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                    },
                    label = "heroActionsTransition",
                ) { state ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        when (state) {
                            2 -> {
                                PillButton(
                                    text = when {
                                        laptopLocked -> "Unlock Laptop"
                                        unlocked -> "Lock Laptop"
                                        else -> "Unlock Remote"
                                    },
                                    role = PillRole.PRIMARY,
                                    onClick = onLockOrUnlockClick,
                                )
                                Text(
                                    text = "Switch",
                                    style = OmalexyTypographyTokens.buttonSm,
                                    color = p.body,
                                    modifier = Modifier
                                        .clip(OmalexyShapes.pill)
                                        .clickable(onClick = onSwitchLaptop)
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                )
                                Text(
                                    text = "Disconnect",
                                    style = OmalexyTypographyTokens.buttonSm,
                                    color = p.mute,
                                    modifier = Modifier
                                        .clip(OmalexyShapes.pill)
                                        .clickable(onClick = onDisconnect)
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                )
                            }
                            1 -> {
                                PillButton(
                                    text = if (reconnecting) "Connecting..." else "Reconnect Now",
                                    role = if (reconnecting) PillRole.TONAL else PillRole.PRIMARY,
                                    enabled = !reconnecting,
                                    onClick = onReconnect,
                                )
                                Text(
                                    text = "Switch Laptop",
                                    style = OmalexyTypographyTokens.buttonSm,
                                    color = p.mute,
                                    modifier = Modifier
                                        .clip(OmalexyShapes.pill)
                                        .clickable(onClick = onSwitchLaptop)
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                )
                            }
                            else -> {
                                PillButton(
                                    text = "Pair & Connect",
                                    role = PillRole.PRIMARY,
                                    onClick = onSwitchLaptop,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Quick Share 4-Icon Strip (zero square boxes)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(shareAlpha),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                QuickShareCircle(
                    iconRes = R.drawable.ic_ph_upload_simple,
                    label = "Files",
                    enabled = connected,
                    onClick = onSendFiles,
                    modifier = Modifier.weight(1f),
                )
                QuickShareCircle(
                    iconRes = R.drawable.ic_ph_clipboard_text,
                    label = "Clipboard",
                    enabled = connected,
                    onClick = onPushClipboard,
                    modifier = Modifier.weight(1f),
                )
                QuickShareCircle(
                    iconRes = R.drawable.ic_ph_link_simple,
                    label = "Open URL",
                    enabled = connected,
                    onClick = { showUrlSheet = true },
                    modifier = Modifier.weight(1f),
                )
                QuickShareCircle(
                    iconRes = R.drawable.ic_ph_bell_ringing,
                    label = "Ring",
                    enabled = connected,
                    onClick = onRingLaptop,
                    modifier = Modifier.weight(1f),
                )
            }

            // 3b. Continue from Laptop Tab Handoff
            AnimatedVisibility(visible = connected && handoffUrl.isNotBlank()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MonoEyebrow(text = "CONTINUE FROM LAPTOP", color = p.mute)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(OmalexyShapes.md)
                            .background(p.canvas)
                            .border(1.dp, p.hairline, OmalexyShapes.md)
                            .clickable { onOpenHandoff(handoffUrl) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PhIcon(
                            resId = R.drawable.ic_ph_link_simple,
                            contentDescription = null,
                            tint = p.link,
                            size = 18.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = handoffTitle.ifBlank { handoffUrl },
                                style = OmalexyTypographyTokens.bodyMdStrong,
                                color = p.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = handoffUrl,
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.mute,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        PhIcon(
                            resId = R.drawable.ic_ph_caret_right,
                            contentDescription = null,
                            tint = p.mute,
                            size = 16.dp,
                        )
                    }
                }
            }

            // 4. Recent Clipboard (Cardless hairline list)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(clipAlpha),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    MonoEyebrow(
                        text = if (connected) "RECENT CLIPBOARD" else "CACHED CLIPBOARD",
                        color = p.mute,
                    )
                    if (connected) {
                        Text(
                            text = "View all",
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.link,
                            modifier = Modifier
                                .clip(OmalexyShapes.sm)
                                .clickable(onClick = onOpenClipboardHistory)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    } else {
                        Text(
                            text = "Offline",
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.mute,
                        )
                    }
                }

                if (clipboardItems.isEmpty()) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                        ) {
                            Text(
                                text = if (connected) "No recent laptop clipboard items yet" else "Reconnect to sync clipboard",
                                style = OmalexyTypographyTokens.codeTerminal,
                                color = p.mute,
                            )
                        }
                        HairlineDivider()
                    }
                } else {
                    clipboardItems.take(3).forEach { entry ->
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = connected) { onSendClipboardItem(entry) }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = entry.replace("\n", " ").trim(),
                                    style = OmalexyTypographyTokens.codeTerminal,
                                    color = if (connected) p.ink else p.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (connected) {
                                    PhIcon(
                                        resId = R.drawable.ic_ph_upload_simple,
                                        contentDescription = "Send to laptop",
                                        tint = p.mute,
                                        size = 16.dp,
                                        modifier = Modifier.padding(start = 12.dp),
                                    )
                                }
                            }
                            HairlineDivider()
                        }
                    }
                }
            }

            // 5. Quick Launch Strip
            AnimatedVisibility(
                visible = connected,
                enter = fadeIn(tween(220)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(160)) + shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MonoEyebrow("LAUNCH ON LAPTOP", color = p.mute)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            "terminal" to "Terminal",
                            "browser" to "Browser",
                            "files" to "Files",
                            "editor" to "Editor",
                        ).forEach { (id, label) ->
                            Box(
                                modifier = Modifier
                                    .clip(OmalexyShapes.pill)
                                    .background(p.tonal)
                                    .clickable { onLaunchApp(id, label) }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = OmalexyTypographyTokens.buttonSm,
                                    color = p.ink,
                                )
                            }
                        }
                    }
                }
            }

            // 6. Quiet Permissions Banner (only if permissions missing)
            if (missingPermsCount > 0) {
                Column {
                    HairlineDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenPermissionsSetup)
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Finish Phone Permissions",
                                style = OmalexyTypographyTokens.bodyMdStrong,
                                color = p.ink,
                            )
                            Text(
                                text = "$missingPermsCount permission(s) recommended for calls & storage",
                                style = OmalexyTypographyTokens.bodySm,
                                color = p.body,
                            )
                        }
                        PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
                    }
                    HairlineDivider()
                }
            }
        }
    }

    // Open URL Sheet
    if (showUrlSheet) {
        ModalBottomSheet(
            onDismissRequest = { showUrlSheet = false },
            containerColor = p.canvas,
            contentColor = p.ink,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                MonoEyebrow("OPEN URL ON LAPTOP", color = p.mute)
                Text(
                    text = "Open Link in Desktop Browser",
                    style = OmalexyTypographyTokens.titleSm,
                    color = p.ink,
                )
                MonoInputBox(
                    value = urlText,
                    onValueChange = { urlText = it },
                    placeholder = "https://...",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton(
                        text = "Cancel",
                        role = PillRole.TONAL,
                        onClick = { showUrlSheet = false },
                        modifier = Modifier.weight(1f),
                    )
                    PillButton(
                        text = "Open URL",
                        role = PillRole.PRIMARY,
                        onClick = {
                            val trimmed = urlText.trim()
                            if (trimmed.isNotEmpty()) {
                                onSendUrl(trimmed)
                                urlText = ""
                                showUrlSheet = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    // Power Menu Sheet
    if (showPowerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPowerSheet = false },
            containerColor = p.canvas,
            contentColor = p.ink,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MonoEyebrow("LAPTOP POWER", color = p.mute, modifier = Modifier.padding(bottom = 8.dp))
                PowerMenuRow("Suspend Laptop", "Put your laptop to sleep", R.drawable.ic_ph_moon_stars, false) {
                    showPowerSheet = false
                    pendingPowerAction = Triple("suspend", "Suspend Laptop", "Put your laptop to sleep?")
                }
                PowerMenuRow("Reboot Laptop", "Restart your laptop right now", R.drawable.ic_ph_power, true) {
                    showPowerSheet = false
                    pendingPowerAction = Triple("reboot", "Reboot Laptop", "Restart your laptop right now?")
                }
                PowerMenuRow("Log Out Hyprland", "Exit the active desktop session", R.drawable.ic_ph_lock_simple, true) {
                    showPowerSheet = false
                    pendingPowerAction = Triple("logout", "Log Out Hyprland", "Exit the active desktop session?")
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    pendingPowerAction?.let { (action, title, msg) ->
        AlertDialog(
            onDismissRequest = { pendingPowerAction = null },
            containerColor = p.canvas,
            titleContentColor = p.ink,
            textContentColor = p.body,
            title = { Text(title, style = OmalexyTypographyTokens.titleSm) },
            text = { Text(msg, style = OmalexyTypographyTokens.bodySm) },
            confirmButton = {
                TextButton(onClick = {
                    onPowerAction(action)
                    pendingPowerAction = null
                }) {
                    Text(title, color = p.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPowerAction = null }) {
                    Text("Cancel", color = p.body)
                }
            },
        )
    }
}

@Composable
private fun QuickShareCircle(
    @DrawableRes iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalOmalexyPalette.current
    Column(
        modifier = modifier
            .clip(OmalexyShapes.md)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(p.tonal),
            contentAlignment = Alignment.Center,
        ) {
            PhIcon(resId = iconRes, contentDescription = label, tint = p.ink, size = 20.dp)
        }
        Text(
            text = label,
            style = OmalexyTypographyTokens.bodySm,
            color = p.body,
            maxLines = 1,
        )
    }
}

@Composable
private fun PowerMenuRow(
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    danger: Boolean,
    onClick: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PhIcon(resId = iconRes, tint = if (danger) p.error else p.ink, size = 20.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = OmalexyTypographyTokens.bodyMdStrong, color = if (danger) p.error else p.ink)
                Text(subtitle, style = OmalexyTypographyTokens.bodySm, color = p.body)
            }
            PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
        }
        HairlineDivider()
    }
}

@Composable
fun ClipboardHistoryScreen(
    items: List<String>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPushToLaptop: (String) -> Unit,
    onCopyToPhone: (String) -> Unit,
) {
    val p = LocalOmalexyPalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(items, query) {
        if (query.isBlank()) items
        else items.filter { it.contains(query, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Minimal Open Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    PhIcon(R.drawable.ic_ph_arrow_left, contentDescription = "Back to Home", tint = p.body, size = 20.dp)
                }
                Text(
                    text = "Clipboard History",
                    style = OmalexyTypographyTokens.displayMd,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "Refresh",
                style = OmalexyTypographyTokens.buttonSm,
                color = p.mute,
                modifier = Modifier
                    .clip(OmalexyShapes.pill)
                    .clickable(onClick = onRefresh)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Pill Search Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(OmalexyShapes.pill)
                    .background(p.tonal)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PhIcon(R.drawable.ic_ph_magnifying_glass, tint = p.mute, size = 16.dp)
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search copied text...",
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.mute,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = OmalexyTypographyTokens.bodySm.copy(color = p.ink),
                        cursorBrush = SolidColor(p.ink),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = if (items.isEmpty()) "Tap Refresh to load recent laptop clipboard items." else "No matching snippets.",
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.mute,
                            modifier = Modifier.padding(vertical = 20.dp),
                        )
                    }
                } else {
                    items(filtered) { entry ->
                        val preview = remember(entry) { entry.replace("\n", " ").trim() }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onCopyToPhone(entry) }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = preview,
                                        style = OmalexyTypographyTokens.codeTerminal,
                                        color = p.ink,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "Tap to copy · Push arrow to type on laptop",
                                        style = OmalexyTypographyTokens.captionMono,
                                        color = p.mute,
                                    )
                                }
                                IconButton(
                                    onClick = { onPushToLaptop(entry) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    PhIcon(
                                        resId = R.drawable.ic_ph_upload_simple,
                                        contentDescription = "Push to laptop",
                                        tint = p.mute,
                                        size = 16.dp,
                                    )
                                }
                            }
                            HairlineDivider()
                        }
                    }
                }
            }
        }
    }
}
