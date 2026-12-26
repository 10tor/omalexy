package com.omalexy.companion.ui

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.conflate
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omalexy.companion.LocalOmalexyPalette
import com.omalexy.companion.OmalexyShapes
import com.omalexy.companion.OmalexyTypographyTokens
import com.omalexy.companion.OmarchyMenuEntry
import com.omalexy.companion.R

@Composable
fun OmarchyScreen(
    parentRoute: String,
    canGoBack: Boolean,
    menuItems: List<OmarchyMenuEntry>,
    noticeText: String,
    errorText: String,
    midiAvailable: Boolean,
    hasActivePtyTask: () -> Boolean,
    onToggleLaptopMenu: () -> Unit,
    onCloseLaptopMenu: () -> Unit,
    onSelectCategory: (String) -> Unit,
    onSearchQuery: (String) -> Unit,
    onBackRoute: () -> Unit,
    onClickMenuItem: (OmarchyMenuEntry) -> Unit,
    onOpenLiveOutputSheet: () -> Unit,
    onOpenMidiPad: () -> Unit,
    onOpenFocusTimer: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    var search by remember { mutableStateOf("") }

    val breadcrumb = if (parentRoute == "root" || parentRoute.isBlank()) {
        "Root"
    } else {
        "Root › " + parentRoute.split(".").joinToString(" › ") {
            it.replaceFirstChar { c -> c.uppercase() }
        }
    }

    val uniqueMenuItems = remember(menuItems) { menuItems.distinctBy { it.stableKey() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
        // Open Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (canGoBack) {
                    IconButton(onClick = onBackRoute, modifier = Modifier.size(34.dp)) {
                        PhIcon(R.drawable.ic_ph_arrow_left, contentDescription = "Back", tint = p.body, size = 18.dp)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Omarchy",
                        style = OmalexyTypographyTokens.displayLg,
                        color = p.ink,
                    )
                    Text(
                        text = breadcrumb,
                        style = OmalexyTypographyTokens.captionMono,
                        color = p.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val showPtyChip by remember(hasActivePtyTask) {
                    derivedStateOf { hasActivePtyTask() }
                }
                if (showPtyChip) {
                    CompactChip(
                        text = "PTY",
                        selected = true,
                        accentSoft = true,
                        onClick = onOpenLiveOutputSheet,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(OmalexyShapes.pill)
                        .background(p.tonal)
                        .clickable(onClick = onToggleLaptopMenu)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text("Laptop Menu", style = OmalexyTypographyTokens.buttonSm, color = p.ink)
                }
            }
        }

        // Quick Category Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                "Root" to "root",
                "Apps" to "apps",
                "Install" to "install",
                "Remove" to "remove",
                "Appearance" to "appearance",
                "Themes" to "appearance.theme",
                "Trigger" to "trigger",
                "Setup" to "setup",
                "System" to "system",
            ).forEach { (label, route) ->
                CompactChip(
                    text = label,
                    selected = parentRoute == route,
                    onClick = {
                        search = ""
                        onSelectCategory(route)
                    },
                )
            }
        }

        // Clean Borderless Search Bar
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
                if (search.isEmpty()) {
                    Text(
                        text = "Search Omarchy menu...",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.mute,
                    )
                }
                BasicTextField(
                    value = search,
                    onValueChange = {
                        search = it
                        onSearchQuery(it)
                    },
                    singleLine = true,
                    textStyle = OmalexyTypographyTokens.bodySm.copy(color = p.ink),
                    cursorBrush = SolidColor(p.ink),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (search.isNotEmpty()) {
                Text(
                    text = "✕",
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.mute,
                    modifier = Modifier.clickable {
                        search = ""
                        onSearchQuery("")
                    },
                )
            }
        }

        if (errorText.isNotBlank() || noticeText.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = errorText.ifBlank { noticeText },
                    style = OmalexyTypographyTokens.captionMono,
                    color = if (errorText.isNotBlank()) p.error else p.link,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Close Menu",
                    style = OmalexyTypographyTokens.captionMono,
                    color = p.mute,
                    modifier = Modifier
                        .clip(OmalexyShapes.sm)
                        .clickable(onClick = onCloseLaptopMenu)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        // Cardless Hairline-Divided Menu Rows
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 124.dp),
        ) {
        if (uniqueMenuItems.isEmpty()) {
            item(key = "empty") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No Omarchy menu entries here.",
                        style = OmalexyTypographyTokens.bodySm,
                        color = p.mute,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    HairlineDivider()
                }
            }
        } else {
            items(
                items = uniqueMenuItems,
                key = { entry -> entry.stableKey() },
            ) { entry ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onClickMenuItem(entry) }
                            .padding(vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = entry.label,
                                style = OmalexyTypographyTokens.bodyMdStrong,
                                color = p.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.description.isNotBlank()) {
                                Text(
                                    text = entry.description,
                                    style = OmalexyTypographyTokens.bodySm,
                                    color = p.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (entry.hasChildren && entry.kind == "menu") {
                            PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
                        } else {
                            Text(
                                text = "Run",
                                style = OmalexyTypographyTokens.captionMono,
                                color = p.link,
                            )
                        }
                    }
                    HairlineDivider()
                }
            }
        }

        // PRO TOOLS Section
        item(key = "pro_tools") {
        Column(
            modifier = Modifier.padding(top = 26.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MonoEyebrow("PRO TOOLS", color = p.mute, modifier = Modifier.padding(bottom = 4.dp))

            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenMidiPad)
                        .padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        PhIcon(R.drawable.ic_ph_music_notes_simple, tint = p.ink, size = 20.dp)
                        Column {
                            Text(
                                text = "Virtual MIDI Pad & CC",
                                style = OmalexyTypographyTokens.bodyMdStrong,
                                color = p.ink,
                            )
                            if (!midiAvailable) {
                                Text(
                                    text = "ALSA MIDI offline on laptop",
                                    style = OmalexyTypographyTokens.captionMono,
                                    color = p.mute,
                                )
                            }
                        }
                    }
                    PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
                }
                HairlineDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenFocusTimer)
                        .padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        PhIcon(R.drawable.ic_ph_timer, tint = p.ink, size = 20.dp)
                        Text(
                            text = "Focus Timer",
                            style = OmalexyTypographyTokens.bodyMdStrong,
                            color = p.ink,
                        )
                    }
                    PhIcon(R.drawable.ic_ph_caret_right, tint = p.mute, size = 16.dp)
                }
                HairlineDivider()
            }
        }
        }
        }
    }
}

private fun OmarchyMenuEntry.stableKey(): String = "$parent:$id"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmarchyLiveOutputSheet(
    title: String,
    output: () -> String,
    onSendInput: (String) -> Unit,
    onSendCtrlC: () -> Unit,
    onClose: () -> Unit,
    lines: (() -> List<String>)? = null,
    isFinished: (() -> Boolean)? = null,
    outputSeq: (() -> Long)? = null,
) {
    val p = LocalOmalexyPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var replyText by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val listState = rememberLazyListState()
    val finished = if (isFinished != null) {
        isFinished()
    } else {
        val currentOutput = output()
        remember(currentOutput) { currentOutput.contains("[Finished") }
    }
    val outputLines = if (lines != null) {
        if (finished) emptyList() else lines()
    } else {
        val currentOutput = output()
        remember(currentOutput, finished) {
            if (finished || currentOutput.isBlank()) emptyList() else currentOutput.split('\n')
        }
    }

    val latestOutputLines = androidx.compose.runtime.rememberUpdatedState(outputLines)
    val latestFinished = androidx.compose.runtime.rememberUpdatedState(finished)
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow {
            Pair(outputSeq?.invoke() ?: output().length.toLong(), latestFinished.value)
        }
            .conflate()
            .collect { (_, isDone) ->
                if (isDone) {
                    androidx.compose.runtime.withFrameNanos {}
                    scrollState.scrollTo(scrollState.maxValue)
                } else {
                    val curLines = latestOutputLines.value
                    if (curLines.isNotEmpty()) {
                        listState.scrollToItem(curLines.lastIndex)
                    }
                }
                kotlinx.coroutines.delay(32L)
            }
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheetState,
        containerColor = p.canvas,
        contentColor = p.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Sheet Header
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    MonoEyebrow("OMARCHY TASK · LIVE PTY", color = p.mute)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(color = if (finished) p.success else p.link, size = 6.dp)
                        MonoEyebrow(if (finished) "DONE" else "RUNNING", color = if (finished) p.success else p.link)
                    }
                }
                Text(
                    text = title.ifBlank { "Omarchy Live Output" },
                    style = OmalexyTypographyTokens.displayMd,
                    color = p.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Monospace Streaming Log Box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 280.dp)
                    .clip(OmalexyShapes.md)
                    .background(p.log)
                    .border(1.dp, p.divider, OmalexyShapes.md)
                    .padding(12.dp),
            ) {
                if (finished) {
                    val finalOutput = output()
                    SelectionContainer {
                        Text(
                            text = finalOutput.ifBlank { "Starting task..." },
                            style = OmalexyTypographyTokens.codeTerminal,
                            color = p.body,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(scrollState),
                        )
                    }
                } else if (outputLines.isEmpty()) {
                    Text(
                        text = "Starting task...",
                        style = OmalexyTypographyTokens.codeTerminal,
                        color = p.body,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(outputLines) { line ->
                            Text(
                                text = line,
                                style = OmalexyTypographyTokens.codeTerminal,
                                color = p.body,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // Quick Reply & Input Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillButton(
                    text = "Y",
                    role = PillRole.PRIMARY,
                    onClick = { onSendInput("y\n") },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                )
                PillButton(
                    text = "n",
                    role = PillRole.TONAL,
                    onClick = { onSendInput("n\n") },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(OmalexyShapes.pill)
                        .background(p.canvasSoft2)
                        .border(1.dp, p.divider, OmalexyShapes.pill)
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (replyText.isEmpty()) {
                                Text("Reply...", style = OmalexyTypographyTokens.codeTerminal, color = p.mute)
                            }
                            BasicTextField(
                                value = replyText,
                                onValueChange = { replyText = it },
                                singleLine = true,
                                textStyle = OmalexyTypographyTokens.codeTerminal.copy(color = p.ink),
                                cursorBrush = SolidColor(p.ink),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = {
                                    onSendInput(replyText + "\n")
                                    replyText = ""
                                }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(p.tonal)
                                .clickable {
                                    onSendInput(replyText + "\n")
                                    replyText = ""
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            PhIcon(R.drawable.ic_ph_paper_plane_right, tint = p.ink, size = 15.dp)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillButton(
                    text = "Ctrl+C",
                    role = PillRole.TONAL,
                    onClick = onSendCtrlC,
                    modifier = Modifier.weight(1f),
                )
                PillButton(
                    text = "Close",
                    role = PillRole.TONAL,
                    onClick = onClose,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VirtualMidiScreen(
    midiAvailable: Boolean,
    channel: Int,
    onSelectChannel: (Int) -> Unit,
    onSendMidi: (kind: String, data1: Int, data2: Int) -> Unit,
    onBack: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    var cc1 by remember { mutableFloatStateOf(64f) }
    var cc74 by remember { mutableFloatStateOf(98f) }
    var cc11 by remember { mutableFloatStateOf(112f) }

    val padRows = remember {
        listOf(
            "PAD 01" to 48, "PAD 02" to 49, "PAD 03" to 50, "PAD 04" to 51,
            "PAD 05" to 52, "PAD 06" to 53, "PAD 07" to 54, "PAD 08" to 55,
            "PAD 09" to 56, "PAD 10" to 57, "PAD 11" to 58, "PAD 12" to 59,
            "PAD 13" to 60, "PAD 14" to 61, "PAD 15" to 62, "PAD 16" to 63,
        ).chunked(4)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Minimal Header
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
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    PhIcon(R.drawable.ic_ph_arrow_left, contentDescription = "Back", tint = p.body, size = 20.dp)
                }
                Column {
                    Text("Virtual MIDI", style = OmalexyTypographyTokens.displayMd, color = p.ink)
                    if (!midiAvailable) {
                        Text("ALSA port inactive", style = OmalexyTypographyTokens.captionMono, color = p.mute)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .clip(OmalexyShapes.pill)
                    .background(p.tonal)
                    .clickable { onSelectChannel((channel + 1) % 4) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("CH ${channel + 1}", style = OmalexyTypographyTokens.captionMono, color = p.link)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 4x4 Tactile Velocity Pad Grid
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                padRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { (label, note) ->
                            MidiPadCell(
                                label = label,
                                note = note,
                                onSendMidi = onSendMidi,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 3 Clean Horizontal CC Sliders
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HairlineDivider()
                MidiCcSlider("CC 1 · Mod", cc1) {
                    cc1 = it
                    onSendMidi("cc", 1, it.toInt())
                }
                MidiCcSlider("CC 74 · Cutoff", cc74) {
                    cc74 = it
                    onSendMidi("cc", 74, it.toInt())
                }
                MidiCcSlider("CC 11 · Expr", cc11) {
                    cc11 = it
                    onSendMidi("cc", 11, it.toInt())
                }
            }
        }
    }
}

@Composable
private fun MidiCcSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
) {
    val p = LocalOmalexyPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = OmalexyTypographyTokens.captionMono, color = p.body)
            Text(value.toInt().toString(), style = OmalexyTypographyTokens.captionMono, color = p.ink)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..127f,
            colors = SliderDefaults.colors(
                thumbColor = p.primary,
                activeTrackColor = p.primary,
                inactiveTrackColor = p.tonal,
            ),
            modifier = Modifier.fillMaxWidth().height(26.dp),
        )
    }
}

@Composable
fun FocusTimerScreen(
    remainingSec: Int,
    totalSec: Int,
    running: Boolean,
    modeLabel: String,
    autoDnd: Boolean,
    onSelectMode: (seconds: Int, label: String) -> Unit,
    onToggleStartPause: () -> Unit,
    onReset: () -> Unit,
    onToggleAutoDnd: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val p = LocalOmalexyPalette.current
    val progress = if (totalSec > 0) (remainingSec.toFloat() / totalSec.toFloat()).coerceIn(0f, 1f) else 0f
    val mins = remainingSec / 60
    val secs = remainingSec % 60
    val formatted = String.format("%02d:%02d", mins, secs)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvasSoft)
            .statusBarsPadding()
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Minimal Header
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
            Text("Focus Timer", style = OmalexyTypographyTokens.displayMd, color = p.ink)
        }

        // Centered Countdown Ring
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            Box(
                modifier = Modifier.size(240.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(
                        color = p.divider,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = stroke,
                    )
                    drawArc(
                        color = p.primary,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        style = stroke,
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MonoEyebrow(
                        text = if (modeLabel == "Break") "SHORT BREAK" else "FOCUS SESSION",
                        color = p.mute,
                    )
                    Text(
                        text = formatted,
                        style = OmalexyTypographyTokens.displayLg,
                        color = p.ink,
                    )
                }
            }

            // Mode Pills
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactChip(
                    text = "Focus · 25m",
                    selected = modeLabel == "Focus",
                    onClick = { onSelectMode(25 * 60, "Focus") },
                )
                CompactChip(
                    text = "Short Break · 5m",
                    selected = modeLabel == "Break",
                    onClick = { onSelectMode(5 * 60, "Break") },
                )
            }

            // Primary Start / Pause + Tonal Reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PillButton(
                    text = if (running) "Pause" else "Start",
                    role = PillRole.PRIMARY,
                    large = true,
                    onClick = onToggleStartPause,
                    modifier = Modifier.weight(1f),
                )
                PillButton(
                    text = "Reset",
                    role = PillRole.TONAL,
                    large = true,
                    onClick = onReset,
                )
            }
        }

        // Bottom Hairline Toggle Row
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            HairlineDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAutoDnd(!autoDnd) }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Auto-Enable Laptop DND",
                    style = OmalexyTypographyTokens.bodyMdStrong,
                    color = p.ink,
                )
                Switch(
                    checked = autoDnd,
                    onCheckedChange = onToggleAutoDnd,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = p.onPrimary,
                        checkedTrackColor = p.primary,
                        uncheckedThumbColor = p.body,
                        uncheckedTrackColor = p.tonal,
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun MidiPadCell(
    label: String,
    note: Int,
    onSendMidi: (kind: String, data1: Int, data2: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalOmalexyPalette.current
    var isPressed by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(OmalexyShapes.md)
            .background(if (isPressed) p.primary else p.canvas)
            .then(
                if (isPressed) Modifier.border(1.dp, p.link, OmalexyShapes.md)
                else Modifier
            )
            .pointerInteropFilter { ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        isPressed = true
                        onSendMidi("note_on", note, 110)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isPressed) {
                            isPressed = false
                            onSendMidi("note_off", note, 0)
                        }
                    }
                }
                true
            }
            .padding(8.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = label,
            style = OmalexyTypographyTokens.captionMono,
            color = if (isPressed) p.onPrimary else p.body,
        )
    }
}
