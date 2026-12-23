package com.omalexy.companion.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R

@Composable
fun PhIcon(
    @DrawableRes resId: Int,
    contentDescription: String? = null,
    tint: Color = LocalOmalexyPalette.current.ink,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = painterResource(id = resId),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    val p = LocalOmalexyPalette.current
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        thickness = 1.dp,
        color = p.divider,
    )
}

@Composable
fun MonoEyebrow(
    text: String,
    color: Color = LocalOmalexyPalette.current.mute,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(),
        style = OmalexyTypographyTokens.captionMono,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

enum class PillRole { PRIMARY, TONAL, DANGER }

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: PillRole = PillRole.PRIMARY,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
    large: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = if (large) 12.dp else 9.dp),
) {
    val p = LocalOmalexyPalette.current
    val bg = when (role) {
        PillRole.PRIMARY -> p.primary
        PillRole.TONAL -> p.tonal
        PillRole.DANGER -> p.error
    }
    val fg = when (role) {
        PillRole.PRIMARY -> p.onPrimary
        PillRole.TONAL -> p.ink
        PillRole.DANGER -> Color.White
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = OmalexyShapes.pill,
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = fg,
            disabledContainerColor = bg.copy(alpha = 0.4f),
            disabledContentColor = fg.copy(alpha = 0.5f),
        ),
        contentPadding = contentPadding,
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
        modifier = modifier,
    ) {
        if (iconRes != null) {
            PhIcon(resId = iconRes, tint = fg, size = if (large) 20.dp else 16.dp)
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = if (large) OmalexyTypographyTokens.buttonLg else OmalexyTypographyTokens.buttonSm,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun CompactChip(
    text: String,
    selected: Boolean = false,
    accentSoft: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalOmalexyPalette.current
    val bg = when {
        selected && accentSoft -> p.successSoft
        selected -> p.primary
        else -> p.tonal
    }
    val fg = when {
        selected && accentSoft -> p.link
        selected -> p.onPrimary
        else -> p.body
    }
    Box(
        modifier = modifier
            .clip(OmalexyShapes.pill)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = OmalexyTypographyTokens.captionMono,
            color = fg,
            maxLines = 1,
        )
    }
}

private data class NavTabSpec(
    val index: Int,
    val label: String,
    @DrawableRes val regularIcon: Int,
    @DrawableRes val fillIcon: Int,
)

private val mainNavTabs = listOf(
    NavTabSpec(0, "Home", R.drawable.ic_ph_house, R.drawable.ic_ph_house_fill),
    NavTabSpec(1, "Control", R.drawable.ic_ph_cursor_click, R.drawable.ic_ph_cursor_click_fill),
    NavTabSpec(2, "Remote", R.drawable.ic_ph_sliders_horizontal, R.drawable.ic_ph_sliders_horizontal_fill),
    NavTabSpec(3, "Terminal", R.drawable.ic_ph_terminal_window, R.drawable.ic_ph_terminal_window_fill),
    NavTabSpec(4, "Omarchy", R.drawable.ic_ph_command, R.drawable.ic_ph_command_fill),
)

@Composable
fun FloatingPillDock(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalOmalexyPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = OmalexyShapes.pill,
            color = p.dock,
            shadowElevation = 12.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .border(1.dp, p.dockRim, OmalexyShapes.pill),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                mainNavTabs.forEach { tab ->
                    val active = tab.index == selectedTab
                    val tint by animateColorAsState(
                        targetValue = if (active) {
                            if (p.syncedThemeName != null) p.primary else p.ink
                        } else {
                            p.mute
                        },
                        label = "navTint",
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(OmalexyShapes.pill)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onSelectTab(tab.index) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        PhIcon(
                            resId = if (active) tab.fillIcon else tab.regularIcon,
                            contentDescription = tab.label,
                            tint = tint,
                            size = 20.dp,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = tab.label,
                            style = OmalexyTypographyTokens.captionMono,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

data class PermissionStatusState(
    val notificationSync: Boolean,
    val callAndCallerId: Boolean,
    val bluetoothAudio: Boolean,
    val fullFileAccess: Boolean,
)

@Composable
fun PermissionHairlineRows(
    state: PermissionStatusState,
    showDescriptions: Boolean,
    onAllowNotifications: () -> Unit,
    onAllowCalls: () -> Unit,
    onAllowBluetooth: () -> Unit,
    onAllowStorage: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        PermissionRowItem(
            iconRes = R.drawable.ic_ph_bell,
            title = "Notification Sync",
            subtitle = if (showDescriptions) "Mirror & reply from desktop" else null,
            granted = state.notificationSync,
            onAllow = onAllowNotifications,
        )
        PermissionRowItem(
            iconRes = R.drawable.ic_ph_phone,
            title = "Call & Caller ID",
            subtitle = if (showDescriptions) "Incoming call alerts on laptop" else null,
            granted = state.callAndCallerId,
            onAllow = onAllowCalls,
        )
        PermissionRowItem(
            iconRes = R.drawable.ic_ph_bluetooth,
            title = "Bluetooth Audio",
            subtitle = if (showDescriptions) "Route call audio to desktop" else null,
            granted = state.bluetoothAudio,
            onAllow = onAllowBluetooth,
        )
        PermissionRowItem(
            iconRes = R.drawable.ic_ph_folder,
            title = "Full File Access",
            subtitle = if (showDescriptions) "Wireless phone storage browsing" else null,
            granted = state.fullFileAccess,
            onAllow = onAllowStorage,
        )
    }
}

@Composable
private fun PermissionRowItem(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String?,
    granted: Boolean,
    onAllow: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PhIcon(
                resId = iconRes,
                tint = if (granted) p.ink else p.body,
                size = 20.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (subtitle != null) OmalexyTypographyTokens.bodyMdStrong else OmalexyTypographyTokens.bodySm,
                    color = p.ink,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.body,
                    )
                }
            }
            if (granted) {
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.successSoft)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Granted",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.link,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.tonal)
                        .clickable(onClick = onAllow)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Allow",
                        style = OmalexyTypographyTokens.buttonSm,
                        color = p.ink,
                    )
                }
            }
        }
        HairlineDivider()
    }
}

@Composable
fun StatusDot(
    color: Color,
    size: Dp = 7.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color),
    )
}
