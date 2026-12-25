package com.omalexy.companion.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omalexy.companion.HerdrSessionInfo
import com.omalexy.companion.LinkState
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.R
import com.omalexy.companion.terminal.TerminalCanvasView
import com.omalexy.companion.terminal.TerminalColors
import com.omalexy.companion.terminal.VtTerminalBuffer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    ptyOpen: Boolean,
    ptyMode: String,
    ptyHerdrSession: String,
    herdrAvailable: Boolean,
    herdrSessions: List<HerdrSessionInfo>,
    terminalBuffer: VtTerminalBuffer,
    onOpenSession: (mode: String, herdrSession: String) -> Unit,
    onRefreshHerdrSessions: () -> Unit,
    onResizePty: (cols: Int, rows: Int) -> Unit,
    onClearTerminal: () -> Unit,
    onSendBytes: (ByteArray) -> Unit,
    onSendCommandLine: (String) -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    var fontSp by remember { mutableFloatStateOf(9.0f) }
    var termCols by remember { mutableIntStateOf(80) }
    var termRows by remember { mutableIntStateOf(24) }
    var showSnippets by remember { mutableStateOf(false) }
    var showSessionSheet by remember { mutableStateOf(false) }
    var stickyCtrl by remember { mutableStateOf(false) }
    var stickyAlt by remember { mutableStateOf(false) }
    var scrollOffset by remember { mutableIntStateOf(0) }
    var canvasViewRef by remember { mutableStateOf<TerminalCanvasView?>(null) }

    val termColors = remember(p) {
        TerminalColors(
            background = p.log.toArgb(),
            foreground = p.ink.toArgb(),
            cursor = p.primary.toArgb(),
            cursorText = p.onPrimary.toArgb(),
            isLight = p.isLight,
        )
    }

    LaunchedEffect(Unit) {
        // Collect the terminal revision here instead of at the root of the app,
        // so PTY output only redraws the terminal view rather than recomposing
        // the whole companion UI on every chunk.
        LinkState.terminalRevision.collect {
            canvasViewRef?.refreshFromBuffer()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .imePadding()
            .padding(bottom = if (imeVisible) 0.dp else 76.dp),
    ) {
        // Compact Top Bar with Herdr / Shell session selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .weight(1f)
                    .clip(OmalexyShapes.pill)
                    .clickable {
                        onRefreshHerdrSessions()
                        showSessionSheet = true
                    }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
            ) {
                StatusDot(color = if (ptyOpen) p.link else p.warning, size = 7.dp)
                val badgeText = when {
                    !ptyOpen -> "OFFLINE"
                    ptyMode == "herdr" -> "HERDR · ${ptyHerdrSession.ifBlank { "default" }} · ${termCols}×${termRows}"
                    else -> "SHELL · ${termCols}×${termRows}"
                }
                Text(
                    text = badgeText,
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PhIcon(
                    resId = R.drawable.ic_ph_caret_right,
                    contentDescription = "Switch session",
                    tint = p.mute,
                    size = 12.dp,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.sm)
                        .background(p.tonal)
                        .clickable { fontSp = (fontSp - 1.0f).coerceAtLeast(6.0f) }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text("A-", style = OmalexyTypographyTokens.captionMono, color = p.body)
                }
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.sm)
                        .background(p.tonal)
                        .clickable { fontSp = (fontSp + 1.0f).coerceAtMost(18.0f) }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text("A+", style = OmalexyTypographyTokens.captionMono, color = p.body)
                }
                IconButton(
                    onClick = { canvasViewRef?.showSoftKeyboard() },
                    modifier = Modifier.size(30.dp),
                ) {
                    PhIcon(
                        resId = R.drawable.ic_ph_keyboard,
                        contentDescription = "Show keyboard",
                        tint = p.body,
                        size = 16.dp,
                    )
                }
                IconButton(
                    onClick = { showSnippets = !showSnippets },
                    modifier = Modifier.size(30.dp),
                ) {
                    PhIcon(
                        resId = R.drawable.ic_ph_lightning,
                        contentDescription = "Quick Snippets",
                        tint = if (showSnippets) p.link else p.body,
                        size = 16.dp,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.tonal)
                        .clickable(onClick = onClearTerminal)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text("Clear", style = OmalexyTypographyTokens.captionMono, color = p.body)
                }
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.tonal)
                        .clickable { onOpenSession(ptyMode, ptyHerdrSession) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(if (ptyOpen) "Sync" else "Connect", style = OmalexyTypographyTokens.captionMono, color = p.ink)
                }
            }
        }
        HairlineDivider()

        AnimatedVisibility(visible = showSnippets) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val snippets = buildList {
                        if (herdrAvailable && ptyMode != "herdr") add("herdr")
                        addAll(listOf("ls -la", "git status", "htop", "free -h", "fastfetch"))
                    }
                    snippets.forEach { snippet ->
                        Box(
                            modifier = Modifier
                                .clip(OmalexyShapes.pill)
                                .background(p.tonal)
                                .clickable {
                                    onSendCommandLine(snippet)
                                    showSnippets = false
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(snippet, style = OmalexyTypographyTokens.captionMono, color = p.ink)
                        }
                    }
                }
                HairlineDivider()
            }
        }

        // Direct Interactive Terminal Canvas (tap anywhere to type straight into PTY)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(p.log),
        ) {
            AndroidView(
                factory = { ctx ->
                    TerminalCanvasView(ctx).apply {
                        setPadding(10, 10, 10, 10)
                        this.buffer = terminalBuffer
                        this.onSendBytes = onSendBytes
                        this.onGridResized = { cols, rows ->
                            termCols = cols
                            termRows = rows
                            onResizePty(cols, rows)
                        }
                        this.onScrollOffsetChanged = { scrollOffset = it }
                        this.onFontSizeChanged = { next -> fontSp = next }
                        this.onConsumeStickyModifiers = {
                            stickyCtrl = false
                            stickyAlt = false
                        }
                        applyTheme(termColors, fontSp)
                        canvasViewRef = this
                    }
                },
                update = { view ->
                    view.buffer = terminalBuffer
                    view.onSendBytes = onSendBytes
                    view.onGridResized = { cols, rows ->
                        termCols = cols
                        termRows = rows
                        onResizePty(cols, rows)
                    }
                    view.onScrollOffsetChanged = { scrollOffset = it }
                    view.onFontSizeChanged = { next -> fontSp = next }
                    view.stickyCtrl = stickyCtrl
                    view.stickyAlt = stickyAlt
                    view.onConsumeStickyModifiers = {
                        stickyCtrl = false
                        stickyAlt = false
                    }
                    view.applyTheme(termColors, fontSp)
                    canvasViewRef = view
                },
                modifier = Modifier.fillMaxSize(),
            )

            if (scrollOffset > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .clip(OmalexyShapes.pill)
                        .background(p.dock)
                        .border(1.dp, p.dockRim, OmalexyShapes.pill)
                        .clickable { canvasViewRef?.scrollToBottom() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = "↓ Bottom ($scrollOffset)",
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.ink,
                    )
                }
            }
        }

        HairlineDivider()

        // Bottom Dock: Extra Keys + Herdr Prefix on Left, BlackBerry-style Trackball Cursor Puck on Right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(p.canvasSoft)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    // Sticky Ctrl / Alt modifiers + Herdr Ctrl+Space prefix
                    TermKeyChip(
                        label = "Ctrl",
                        active = stickyCtrl,
                        onClick = { stickyCtrl = !stickyCtrl },
                    )
                    TermKeyChip(
                        label = "Alt",
                        active = stickyAlt,
                        onClick = { stickyAlt = !stickyAlt },
                    )
                    if (ptyMode == "herdr" || herdrAvailable) {
                        TermKeyChip(
                            label = "Prefix",
                            active = false,
                            accent = true,
                            onClick = {
                                canvasViewRef?.scrollToBottom()
                                onSendBytes(byteArrayOf(0x00)) // Ctrl+Space (NUL)
                            },
                        )
                    }
                    listOf(
                        "Esc" to byteArrayOf(0x1B),
                        "Tab" to byteArrayOf(0x09),
                        "Ctrl+C" to byteArrayOf(0x03),
                        "Ctrl+D" to byteArrayOf(0x04),
                        "Ctrl+Z" to byteArrayOf(0x1A),
                        "Ctrl+L" to byteArrayOf(0x0C),
                    ).forEach { (label, bytes) ->
                        TermKeyChip(
                            label = label,
                            onClick = {
                                canvasViewRef?.scrollToBottom()
                                onSendBytes(bytes)
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    listOf(
                        "Enter" to byteArrayOf(0x0D),
                        "/" to "/".toByteArray(),
                        "-" to "-".toByteArray(),
                        "|" to "|".toByteArray(),
                        "~" to "~".toByteArray(),
                        "Home" to "\u001B[H".toByteArray(),
                        "End" to "\u001B[F".toByteArray(),
                        "PgUp" to "\u001B[5~".toByteArray(),
                        "PgDn" to "\u001B[6~".toByteArray(),
                    ).forEach { (label, bytes) ->
                        TermKeyChip(
                            label = label,
                            onClick = {
                                canvasViewRef?.scrollToBottom()
                                onSendBytes(bytes)
                            },
                        )
                    }
                }
            }

            // Digital BlackBerry-style Trackball Cursor Puck
            BlackBerryTrackballPuck(
                onArrow = { dir ->
                    canvasViewRef?.scrollToBottom()
                    val appCursor = terminalBuffer.currentAppCursorKeys()
                    val seq = when (dir) {
                        TrackDirection.UP -> if (appCursor) "\u001BOA" else "\u001B[A"
                        TrackDirection.DOWN -> if (appCursor) "\u001BOB" else "\u001B[B"
                        TrackDirection.LEFT -> if (appCursor) "\u001BOD" else "\u001B[D"
                        TrackDirection.RIGHT -> if (appCursor) "\u001BOC" else "\u001B[C"
                    }
                    onSendBytes(seq.toByteArray(Charsets.US_ASCII))
                },
                onCenterTap = {
                    canvasViewRef?.scrollToBottom()
                    canvasViewRef?.showSoftKeyboard()
                    onSendBytes(byteArrayOf(0x0D))
                },
            )
        }
    }

    if (showSessionSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSessionSheet = false },
            containerColor = p.canvas,
            contentColor = p.ink,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Terminal Connection", style = OmalexyTypographyTokens.titleSm, color = p.ink)
                Text(
                    text = if (herdrAvailable) {
                        "Attach directly to a persistent Herdr workspace on your laptop, or open a standalone shell."
                    } else {
                        "Herdr is not detected on your laptop; using standalone interactive shell."
                    },
                    style = OmalexyTypographyTokens.bodySm,
                    color = p.body,
                )

                if (herdrAvailable) {
                    val sessions = herdrSessions.ifEmpty {
                        listOf(HerdrSessionInfo("default", "ready", ""))
                    }
                    sessions.forEach { sess ->
                        val selected = ptyMode == "herdr" && (ptyHerdrSession == sess.name || (ptyHerdrSession.isBlank() && sess.name == "default"))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(OmalexyShapes.md)
                                .background(if (selected) p.tonal else p.canvasSoft)
                                .border(1.dp, if (selected) p.primary else p.divider, OmalexyShapes.md)
                                .clickable {
                                    showSessionSheet = false
                                    onOpenSession("herdr", sess.name)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                StatusDot(
                                    color = if (sess.status == "running") p.link else p.mute,
                                    size = 8.dp,
                                )
                                Column {
                                    Text(
                                        text = "Herdr · ${sess.name}",
                                        style = OmalexyTypographyTokens.bodyMdStrong,
                                        color = p.ink,
                                    )
                                    Text(
                                        text = if (sess.directory.isNotBlank()) "${sess.status} · ${sess.directory}" else sess.status,
                                        style = OmalexyTypographyTokens.captionMono,
                                        color = p.mute,
                                    )
                                }
                            }
                            if (selected) {
                                Text("ACTIVE", style = OmalexyTypographyTokens.captionMono, color = p.link)
                            }
                        }
                    }
                }

                val shellSelected = ptyMode == "shell"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(OmalexyShapes.md)
                        .background(if (shellSelected) p.tonal else p.canvasSoft)
                        .border(1.dp, if (shellSelected) p.primary else p.divider, OmalexyShapes.md)
                        .clickable {
                            showSessionSheet = false
                            onOpenSession("shell", ptyHerdrSession)
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("Standalone Shell", style = OmalexyTypographyTokens.bodyMdStrong, color = p.ink)
                        Text("Fresh PTY running your laptop's default \$SHELL", style = OmalexyTypographyTokens.captionMono, color = p.mute)
                    }
                    if (shellSelected) {
                        Text("ACTIVE", style = OmalexyTypographyTokens.captionMono, color = p.link)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun TermKeyChip(
    label: String,
    active: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val bg = when {
        active -> p.primary
        accent -> p.link.copy(alpha = 0.18f)
        else -> p.tonal
    }
    val fg = when {
        active -> p.onPrimary
        accent -> p.link
        else -> p.ink
    }
    Box(
        modifier = Modifier
            .clip(OmalexyShapes.xs)
            .background(bg)
            .border(1.dp, if (accent) p.link.copy(alpha = 0.45f) else p.divider, OmalexyShapes.xs)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text(label, style = OmalexyTypographyTokens.captionMono, color = fg)
    }
}

private enum class TrackDirection { UP, DOWN, LEFT, RIGHT }

/**
 * Digital BlackBerry-style round optical trackball puck.
 * - Zero-lag 1:1 thumb tracking while dragged; springs smoothly back to center on release.
 * - Gentle micro-nudge precision: small slight moves step 1 character cleanly without
 *   overshooting, and holding slightly off-center repeats slowly (~3 chars/sec).
 * - Full-rim push accelerates smoothly for quick line sweeps or scrolling.
 * - Tapping the center puck sends Enter and focuses the terminal keyboard.
 */
@Composable
private fun BlackBerryTrackballPuck(
    onArrow: (TrackDirection) -> Unit,
    onCenterTap: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val view = LocalView.current
    val density = LocalDensity.current
    val maxTravelPx = with(density) { 24.dp.toPx() }
    val stepPx = with(density) { 15.dp.toPx() }
    val slowHoldThresholdPx = maxTravelPx * 0.28f
    val fastRimThresholdPx = maxTravelPx * 0.72f
    val tapThresholdPx = with(density) { 6.dp.toPx() }

    val latestOnArrow by rememberUpdatedState(onArrow)
    val latestOnCenterTap by rememberUpdatedState(onCenterTap)

    var rawOffset by remember { mutableStateOf(Offset.Zero) }
    var isDragging by remember { mutableStateOf(false) }
    var lastPulseDir by remember { mutableStateOf<TrackDirection?>(null) }
    val scope = rememberCoroutineScope()
    val puckAnim = remember { Animatable(Offset.Zero, Offset.VectorConverter) }

    val holdDir = remember(rawOffset, isDragging) {
        if (!isDragging) null
        else {
            val ax = abs(rawOffset.x)
            val ay = abs(rawOffset.y)
            val mag = hypot(ax, ay)
            if (mag < slowHoldThresholdPx) null
            else if (ax > ay) {
                if (rawOffset.x > 0f) TrackDirection.RIGHT else TrackDirection.LEFT
            } else {
                if (rawOffset.y > 0f) TrackDirection.DOWN else TrackDirection.UP
            }
        }
    }

    val highlightDir = holdDir ?: if (isDragging) lastPulseDir else null

    // Gentle slow-step repeat when held slightly off-center; faster only near outer rim
    LaunchedEffect(isDragging, holdDir) {
        val dir = holdDir ?: return@LaunchedEffect
        delay(290L)
        while (isDragging) {
            latestOnArrow(dir)
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val mag = hypot(rawOffset.x, rawOffset.y)
            val intervalMs = if (mag < fastRimThresholdPx) {
                val slowRatio = ((mag - slowHoldThresholdPx) / (fastRimThresholdPx - slowHoldThresholdPx)).coerceIn(0f, 1f)
                (330L - (140L * slowRatio).toLong()).coerceIn(190L, 330L)
            } else {
                val rimRatio = ((mag - fastRimThresholdPx) / (maxTravelPx - fastRimThresholdPx)).coerceIn(0f, 1f)
                (165L - (90L * rimRatio).toLong()).coerceIn(75L, 165L)
            }
            delay(intervalMs)
        }
    }

    Box(
        modifier = Modifier
            .size(78.dp)
            .clip(CircleShape)
            .background(p.canvas)
            .border(
                width = if (highlightDir != null) 1.5.dp else 1.dp,
                color = if (highlightDir != null) p.primary.copy(alpha = 0.8f) else p.divider,
                shape = CircleShape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    isDragging = true
                    var totalTravel = 0f
                    var accumX = 0f
                    var accumY = 0f
                    var emittedAnyStep = false
                    var lastSnapNs = 0L
                    var lastPos = down.position
                    rawOffset = Offset.Zero
                    lastPulseDir = null

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                        if (change == null || !change.pressed) break
                        val delta = change.position - lastPos
                        lastPos = change.position
                        totalTravel += hypot(delta.x, delta.y)

                        val candidate = rawOffset + delta
                        val dist = hypot(candidate.x, candidate.y)
                        rawOffset = if (dist > maxTravelPx && dist > 0f) {
                            candidate * (maxTravelPx / dist)
                        } else {
                            candidate
                        }
                        val snapped = rawOffset
                        val nowNs = System.nanoTime()
                        if (nowNs - lastSnapNs >= 16_000_000L) {
                            lastSnapNs = nowNs
                            scope.launch { puckAnim.snapTo(snapped) }
                        }

                        // Deliberate 1-char incremental stepping on gentle roll
                        accumX += delta.x
                        accumY += delta.y

                        if (abs(accumX) >= stepPx) {
                            val dir = if (accumX > 0f) TrackDirection.RIGHT else TrackDirection.LEFT
                            accumX -= if (accumX > 0f) stepPx else -stepPx
                            accumY *= 0.45f
                            lastPulseDir = dir
                            emittedAnyStep = true
                            latestOnArrow(dir)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        if (abs(accumY) >= stepPx) {
                            val dir = if (accumY > 0f) TrackDirection.DOWN else TrackDirection.UP
                            accumY -= if (accumY > 0f) stepPx else -stepPx
                            accumX *= 0.45f
                            lastPulseDir = dir
                            emittedAnyStep = true
                            latestOnArrow(dir)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }

                        change.consume()
                    }

                    val wasTap = !emittedAnyStep && totalTravel < tapThresholdPx
                    isDragging = false
                    rawOffset = Offset.Zero
                    lastPulseDir = null
                    scope.launch {
                        puckAnim.animateTo(
                            Offset.Zero,
                            spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                        )
                    }
                    if (wasTap) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        latestOnCenterTap()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val edgeR = size.minDimension * 0.40f
            val dotR = size.minDimension * 0.044f

            fun indicatorColor(dir: TrackDirection) =
                if (highlightDir == dir) p.primary else p.mute.copy(alpha = 0.55f)

            drawCircle(indicatorColor(TrackDirection.UP), radius = dotR, center = c + Offset(0f, -edgeR))
            drawCircle(indicatorColor(TrackDirection.DOWN), radius = dotR, center = c + Offset(0f, edgeR))
            drawCircle(indicatorColor(TrackDirection.LEFT), radius = dotR, center = c + Offset(-edgeR, 0f))
            drawCircle(indicatorColor(TrackDirection.RIGHT), radius = dotR, center = c + Offset(edgeR, 0f))

            // Subtle inner guide ring
            drawCircle(
                color = p.divider.copy(alpha = 0.7f),
                radius = size.minDimension * 0.28f,
                center = c,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f),
            )

            // Tactile trackball sphere with center highlight
            // Read Animatable.value in draw phase so spring/drag frames skip recomposition.
            val puckCenter = c + puckAnim.value
            val puckRadius = size.minDimension * 0.235f
            drawCircle(
                color = if (isDragging) p.primary else p.tonal,
                radius = puckRadius,
                center = puckCenter,
            )
            drawCircle(
                color = if (isDragging) p.primary else p.body.copy(alpha = 0.5f),
                radius = puckRadius,
                center = puckCenter,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f),
            )
            drawCircle(
                color = if (isDragging) p.onPrimary.copy(alpha = 0.28f) else p.ink.copy(alpha = 0.14f),
                radius = puckRadius * 0.52f,
                center = puckCenter,
            )
            drawCircle(
                color = if (isDragging) p.onPrimary else p.ink,
                radius = puckRadius * 0.22f,
                center = puckCenter,
            )
        }
    }
}
