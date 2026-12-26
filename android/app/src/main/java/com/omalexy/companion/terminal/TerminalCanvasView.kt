package com.omalexy.companion.terminal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class TerminalColors(
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    val cursorText: Int,
    val isLight: Boolean,
)

/**
 * Hardware-accelerated native Android terminal view backed by [VtTerminalBuffer].
 * Supports direct soft-keyboard typing via InputConnection, blinking cursor rendering,
 * scrollback touch scrolling, SGR mouse taps/wheel for Herdr panes, and live resize.
 */
class TerminalCanvasView(context: Context) : View(context) {
    var buffer: VtTerminalBuffer? = null
    var onSendBytes: ((ByteArray) -> Unit)? = null
    var onGridResized: ((cols: Int, rows: Int) -> Unit)? = null
    var onScrollOffsetChanged: ((Int) -> Unit)? = null
    var onFontSizeChanged: ((Float) -> Unit)? = null
    var stickyCtrl: Boolean = false
    var stickyAlt: Boolean = false
    var onConsumeStickyModifiers: (() -> Unit)? = null

    private var colors = TerminalColors(
        background = 0xFF0E0E0E.toInt(),
        foreground = 0xFFF4F4F5.toInt(),
        cursor = 0xFFFFFFFF.toInt(),
        cursorText = 0xFF0E0E0E.toInt(),
        isLight = false,
    )

    private val bgPaint = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }
    private val cursorPaint = Paint()
    private val linePaint = Paint()

    private var fontSizeSp = 9.0f
    private var charWidth = 12f
    private var lineHeight = 24f
    private var baselineOffset = 18f
    private var currentCols = 80
    private var currentRows = 24
    private var scrollOffsetRows = 0 // 0 = pinned to bottom

    // Deep-copying the scrollback on every draw (and every cursor blink) made
    // rendering allocate megabytes per second, so keep the last snapshot until
    // the terminal actually changes or the user scrolls.
    private var cachedSnapshot: TermSnapshot? = null
    private var cachedSnapshotBuffer: VtTerminalBuffer? = null
    private var cachedSnapshotRevision = Long.MIN_VALUE
    private var cachedSnapshotScrollOffset = Int.MIN_VALUE

    // Offscreen grid layer: text/bg runs are rendered once per terminal
    // revision instead of re-issuing up to thousands of drawText calls on
    // every cursor blink.
    private var frameBitmap: Bitmap? = null
    private var frameCanvas: Canvas? = null
    private var frameRevision = Long.MIN_VALUE
    private var frameScrollOffset = Int.MIN_VALUE
    private var frameColors: TerminalColors? = null
    private var frameFontSizeSp = Float.NaN
    private var frameCols = -1
    private var frameRowVersions = LongArray(0)
    private var runChars = CharArray(256)
    private val singleCharBuf = CharArray(2)

    private var cursorBlinkOn = true
    private val blinkHandler = Handler(Looper.getMainLooper())
    private fun isBlinkCursorStyle(style: Int): Boolean =
        style == 0 || style == 1 || style == 3 || style == 5

    private val blinkRunnable = object : Runnable {
        override fun run() {
            val snap = cachedSnapshot
            val shouldBlink = scrollOffsetRows == 0 && (snap == null || (snap.cursorVisible && isBlinkCursorStyle(snap.cursorStyle)))
            if (shouldBlink) {
                cursorBlinkOn = !cursorBlinkOn
                invalidate()
            } else if (!cursorBlinkOn) {
                cursorBlinkOn = true
                invalidate()
            }
            blinkHandler.postDelayed(this, 530L)
        }
    }

    private var scrollAccumPx = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (fontSizeSp * detector.scaleFactor).coerceIn(6.0f, 18.0f)
            if (abs(next - fontSizeSp) > 0.08f) {
                fontSizeSp = next
                updateMetrics()
                recomputeGridSize()
                onFontSizeChanged?.invoke(next)
                invalidate()
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scrollAccumPx = 0f
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            requestFocus()
            showSoftKeyboard()
            val snap = snapshotForDraw()
            if (snap != null && snap.mouseEnabled && snap.sgrMouse && charWidth > 0f && lineHeight > 0f) {
                val col = ((e.x - paddingLeft) / charWidth).toInt().coerceIn(0, snap.cols - 1) + 1
                val row = ((e.y - paddingTop) / lineHeight).toInt().coerceIn(0, snap.rows - 1) + 1
                onSendBytes?.invoke("\u001B[<0;$col;${row}M\u001B[<0;$col;${row}m".toByteArray(Charsets.US_ASCII))
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val snap = snapshotForDraw() ?: return false
            if (lineHeight <= 0f) return false
            scrollAccumPx += distanceY
            val stepRows = (scrollAccumPx / lineHeight).toInt()
            if (stepRows == 0) return true
            scrollAccumPx -= stepRows * lineHeight

            if (snap.usingAltScreen) {
                if (snap.mouseEnabled && snap.sgrMouse) {
                    val col = ((e2.x - paddingLeft) / charWidth).toInt().coerceIn(0, snap.cols - 1) + 1
                    val row = ((e2.y - paddingTop) / lineHeight).toInt().coerceIn(0, snap.rows - 1) + 1
                    val button = if (stepRows < 0) 64 else 65
                    repeat(min(abs(stepRows), 6)) {
                        onSendBytes?.invoke("\u001B[<$button;$col;${row}M".toByteArray(Charsets.US_ASCII))
                    }
                } else {
                    val seq = if (stepRows < 0) {
                        if (snap.appCursorKeys) "\u001BOA" else "\u001B[A"
                    } else {
                        if (snap.appCursorKeys) "\u001BOB" else "\u001B[B"
                    }
                    repeat(min(abs(stepRows), 4)) {
                        onSendBytes?.invoke(seq.toByteArray(Charsets.US_ASCII))
                    }
                }
            } else {
                // Dragging finger down (distanceY < 0) moves up into scrollback
                scrollOffsetRows = (scrollOffsetRows - stepRows).coerceIn(0, snap.scrollbackSize)
                onScrollOffsetChanged?.invoke(scrollOffsetRows)
                invalidate()
            }
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        updateMetrics()
    }

    fun applyTheme(newColors: TerminalColors, newFontSp: Float) {
        val fontChanged = abs(fontSizeSp - newFontSp) > 0.05f
        if (!fontChanged && colors == newColors)
            return
        colors = newColors
        fontSizeSp = newFontSp
        if (fontChanged) {
            updateMetrics()
            recomputeGridSize()
        }
        invalidate()
    }

    fun scrollToBottom() {
        if (scrollOffsetRows != 0) {
            scrollOffsetRows = 0
            onScrollOffsetChanged?.invoke(0)
            invalidate()
        }
    }

    fun showSoftKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun refreshFromBuffer() {
        val buf = buffer
        if (buf != null && buf.usingAltScreen() && scrollOffsetRows != 0) {
            scrollOffsetRows = 0
            onScrollOffsetChanged?.invoke(0)
        } else if (buf != null && scrollOffsetRows > buf.scrollbackSize()) {
            scrollOffsetRows = buf.scrollbackSize()
        }
        cachedSnapshotRevision = Long.MIN_VALUE
        invalidate()
    }

    private fun snapshotForDraw(): TermSnapshot? {
        val buf = buffer ?: return null
        val revision = buf.currentRevision()
        if (cachedSnapshot == null || cachedSnapshotBuffer !== buf
            || cachedSnapshotRevision != revision
            || cachedSnapshotScrollOffset != scrollOffsetRows
        ) {
            cachedSnapshot = buf.snapshot(scrollOffsetRows)
            cachedSnapshotBuffer = buf
            cachedSnapshotRevision = revision
            cachedSnapshotScrollOffset = scrollOffsetRows
        }
        return cachedSnapshot
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        blinkHandler.removeCallbacks(blinkRunnable)
        blinkHandler.postDelayed(blinkRunnable, 530L)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        blinkHandler.removeCallbacks(blinkRunnable)
        frameBitmap?.recycle()
        frameBitmap = null
        frameCanvas = null
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing = ""

            private fun replaceComposingWith(next: String, keepComposing: Boolean) {
                var common = 0
                val limit = min(composing.length, next.length)
                while (common < limit && composing[common] == next[common]) common++
                val deletes = composing.length - common
                if (deletes > 0) {
                    scrollToBottom()
                    onSendBytes?.invoke(ByteArray(deletes) { 0x7F })
                }
                if (common < next.length) {
                    sendTypedText(next.substring(common))
                }
                composing = if (keepComposing) next else ""
            }

            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val raw = text?.toString().orEmpty()
                replaceComposingWith(raw, keepComposing = false)
                return true
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val raw = text?.toString().orEmpty()
                replaceComposingWith(raw, keepComposing = true)
                return true
            }

            override fun finishComposingText(): Boolean {
                composing = ""
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                composing = ""
                if (beforeLength > 0) {
                    val dels = ByteArray(min(beforeLength, 16)) { 0x7F }
                    scrollToBottom()
                    onSendBytes?.invoke(dels)
                }
                return true
            }

            override fun performEditorAction(editorAction: Int): Boolean {
                composing = ""
                scrollToBottom()
                onSendBytes?.invoke(byteArrayOf(0x0D))
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    composing = ""
                    if (handleTerminalKeyEvent(event)) return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleTerminalKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        val chars = event.characters
        if (!chars.isNullOrEmpty()) {
            sendTypedText(chars)
            return true
        }
        return super.onKeyMultiple(keyCode, repeatCount, event)
    }

    private fun handleTerminalKeyEvent(event: KeyEvent): Boolean {
        val appCursor = buffer?.currentAppCursorKeys() == true
        val bytes: ByteArray? = when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> byteArrayOf(0x0D)
            KeyEvent.KEYCODE_DEL -> byteArrayOf(0x7F)
            KeyEvent.KEYCODE_FORWARD_DEL -> "\u001B[3~".toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_TAB -> byteArrayOf(0x09)
            KeyEvent.KEYCODE_ESCAPE -> byteArrayOf(0x1B)
            KeyEvent.KEYCODE_DPAD_UP -> (if (appCursor) "\u001BOA" else "\u001B[A").toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_DPAD_DOWN -> (if (appCursor) "\u001BOB" else "\u001B[B").toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_DPAD_RIGHT -> (if (appCursor) "\u001BOC" else "\u001B[C").toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_DPAD_LEFT -> (if (appCursor) "\u001BOD" else "\u001B[D").toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_MOVE_HOME -> "\u001B[H".toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_MOVE_END -> "\u001B[F".toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_PAGE_UP -> "\u001B[5~".toByteArray(Charsets.US_ASCII)
            KeyEvent.KEYCODE_PAGE_DOWN -> "\u001B[6~".toByteArray(Charsets.US_ASCII)
            else -> {
                val unicode = event.unicodeChar
                if (unicode > 0) {
                    val ch = String(Character.toChars(unicode))
                    sendTypedText(ch, event.isCtrlPressed, event.isAltPressed)
                    return true
                }
                null
            }
        }
        if (bytes != null) {
            scrollToBottom()
            onSendBytes?.invoke(bytes)
            return true
        }
        return false
    }

    private fun sendTypedText(raw: String, hwCtrl: Boolean = false, hwAlt: Boolean = false) {
        scrollToBottom()
        val useCtrl = stickyCtrl || hwCtrl
        val useAlt = stickyAlt || hwAlt
        if (useCtrl || useAlt) {
            for (ch in raw) {
                var byteVal = ch.code
                if (useCtrl) {
                    byteVal = when {
                        ch in 'a'..'z' -> ch.code - 'a'.code + 1
                        ch in 'A'..'Z' -> ch.code - 'A'.code + 1
                        ch == ' ' || ch == '@' -> 0
                        ch == '[' -> 27
                        ch == '\\' -> 28
                        ch == ']' -> 29
                        ch == '^' -> 30
                        ch == '_' -> 31
                        else -> ch.code
                    }
                }
                val payload = if (useAlt) {
                    byteArrayOf(0x1B, (byteVal and 0xFF).toByte())
                } else {
                    byteArrayOf((byteVal and 0xFF).toByte())
                }
                onSendBytes?.invoke(payload)
            }
            if (stickyCtrl || stickyAlt) onConsumeStickyModifiers?.invoke()
            return
        }
        val normalized = raw.replace("\n", "\r")
        onSendBytes?.invoke(normalized.toByteArray(Charsets.UTF_8))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        val handled = gestureDetector.onTouchEvent(event)
        return handled || super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeGridSize()
    }

    private fun updateMetrics() {
        textPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            fontSizeSp,
            resources.displayMetrics,
        )
        charWidth = max(4f, textPaint.measureText("M"))
        val fm = textPaint.fontMetrics
        lineHeight = max(8f, (fm.descent - fm.ascent) * 1.15f)
        baselineOffset = -fm.ascent + (lineHeight - (fm.descent - fm.ascent)) * 0.5f
    }

    private fun recomputeGridSize() {
        val availW = max(0, width - paddingLeft - paddingRight)
        val availH = max(0, height - paddingTop - paddingBottom)
        if (availW <= 0 || availH <= 0 || charWidth <= 0f || lineHeight <= 0f) return
        val newCols = floor(availW / charWidth).toInt().coerceIn(20, 400)
        val newRows = floor(availH / lineHeight).toInt().coerceIn(5, 200)
        if (newCols != currentCols || newRows != currentRows) {
            currentCols = newCols
            currentRows = newRows
            buffer?.resize(newCols, newRows)
            onGridResized?.invoke(newCols, newRows)
        }
    }

    private fun resolvedBackground(row: TermRow, col: Int): Int {
        val attr = row.attrs[col]
        val inverse = (attr and VtTerminalBuffer.ATTR_INVERSE) != 0
        val bg = resolveColor(row.bgs[col], isFg = false, bold = false)
        if (!inverse) return bg
        return resolveColor(row.fgs[col], isFg = true, bold = (attr and VtTerminalBuffer.ATTR_BOLD) != 0)
    }

    private fun resolvedForeground(row: TermRow, col: Int): Int {
        val attr = row.attrs[col]
        val inverse = (attr and VtTerminalBuffer.ATTR_INVERSE) != 0
        var fg = resolveColor(row.fgs[col], isFg = true, bold = (attr and VtTerminalBuffer.ATTR_BOLD) != 0)
        val bg = resolveColor(row.bgs[col], isFg = false, bold = false)
        if (inverse) fg = bg
        if ((attr and VtTerminalBuffer.ATTR_DIM) != 0) {
            fg = Color.argb(165, Color.red(fg), Color.green(fg), Color.blue(fg))
        }
        return fg
    }

    private fun renderFrame(
        canvas: Canvas,
        snap: TermSnapshot,
        startX: Float,
        startY: Float,
        sbSize: Int,
        firstVisibleGlobalRow: Int,
        fullRedraw: Boolean,
    ) {
        if (fullRedraw) {
            canvas.drawColor(colors.background)
        }
        if (frameRowVersions.size != snap.rows) {
            frameRowVersions = LongArray(snap.rows) { Long.MIN_VALUE }
        }

        fun rowAt(globalIdx: Int): TermRow? = when {
            globalIdx < 0 -> null
            globalIdx < sbSize -> snap.scrollbackRow(globalIdx)
            globalIdx - sbSize < snap.screen.size -> snap.screen[globalIdx - sbSize]
            else -> null
        }

        if (runChars.size < snap.cols) {
            runChars = CharArray(max(256, snap.cols))
        }
        var runLen = 0
        var runStartCol = -1
        var runFg = 0
        var runAttr = 0

        for (vy in 0 until snap.rows) {
            val globalRowIdx = firstVisibleGlobalRow + vy
            val row = rowAt(globalRowIdx)
            val rowVer = row?.version ?: -1L
            if (!fullRedraw && frameRowVersions[vy] == rowVer) {
                continue
            }
            frameRowVersions[vy] = rowVer

            val top = startY + vy * lineHeight
            val bottom = top + lineHeight
            if (!fullRedraw) {
                bgPaint.color = colors.background
                canvas.drawRect(0f, top, width.toFloat(), bottom + 0.5f, bgPaint)
            }
            if (row == null) continue

            val baseline = top + baselineOffset
            val colCount = min(snap.cols, row.size)

            // Batch consecutive background cells with the same colour.
            var vx = 0
            while (vx < colCount) {
                val bg = resolvedBackground(row, vx)
                if (bg == colors.background) {
                    vx++
                    continue
                }
                var runEnd = vx + 1
                while (runEnd < colCount && resolvedBackground(row, runEnd) == bg) runEnd++
                bgPaint.color = bg
                canvas.drawRect(
                    startX + vx * charWidth,
                    top,
                    startX + runEnd * charWidth + 0.5f,
                    bottom + 0.5f,
                    bgPaint,
                )
                vx = runEnd
            }

            // Batch glyphs with matching paint attributes into one drawText call.
            fun flushRun() {
                if (runStartCol >= 0 && runLen > 0) {
                    textPaint.color = runFg
                    textPaint.isFakeBoldText = (runAttr and VtTerminalBuffer.ATTR_BOLD) != 0
                    textPaint.textSkewX = if ((runAttr and VtTerminalBuffer.ATTR_ITALIC) != 0) -0.2f else 0f
                    textPaint.isUnderlineText = (runAttr and VtTerminalBuffer.ATTR_UNDERLINE) != 0
                    textPaint.isStrikeThruText = (runAttr and VtTerminalBuffer.ATTR_STRIKE) != 0
                    canvas.drawText(runChars, 0, runLen, startX + runStartCol * charWidth, baseline, textPaint)
                }
                runLen = 0
                runStartCol = -1
            }

            for (col in 0 until colCount) {
                val cp = row.chars[col]
                if (cp <= 32) {
                    if (runStartCol >= 0) runChars[runLen++] = ' '
                    continue
                }
                val fg = resolvedForeground(row, col)
                val attr = row.attrs[col] and (VtTerminalBuffer.ATTR_BOLD or VtTerminalBuffer.ATTR_ITALIC
                    or VtTerminalBuffer.ATTR_UNDERLINE or VtTerminalBuffer.ATTR_STRIKE)
                if (cp >= 0x7F) {
                    // Fallback-font / wide glyphs may not advance by exactly charWidth;
                    // flush any ASCII run and place this glyph directly at its cell origin.
                    flushRun()
                    textPaint.color = fg
                    textPaint.isFakeBoldText = (attr and VtTerminalBuffer.ATTR_BOLD) != 0
                    textPaint.textSkewX = if ((attr and VtTerminalBuffer.ATTR_ITALIC) != 0) -0.2f else 0f
                    textPaint.isUnderlineText = (attr and VtTerminalBuffer.ATTR_UNDERLINE) != 0
                    textPaint.isStrikeThruText = (attr and VtTerminalBuffer.ATTR_STRIKE) != 0
                    val count = Character.toChars(cp, singleCharBuf, 0)
                    canvas.drawText(singleCharBuf, 0, count, startX + col * charWidth, baseline, textPaint)
                } else if (runStartCol >= 0 && runFg == fg && runAttr == attr) {
                    runChars[runLen++] = cp.toChar()
                } else {
                    flushRun()
                    runStartCol = col
                    runFg = fg
                    runAttr = attr
                    runChars[runLen++] = cp.toChar()
                }
            }
            flushRun()
        }

        textPaint.isFakeBoldText = false
        textPaint.textSkewX = 0f
        textPaint.isUnderlineText = false
        textPaint.isStrikeThruText = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val snap = snapshotForDraw() ?: return
        if (width <= 0 || height <= 0) return

        val startX = paddingLeft.toFloat()
        val startY = paddingTop.toFloat()
        val sbSize = snap.scrollbackSize
        val clampedScroll = if (snap.usingAltScreen) 0 else scrollOffsetRows.coerceIn(0, sbSize)
        val totalRows = sbSize + snap.screen.size
        val firstVisibleGlobalRow = max(0, totalRows - snap.rows - clampedScroll)

        var frame = frameBitmap
        if (frame == null || width > frame.width || height > frame.height) {
            val newW = max(width, frame?.width ?: 0)
            val newH = max(height, frame?.height ?: 0)
            frame?.recycle()
            frame = Bitmap.createBitmap(newW, newH, Bitmap.Config.RGB_565)
            frameBitmap = frame
            frameCanvas = Canvas(frame)
            frameRevision = Long.MIN_VALUE
            frameScrollOffset = Int.MIN_VALUE
            frameColors = null
            frameFontSizeSp = Float.NaN
        }

        val fullRedraw = frameRevision == Long.MIN_VALUE || frameScrollOffset != clampedScroll
            || frameColors != colors || frameFontSizeSp != fontSizeSp
            || frameCols != snap.cols || frameRowVersions.size != snap.rows
        if (fullRedraw || frameRevision != snap.revision) {
            renderFrame(frameCanvas!!, snap, startX, startY, sbSize, firstVisibleGlobalRow, fullRedraw)
            frameRevision = snap.revision
            frameScrollOffset = clampedScroll
            frameColors = colors
            frameFontSizeSp = fontSizeSp
            frameCols = snap.cols
        }
        canvas.drawBitmap(frame, 0f, 0f, null)

        // Draw live terminal cursor when scrolled to bottom
        val charBuf = CharArray(2)
        if (snap.cursorVisible && clampedScroll == 0) {
            val cursorGlobalIdx = sbSize + snap.cursorY
            val vy = cursorGlobalIdx - firstVisibleGlobalRow
            if (vy in 0 until snap.rows && snap.cursorX in 0 until snap.cols) {
                val isBlinkStyle = isBlinkCursorStyle(snap.cursorStyle)
                val drawSolid = !isBlinkStyle || cursorBlinkOn || !hasFocus()
                val left = startX + snap.cursorX * charWidth
                val top = startY + vy * lineHeight
                val right = left + charWidth
                val bottom = top + lineHeight

                cursorPaint.color = colors.cursor
                if (!hasFocus()) {
                    cursorPaint.style = Paint.Style.STROKE
                    cursorPaint.strokeWidth = 2f
                    canvas.drawRect(left + 1f, top + 1f, right - 1f, bottom - 1f, cursorPaint)
                    cursorPaint.style = Paint.Style.FILL
                } else if (drawSolid) {
                    when (snap.cursorStyle) {
                        3, 4 -> { // Underline
                            cursorPaint.style = Paint.Style.FILL
                            canvas.drawRect(left, bottom - max(3f, lineHeight * 0.14f), right, bottom, cursorPaint)
                        }
                        5, 6 -> { // Bar
                            cursorPaint.style = Paint.Style.FILL
                            canvas.drawRect(left, top + 1f, left + max(3f, charWidth * 0.18f), bottom - 1f, cursorPaint)
                        }
                        else -> { // Block cursor with inverted glyph underneath
                            cursorPaint.style = Paint.Style.FILL
                            canvas.drawRect(left, top, right, bottom, cursorPaint)
                            val row = snap.screen.getOrNull(snap.cursorY)
                            val cp = row?.chars?.getOrNull(snap.cursorX) ?: ' '.code
                            if (cp > 32) {
                                textPaint.color = colors.cursorText
                                val count = Character.toChars(cp, charBuf, 0)
                                canvas.drawText(charBuf, 0, count, left, top + baselineOffset, textPaint)
                            }
                        }
                    }
                }
            }
        }

        // Scrollback indicator line when scrolled up
        if (clampedScroll > 0) {
            linePaint.color = colors.cursor
            linePaint.alpha = 110
            canvas.drawRect(0f, height - 3f, width.toFloat(), height.toFloat(), linePaint)
        }
    }

    private fun resolveColor(encoded: Int, isFg: Boolean, bold: Boolean): Int {
        if (encoded == VtTerminalBuffer.COLOR_DEFAULT) {
            return if (isFg) colors.foreground else colors.background
        }
        val kind = encoded and VtTerminalBuffer.COLOR_TYPE_MASK
        if (kind == VtTerminalBuffer.COLOR_TYPE_RGB) {
            return (0xFF shl 24) or (encoded and 0xFFFFFF)
        }
        if (kind == VtTerminalBuffer.COLOR_TYPE_INDEX) {
            var idx = encoded and 0xFF
            if (isFg && bold && idx in 0..7) idx += 8
            return xterm256Color(idx)
        }
        return if (isFg) colors.foreground else colors.background
    }

    private fun xterm256Color(idx: Int): Int {
        if (idx < 16) {
            return if (colors.isLight) ANSI_16_LIGHT[idx] else ANSI_16_DARK[idx]
        }
        if (idx in 16..231) {
            val c = idx - 16
            val r = (c / 36).let { if (it == 0) 0 else 55 + it * 40 }
            val g = ((c / 6) % 6).let { if (it == 0) 0 else 55 + it * 40 }
            val b = (c % 6).let { if (it == 0) 0 else 55 + it * 40 }
            return Color.rgb(r, g, b)
        }
        val v = 8 + (idx - 232) * 10
        return Color.rgb(v, v, v)
    }

    companion object {
        private val ANSI_16_DARK = intArrayOf(
            0xFF1A1B26.toInt(), 0xFFF7768E.toInt(), 0xFF9ECE6A.toInt(), 0xFFE0AF68.toInt(),
            0xFF7AA2F7.toInt(), 0xFFBB9AF7.toInt(), 0xFF7DCFFF.toInt(), 0xFFA9B1D6.toInt(),
            0xFF414868.toInt(), 0xFFFF899D.toInt(), 0xFFAFDE7E.toInt(), 0xFFF0BF78.toInt(),
            0xFF8DB4FF.toInt(), 0xFFCDB1FF.toInt(), 0xFF97DBFF.toInt(), 0xFFF4F4F5.toInt(),
        )
        private val ANSI_16_LIGHT = intArrayOf(
            0xFF1F2328.toInt(), 0xFFCF222E.toInt(), 0xFF1A7F37.toInt(), 0xFF9A6700.toInt(),
            0xFF0969DA.toInt(), 0xFF8250DF.toInt(), 0xFF1B7C83.toInt(), 0xFF57606A.toInt(),
            0xFF6E7781.toInt(), 0xFFA40E26.toInt(), 0xFF2DA44E.toInt(), 0xFFBF8700.toInt(),
            0xFF218BFF.toInt(), 0xFFA475F9.toInt(), 0xFF3192AA.toInt(), 0xFF0B0E14.toInt(),
        )
    }
}
