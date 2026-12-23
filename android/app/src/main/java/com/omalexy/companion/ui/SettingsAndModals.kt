package com.omalexy.companion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R
import com.omalexy.companion.ThemeAppearanceMode
import com.omalexy.companion.ThemeEngine
import com.omalexy.companion.ThemeSource

@Composable
fun SettingsScreen(
    connected: Boolean,
    hostName: String,
    ip: String,
    port: Int,
    appearanceMode: ThemeAppearanceMode,
    onAppearanceModeChange: (ThemeAppearanceMode) -> Unit,
    themeSource: ThemeSource,
    onThemeSourceChange: (ThemeSource) -> Unit,
    selectedOmarchyPresetId: String,
    onSelectOmarchyPreset: (String) -> Unit,
    permState: PermissionStatusState,
    onAllowNotifications: () -> Unit,
    onAllowCalls: () -> Unit,
    onAllowBluetooth: () -> Unit,
    onAllowStorage: () -> Unit,
    filePasswordEnabled: Boolean,
    onSetFilePassword: (String) -> Unit,
    onDisableFilePassword: () -> Unit,
    onSwitchLaptop: () -> Unit,
    onForgetLaptop: () -> Unit,
    onBack: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val effectiveHost = hostName.ifBlank { "No laptop paired" }
    var showFilePwDialog by remember { mutableStateOf(false) }
    var newFilePw by remember { mutableStateOf("") }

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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                PhIcon(R.drawable.ic_ph_arrow_left, contentDescription = "Back", tint = p.body, size = 20.dp)
            }
            Text(
                text = "Settings",
                style = OmalexyTypographyTokens.displayMd,
                color = p.ink,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            // APPEARANCE
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MonoEyebrow("APPEARANCE", color = p.mute)

                AppearanceModeSegmentedPill(
                    selected = appearanceMode,
                    onSelect = onAppearanceModeChange,
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    ThemeSourceHairlineRow(
                        iconRes = null,
                        label = "Omalexy Default (Minimal Monochrome)",
                        selected = themeSource == ThemeSource.DEFAULT,
                        onClick = { onThemeSourceChange(ThemeSource.DEFAULT) },
                    )
                    ThemeSourceHairlineRow(
                        iconRes = null,
                        label = "Follow Omarchy Desktop Live",
                        selected = themeSource == ThemeSource.OMARCHY_LIVE,
                        onClick = { onThemeSourceChange(ThemeSource.OMARCHY_LIVE) },
                    )

                    // Desktop Themes 2-col Swatch Grid
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Desktop Themes",
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.body,
                        )
                        val rows = ThemeEngine.OmarchyThemeGallery.chunked(2)
                        rows.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { spec ->
                                    val active = themeSource == ThemeSource.OMARCHY_PRESET &&
                                        selectedOmarchyPresetId == spec.id
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(OmalexyShapes.md)
                                            .background(p.tonal)
                                            .then(
                                                if (active) Modifier.border(1.dp, p.hairlineStrong, OmalexyShapes.md)
                                                else Modifier
                                            )
                                            .clickable {
                                                onThemeSourceChange(ThemeSource.OMARCHY_PRESET)
                                                onSelectOmarchyPreset(spec.id)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(spec.dot1))
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(spec.dot2))
                                            Box(Modifier.size(8.dp).clip(CircleShape).background(spec.dot3))
                                        }
                                        Text(
                                            text = spec.name,
                                            style = OmalexyTypographyTokens.bodySm,
                                            color = p.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (active) {
                                            PhIcon(R.drawable.ic_ph_check, tint = p.link, size = 14.dp)
                                        }
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // CONNECTED DEVICE & PERMISSIONS
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MonoEyebrow("CONNECTED DEVICE & PERMISSIONS", color = p.mute, modifier = Modifier.padding(bottom = 4.dp))

                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = effectiveHost,
                                style = OmalexyTypographyTokens.bodyMdStrong,
                                color = p.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (ip.isNotBlank()) "$ip:$port" else if (connected) "Connected" else "Offline",
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.body,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Switch",
                                style = OmalexyTypographyTokens.buttonSm,
                                color = p.ink,
                                modifier = Modifier
                                    .clip(OmalexyShapes.sm)
                                    .clickable(onClick = onSwitchLaptop)
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "Forget",
                                style = OmalexyTypographyTokens.buttonSm,
                                color = p.error,
                                modifier = Modifier
                                    .clip(OmalexyShapes.sm)
                                    .clickable(onClick = onForgetLaptop)
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                    }
                    HairlineDivider()
                }

                PermissionHairlineRows(
                    state = permState,
                    showDescriptions = false,
                    onAllowNotifications = onAllowNotifications,
                    onAllowCalls = onAllowCalls,
                    onAllowBluetooth = onAllowBluetooth,
                    onAllowStorage = onAllowStorage,
                )
            }

            // SECURITY
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MonoEyebrow("PHONE ACCESS SECURITY", color = p.mute)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Phone Access Password (Files & Webcam)",
                            style = OmalexyTypographyTokens.bodyMdStrong,
                            color = p.ink,
                        )
                        Text(
                            text = if (filePasswordEnabled) {
                                "Desktop can unlock phone files or webcam with this password (webcam also supports phone fingerprint)"
                            } else {
                                "Files are open; webcam still requires phone fingerprint/PIN approval"
                            },
                            style = OmalexyTypographyTokens.bodySm,
                            color = p.body,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (filePasswordEnabled) {
                            PillButton(
                                text = "Disable",
                                role = PillRole.TONAL,
                                onClick = onDisableFilePassword,
                            )
                        }
                        PillButton(
                            text = if (filePasswordEnabled) "Change" else "Set Password",
                            role = if (filePasswordEnabled) PillRole.TONAL else PillRole.PRIMARY,
                            onClick = {
                                newFilePw = ""
                                showFilePwDialog = true
                            },
                        )
                    }
                }
                HairlineDivider()
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showFilePwDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFilePwDialog = false },
            containerColor = p.canvas,
            titleContentColor = p.ink,
            textContentColor = p.body,
            title = {
                Text(
                    text = if (filePasswordEnabled) "Change File Password" else "Set Device File Password",
                    style = OmalexyTypographyTokens.titleSm,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter a password required on your desktop before browsing or downloading phone files.",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.body,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(OmalexyShapes.sm)
                            .background(p.canvasSoft2)
                            .border(1.dp, p.hairline, OmalexyShapes.sm)
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                    ) {
                        if (newFilePw.isEmpty()) {
                            Text("Enter file password...", style = OmalexyTypographyTokens.bodySm, color = p.mute)
                        }
                        BasicTextField(
                            value = newFilePw,
                            onValueChange = { newFilePw = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = OmalexyTypographyTokens.bodySm.copy(color = p.ink),
                            cursorBrush = SolidColor(p.ink),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                PillButton(
                    text = "Save",
                    role = PillRole.PRIMARY,
                    enabled = newFilePw.isNotEmpty(),
                    onClick = {
                        onSetFilePassword(newFilePw)
                        newFilePw = ""
                        showFilePwDialog = false
                    },
                )
            },
            dismissButton = {
                PillButton(
                    text = "Cancel",
                    role = PillRole.TONAL,
                    onClick = { showFilePwDialog = false },
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnlockGateBottomSheet(
    hostName: String,
    connected: Boolean,
    laptopLocked: Boolean,
    unlocked: Boolean,
    authPending: Boolean,
    authError: String,
    bioAvailable: Boolean,
    bioEnrolled: Boolean,
    bioSessionTrusted: Boolean,
    defaultUnlockScreen: Boolean,
    onUnlockFingerprint: (alsoUnlockScreen: Boolean) -> Unit,
    onUnlockPassword: (password: String, enrollBio: Boolean, alsoUnlockScreen: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.canvas,
        contentColor = p.ink,
    ) {
        UnlockGateContent(
            hostName = hostName,
            connected = connected,
            laptopLocked = laptopLocked,
            unlocked = unlocked,
            authPending = authPending,
            authError = authError,
            bioAvailable = bioAvailable,
            bioEnrolled = bioEnrolled,
            bioSessionTrusted = bioSessionTrusted,
            defaultUnlockScreen = defaultUnlockScreen,
            onUnlockFingerprint = onUnlockFingerprint,
            onUnlockPassword = onUnlockPassword,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

@Composable
fun UnlockGateInline(
    hostName: String,
    connected: Boolean,
    laptopLocked: Boolean,
    unlocked: Boolean,
    authPending: Boolean,
    authError: String,
    bioAvailable: Boolean,
    bioEnrolled: Boolean,
    bioSessionTrusted: Boolean,
    onUnlockFingerprint: (alsoUnlockScreen: Boolean) -> Unit,
    onUnlockPassword: (password: String, enrollBio: Boolean, alsoUnlockScreen: Boolean) -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 32.dp)
            .padding(bottom = 84.dp),
        contentAlignment = Alignment.Center,
    ) {
        UnlockGateContent(
            hostName = hostName,
            connected = connected,
            laptopLocked = laptopLocked,
            unlocked = unlocked,
            authPending = authPending,
            authError = authError,
            bioAvailable = bioAvailable,
            bioEnrolled = bioEnrolled,
            bioSessionTrusted = bioSessionTrusted,
            defaultUnlockScreen = laptopLocked,
            onUnlockFingerprint = onUnlockFingerprint,
            onUnlockPassword = onUnlockPassword,
            modifier = Modifier
                .fillMaxWidth()
                .clip(OmalexyShapes.lg)
                .background(p.canvas)
                .border(1.dp, p.dockRim, OmalexyShapes.lg)
                .padding(20.dp),
        )
    }
}

@Composable
private fun UnlockGateContent(
    hostName: String,
    connected: Boolean,
    laptopLocked: Boolean,
    unlocked: Boolean,
    authPending: Boolean,
    authError: String,
    bioAvailable: Boolean,
    bioEnrolled: Boolean,
    bioSessionTrusted: Boolean,
    defaultUnlockScreen: Boolean,
    onUnlockFingerprint: (alsoUnlockScreen: Boolean) -> Unit,
    onUnlockPassword: (password: String, enrollBio: Boolean, alsoUnlockScreen: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalOmalexyPalette.current
    val effectiveHost = hostName.ifBlank { "Omarchy Laptop" }
    val bioReadyNow = bioAvailable && bioEnrolled && bioSessionTrusted
    var password by remember { mutableStateOf("") }
    var enrollBio by remember(bioAvailable) { mutableStateOf(bioAvailable) }
    var alsoUnlockScreen by remember(defaultUnlockScreen, laptopLocked) {
        mutableStateOf(defaultUnlockScreen || laptopLocked)
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(p.tonal),
            contentAlignment = Alignment.Center,
        ) {
            PhIcon(
                resId = if (bioReadyNow) R.drawable.ic_ph_fingerprint else R.drawable.ic_ph_lock_key,
                tint = p.ink,
                size = 28.dp,
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Unlock $effectiveHost",
                style = OmalexyTypographyTokens.displayMd,
                color = p.ink,
                textAlign = TextAlign.Center,
            )
            Text(
                text = when {
                    !connected -> "Connect to laptop to unlock"
                    bioAvailable && bioEnrolled && !bioSessionTrusted -> "Enter laptop password once first to enable fingerprint"
                    else -> "PAM session locked"
                },
                style = OmalexyTypographyTokens.captionMono,
                color = p.body,
                textAlign = TextAlign.Center,
            )
        }

        if (authError.isNotBlank()) {
            Text(
                text = authError,
                style = OmalexyTypographyTokens.bodySm,
                color = p.error,
                textAlign = TextAlign.Center,
            )
        }

        if (bioReadyNow) {
            PillButton(
                text = "Unlock with Fingerprint",
                iconRes = R.drawable.ic_ph_fingerprint,
                role = PillRole.PRIMARY,
                large = true,
                enabled = connected && !authPending,
                onClick = { onUnlockFingerprint(false) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(OmalexyShapes.sm)
                    .background(p.canvasSoft2)
                    .border(1.dp, p.hairline, OmalexyShapes.sm)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (password.isEmpty()) {
                    Text(
                        text = "Laptop password",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.mute,
                    )
                }
                BasicTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    textStyle = OmalexyTypographyTokens.bodySm.copy(color = p.ink),
                    cursorBrush = SolidColor(p.ink),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            PillButton(
                text = if (authPending) "..." else "Unlock",
                role = if (bioReadyNow) PillRole.TONAL else PillRole.PRIMARY,
                enabled = connected && !authPending && password.isNotEmpty(),
                onClick = { onUnlockPassword(password, bioAvailable && enrollBio, alsoUnlockScreen) },
            )
        }

        if (bioAvailable && !bioEnrolled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { enrollBio = !enrollBio },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = enrollBio,
                    onCheckedChange = { enrollBio = it },
                    colors = CheckboxDefaults.colors(checkedColor = p.primary, checkmarkColor = p.onPrimary),
                )
                Text(
                    text = "Enable Phone Fingerprint Unlock",
                    style = OmalexyTypographyTokens.bodySm,
                    color = p.body,
                )
            }
        }

        if (laptopLocked || !unlocked) {
            Row(
                modifier = Modifier
                    .clip(OmalexyShapes.pill)
                    .clickable(enabled = connected) {
                        if (bioReadyNow) {
                            onUnlockFingerprint(true)
                        } else {
                            alsoUnlockScreen = !alsoUnlockScreen
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PhIcon(R.drawable.ic_ph_lock_key, tint = p.body, size = 16.dp)
                Text(
                    text = if (bioReadyNow) {
                        "Unlock Laptop Lock-Screen"
                    } else if (alsoUnlockScreen) {
                        "Also unlock laptop lock-screen: ON"
                    } else {
                        "Also unlock laptop lock-screen: OFF"
                    },
                    style = OmalexyTypographyTokens.bodySm,
                    color = p.body,
                )
            }
        }
    }
}
