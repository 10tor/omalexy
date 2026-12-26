package com.omalexy.companion.terminal

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Compact row storage using primitive arrays so rendering a 60x160 grid on
 * Android Canvas allocates zero per-cell objects. Supports copy-on-write
 * snapshot sharing and monotonic version tracking for dirty-row redraws.
 */
class TermRow(cols: Int, initFg: Int = 0, initBg: Int = 0) {
    companion object {
        private val nextVersion = AtomicLong(1L)
    }

    var chars = IntArray(cols) { ' '.code }
        private set
    var fgs = if (initFg == 0) IntArray(cols) else IntArray(cols) { initFg }
        private set
    var bgs = if (initBg == 0) IntArray(cols) else IntArray(cols) { initBg }
        private set
    var attrs = IntArray(cols)
        private set
    var version: Long = nextVersion.getAndIncrement()
        private set
    private var cachedClone: TermRow? = null

    val size: Int get() = chars.size

    fun markDirty() {
        cachedClone = null
        version = nextVersion.getAndIncrement()
    }

    fun snapshotCopy(): TermRow {
        cachedClone?.let { return it }
        return clone().also {
            it.version = this.version
            cachedClone = it
        }
    }

    fun clear(startCol: Int = 0, endCol: Int = chars.size, fg: Int = 0, bg: Int = 0, attr: Int = 0) {
        val from = max(0, startCol)
        val to = min(chars.size, endCol)
        for (i in from until to) {
            chars[i] = ' '.code
            fgs[i] = fg
            bgs[i] = bg
            attrs[i] = attr
        }
        markDirty()
    }

    fun resize(newCols: Int) {
        if (newCols == chars.size) return
        val oldSize = chars.size
        val nc = IntArray(newCols) { i -> if (i < oldSize) chars[i] else ' '.code }
        val nf = IntArray(newCols) { i -> if (i < oldSize) fgs[i] else 0 }
        val nb = IntArray(newCols) { i -> if (i < oldSize) bgs[i] else 0 }
        val na = IntArray(newCols) { i -> if (i < oldSize) attrs[i] else 0 }
        chars = nc
        fgs = nf
        bgs = nb
        attrs = na
        markDirty()
    }

    fun copyFrom(other: TermRow) {
        val len = min(chars.size, other.chars.size)
        System.arraycopy(other.chars, 0, chars, 0, len)
        System.arraycopy(other.fgs, 0, fgs, 0, len)
        System.arraycopy(other.bgs, 0, bgs, 0, len)
        System.arraycopy(other.attrs, 0, attrs, 0, len)
        if (len < chars.size) clear(len, chars.size)
        markDirty()
    }

    fun clone(): TermRow = TermRow(chars.size).also { copy ->
        val len = chars.size
        System.arraycopy(chars, 0, copy.chars, 0, len)
        System.arraycopy(fgs, 0, copy.fgs, 0, len)
        System.arraycopy(bgs, 0, copy.bgs, 0, len)
        System.arraycopy(attrs, 0, copy.attrs, 0, len)
        copy.version = version
    }
}

data class TermSnapshot(
    val cols: Int,
    val rows: Int,
    val scrollbackSize: Int,
    val scrollbackStart: Int,
    val scrollback: List<TermRow>,
    val screen: List<TermRow>,
    val cursorX: Int,
    val cursorY: Int,
    val cursorVisible: Boolean,
    val cursorStyle: Int,
    val usingAltScreen: Boolean,
    val appCursorKeys: Boolean,
    val bracketedPaste: Boolean,
    val mouseEnabled: Boolean,
    val sgrMouse: Boolean,
    val title: String,
    val revision: Long,
) {
    fun scrollbackRow(globalIndex: Int): TermRow? {
        val local = globalIndex - scrollbackStart
        return if (local in scrollback.indices) scrollback[local] else null
    }
}

/**
 * Stateful VT100/xterm-256color/truecolor terminal emulator supporting primary +
 * alternate screen buffers, scrollback, DECSTBM scroll regions, SGR colors,
 * DECCKM application cursor keys, SGR mouse mode, and incremental UTF-8.
 */
class VtTerminalBuffer(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 1500,
) {
    companion object {
        const val ATTR_BOLD = 1 shl 0
        const val ATTR_DIM = 1 shl 1
        const val ATTR_ITALIC = 1 shl 2
        const val ATTR_UNDERLINE = 1 shl 3
        const val ATTR_INVERSE = 1 shl 4
        const val ATTR_STRIKE = 1 shl 5

        const val COLOR_DEFAULT = 0
        const val COLOR_TYPE_MASK = 0x03000000
        const val COLOR_TYPE_INDEX = 0x01000000
        const val COLOR_TYPE_RGB = 0x02000000

        fun indexedColor(idx: Int): Int = COLOR_TYPE_INDEX or (idx and 0xFF)
        fun rgbColor(r: Int, g: Int, b: Int): Int =
            COLOR_TYPE_RGB or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    private enum class ParseState {
        GROUND, ESCAPE, ESC_INTERMEDIATE, CSI, OSC, OSC_ESC, DCS, DCS_ESC
    }

    private var cols = initialCols.coerceIn(20, 400)
    private var rows = initialRows.coerceIn(5, 200)

    private var primaryScreen = MutableList(rows) { TermRow(cols) }
    private var altScreen = MutableList(rows) { TermRow(cols) }
    // Ring buffer of scrollback rows: O(1) indexed access in snapshot() and
    // row recycling when capacity is reached.
    private val scrollbackRing = arrayOfNulls<TermRow>(maxScrollback.coerceAtLeast(1))
    private var sbHead = 0
    private var sbCount = 0
    private var recycledRow: TermRow? = null
    private var csiParamInts = IntArray(16)
    private var csiParamHasValue = BooleanArray(16)
    private var usingAlt = false

    private fun clearScrollback() {
        java.util.Arrays.fill(scrollbackRing, null)
        sbHead = 0
        sbCount = 0
    }

    private fun scrollbackRowAt(index: Int): TermRow {
        val cap = scrollbackRing.size
        val slot = (sbHead + index) % cap
        return scrollbackRing[slot]!!
    }

    private var cursorX = 0
    private var cursorY = 0
    private var pendingWrap = false

    private var curFg = COLOR_DEFAULT
    private var curBg = COLOR_DEFAULT
    private var curAttr = 0

    private var savedX = 0
    private var savedY = 0
    private var savedFg = COLOR_DEFAULT
    private var savedBg = COLOR_DEFAULT
    private var savedAttr = 0
    private var savedPendingWrap = false

    private var altSavedX = 0
    private var altSavedY = 0
    private var altSavedFg = COLOR_DEFAULT
    private var altSavedBg = COLOR_DEFAULT
    private var altSavedAttr = 0

    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private var autoWrap = true
    private var originMode = false
    private var insertMode = false
    private var cursorVisible = true
    private var cursorStyle = 1 // 1=blinking block, 2=steady block, 3/4=underline, 5/6=bar
    private var appCursorKeys = false
    private var bracketedPaste = false
    private var mouseMode = 0
    private var sgrMouse = false
    private var decLineDrawingG0 = false
    private var decLineDrawingG1 = false
    private var useG1 = false
    private var lastPrintedChar = ' '.code
    private var title = ""

    private var tabStops = BooleanArray(cols) { it % 8 == 0 }

    private var parseState = ParseState.GROUND
    private val escIntermediates = StringBuilder()
    private val csiBuffer = StringBuilder()
    private val oscBuffer = StringBuilder()

    // Incremental UTF-8 decoder state
    private var utf8Codepoint = 0
    private var utf8Remaining = 0

    private var revision = 0L

    private fun activeScreen(): MutableList<TermRow> = if (usingAlt) altScreen else primaryScreen

    @Synchronized
    fun reset() {
        primaryScreen = MutableList(rows) { TermRow(cols) }
        altScreen = MutableList(rows) { TermRow(cols) }
        clearScrollback()
        usingAlt = false
        cursorX = 0
        cursorY = 0
        pendingWrap = false
        curFg = COLOR_DEFAULT
        curBg = COLOR_DEFAULT
        curAttr = 0
        scrollTop = 0
        scrollBottom = rows - 1
        autoWrap = true
        originMode = false
        insertMode = false
        cursorVisible = true
        cursorStyle = 1
        appCursorKeys = false
        bracketedPaste = false
        mouseMode = 0
        sgrMouse = false
        decLineDrawingG0 = false
        decLineDrawingG1 = false
        useG1 = false
        parseState = ParseState.GROUND
        utf8Remaining = 0
        tabStops = BooleanArray(cols) { it % 8 == 0 }
        revision++
    }

    @Synchronized
    fun resize(newCols: Int, newRows: Int): Boolean {
        val nc = newCols.coerceIn(20, 400)
        val nr = newRows.coerceIn(5, 200)
        if (nc == cols && nr == rows) return false

        primaryScreen.forEach { it.resize(nc) }
        altScreen.forEach { it.resize(nc) }

        while (primaryScreen.size < nr) primaryScreen.add(TermRow(nc))
        while (primaryScreen.size > nr) {
            val removed = primaryScreen.removeAt(0)
            if (!usingAlt && cursorY > 0) {
                cursorY--
                pushScrollback(removed)
            }
        }
        while (altScreen.size < nr) altScreen.add(TermRow(nc))
        while (altScreen.size > nr) altScreen.removeAt(altScreen.lastIndex)

        cols = nc
        rows = nr
        tabStops = BooleanArray(cols) { it % 8 == 0 }
        scrollTop = 0
        scrollBottom = rows - 1
        cursorX = cursorX.coerceIn(0, cols - 1)
        cursorY = cursorY.coerceIn(0, rows - 1)
        pendingWrap = false
        revision++
        return true
    }

    @Synchronized
    fun feed(bytes: ByteArray, onReply: ((ByteArray) -> Unit)? = null) {
        if (bytes.isEmpty()) return
        for (rawByte in bytes) {
            val b = rawByte.toInt() and 0xFF
            when (parseState) {
                ParseState.GROUND -> feedGroundByte(b, onReply)
                ParseState.ESCAPE -> feedEscapeByte(b)
                ParseState.ESC_INTERMEDIATE -> feedEscIntermediateByte(b)
                ParseState.CSI -> feedCsiByte(b, onReply)
                ParseState.OSC -> feedOscByte(b)
                ParseState.OSC_ESC -> {
                    if (b == '\\'.code) {
                        handleOsc(oscBuffer.toString())
                        parseState = ParseState.GROUND
                    } else {
                        oscBuffer.append('\u001B')
                        parseState = ParseState.OSC
                        feedOscByte(b)
                    }
                }
                ParseState.DCS -> {
                    if (b == 0x1B) parseState = ParseState.DCS_ESC
                }
                ParseState.DCS_ESC -> {
                    parseState = if (b == '\\'.code) ParseState.GROUND else ParseState.DCS
                }
            }
        }
        revision++
    }

    @Synchronized
    fun currentRevision(): Long = revision

    @Synchronized
    fun scrollbackSize(): Int = sbCount

    @Synchronized
    fun usingAltScreen(): Boolean = usingAlt

    @Synchronized
    fun snapshot(scrollOffsetRows: Int = 0): TermSnapshot {
        val sbSize = sbCount
        val clampedScroll = if (usingAlt) 0 else scrollOffsetRows.coerceIn(0, sbSize)
        val totalRows = sbSize + rows
        val firstVisibleGlobalRow = max(0, totalRows - rows - clampedScroll)
        val windowStart = min(sbSize, firstVisibleGlobalRow)
        val windowEnd = min(sbSize, firstVisibleGlobalRow + rows)
        val sbWindow = ArrayList<TermRow>(max(0, windowEnd - windowStart))
        for (index in windowStart until windowEnd) {
            sbWindow.add(scrollbackRowAt(index).snapshotCopy())
        }
        return TermSnapshot(
            cols = cols,
            rows = rows,
            scrollbackSize = sbSize,
            scrollbackStart = windowStart,
            scrollback = sbWindow,
            screen = activeScreen().map { it.snapshotCopy() },
            cursorX = cursorX,
            cursorY = cursorY,
            cursorVisible = cursorVisible,
            cursorStyle = cursorStyle,
            usingAltScreen = usingAlt,
            appCursorKeys = appCursorKeys,
            bracketedPaste = bracketedPaste,
            mouseEnabled = mouseMode != 0,
            sgrMouse = sgrMouse,
            title = title,
            revision = revision,
        )
    }

    @Synchronized
    fun currentAppCursorKeys(): Boolean = appCursorKeys

    private fun feedGroundByte(b: Int, onReply: ((ByteArray) -> Unit)?) {
        // C0 controls can interrupt UTF-8 cleanly
        if (b < 0x20 || b == 0x7F) {
            utf8Remaining = 0
            handleControl(b)
            return
        }
        if (b < 0x80) {
            utf8Remaining = 0
            printCodepoint(mapCharset(b))
            return
        }
        if ((b and 0xC0) == 0x80) {
            if (utf8Remaining > 0) {
                utf8Codepoint = (utf8Codepoint shl 6) or (b and 0x3F)
                utf8Remaining--
                if (utf8Remaining == 0) {
                    printCodepoint(utf8Codepoint)
                }
            }
            return
        }
        when {
            (b and 0xE0) == 0xC0 -> {
                utf8Codepoint = b and 0x1F
                utf8Remaining = 1
            }
            (b and 0xF0) == 0xE0 -> {
                utf8Codepoint = b and 0x0F
                utf8Remaining = 2
            }
            (b and 0xF8) == 0xF0 -> {
                utf8Codepoint = b and 0x07
                utf8Remaining = 3
            }
            else -> utf8Remaining = 0
        }
    }

    private fun handleControl(b: Int) {
        when (b) {
            0x07 -> Unit // BEL
            0x08 -> { // BS
                pendingWrap = false
                if (cursorX > 0) cursorX--
            }
            0x09 -> { // HT
                pendingWrap = false
                var next = cursorX + 1
                while (next < cols && !tabStops[next]) next++
                cursorX = min(cols - 1, next)
            }
            0x0A, 0x0B, 0x0C -> { // LF, VT, FF
                lineFeed()
            }
            0x0D -> { // CR
                pendingWrap = false
                cursorX = 0
            }
            0x0E -> useG1 = true
            0x0F -> useG1 = false
            0x1B -> { // ESC
                escIntermediates.setLength(0)
                parseState = ParseState.ESCAPE
            }
        }
    }

    private fun feedEscapeByte(b: Int) {
        when (b) {
            '['.code -> {
                csiBuffer.setLength(0)
                parseState = ParseState.CSI
            }
            ']'.code -> {
                oscBuffer.setLength(0)
                parseState = ParseState.OSC
            }
            'P'.code, '_'.code, '^'.code, 'X'.code -> {
                parseState = ParseState.DCS
            }
            in 0x20..0x2F -> {
                escIntermediates.append(b.toChar())
                parseState = ParseState.ESC_INTERMEDIATE
            }
            '7'.code -> { // DECSC
                saveCursor()
                parseState = ParseState.GROUND
            }
            '8'.code -> { // DECRC
                restoreCursor()
                parseState = ParseState.GROUND
            }
            'D'.code -> { // IND
                lineFeed()
                parseState = ParseState.GROUND
            }
            'E'.code -> { // NEL
                pendingWrap = false
                cursorX = 0
                lineFeed()
                parseState = ParseState.GROUND
            }
            'H'.code -> { // HTS
                if (cursorX in 0 until cols) tabStops[cursorX] = true
                parseState = ParseState.GROUND
            }
            'M'.code -> { // RI
                reverseIndex()
                parseState = ParseState.GROUND
            }
            'c'.code -> { // RIS
                reset()
                parseState = ParseState.GROUND
            }
            else -> parseState = ParseState.GROUND
        }
    }

    private fun feedEscIntermediateByte(b: Int) {
        if (b in 0x20..0x2F) {
            escIntermediates.append(b.toChar())
            return
        }
        val inter = escIntermediates.toString()
        if (inter == "(") decLineDrawingG0 = (b == '0'.code)
        else if (inter == ")") decLineDrawingG1 = (b == '0'.code)
        parseState = ParseState.GROUND
    }

    private fun feedCsiByte(b: Int, onReply: ((ByteArray) -> Unit)?) {
        if (b < 0x20) {
            // Execute C0 inside CSI except ESC which restarts escape
            if (b == 0x1B) {
                escIntermediates.setLength(0)
                parseState = ParseState.ESCAPE
            } else {
                handleControl(b)
            }
            return
        }
        if (b in 0x40..0x7E) {
            handleCsi(csiBuffer, b.toChar(), onReply)
            parseState = ParseState.GROUND
        } else {
            if (csiBuffer.length < 256) csiBuffer.append(b.toChar())
        }
    }

    private fun feedOscByte(b: Int) {
        when (b) {
            0x07 -> {
                handleOsc(oscBuffer.toString())
                parseState = ParseState.GROUND
            }
            0x1B -> parseState = ParseState.OSC_ESC
            else -> if (oscBuffer.length < 1024 && b >= 0x20) oscBuffer.append(b.toChar())
        }
    }

    private fun handleOsc(osc: String) {
        val idx = osc.indexOf(';')
        if (idx > 0) {
            val code = osc.substring(0, idx)
            if (code == "0" || code == "2") {
                title = osc.substring(idx + 1)
            }
        }
    }

    private fun mapCharset(b: Int): Int {
        val lineDraw = if (useG1) decLineDrawingG1 else decLineDrawingG0
        if (!lineDraw) return b
        return when (b) {
            0x60 -> 0x25C6 // ◆
            0x61 -> 0x2592 // ▒
            0x6A -> 0x2518 // ┘
            0x6B -> 0x2510 // ┐
            0x6C -> 0x250C // ┌
            0x6D -> 0x2514 // └
            0x6E -> 0x253C // ┼
            0x71 -> 0x2500 // ─
            0x74 -> 0x251C // ├
            0x75 -> 0x2524 // ┤
            0x76 -> 0x2534 // ┴
            0x77 -> 0x252C // ┬
            0x78 -> 0x2502 // │
            else -> b
        }
    }

    private fun printCodepoint(cp: Int) {
        lastPrintedChar = cp
        if (pendingWrap) {
            if (autoWrap) {
                cursorX = 0
                lineFeed()
            }
            pendingWrap = false
        }
        val screen = activeScreen()
        val row = screen[cursorY]
        if (insertMode) {
            for (i in cols - 1 downTo cursorX + 1) {
                row.chars[i] = row.chars[i - 1]
                row.fgs[i] = row.fgs[i - 1]
                row.bgs[i] = row.bgs[i - 1]
                row.attrs[i] = row.attrs[i - 1]
            }
        }
        row.chars[cursorX] = cp
        row.fgs[cursorX] = curFg
        row.bgs[cursorX] = curBg
        row.attrs[cursorX] = curAttr
        row.markDirty()

        if (cursorX >= cols - 1) {
            if (autoWrap) pendingWrap = true
        } else {
            cursorX++
        }
    }

    private fun lineFeed() {
        pendingWrap = false
        if (cursorY == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1)
        } else if (cursorY < rows - 1) {
            cursorY++
        }
    }

    private fun reverseIndex() {
        pendingWrap = false
        if (cursorY == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1)
        } else if (cursorY > 0) {
            cursorY--
        }
    }

    private fun obtainClearedRow(): TermRow {
        val reuse = recycledRow
        recycledRow = null
        if (reuse != null && reuse.chars.size == cols) {
            reuse.clear(0, cols, curFg, curBg, 0)
            return reuse
        }
        return TermRow(cols, curFg, curBg)
    }

    private fun scrollUp(top: Int, bottom: Int, count: Int) {
        val screen = activeScreen()
        val n = min(count, bottom - top + 1)
        if (n <= 0) return
        for (i in 0 until n) {
            val removed = screen.removeAt(top)
            if (!usingAlt && top == 0 && bottom == rows - 1) {
                pushScrollback(removed)
            } else {
                recycledRow = removed
            }
            screen.add(bottom, obtainClearedRow())
        }
    }

    private fun scrollDown(top: Int, bottom: Int, count: Int) {
        val screen = activeScreen()
        val n = min(count, bottom - top + 1)
        if (n <= 0) return
        for (i in 0 until n) {
            val removed = screen.removeAt(bottom)
            recycledRow = removed
            screen.add(top, obtainClearedRow())
        }
    }

    private fun pushScrollback(row: TermRow) {
        val cap = scrollbackRing.size
        if (sbCount < cap) {
            scrollbackRing[(sbHead + sbCount) % cap] = row
            sbCount++
        } else {
            val evicted = scrollbackRing[sbHead]
            scrollbackRing[sbHead] = row
            sbHead = (sbHead + 1) % cap
            recycledRow = evicted
        }
    }

    private fun saveCursor() {
        savedX = cursorX
        savedY = cursorY
        savedFg = curFg
        savedBg = curBg
        savedAttr = curAttr
        savedPendingWrap = pendingWrap
    }

    private fun restoreCursor() {
        cursorX = savedX.coerceIn(0, cols - 1)
        cursorY = savedY.coerceIn(0, rows - 1)
        curFg = savedFg
        curBg = savedBg
        curAttr = savedAttr
        pendingWrap = savedPendingWrap
    }

    private fun handleCsi(raw: CharSequence, finalChar: Char, onReply: ((ByteArray) -> Unit)?) {
        var start = 0
        var end = raw.length
        val prefixChar = if (start < end && (raw[start] == '?' || raw[start] == '>' || raw[start] == '=')) {
            raw[start++]
        } else {
            '\u0000'
        }
        val suffixEnd = end
        while (end > start && raw[end - 1] in ' '..'/') {
            end--
        }
        val hasSpaceSuffix = (suffixEnd - end == 1 && raw[end] == ' ')
        val bodyStart = start
        val bodyEnd = end
        val bodyLen = bodyEnd - bodyStart

        // Parse numeric CSI parameters into reusable scratch arrays (zero alloc for common escapes).
        var paramCount = 0
        if (bodyLen > 0) {
            var semiCount = 0
            for (ci in bodyStart until bodyEnd) {
                if (raw[ci] == ';') semiCount++
            }
            val needed = max(1, semiCount + 1)
            if (csiParamInts.size < needed) {
                csiParamInts = IntArray(needed)
                csiParamHasValue = BooleanArray(needed)
            }
            var idx = bodyStart
            while (idx <= bodyEnd) {
                var semi = -1
                for (ci in idx until bodyEnd) {
                    if (raw[ci] == ';') {
                        semi = ci
                        break
                    }
                }
                val tokEnd = if (semi < 0) bodyEnd else semi
                var valAcc = 0
                var overflow = false
                var k = idx
                while (k < tokEnd) {
                    val ch = raw[k]
                    if (ch in '0'..'9') {
                        val digit = ch - '0'
                        if (valAcc > (Int.MAX_VALUE - digit) / 10) {
                            overflow = true
                        } else {
                            valAcc = valAcc * 10 + digit
                        }
                        k++
                    } else {
                        break
                    }
                }
                val validInt = (k == tokEnd && k > idx && !overflow)
                csiParamInts[paramCount] = if (validInt) valAcc else 0
                csiParamHasValue[paramCount] = validInt
                paramCount++
                if (semi < 0) break
                idx = semi + 1
            }
        }
        fun p(idx: Int, default: Int): Int {
            if (idx >= paramCount || !csiParamHasValue[idx]) return default
            val v = csiParamInts[idx]
            return if (v == 0 && default > 0) default else v
        }
        fun pZero(idx: Int, default: Int = 0): Int {
            if (idx >= paramCount || !csiParamHasValue[idx]) return default
            return csiParamInts[idx]
        }

        if (prefixChar == '?') {
            val count = if (paramCount == 0) 1 else paramCount
            val set = finalChar == 'h'
            if (finalChar == 'h' || finalChar == 'l') {
                for (i in 0 until count) {
                    if (paramCount > 0 && !csiParamHasValue[i]) continue
                    handleDecPrivateMode(if (paramCount == 0) 0 else csiParamInts[i], set)
                }
            }
            return
        }
        if (prefixChar != '\u0000') return

        if (hasSpaceSuffix && finalChar == 'q') {
            cursorStyle = pZero(0, 1).coerceIn(0, 6)
            return
        }

        when (finalChar) {
            'A' -> { // CUU
                pendingWrap = false
                val minRow = if (originMode) scrollTop else 0
                cursorY = max(minRow, cursorY - p(0, 1).coerceAtMost(rows))
            }
            'B' -> { // CUD
                pendingWrap = false
                val maxRow = if (originMode) scrollBottom else rows - 1
                cursorY = min(maxRow, cursorY + p(0, 1).coerceAtMost(rows))
            }
            'C' -> { // CUF
                pendingWrap = false
                cursorX = min(cols - 1, cursorX + p(0, 1).coerceAtMost(cols))
            }
            'D' -> { // CUB
                pendingWrap = false
                cursorX = max(0, cursorX - p(0, 1).coerceAtMost(cols))
            }
            'E' -> { // CNL
                pendingWrap = false
                cursorX = 0
                cursorY = min(rows - 1, cursorY + p(0, 1).coerceAtMost(rows))
            }
            'F' -> { // CPL
                pendingWrap = false
                cursorX = 0
                cursorY = max(0, cursorY - p(0, 1).coerceAtMost(rows))
            }
            'G', '`' -> { // CHA / HPA
                pendingWrap = false
                cursorX = (p(0, 1) - 1).coerceIn(0, cols - 1)
            }
            'H', 'f' -> { // CUP / HVP
                pendingWrap = false
                val r = p(0, 1) - 1
                val c = p(1, 1) - 1
                val baseY = if (originMode) scrollTop else 0
                val maxY = if (originMode) scrollBottom else rows - 1
                cursorY = (baseY + r).coerceIn(0, maxY)
                cursorX = c.coerceIn(0, cols - 1)
            }
            'I' -> { // CHT
                pendingWrap = false
                repeat(p(0, 1).coerceAtMost(cols)) {
                    var next = cursorX + 1
                    while (next < cols && !tabStops[next]) next++
                    cursorX = min(cols - 1, next)
                }
            }
            'J' -> { // ED
                val mode = pZero(0, 0)
                val screen = activeScreen()
                when (mode) {
                    0 -> {
                        screen[cursorY].clear(cursorX, cols, curFg, curBg, 0)
                        for (y in cursorY + 1 until rows) screen[y].clear(0, cols, curFg, curBg, 0)
                    }
                    1 -> {
                        for (y in 0 until cursorY) screen[y].clear(0, cols, curFg, curBg, 0)
                        screen[cursorY].clear(0, cursorX + 1, curFg, curBg, 0)
                    }
                    2, 3 -> {
                        for (y in 0 until rows) screen[y].clear(0, cols, curFg, curBg, 0)
                        if (mode == 3 && !usingAlt) clearScrollback()
                    }
                }
            }
            'K' -> { // EL
                val mode = pZero(0, 0)
                val row = activeScreen()[cursorY]
                when (mode) {
                    0 -> row.clear(cursorX, cols, curFg, curBg, 0)
                    1 -> row.clear(0, cursorX + 1, curFg, curBg, 0)
                    2 -> row.clear(0, cols, curFg, curBg, 0)
                }
            }
            'L' -> { // IL
                if (cursorY in scrollTop..scrollBottom) {
                    scrollDown(cursorY, scrollBottom, p(0, 1).coerceAtMost(rows))
                }
            }
            'M' -> { // DL
                if (cursorY in scrollTop..scrollBottom) {
                    scrollUp(cursorY, scrollBottom, p(0, 1).coerceAtMost(rows))
                }
            }
            'P' -> { // DCH
                val n = p(0, 1).coerceAtMost(cols)
                val row = activeScreen()[cursorY]
                for (i in cursorX until cols) {
                    val src = i + n
                    if (src < cols) {
                        row.chars[i] = row.chars[src]
                        row.fgs[i] = row.fgs[src]
                        row.bgs[i] = row.bgs[src]
                        row.attrs[i] = row.attrs[src]
                    } else {
                        row.chars[i] = ' '.code
                        row.fgs[i] = curFg
                        row.bgs[i] = curBg
                        row.attrs[i] = 0
                    }
                }
                row.markDirty()
            }
            'S' -> scrollUp(scrollTop, scrollBottom, p(0, 1).coerceAtMost(rows))
            'T' -> scrollDown(scrollTop, scrollBottom, p(0, 1).coerceAtMost(rows))
            'X' -> { // ECH
                val n = p(0, 1).coerceAtMost(cols)
                activeScreen()[cursorY].clear(cursorX, min(cols, cursorX + n), curFg, curBg, 0)
            }
            'Z' -> { // CBT
                pendingWrap = false
                repeat(p(0, 1).coerceAtMost(cols)) {
                    var prev = cursorX - 1
                    while (prev > 0 && !tabStops[prev]) prev--
                    cursorX = max(0, prev)
                }
            }
            '@' -> { // ICH
                val n = p(0, 1).coerceAtMost(cols)
                val row = activeScreen()[cursorY]
                for (i in cols - 1 downTo cursorX) {
                    val src = i - n
                    if (src >= cursorX) {
                        row.chars[i] = row.chars[src]
                        row.fgs[i] = row.fgs[src]
                        row.bgs[i] = row.bgs[src]
                        row.attrs[i] = row.attrs[src]
                    } else {
                        row.chars[i] = ' '.code
                        row.fgs[i] = curFg
                        row.bgs[i] = curBg
                        row.attrs[i] = 0
                    }
                }
                row.markDirty()
            }
            'b' -> repeat(min(p(0, 1), cols)) { printCodepoint(lastPrintedChar) }
            'c' -> {
                if (pZero(0, 0) == 0) onReply?.invoke("\u001B[?1;2c".toByteArray(Charsets.US_ASCII))
            }
            'd' -> { // VPA
                pendingWrap = false
                cursorY = (p(0, 1) - 1).coerceIn(0, rows - 1)
            }
            'g' -> { // TBC
                when (pZero(0, 0)) {
                    0 -> if (cursorX in 0 until cols) tabStops[cursorX] = false
                    3 -> tabStops.fill(false)
                }
            }
            'h' -> if (pZero(0, 0) == 4) insertMode = true
            'l' -> if (pZero(0, 0) == 4) insertMode = false
            'm' -> handleSgr(raw, bodyStart, bodyEnd)
            'n' -> {
                when (pZero(0, 0)) {
                    5 -> onReply?.invoke("\u001B[0n".toByteArray(Charsets.US_ASCII))
                    6 -> onReply?.invoke("\u001B[${cursorY + 1};${cursorX + 1}R".toByteArray(Charsets.US_ASCII))
                }
            }
            'r' -> { // DECSTBM
                pendingWrap = false
                val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
                val bot = (p(1, rows) - 1).coerceIn(0, rows - 1)
                if (top < bot) {
                    scrollTop = top
                    scrollBottom = bot
                } else {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cursorX = 0
                cursorY = if (originMode) scrollTop else 0
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
        }
    }

    private fun handleDecPrivateMode(mode: Int, set: Boolean) {
        when (mode) {
            1 -> appCursorKeys = set
            6 -> {
                originMode = set
                cursorX = 0
                cursorY = if (set) scrollTop else 0
            }
            7 -> autoWrap = set
            25 -> cursorVisible = set
            47, 1047 -> switchAltScreen(set, saveAndClear = false)
            1049 -> switchAltScreen(set, saveAndClear = true)
            1000, 1002, 1003 -> mouseMode = if (set) mode else 0
            1006 -> sgrMouse = set
            2004 -> bracketedPaste = set
        }
    }

    private fun switchAltScreen(toAlt: Boolean, saveAndClear: Boolean) {
        if (toAlt == usingAlt) return
        if (toAlt) {
            if (saveAndClear) {
                altSavedX = cursorX
                altSavedY = cursorY
                altSavedFg = curFg
                altSavedBg = curBg
                altSavedAttr = curAttr
            }
            usingAlt = true
            altScreen.forEach { it.clear() }
            if (saveAndClear) {
                cursorX = 0
                cursorY = 0
            }
        } else {
            usingAlt = false
            if (saveAndClear) {
                cursorX = altSavedX.coerceIn(0, cols - 1)
                cursorY = altSavedY.coerceIn(0, rows - 1)
                curFg = altSavedFg
                curBg = altSavedBg
                curAttr = altSavedAttr
            }
        }
        scrollTop = 0
        scrollBottom = rows - 1
        pendingWrap = false
    }

    private fun handleSgr(body: CharSequence, start: Int = 0, end: Int = body.length) {
        if (start >= end) {
            curFg = COLOR_DEFAULT
            curBg = COLOR_DEFAULT
            curAttr = 0
            return
        }
        var hasColon = false
        for (ci in start until end) {
            if (body[ci] == ':') {
                hasColon = true
                break
            }
        }
        // Fast path: avoid split(), Pair, and boxed Integer allocations when no colon sub-parameters exist.
        if (!hasColon) {
            var idx = start
            var nextCursor = start
            fun readNextCode(pos: Int): Int {
                if (pos > end) {
                    nextCursor = pos
                    return -2
                }
                var semi = -1
                for (ci in pos until end) {
                    if (body[ci] == ';') {
                        semi = ci
                        break
                    }
                }
                val tokEnd = if (semi < 0) end else semi
                nextCursor = if (semi < 0) end + 1 else semi + 1
                if (tokEnd == pos) return 0
                var value = 0
                var overflow = false
                var k = pos
                while (k < tokEnd) {
                    val ch = body[k]
                    if (ch in '0'..'9') {
                        val digit = ch - '0'
                        if (value > (Int.MAX_VALUE - digit) / 10) {
                            overflow = true
                        } else {
                            value = value * 10 + digit
                        }
                        k++
                    } else {
                        break
                    }
                }
                return if (k == tokEnd && !overflow) value else -1
            }
            while (idx <= end) {
                val code = readNextCode(idx)
                idx = nextCursor
                // -1 = malformed/overflow token (skip); -2 = EOF (only returned past end for 38/48 sub-peeks).
                if (code == -1) continue
                when (code) {
                    0 -> {
                        curFg = COLOR_DEFAULT
                        curBg = COLOR_DEFAULT
                        curAttr = 0
                    }
                    1 -> curAttr = curAttr or ATTR_BOLD
                    2 -> curAttr = curAttr or ATTR_DIM
                    3 -> curAttr = curAttr or ATTR_ITALIC
                    4 -> curAttr = curAttr or ATTR_UNDERLINE
                    7 -> curAttr = curAttr or ATTR_INVERSE
                    9 -> curAttr = curAttr or ATTR_STRIKE
                    22 -> curAttr = curAttr and (ATTR_BOLD or ATTR_DIM).inv()
                    23 -> curAttr = curAttr and ATTR_ITALIC.inv()
                    24 -> curAttr = curAttr and ATTR_UNDERLINE.inv()
                    27 -> curAttr = curAttr and ATTR_INVERSE.inv()
                    29 -> curAttr = curAttr and ATTR_STRIKE.inv()
                    in 30..37 -> curFg = indexedColor(code - 30)
                    39 -> curFg = COLOR_DEFAULT
                    in 40..47 -> curBg = indexedColor(code - 40)
                    49 -> curBg = COLOR_DEFAULT
                    in 90..97 -> curFg = indexedColor(code - 90 + 8)
                    in 100..107 -> curBg = indexedColor(code - 100 + 8)
                    38, 48 -> {
                        val isFg = code == 38
                        val kind = readNextCode(idx)
                        val afterKind = nextCursor
                        if (kind == 5) {
                            val c = readNextCode(afterKind)
                            val afterC = nextCursor
                            if (c >= 0) {
                                idx = afterC
                                if (isFg) curFg = indexedColor(c) else curBg = indexedColor(c)
                            }
                        } else if (kind == 2) {
                            val r = readNextCode(afterKind)
                            val afterR = nextCursor
                            val g = readNextCode(afterR)
                            val afterG = nextCursor
                            val b = readNextCode(afterG)
                            val afterB = nextCursor
                            if (r >= 0 && g >= 0 && b >= 0) {
                                idx = afterB
                                if (isFg) curFg = rgbColor(r, g, b) else curBg = rgbColor(r, g, b)
                            }
                        }
                    }
                }
            }
            return
        }
        val tokens = body.subSequence(start, end).toString().split(';')
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.contains(':')) {
                val sub = tok.split(':').map { it.toIntOrNull() ?: 0 }
                val code = sub.getOrElse(0) { 0 }
                if (code == 38 || code == 48) {
                    val isFg = code == 38
                    val kind = sub.getOrElse(1) { 0 }
                    if (kind == 5 && sub.size >= 3) {
                        if (isFg) curFg = indexedColor(sub[2]) else curBg = indexedColor(sub[2])
                    } else if (kind == 2) {
                        val r = sub.getOrElse(if (sub.size >= 6) 3 else 2) { 0 }
                        val g = sub.getOrElse(if (sub.size >= 6) 4 else 3) { 0 }
                        val b = sub.getOrElse(if (sub.size >= 6) 5 else 4) { 0 }
                        if (isFg) curFg = rgbColor(r, g, b) else curBg = rgbColor(r, g, b)
                    }
                }
                i++
                continue
            }

            val parsed = if (tok.isEmpty()) 0 else tok.toIntOrNull()
            if (parsed == null) {
                i++
                continue
            }
            val code = parsed
            when (code) {
                0 -> {
                    curFg = COLOR_DEFAULT
                    curBg = COLOR_DEFAULT
                    curAttr = 0
                }
                1 -> curAttr = curAttr or ATTR_BOLD
                2 -> curAttr = curAttr or ATTR_DIM
                3 -> curAttr = curAttr or ATTR_ITALIC
                4 -> curAttr = curAttr or ATTR_UNDERLINE
                7 -> curAttr = curAttr or ATTR_INVERSE
                9 -> curAttr = curAttr or ATTR_STRIKE
                22 -> curAttr = curAttr and (ATTR_BOLD or ATTR_DIM).inv()
                23 -> curAttr = curAttr and ATTR_ITALIC.inv()
                24 -> curAttr = curAttr and ATTR_UNDERLINE.inv()
                27 -> curAttr = curAttr and ATTR_INVERSE.inv()
                29 -> curAttr = curAttr and ATTR_STRIKE.inv()
                in 30..37 -> curFg = indexedColor(code - 30)
                38 -> {
                    val mode = tokens.getOrNull(i + 1)?.toIntOrNull() ?: 0
                    if (mode == 5 && i + 2 < tokens.size) {
                        curFg = indexedColor(tokens[i + 2].toIntOrNull() ?: 0)
                        i += 2
                    } else if (mode == 2 && i + 4 < tokens.size) {
                        curFg = rgbColor(
                            tokens[i + 2].toIntOrNull() ?: 0,
                            tokens[i + 3].toIntOrNull() ?: 0,
                            tokens[i + 4].toIntOrNull() ?: 0,
                        )
                        i += 4
                    }
                }
                39 -> curFg = COLOR_DEFAULT
                in 40..47 -> curBg = indexedColor(code - 40)
                48 -> {
                    val mode = tokens.getOrNull(i + 1)?.toIntOrNull() ?: 0
                    if (mode == 5 && i + 2 < tokens.size) {
                        curBg = indexedColor(tokens[i + 2].toIntOrNull() ?: 0)
                        i += 2
                    } else if (mode == 2 && i + 4 < tokens.size) {
                        curBg = rgbColor(
                            tokens[i + 2].toIntOrNull() ?: 0,
                            tokens[i + 3].toIntOrNull() ?: 0,
                            tokens[i + 4].toIntOrNull() ?: 0,
                        )
                        i += 4
                    }
                }
                49 -> curBg = COLOR_DEFAULT
                in 90..97 -> curFg = indexedColor(code - 90 + 8)
                in 100..107 -> curBg = indexedColor(code - 100 + 8)
            }
            i++
        }
    }
}
