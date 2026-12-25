package com.omalexy.companion.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omalexy.companion.DiscoveredHost
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R
import com.omalexy.companion.ThemeAppearanceMode
import com.omalexy.companion.ThemeEngine
import com.omalexy.companion.ThemeSource

@Composable
fun PairConnectScreen(
    discoveredHosts: List<DiscoveredHost>,
    savedTokenProvider: (DiscoveredHost) -> String?,
    statusText: String,
    manualIp: String,
    onManualIpChange: (String) -> Unit,
    manualPort: String,
    onManualPortChange: (String) -> Unit,
    manualCode: String,
    onManualCodeChange: (String) -> Unit,
    canCloseToHome: Boolean,
    onCloseToHome: () -> Unit,
    onScanQr: () -> Unit,
    onScanWifi: () -> Unit,
    onConnectDiscovered: (DiscoveredHost) -> Unit,
    onManualPair: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft),
    ) {
        // Subtle Vercel multi-stop mesh glow strictly behind the top hero header
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(290.dp),
        ) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x38007CF0), Color.Transparent),
                    center = Offset(size.width * 0.25f, size.height * 0.15f),
                    radius = size.width * 0.75f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x337928CA), Color.Transparent),
                    center = Offset(size.width * 0.78f, size.height * 0.22f),
                    radius = size.width * 0.70f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x2400DFD8), Color.Transparent),
                    center = Offset(size.width * 0.50f, size.height * 0.35f),
                    radius = size.width * 0.65f,
                ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            if (canCloseToHome) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(OmalexyShapes.pill)
                            .clickable(onClick = onCloseToHome)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhIcon(R.drawable.ic_ph_arrow_left, contentDescription = "Back", tint = p.body, size = 18.dp)
                        Text("Back", style = OmalexyTypographyTokens.buttonSm, color = p.body)
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }

            // Centered Hero
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.omalexy_logo),
                    contentDescription = "Omalexy logo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(OmalexyShapes.lg)
                        .border(1.dp, p.hairline, OmalexyShapes.lg),
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Omalexy",
                        style = OmalexyTypographyTokens.displayLg,
                        color = p.ink,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Wireless bridge for your Omarchy desktop",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.body,
                        textAlign = TextAlign.Center,
                    )
                }

                if (statusText.isNotBlank() && statusText != "Not connected") {
                    Text(
                        text = statusText,
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.link,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton(
                        text = "Scan Pair QR",
                        iconRes = R.drawable.ic_ph_qr_code,
                        role = PillRole.PRIMARY,
                        large = true,
                        onClick = onScanQr,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PillButton(
                        text = "Scan Wi-Fi",
                        iconRes = R.drawable.ic_ph_wifi_high,
                        role = PillRole.TONAL,
                        large = false,
                        onClick = onScanWifi,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Cardless NEARBY LAPTOPS hairline list
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoEyebrow("NEARBY LAPTOPS", color = p.mute)
                    MonoEyebrow("UDP · 45920", color = p.link)
                }

                if (discoveredHosts.isEmpty()) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "No laptops found yet — tap Scan Wi-Fi",
                                style = OmalexyTypographyTokens.bodySm,
                                color = p.mute,
                            )
                        }
                        HairlineDivider()
                    }
                } else {
                    discoveredHosts.forEachIndexed { idx, host ->
                        val saved = !savedTokenProvider(host).isNullOrBlank()
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PhIcon(
                                    resId = R.drawable.ic_ph_laptop,
                                    tint = if (idx == 0) p.ink else p.body,
                                    size = 20.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = host.host,
                                        style = OmalexyTypographyTokens.bodyMdStrong,
                                        color = p.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${host.ip}:${host.tlsPort}",
                                        style = OmalexyTypographyTokens.captionMono,
                                        color = p.body,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                PillButton(
                                    text = if (saved) "Reconnect" else "Connect",
                                    role = if (idx == 0 || saved) PillRole.PRIMARY else PillRole.TONAL,
                                    onClick = { onConnectDiscovered(host) },
                                )
                            }
                            HairlineDivider()
                        }
                    }
                }
            }

            // Manual Connect hairline section
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Manual Connect",
                        style = OmalexyTypographyTokens.bodyMdStrong,
                        color = p.ink,
                    )
                    MonoEyebrow("TLS PINNED", color = p.mute)
                }
                HairlineDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MonoInputBox(
                        value = manualIp,
                        onValueChange = onManualIpChange,
                        placeholder = "Laptop IP",
                        modifier = Modifier.weight(2f),
                    )
                    MonoInputBox(
                        value = manualPort,
                        onValueChange = onManualPortChange,
                        placeholder = "Port",
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonoInputBox(
                        value = manualCode,
                        onValueChange = onManualCodeChange,
                        placeholder = "6-digit pairing code",
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f),
                    )
                    PillButton(
                        text = "Pair",
                        role = PillRole.TONAL,
                        onClick = onManualPair,
                    )
                }
            }
        }
    }
}

@Composable
fun MonoInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val p = LocalOmalexyPalette.current
    Box(
        modifier = modifier
            .clip(OmalexyShapes.sm)
            .background(p.tonal)
            .border(1.dp, p.divider, OmalexyShapes.sm)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = OmalexyTypographyTokens.codeTerminal,
                color = p.mute,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = OmalexyTypographyTokens.codeTerminal.copy(color = p.ink),
            cursorBrush = SolidColor(p.ink),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            visualTransformation = visualTransformation,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun SetupPermissionsThemeScreen(
    pairedHostName: String,
    permState: PermissionStatusState,
    onAllowNotifications: () -> Unit,
    onAllowCalls: () -> Unit,
    onAllowBluetooth: () -> Unit,
    onAllowStorage: () -> Unit,
    appearanceMode: ThemeAppearanceMode,
    onAppearanceModeChange: (ThemeAppearanceMode) -> Unit,
    themeSource: ThemeSource,
    onThemeSourceChange: (ThemeSource) -> Unit,
    selectedOmarchyPresetId: String,
    onSelectOmarchyPreset: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val hostLabel = pairedHostName.ifBlank { "THINKPAD-X1" }.uppercase()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 84.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MonoEyebrow("PAIRED · $hostLabel", color = p.link)
                Text(
                    text = "Finish Setup",
                    style = OmalexyTypographyTokens.displayLg,
                    color = p.ink,
                )
            }

            // Step 1: PERMISSIONS
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MonoEyebrow("PERMISSIONS", color = p.mute, modifier = Modifier.padding(bottom = 4.dp))
                PermissionHairlineRows(
                    state = permState,
                    showDescriptions = true,
                    onAllowNotifications = onAllowNotifications,
                    onAllowCalls = onAllowCalls,
                    onAllowBluetooth = onAllowBluetooth,
                    onAllowStorage = onAllowStorage,
                )
            }

            // Step 2: CHOOSE YOUR STYLE
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MonoEyebrow("CHOOSE YOUR STYLE", color = p.mute)

                AppearanceModeSegmentedPill(
                    selected = appearanceMode,
                    onSelect = onAppearanceModeChange,
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    // Row 1: Omalexy Default
                    ThemeSourceHairlineRow(
                        iconRes = R.drawable.ic_ph_palette,
                        label = "Omalexy Default (Minimal Monochrome)",
                        selected = themeSource == ThemeSource.DEFAULT,
                        onClick = { onThemeSourceChange(ThemeSource.DEFAULT) },
                    )
                    // Row 2: Follow Omarchy Desktop Live
                    ThemeSourceHairlineRow(
                        iconRes = null,
                        label = "Follow Omarchy Desktop Live",
                        selected = themeSource == ThemeSource.OMARCHY_LIVE,
                        onClick = { onThemeSourceChange(ThemeSource.OMARCHY_LIVE) },
                    )
                    // Row 3: Pick an Omarchy Theme
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Pick an Omarchy Theme",
                            style = if (themeSource == ThemeSource.OMARCHY_PRESET) OmalexyTypographyTokens.bodyMdStrong else OmalexyTypographyTokens.bodyMd,
                            color = if (themeSource == ThemeSource.OMARCHY_PRESET) p.ink else p.body,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemeEngine.OmarchyThemeGallery.forEach { spec ->
                                val active = themeSource == ThemeSource.OMARCHY_PRESET && selectedOmarchyPresetId == spec.id
                                Row(
                                    modifier = Modifier
                                        .clip(OmalexyShapes.pill)
                                        .background(p.tonal)
                                        .then(
                                            if (active) Modifier.border(1.dp, p.hairlineStrong, OmalexyShapes.pill)
                                            else Modifier
                                        )
                                        .clickable {
                                            onThemeSourceChange(ThemeSource.OMARCHY_PRESET)
                                            onSelectOmarchyPreset(spec.id)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(spec.dot1))
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(spec.dot2))
                                        Box(Modifier.size(10.dp).clip(CircleShape).background(spec.dot3))
                                    }
                                    Text(
                                        text = spec.name,
                                        style = OmalexyTypographyTokens.buttonSm,
                                        color = if (active) p.ink else p.body,
                                    )
                                    if (active) {
                                        PhIcon(R.drawable.ic_ph_check, tint = p.ink, size = 14.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Sticky Bottom Pill CTA
        Surface(
            color = p.canvasSoft.copy(alpha = 0.92f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Column {
                HairlineDivider()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    PillButton(
                        text = "Continue to Omalexy",
                        role = PillRole.PRIMARY,
                        large = true,
                        onClick = onContinue,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
fun AppearanceModeSegmentedPill(
    selected: ThemeAppearanceMode,
    onSelect: (ThemeAppearanceMode) -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(OmalexyShapes.pill)
            .background(p.tonal)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ThemeAppearanceMode.entries.forEach { mode ->
            val active = mode == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(OmalexyShapes.pill)
                    .background(if (active) p.primary else Color.Transparent)
                    .clickable { onSelect(mode) }
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = mode.label,
                    style = OmalexyTypographyTokens.buttonSm,
                    color = if (active) p.onPrimary else p.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun ThemeSourceHairlineRow(
    iconRes: Int?,
    label: String,
    selected: Boolean,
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
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (iconRes != null) {
                    PhIcon(resId = iconRes, tint = if (selected) p.ink else p.body, size = 20.dp)
                }
                Text(
                    text = label,
                    style = if (selected) OmalexyTypographyTokens.bodyMdStrong else OmalexyTypographyTokens.bodyMd,
                    color = if (selected) p.ink else p.body,
                )
            }
            if (selected) {
                PhIcon(R.drawable.ic_ph_check, tint = p.link, size = 16.dp)
            }
        }
        HairlineDivider()
    }
}
