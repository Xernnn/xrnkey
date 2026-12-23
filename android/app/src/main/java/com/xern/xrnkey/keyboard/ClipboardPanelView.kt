package com.xern.xrnkey.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.xern.xrnkey.R
import com.xern.xrnkey.clip.Clip

/**
 * The clipboard panel, in place of the strip and the keys: a header (back to the keys, clear),
 * then the clips as cards, two to a row, newest first; an image's card is its picture. A tap
 * pastes (an image only where the field takes it: elsewhere its card is dimmed and a tap does
 * nothing); holding a card offers pin, edit (a text) and delete over it. For a few seconds after a clear, the
 * bin's corner undoes it.
 */
@SuppressLint("ViewConstructor")
class ClipboardPanelView(context: Context) : View(context) {

    interface Listener {
        fun onPaste(text: String) {}
        /** An image's card tapped, where the field takes it. */
        fun onPasteImage(clip: Clip) {}
        /** Pin or unpin the clip of [key] ([Clip.key]: a text's own text). */
        fun onPin(key: String, pinned: Boolean) {}
        fun onDelete(key: String) {}
        /** The pencil of a text's card. */
        fun onEdit(text: String) {}
        fun onClearClips() {}
        /** The bin's corner again, while [canPutBack]: what it cleared comes back. */
        fun onPutBackClips() {}
        fun onClosePanel() {}
    }

    var listener: Listener? = null
    var palette: Palette = Palette.DARK
        set(value) { field = value; invalidate() }
    var clips: List<Clip> = emptyList()
        set(value) { field = value; layouts.clear(); actions = null; scrollGrid(offset); invalidate() }

    /** The bin was just used: its corner brings the clips back instead. */
    var canPutBack: Boolean = false
        set(value) { field = value; invalidate() }

    /** Texts can be edited here (not from a password or incognito field). */
    var canEdit: Boolean = true
        set(value) { field = value; invalidate() }

    /** An image clip's picture (its thumbnail), or null while there is none. */
    var thumbnail: (Clip) -> Bitmap? = { null }
        set(value) { field = value; invalidate() }

    /** Whether a tap can paste the clip here: an image only where the field takes its type. */
    var canPaste: (Clip) -> Boolean = { true }
        set(value) { field = value; invalidate() }

    private val dp = resources.displayMetrics.density
    private val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
    private val headerHeight = 48 * dp
    private val gap = 8 * dp
    private val cardHeight = 84 * dp
    private val font: Typeface = try { resources.getFont(R.font.misans_vf) } catch (e: Exception) { Typeface.DEFAULT }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textSize = 15 * sp }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = font }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f * dp
    }

    private val layouts = HashMap<String, StaticLayout>()
    private var offset = 0f
    private val scroller = OverScroller(context)

    /** The card whose buttons are showing. */
    private var actions: Int? = null

    // ---- geometry -----------------------------------------------------------------------------

    private fun cardWidth() = (width - 3 * gap) / 2

    private fun cardRect(i: Int): RectF {
        val row = i / 2
        val col = i % 2
        val left = gap + col * (cardWidth() + gap)
        val top = headerHeight + gap + row * (cardHeight + gap) - offset
        return RectF(left, top, left + cardWidth(), top + cardHeight)
    }

    private fun maxScroll(): Float {
        val rows = (clips.size + 1) / 2
        return maxOf(0f, gap + rows * (cardHeight + gap) - (height - headerHeight))
    }

    private fun scrollGrid(y: Float) { offset = y.coerceIn(0f, maxScroll()) }

    private fun backRect() = RectF(0f, 0f, 64 * dp, headerHeight)
    private fun clearRect() = RectF(width - 56 * dp, 0f, width.toFloat(), headerHeight)

    private enum class Act { PIN, EDIT, DELETE }

    /** What a held card offers, each on its button: side by side in the card's middle. */
    private fun buttons(clip: Clip, card: RectF): List<Pair<Act, RectF>> {
        val acts = if (clip.image == null && canEdit) Act.entries else listOf(Act.PIN, Act.DELETE)
        // 44 dp buttons, a little smaller where the card is narrow (one-handed).
        val step = minOf(if (acts.size > 2) 52 * dp else 60 * dp, card.width() / acts.size)
        val r = minOf(22 * dp, step / 2 - 2 * dp)
        return acts.mapIndexed { i, act ->
            val cx = card.centerX() + (i - (acts.size - 1) / 2f) * step
            act to RectF(cx - r, card.centerY() - r, cx + r, card.centerY() + r)
        }
    }

    // ---- drawing ------------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        canvas.save()
        canvas.clipRect(0f, headerHeight, width.toFloat(), height.toFloat())
        if (clips.isEmpty()) drawClipboard(canvas, width / 2f, headerHeight + (height - headerHeight) / 2, 22 * dp, palette.space)
        clips.forEachIndexed { i, clip ->
            val r = cardRect(i)
            if (r.bottom < headerHeight || r.top > height) return@forEachIndexed
            drawCard(canvas, clip, r, actions == i)
        }
        canvas.restore()
        drawHeader(canvas)
    }

    private fun drawHeader(canvas: Canvas) {
        fill.color = palette.strip
        canvas.drawRect(0f, 0f, width.toFloat(), headerHeight, fill)
        glyph.textSize = 15 * sp
        glyph.color = palette.dim
        val m = glyph.fontMetrics
        canvas.drawText("ABC", 32 * dp, headerHeight / 2 - (m.ascent + m.descent) / 2, glyph)
        drawClipboard(canvas, width / 2f, headerHeight / 2, 9 * dp, palette.glyph)
        when {
            canPutBack -> drawUndo(canvas, clearRect().centerX(), headerHeight / 2, 9 * dp, palette.glyph)
            clips.any { !it.pinned } -> drawBin(canvas, clearRect().centerX(), headerHeight / 2, 9 * dp, palette.dim)
        }
    }

    private fun layoutOf(clip: Clip, width: Int): StaticLayout = layouts.getOrPut(clip.key) {
        val shown = clip.text.trim().replace(Regex("\\s*\n\\s*"), " ⏎ ")
        StaticLayout.Builder.obtain(shown, 0, minOf(shown.length, 400), text, width)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
    }

    private fun drawCard(canvas: Canvas, clip: Clip, r: RectF, showActions: Boolean) {
        fill.color = palette.space
        canvas.drawRoundRect(r, 12 * dp, 12 * dp, fill)
        val pad = 12 * dp
        if (clip.image != null) {
            drawPicture(canvas, clip, r)
        } else {
            val room = (r.width() - 2 * pad - if (clip.pinned) 18 * dp else 0f).toInt()
            text.color = palette.glyph
            canvas.save()
            canvas.translate(r.left + pad, r.top + pad)
            layoutOf(clip, room).draw(canvas)
            canvas.restore()
        }
        if (clip.pinned) {
            if (clip.image != null) {
                // On a picture: on a disc of the card's colour, so it shows on any image.
                fill.color = palette.space
                canvas.drawCircle(r.right - 14 * dp, r.top + 14 * dp, 10 * dp, fill)
            }
            drawPin(canvas, r.right - 14 * dp, r.top + 14 * dp, 6 * dp, palette.accent)
        }
        if (showActions) {
            fill.color = palette.preview
            canvas.drawRoundRect(r, 12 * dp, 12 * dp, fill)
            for ((act, b) in buttons(clip, r)) {
                fill.color = palette.space
                canvas.drawCircle(b.centerX(), b.centerY(), b.width() / 2, fill)
                when (act) {
                    Act.PIN -> drawPin(canvas, b.centerX(), b.centerY(), 8 * dp, if (clip.pinned) palette.accent else palette.glyph)
                    Act.EDIT -> drawPencil(canvas, b.centerX(), b.centerY(), 9 * dp, palette.glyph)
                    Act.DELETE -> drawBin(canvas, b.centerX(), b.centerY(), 9 * dp, palette.glyph)
                }
            }
        }
    }

    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * An image's card: its thumbnail filling the card (cut to it, the middle kept), dimmed where
     * the field doesn't take it; a mountain-and-sun outline while there is no thumbnail.
     */
    private fun drawPicture(canvas: Canvas, clip: Clip, r: RectF) {
        val bmp = thumbnail(clip)
        val usable = canPaste(clip)
        if (bmp == null) {
            val c = if (usable) palette.dim else palette.preview
            line.color = c
            val s = 12 * dp
            val cx = r.centerX()
            val cy = r.centerY()
            canvas.drawRoundRect(RectF(cx - s * 1.3f, cy - s, cx + s * 1.3f, cy + s), 3 * dp, 3 * dp, line)
            canvas.drawLine(cx - s * 1.3f, cy + s * 0.6f, cx - s * 0.3f, cy - s * 0.2f, line)
            canvas.drawLine(cx - s * 0.3f, cy - s * 0.2f, cx + s * 1.3f, cy + s * 0.9f, line)
            canvas.drawCircle(cx + s * 0.6f, cy - s * 0.45f, s * 0.22f, line)
            return
        }
        val scale = maxOf(r.width() / bmp.width, r.height() / bmp.height)
        val w = r.width() / scale
        val h = r.height() / scale
        val src = Rect(((bmp.width - w) / 2).toInt(), ((bmp.height - h) / 2).toInt(), ((bmp.width + w) / 2).toInt(), ((bmp.height + h) / 2).toInt())
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(r, 12 * dp, 12 * dp, Path.Direction.CW) })
        picture.alpha = if (usable) 255 else 70
        canvas.drawBitmap(bmp, src, r, picture)
        canvas.restore()
    }

    private fun drawClipboard(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        line.color = color
        canvas.drawRoundRect(RectF(cx - s * 0.8f, cy - s, cx + s * 0.8f, cy + s), s * 0.2f, s * 0.2f, line)
        canvas.drawRoundRect(RectF(cx - s * 0.4f, cy - s * 1.15f, cx + s * 0.4f, cy - s * 0.75f), s * 0.1f, s * 0.1f, line)
    }

    private fun drawBin(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        line.color = color
        canvas.drawLine(cx - s, cy - s * 0.7f, cx + s, cy - s * 0.7f, line)
        canvas.drawLine(cx - s * 0.3f, cy - s, cx + s * 0.3f, cy - s, line)
        val body = Path().apply {
            moveTo(cx - s * 0.75f, cy - s * 0.7f)
            lineTo(cx - s * 0.6f, cy + s)
            lineTo(cx + s * 0.6f, cy + s)
            lineTo(cx + s * 0.75f, cy - s * 0.7f)
        }
        canvas.drawPath(body, line)
    }

    /** A pencil, its point down to the left. */
    private fun drawPencil(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        line.color = color
        val body = Path().apply {
            moveTo(cx - s * 0.9f, cy + s * 0.9f)
            lineTo(cx - s * 0.7f, cy + s * 0.2f)
            lineTo(cx + s * 0.4f, cy - s * 0.9f)
            lineTo(cx + s * 0.9f, cy - s * 0.4f)
            lineTo(cx - s * 0.2f, cy + s * 0.7f)
            close()
        }
        canvas.drawPath(body, line)
    }

    /** An arrow turning back to the left. */
    private fun drawUndo(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        line.color = color
        val top = cy - s * 0.35f
        val bottom = cy + s * 0.75f
        val r = (bottom - top) / 2
        val turn = Path().apply {
            moveTo(cx - s * 0.45f, top - s * 0.5f)
            lineTo(cx - s, top)
            lineTo(cx - s * 0.45f, top + s * 0.5f)
            moveTo(cx - s, top)
            lineTo(cx + s - r, top)
            arcTo(RectF(cx + s - 2 * r, top, cx + s, bottom), -90f, 180f)
            lineTo(cx - s * 0.4f, bottom)
        }
        canvas.drawPath(turn, line)
    }

    private fun drawPin(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill.color = color
        line.color = color
        canvas.drawCircle(cx, cy - s * 0.3f, s * 0.6f, fill)
        canvas.drawLine(cx, cy - s * 0.3f, cx, cy + s, line)
    }

    // ---- touch ---------------------------------------------------------------------------------

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var held = false

    /** The finger came down on a list still moving, and stopped it: not a tap. */
    private var stopped = false
    private var velocity: VelocityTracker? = null
    private var pressed = -1

    private val hold = Runnable {
        if (pressed >= 0) {
            held = true
            actions = pressed
            invalidate()
        }
    }

    private fun cardAt(x: Float, y: Float): Int {
        if (y < headerHeight) return -1
        return clips.indices.firstOrNull { cardRect(it).contains(x, y) } ?: -1
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollGrid(scroller.currY.toFloat())
            postInvalidateOnAnimation()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A finger that stops the list moving is no tap: the card under it pasted itself.
                // Brought up to date first: one whose time has run out isn't moving any more.
                scroller.computeScrollOffset()
                stopped = !scroller.isFinished
                scroller.forceFinished(true)
                downY = e.y; lastY = e.y
                dragging = false
                held = false
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                pressed = if (actions == null && !stopped) cardAt(e.x, e.y) else -1
                if (pressed >= 0) postDelayed(hold, 400)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (!dragging && !held && Math.abs(e.y - downY) > slop) {
                    dragging = true
                    removeCallbacks(hold)
                }
                if (dragging) {
                    scrollGrid(offset - (e.y - lastY))
                    invalidate()
                }
                lastY = e.y
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                if (dragging) {
                    velocity?.let {
                        it.computeCurrentVelocity(1000)
                        scroller.fling(0, offset.toInt(), 0, -it.yVelocity.toInt(), 0, 0, 0, maxScroll().toInt())
                        postInvalidateOnAnimation()
                    }
                } else if (!held && !stopped) {
                    tap(e.x, e.y)
                }
                velocity?.recycle(); velocity = null
                pressed = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                velocity?.recycle(); velocity = null
                pressed = -1
            }
        }
        return true
    }

    /** Holding a card: shows its buttons. Public for the tests. */
    fun hold(index: Int) {
        actions = index.takeIf { it in clips.indices }
        invalidate()
    }

    /** A tap where the finger went down and lifted. Public for the tests. */
    fun tap(x: Float, y: Float) {
        val l = listener
        val shown = actions
        if (shown != null) {
            actions = null
            val clip = clips.getOrNull(shown)
            val act = clip?.let { c -> buttons(c, cardRect(shown)).firstOrNull { it.second.contains(x, y) }?.first }
            when (act) {
                Act.PIN -> l?.onPin(clip.key, !clip.pinned)
                Act.EDIT -> l?.onEdit(clip.text)
                Act.DELETE -> l?.onDelete(clip.key)
                null -> Unit
            }
            invalidate()
            return
        }
        when {
            backRect().contains(x, y) -> l?.onClosePanel()
            clearRect().contains(x, y) -> when {
                canPutBack -> l?.onPutBackClips()
                clips.any { !it.pinned } -> l?.onClearClips()
            }
            else -> clips.getOrNull(cardAt(x, y))?.let {
                when {
                    it.image == null -> l?.onPaste(it.text)
                    canPaste(it) -> l?.onPasteImage(it)
                }
            }
        }
    }
}
