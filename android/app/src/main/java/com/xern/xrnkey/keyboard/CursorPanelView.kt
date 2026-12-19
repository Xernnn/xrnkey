package com.xern.xrnkey.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.xern.xrnkey.R

/** The cursor panel's keys. */
enum class CursorKey(val label: String = "", val repeats: Boolean = false) {
    UP(repeats = true), LEFT(repeats = true), SELECT("Select"), RIGHT(repeats = true), DOWN(repeats = true),
    HOME, END,
    ALL("All"), DELETE(repeats = true), COPY("Copy"), CUT("Cut"), PASTE("Paste"), ENTER,
}

/**
 * The cursor panel, in place of the strip and the keys: a header (back to the keys), the arrows
 * around Select with the line's start and end under them, and beside them what is done with the
 * text. With Select on, what moves the cursor selects. The arrows and ⌫ go on while held.
 */
@SuppressLint("ViewConstructor")
class CursorPanelView(context: Context) : View(context) {

    interface Listener {
        fun onCursorKey(key: CursorKey) {}
        fun onClosePanel() {}
    }

    var listener: Listener? = null
    var palette: Palette = Palette.DARK
        set(value) { field = value; invalidate() }

    /** Select is on. */
    var selecting = false
        set(value) { field = value; invalidate() }

    /** The field has text selected: Copy and Cut have something to take. */
    var hasSelection = false
        set(value) { field = value; invalidate() }

    /** There is something to paste. */
    var canPaste = false
        set(value) { field = value; invalidate() }

    /** What a held arrow waits before it goes on, as ⌫ on the keys. */
    var holdMillis = 400L

    private val dp = resources.displayMetrics.density
    private val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
    private val headerHeight = 48 * dp
    private val gap = 8 * dp
    private val font: Typeface = try { resources.getFont(R.font.misans_vf) } catch (e: Exception) { Typeface.DEFAULT }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = font; textSize = 15 * sp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.2f * dp
    }

    // ---- geometry -----------------------------------------------------------------------------

    /** Where `key` is: the arrows' cells reach each other, so a thumb finds them without looking. */
    fun rectOf(key: CursorKey): RectF {
        val top = headerHeight + gap
        val bottom = height - gap
        val split = width * 0.52f
        fun cell(left: Float, right: Float, columns: Int, rows: Int, column: Int, row: Int, inset: Float): RectF {
            val w = (right - left) / columns
            val h = (bottom - top) / rows
            return RectF(left + column * w, top + row * h, left + (column + 1) * w, top + (row + 1) * h).apply { inset(inset, inset) }
        }
        fun arrows(column: Int, row: Int) = cell(gap / 2, split, 3, 3, column, row, gap / 4)
        fun deeds(column: Int, row: Int) = cell(split + gap / 2, width - gap / 2, 2, 3, column, row, gap / 2)
        return when (key) {
            CursorKey.UP -> arrows(1, 0)
            CursorKey.LEFT -> arrows(0, 1)
            CursorKey.SELECT -> arrows(1, 1)
            CursorKey.RIGHT -> arrows(2, 1)
            CursorKey.DOWN -> arrows(1, 2)
            CursorKey.HOME -> arrows(0, 2)
            CursorKey.END -> arrows(2, 2)
            CursorKey.ALL -> deeds(0, 0)
            CursorKey.DELETE -> deeds(1, 0)
            CursorKey.COPY -> deeds(0, 1)
            CursorKey.CUT -> deeds(1, 1)
            CursorKey.PASTE -> deeds(0, 2)
            CursorKey.ENTER -> deeds(1, 2)
        }
    }

    private fun enabled(key: CursorKey) = when (key) {
        CursorKey.COPY, CursorKey.CUT -> hasSelection
        CursorKey.PASTE -> canPaste
        else -> true
    }

    private fun keyAt(x: Float, y: Float): CursorKey? = CursorKey.entries.firstOrNull { rectOf(it).contains(x, y) }

    // ---- drawing ------------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        fill.color = palette.strip
        canvas.drawRect(0f, 0f, width.toFloat(), headerHeight, fill)
        write(canvas, "ABC", 32 * dp, headerHeight / 2, palette.dim)
        CursorKey.entries.forEach { drawKey(canvas, it) }
    }

    private fun write(canvas: Canvas, text: String, cx: Float, cy: Float, color: Int) {
        label.color = color
        val m = label.fontMetrics
        canvas.drawText(text, cx, cy - (m.ascent + m.descent) / 2, label)
    }

    private fun drawKey(canvas: Canvas, key: CursorKey) {
        val r = rectOf(key)
        val on = key == CursorKey.SELECT && selecting
        val button = key.label.isNotEmpty() || key == CursorKey.DELETE || key == CursorKey.ENTER
        if (button || key == pressed) {
            fill.color = when {
                on -> if (key == pressed) palette.accentPressed else palette.accent
                key == pressed -> palette.pressed
                else -> palette.space
            }
            fill.alpha = if (enabled(key)) 255 else 110
            canvas.drawRoundRect(r, 12 * dp, 12 * dp, fill)
            fill.alpha = 255
        }
        val color = when {
            on -> palette.onAccent
            enabled(key) -> palette.glyph
            else -> (palette.dim and 0x00FFFFFF) or (0x66 shl 24)
        }
        val cx = r.centerX()
        val cy = r.centerY()
        if (key.label.isNotEmpty()) {
            write(canvas, key.label, cx, cy, color)
            return
        }
        line.color = color
        val s = 9 * dp
        when (key) {
            CursorKey.LEFT -> chevron(canvas, cx, cy, s, -1f, 0f)
            CursorKey.RIGHT -> chevron(canvas, cx, cy, s, 1f, 0f)
            CursorKey.UP -> chevron(canvas, cx, cy, s, 0f, -1f)
            CursorKey.DOWN -> chevron(canvas, cx, cy, s, 0f, 1f)
            CursorKey.HOME -> {
                chevron(canvas, cx + s * 0.3f, cy, s, -1f, 0f)
                canvas.drawLine(cx - s * 0.75f, cy - s, cx - s * 0.75f, cy + s, line)
            }
            CursorKey.END -> {
                chevron(canvas, cx - s * 0.3f, cy, s, 1f, 0f)
                canvas.drawLine(cx + s * 0.75f, cy - s, cx + s * 0.75f, cy + s, line)
            }
            CursorKey.DELETE -> {
                val p = Path().apply {
                    moveTo(cx - s * 1.15f, cy)
                    lineTo(cx - s * 0.5f, cy - s * 0.7f)
                    lineTo(cx + s, cy - s * 0.7f)
                    lineTo(cx + s, cy + s * 0.7f)
                    lineTo(cx - s * 0.5f, cy + s * 0.7f)
                    close()
                }
                canvas.drawPath(p, line)
                val x = cx + s * 0.25f
                val d = s * 0.3f
                canvas.drawLine(x - d, cy - d, x + d, cy + d, line)
                canvas.drawLine(x - d, cy + d, x + d, cy - d, line)
            }
            else -> {
                canvas.drawLine(cx + s * 0.8f, cy - s * 0.7f, cx + s * 0.8f, cy + s * 0.2f, line)
                canvas.drawLine(cx + s * 0.8f, cy + s * 0.2f, cx - s * 0.8f, cy + s * 0.2f, line)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.2f, cx - s * 0.35f, cy - s * 0.25f, line)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.2f, cx - s * 0.35f, cy + s * 0.65f, line)
            }
        }
    }

    /** An arrowhead pointing along (dx, dy). */
    private fun chevron(canvas: Canvas, cx: Float, cy: Float, s: Float, dx: Float, dy: Float) {
        val tipX = cx + dx * s * 0.5f
        val tipY = cy + dy * s * 0.5f
        val backX = cx - dx * s * 0.4f
        val backY = cy - dy * s * 0.4f
        canvas.drawLine(backX - dy * s * 0.9f, backY - dx * s * 0.9f, tipX, tipY, line)
        canvas.drawLine(backX + dy * s * 0.9f, backY + dx * s * 0.9f, tipX, tipY, line)
    }

    // ---- touch --------------------------------------------------------------------------------

    private var pressed: CursorKey? = null
    private var closing = false

    private val repeat = object : Runnable {
        override fun run() {
            val k = pressed?.takeIf { it.repeats } ?: return
            listener?.onCursorKey(k)
            postDelayed(this, REPEAT_MILLIS)
        }
    }

    private fun let() {
        removeCallbacks(repeat)
        pressed = null
        closing = false
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                let()
                closing = e.y < headerHeight && e.x < 64 * dp
                val k = keyAt(e.x, e.y)?.takeIf(::enabled) ?: return true
                pressed = k
                // An arrow moves at once, and goes on while it is held.
                if (k.repeats) {
                    listener?.onCursorKey(k)
                    postDelayed(repeat, holdMillis)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val k = pressed
                val close = closing && e.y < headerHeight && e.x < 64 * dp
                let()
                when {
                    close -> listener?.onClosePanel()
                    k != null && !k.repeats && rectOf(k).contains(e.x, e.y) -> listener?.onCursorKey(k)
                }
            }
            MotionEvent.ACTION_CANCEL -> let()
        }
        return true
    }

    /** The keyboard hides, or another panel takes its place, with an arrow held: it stops. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) let()
    }

    private companion object {
        const val REPEAT_MILLIS = 50L
    }
}
