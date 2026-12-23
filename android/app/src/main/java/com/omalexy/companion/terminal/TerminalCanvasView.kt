package com.omalexy.companion.terminal

import android.content.Context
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

    private var cursorBlinkOn = true
    private val blinkHandler = Handler(Looper.getMainLooper())
    private val blinkRunnable = object : Runnable {
        override fun run() {
            cursorBlinkOn = !cursorBlinkOn
            invalidate()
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
            val snap = buffer?.snapshot()
            if (snap != null && snap.mouseEnabled && snap.sgrMouse && charWidth > 0f && lineHeight > 0f) {
                val col = ((e.x - paddingLeft) / charWidth).toInt().coerceIn(0, snap.cols - 1) + 1
                val row = ((e.y - paddingTop) / lineHeight).toInt().coerceIn(0, snap.rows - 1) + 1
                onSendBytes?.invoke("\u001B[<0;$col;${row}M\u001B[<0;$col;${row}m".toByteArray(Charsets.US_ASCII))
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val snap = buffer?.snapshot() ?: return false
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
                scrollOffsetRows = (scrollOffsetRows - stepRows).coerceIn(0, snap.scrollback.size)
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
        val snap = buffer?.snapshot()
        if (snap != null && snap.usingAltScreen && scrollOffsetRows != 0) {
            scrollOffsetRows = 0
            onScrollOffsetChanged?.invoke(0)
        } else if (snap != null && scrollOffsetRows > snap.scrollback.size) {
            scrollOffsetRows = snap.scrollback.size
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        blinkHandler.removeCallbacks(blinkRunnable)
        blinkHandler.postDelayed(blinkRunnable, 530L)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        blinkHandler.removeCallbacks(blinkRunnable)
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(colors.background)

        val snap = buffer?.snapshot() ?: return
        val startX = paddingLeft.toFloat()
        val startY = paddingTop.toFloat()

        val sbSize = snap.scrollback.size
        val clampedScroll = if (snap.usingAltScreen) 0 else scrollOffsetRows.coerceIn(0, sbSize)
        val totalRows = sbSize + snap.screen.size
        val firstVisibleGlobalRow = max(0, totalRows - snap.rows - clampedScroll)

        fun rowAt(globalIdx: Int): TermRow? = when {
            globalIdx < 0 -> null
            globalIdx < sbSize -> snap.scrollback[globalIdx]
            globalIdx - sbSize < snap.screen.size -> snap.screen[globalIdx - sbSize]
            else -> null
        }

        val charBuf = CharArray(2)
        for (vy in 0 until snap.rows) {
            val globalRowIdx = firstVisibleGlobalRow + vy
            val row = rowAt(globalRowIdx) ?: continue
            val top = startY + vy * lineHeight
            val bottom = top + lineHeight
            val baseline = top + baselineOffset
            val colCount = min(snap.cols, row.size)

            for (vx in 0 until colCount) {
                val cellAttr = row.attrs[vx]
                val inverse = (cellAttr and VtTerminalBuffer.ATTR_INVERSE) != 0
                var fg = resolveColor(row.fgs[vx], isFg = true, bold = (cellAttr and VtTerminalBuffer.ATTR_BOLD) != 0)
                var bg = resolveColor(row.bgs[vx], isFg = false, bold = false)
                if (inverse) {
                    val tmp = fg
                    fg = bg
                    bg = tmp
                }
                if ((cellAttr and VtTerminalBuffer.ATTR_DIM) != 0) {
                    fg = Color.argb(165, Color.red(fg), Color.green(fg), Color.blue(fg))
                }

                val left = startX + vx * charWidth
                val right = left + charWidth
                if (bg != colors.background) {
                    bgPaint.color = bg
                    canvas.drawRect(left, top, right + 0.5f, bottom + 0.5f, bgPaint)
                }

                val cp = row.chars[vx]
                if (cp > 32) {
                    textPaint.color = fg
                    textPaint.isFakeBoldText = (cellAttr and VtTerminalBuffer.ATTR_BOLD) != 0
                    textPaint.textSkewX = if ((cellAttr and VtTerminalBuffer.ATTR_ITALIC) != 0) -0.2f else 0f
                    textPaint.isUnderlineText = (cellAttr and VtTerminalBuffer.ATTR_UNDERLINE) != 0
                    textPaint.isStrikeThruText = (cellAttr and VtTerminalBuffer.ATTR_STRIKE) != 0
                    val count = Character.toChars(cp, charBuf, 0)
                    canvas.drawText(charBuf, 0, count, left, baseline, textPaint)
                }
            }
        }

        // Reset paint style flags
        textPaint.isFakeBoldText = false
        textPaint.textSkewX = 0f
        textPaint.isUnderlineText = false
        textPaint.isStrikeThruText = false

        // Draw live terminal cursor when scrolled to bottom
        if (snap.cursorVisible && clampedScroll == 0) {
            val cursorGlobalIdx = sbSize + snap.cursorY
            val vy = cursorGlobalIdx - firstVisibleGlobalRow
            if (vy in 0 until snap.rows && snap.cursorX in 0 until snap.cols) {
                val isBlinkStyle = snap.cursorStyle == 0 || snap.cursorStyle == 1 || snap.cursorStyle == 3 || snap.cursorStyle == 5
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
