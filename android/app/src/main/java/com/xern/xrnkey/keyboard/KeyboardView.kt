package com.xern.xrnkey.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import com.xern.xrnkey.Options
import com.xern.xrnkey.R

/**
 * The keyboard: the strip (or the tool row) and the keys, drawn on one Canvas, with no view per
 * key, so a key costs one hit test and one redraw. Labels are borderless glyphs in MiSans.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context) : View(context) {

    interface Listener {
        fun onText(text: String) {}
        /**
         * A letter key tapped, and where the finger landed on it: [dx] key widths right of its
         * centre, [dy] key heights below it; [keyHeight] is the key's height in key widths. For
         * the typo fixes; by default, text like any other.
         */
        fun onLetter(text: String, dx: Float, dy: Float, keyHeight: Float) = onText(text)
        fun onBackspace() {}
        fun onEnter() {}
        fun onCandidate(slot: Int) {}
        fun onTool(tool: Tool) {}
        /** Holding the comma, then ⌨: Android's keyboard menu. */
        fun onKeyboardMenu() {}
        /** Holding the comma, then a language ("vi", "en", ...). */
        fun onLanguage(code: String) {}
        fun onStripMenu() {}
        /** The space bar takes the cursor: the word in progress ends. */
        fun onCursorStart() {}
        /** Move the cursor by characters. */
        fun onCursor(dx: Int) {}
        fun onCursorEnd() {}
        fun onSearchClose() {}
        fun onSearchPick(emoji: String) {}
        /** A swipe left from Backspace: the word before the cursor goes, one per swipe. */
        fun onDeleteWord() {}
        /** Backspace held for [WORDS_AFTER]: a word more goes, again and again until it lifts. */
        fun onHeldDeleteWord() {}
        /** An emoticon from the number row's second page. */
        fun onEmoticon(text: String) {}
        /** A candidate taken from the more-suggestions panel. */
        fun onMorePick(text: String) {}
        /** A strip slot's remove mark, while the panel is open: the word or phrase is offered no more. */
        fun onRemove(text: String) {}
        /** The 12-key pad: a kana, tapped or flicked (or its 、。？！). */
        fun onKana(text: String) {}
        /** The 12-key pad: the same key tapped again in time, the last kana steps along [cycle]. */
        fun onKanaToggle(cycle: String) {}
        /** The 12-key pad's ↺: the last kana a step back along its key's toggle. */
        fun onKanaBack() {}
        /** The 12-key pad's ゛゜小: the last kana in its next form. */
        fun onKanaMark() {}
        /** A Japanese conversion's ⇤ (-1) or ⇥ (1) on the strip: the focused phrase shrinks or stretches. */
        fun onResize(by: Int) {}
        /** The strip's chip of a text just copied ([Strip.Copied]): paste it. */
        fun onCopiedChip() {}
    }

    var listener: Listener? = null

    var palette: Palette = Palette.DARK
        set(value) { field = value; panel?.palette = value; invalidate() }
    var page: Page = Page.LETTERS
        set(value) { if (field != value) { field = value; relayout() } }
    /** Where the symbols' way back leads: the letters, or the field's pad. */
    var home: Page = Page.LETTERS
        set(value) { if (field != value) { field = value; relayout() } }
    /** What a number pad adds to its digits (a separator, a minus). */
    var pad: Pad = Pad()
        set(value) { if (field != value) { field = value; relayout() } }
    var shift: Shift = Shift.OFF
        set(value) { if (field != value) { field = value; relayout() } }
    var numberRow: Boolean = true
        set(value) { if (field != value) { field = value; requestLayout(); relayout() } }
    var strip: Strip = Strip.Tools
        set(value) {
            field = value
            // What the panel showed is gone; a slide still under way takes nothing.
            if (stripPointer >= 0) stripLeft = true
            closeMore()
            invalidate()
        }
    var enterAction: EnterAction = EnterAction.NEWLINE
        set(value) { field = value; invalidate() }
    /** The tool row's buttons, left to right (one-handed only where it can be: portrait). */
    var tools: List<Tool> = Tool.entries
        set(value) { if (field != value) { field = value; invalidate() } }
    var keyPreview = true
    var holdMillis = 400L
    /** The keys' height, in percent of the usual. */
    var heightPercent = 100
        set(value) { if (field != value) { field = value; requestLayout() } }

    /** Holding a top-row letter gives its digit, where there is no number row. */
    var holdDigits = true
        set(value) { if (field != value) { field = value; relayout() } }

    /** The number row shows the emoticons: swiped left to them, right back to the digits. */
    var emoticonRow = false
        private set(value) { if (field != value) { field = value; relayout() } }
    /** Sliding along the space bar moves the cursor. */
    var spaceSwipe = true
    /**
     * Holding the comma opens a T-shaped menu to slide to ([menuForms]): the language to change
     * to under the finger, ⌨ (Android's keyboard menu) to its left, and the rest of [languages]
     * to its right and above it.
     */
    var commaHold = true

    /** The keyboard's language ("vi", "en", ...): the space bar says which. */
    var language = "vi"
        set(value) {
            if (field != value) {
                field = value
                relayout()
            }
        }

    /** The languages the comma's menu offers, in its order. */
    var languages = listOf("vi", "en")

    /** The Japanese keyboard types here: the letters' comma and full stop are 、 and 。. */
    var kana = false
        set(value) { if (field != value) { field = value; relayout() } }

    /** The 12-key pad: the same kana key tapped again in time steps along its toggle (あ い う). */
    var toggleInput = true

    /**
     * A reading is composing (the service says so): the 12-key pad's space says 変換 and its Enter
     * 確定, and its ▶ only ends a toggle.
     */
    var composing = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /**
     * A Japanese reading is converted into phrases (the service says so): ◀ and ▶, and the space
     * bar's slide (a phrase per 30 dp), move the focus between them, so ▶ moves too.
     */
    var converting = false

    private val dp = resources.displayMetrics.density
    private val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
    /** As tall as Laban Key's strip on the same phone (110 px at 2.5 px a dp). */
    private val stripHeight = 44 * dp
    private val rowScale get() = dp * heightPercent / 100f
    /**
     * Laban Key's grid on the same phone (2.5 px a dp): a number row of 131 px over rows of 153,
     * and 7 px under the last. A number row as tall as the others put each letter row 9 to 19 px
     * lower than thumbs used to Laban Key reach for: the top of "e" typed "3", of "s" "w".
     */
    private val rowHeight get() = if (sideways) 46.7f * sidewaysScale else 61.2f * rowScale
    private val numberRowHeight get() = 52.4f * rowScale
    private val bottomGap get() = if (sideways) 4 * sidewaysScale else 2.8f * rowScale

    /**
     * A phone on its side, laid out as Laban Key's: four rows of 117 px with 10 over and under
     * them, 596 px with the strip of the screen's 1,080, and the rows split in two for the thumbs
     * ([splitGap]). At the upright rows' height the keyboard covered the field being typed in.
     */
    private val sideways = resources.configuration.isSideways
    private val topGap get() = if (sideways) 4 * sidewaysScale else 0f

    /** The Height setting on a phone on its side: the keys never take more than half the screen. */
    private val sidewaysScale: Float
        get() {
            val usual = SIDEWAYS_KEYS * heightPercent / 100f
            return dp * minOf(usual, resources.configuration.screenHeightDp * 0.5f).coerceAtLeast(SIDEWAYS_KEYS * 0.7f) / SIDEWAYS_KEYS
        }

    /** The gap between the two halves of the letters' and symbols' rows: a quarter of the width. */
    private val splitGap get() = if (sideways && !page.isPad && !page.isFlick && page != Page.NUMPAD) width / 4f else 0f

    /** A key one wide: a tenth of the width the keys share. */
    private val unit get() = (width - splitGap) / 10f
    private val font: Typeface = try {
        resources.getFont(R.font.misans_vf)
    } catch (e: Exception) {
        Typeface.DEFAULT
    }
    private val fontStrong: Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(font, 630, false) else font

    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** A key, where it takes touches, and where it is drawn: its row, without the gap under the last. */
    private class Hit(val key: Key, val rect: RectF, val face: RectF = rect)
    private var hits: List<Hit> = emptyList()

    /** The letter page's row count sets the height; the other pages share it out. */
    private fun keyRows(): Int = Layouts.rows(Page.LETTERS, numberRow = numberRow).size

    /** Laban Key's rows, top to bottom: the number row (or emoticons) short, the others full. */
    private fun gridRows(n: Int): FloatArray = FloatArray(n) { if (it == 0 && numberRow) numberRowHeight else rowHeight }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (stripHeight + topGap + gridRows(keyRows()).sum() + bottomGap).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = relayout()

    private fun relayout() {
        val rows = Layouts.rows(page, shift, numberRow, holdDigits, pad, home, emoticons = emoticonRow, kana = kana, english = language == "en")
        val w = width.toFloat()
        // Every page has the strip, a field's pad too: the keys share the letters' room, so a
        // pad's keys are no bigger than the symbols' number pad's (as on Laban Key). A pad
        // spread over the strip's height too had keys 86 dp tall to the letters' 61.
        // The gap over the first row is its keys'.
        val first = stripHeight + topGap
        val room = height - first
        // The letters and the symbols have Laban Key's grid; the pads share the height equally.
        val grid = !page.isPad && !page.isFlick && rows.size == keyRows()
        val nominal = if (grid) gridRows(rows.size) else FloatArray(rows.size) { 1f }
        val fit = room / (nominal.sum() + if (grid) bottomGap else 0f)
        val out = ArrayList<Hit>()
        val unit = unit
        val gap = splitGap
        var top = first
        rows.forEachIndexed { r, row ->
            var x = row.inset * unit
            val rowH = nominal[r] * fit
            // The gap under the last row is still its key's.
            val bottom = if (r == rows.size - 1) first + room else top + rowH
            // The halves part before the first key that starts past the middle; the space bar, over
            // the middle, takes the gap.
            var parted = gap == 0f
            for (k in row.keys) {
                var keyW = k.width * unit
                if (!parted && k.kind == KeyKind.SPACE) {
                    keyW += gap
                    parted = true
                } else if (!parted && x >= 4.99f * unit) {
                    x += gap
                    parted = true
                }
                out += Hit(k, RectF(x, if (r == 0) stripHeight else top, x + keyW, bottom), RectF(x, top, x + keyW, top + rowH))
                x += keyW
            }
            top += rowH
        }
        hits = out
        // A swipe from Backspace deletes a word. Backspace touches the right edge, where the
        // system's Back gesture would take a swipe that starts on its outer part and close the
        // keyboard instead. HyperOS ignores this (its own edge window takes the swipe), so
        // there only a swipe from the key's left part, or one that rests first, deletes.
        if (Build.VERSION.SDK_INT >= 29) {
            systemGestureExclusionRects = out.filter { it.key.kind == KeyKind.BACKSPACE }.map { h ->
                Rect().also { h.rect.roundOut(it) }
            }
        }
        out.firstOrNull { it.key.kind == KeyKind.SPACE }?.let { languageLabel = spaceLabelFor(spaceBar(it.face).width()) }
        if (menuOpen) closeMenu()
        invalidate()
    }

    // ---- drawing ------------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        fill.color = palette.strip
        canvas.drawRect(0f, 0f, width.toFloat(), stripHeight, fill)
        when (val s = strip) {
            Strip.Tools -> drawTools(canvas)
            is Strip.Candidates -> drawCandidates(canvas, s)
            is Strip.Search -> drawSearch(canvas, s)
            is Strip.Copied -> drawCopied(canvas, s)
        }
        // A kana key under its guide isn't lit itself: the guide's middle is.
        for (h in hits) drawKey(canvas, h, h === pressed && !holdFired && !(keyPreview && h.key.kind == KeyKind.KANA))
        // A pad's keys are big enough to need no popup (and a PIN's shouldn't show one). A kana
        // key's popup is its guide.
        pressed?.let {
            if (keyPreview && !page.isPad && it.key.kind == KeyKind.CHAR && !holdFired) drawPreview(canvas, it)
            if (keyPreview && it.key.kind == KeyKind.KANA) drawGuide(canvas, it)
        }
        if (sliding) drawSlide(canvas)
        popup?.let { drawPopup(canvas, it) }
    }

    /** The space bar moves the cursor: the keys fade, it shows the arrows. */
    private fun drawSlide(canvas: Canvas) {
        fill.color = palette.background
        fill.alpha = 225
        canvas.drawRect(0f, stripHeight, width.toFloat(), height.toFloat(), fill)
        fill.alpha = 255
        val space = hits.firstOrNull { it.key.kind == KeyKind.SPACE } ?: return
        val cx = space.face.centerX()
        val cy = space.face.centerY()
        val s = 7 * dp
        stroke(palette.glyph, 2.2f * dp)
        for (dir in listOf(-1f, 1f)) {
            val x = cx + dir * 22 * dp
            canvas.drawLine(x, cy - s, x + dir * s, cy, line)
            canvas.drawLine(x + dir * s, cy, x, cy + s, line)
        }
    }

    /**
     * A held key's popup: its forms in their cells ([PopupGrid]), and how far the first form's
     * centre was from the finger when it opened. The finger chooses relative to that, so it starts
     * on the first form even where the popup had to move to stay inside the keyboard.
     */
    private class Popup(
        val forms: List<String>, val cells: List<RectF>, val dx: Float, val dy: Float,
        /** The comma's menu: its forms are choices, not text, its cells a T ([menuCells]). */
        val menu: Boolean = false,
    ) {
        val bounds: List<FloatArray> = cells.map { floatArrayOf(it.left, it.top, it.right, it.bottom) }
    }

    private var popup: Popup? = null
    private var popupChoice = 0

    /** What the held key's popup offers, and the one the finger is on (for the tests). */
    val popupForms: List<String> get() = popup?.forms.orEmpty()
    val popupChosen: String? get() = popup?.forms?.getOrNull(popupChoice)

    /**
     * The popup over a held key: its bottom row on the key's row, the first form under the
     * finger, the cells a key wide and a little shorter than a row, so a slide to any form is short.
     */
    private fun openPopup(h: Hit, forms: List<String> = h.key.variants, menu: Boolean = false) {
        val n = forms.size
        val columns = PopupGrid.columns(n)
        val rows = PopupGrid.rows(n)
        val cw = unit
        val ch = minOf(h.rect.height(), 44 * dp)
        val home = PopupGrid.home(n, h.rect.left, h.rect.right, cw, width.toFloat())
        val left = (h.rect.left - home * cw).coerceIn(0f, maxOf(0f, width - columns * cw))
        val top = (h.rect.centerY() - ch / 2 - (rows - 1) * ch).coerceIn(0f, maxOf(0f, height - rows * ch))
        val cells = if (menu) menuCells(h, cw, ch) else PopupGrid.cells(n, home).map { (c, r) ->
            val x = left + c * cw
            val y = top + (rows - 1 - r) * ch
            RectF(x, y, x + cw, y + ch)
        }
        popup = Popup(forms, cells, cells[0].centerX() - fingerX, cells[0].centerY() - fingerY, menu)
        popupChoice = 0
    }

    /**
     * The comma's menu as a T over the key: the middle over it, ⌨ to its left, the others to its
     * right and above it, each where [menu] has it. The whole T moves to stay inside the keyboard
     * (🌐 is at its left edge); the finger still starts on the middle.
     */
    private fun menuCells(h: Hit, cw: Float, ch: Float): List<RectF> {
        val x = (h.rect.centerX() - cw / 2).coerceIn(cw, maxOf(cw, width - 2 * cw))
        val y = (h.rect.centerY() - ch / 2).coerceIn(ch, maxOf(ch, height - ch))
        return menu().map { (_, at) ->
            val left = x + at.first * cw
            val top = y + at.second * ch
            RectF(left, top, left + cw, top + ch)
        }
    }

    /**
     * What the comma's menu offers and where, in cells from the middle (right and down). The
     * language in use isn't offered: the space bar names it. The middle is the one to change to,
     * so a hold and a lift goes back to Vietnamese, or from Vietnamese to English. JA is above it
     * and あ to its right; where one of those is in use, the other of Vietnamese and English has
     * its place.
     */
    private fun menu(): List<Pair<String, Pair<Int, Int>>> {
        val middle = if (language == "vi") "en" else "vi"
        val places = linkedMapOf(Options.FLICK to (1 to 0), "ja" to (0 to -1))
        val out = arrayListOf(middle to (0 to 0))
        for ((code, at) in places) {
            val offered = if (code == language) "en" else code
            if (offered in languages) out += offered to at
        }
        return out.map { (code, at) -> (LANGUAGE_LABELS[code] ?: code) to at } + (KEYBOARD_MENU to (-1 to 0))
    }

    /** The menu's choices, the middle one first. */
    fun menuForms(): List<String> = menu().map { it.first }

    private fun drawPopup(canvas: Canvas, p: Popup) {
        fill.color = palette.preview
        if (p.menu) {
            // The T: its bar (the cells beside the middle) and its stem (the one above it).
            val bar = p.cells.filter { it.top == p.cells[0].top }
            val stem = p.cells.filter { it.left == p.cells[0].left }
            for (part in listOf(bar, stem)) {
                canvas.drawRoundRect(RectF(part.minOf { it.left }, part.minOf { it.top }, part.maxOf { it.right }, part.maxOf { it.bottom }), 10 * dp, 10 * dp, fill)
            }
        } else {
            val box = RectF(p.cells.minOf { it.left }, p.cells.minOf { it.top }, p.cells.maxOf { it.right }, p.cells.maxOf { it.bottom })
            canvas.drawRoundRect(box, 10 * dp, 10 * dp, fill)
        }
        p.forms.forEachIndexed { i, v ->
            val r = RectF(p.cells[i]).apply { inset(3 * dp, 3 * dp) }
            if (i == popupChoice) {
                fill.color = palette.accent
                canvas.drawRoundRect(r, 8 * dp, 8 * dp, fill)
            }
            val color = if (i == popupChoice) palette.onAccent else palette.glyph
            when {
                p.menu && v == KEYBOARD_MENU -> drawKeyboardIcon(canvas, r.centerX(), r.centerY(), 9 * dp, color)
                p.menu -> drawLabel(canvas, v, r.centerX(), r.centerY(), 17 * sp, color)
                else -> drawLabel(canvas, v, r.centerX(), r.centerY(), 24 * sp, color)
            }
        }
    }

    private fun drawKeyboardIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke(color, 1.8f * dp)
        canvas.drawRoundRect(RectF(cx - s * 1.25f, cy - s * 0.8f, cx + s * 1.25f, cy + s * 0.8f), s * 0.25f, s * 0.25f, line)
        fill.color = color
        for (row in 0..1) for (k in -2..2) canvas.drawCircle(cx + k * s * 0.42f, cy - s * 0.38f + row * s * 0.4f, 1.2f * dp, fill)
        canvas.drawLine(cx - s * 0.5f, cy + s * 0.45f, cx + s * 0.5f, cy + s * 0.45f, line)
    }

    /** A choice of the comma's menu: Android's keyboard menu, or a language. */
    private fun menuChoice(form: String) {
        if (form == KEYBOARD_MENU) {
            listener?.onKeyboardMenu()
            return
        }
        val code = LANGUAGE_LABELS.entries.firstOrNull { it.value == form }?.key ?: return
        if (code != language) listener?.onLanguage(code)
    }

    /** Letters as large as Laban Key's (their "o" is 41 px tall at 2.5 px a dp, ours 30 sp). */
    private fun textSize(k: Key): Float = when {
        page.isPad && k.kind == KeyKind.CHAR -> if (k.label.length > 1 || sideways) 24 * sp else 36 * sp
        page.isPad -> 20 * sp
        else -> keyTextSize(k)
    }

    private fun keyTextSize(k: Key): Float = when (k.kind) {
        KeyKind.CHAR -> if (k.label.length > 1) 19 * sp else if (sideways) 24 * sp else 30 * sp
        KeyKind.COMMA, KeyKind.PERIOD -> if (sideways) 25 * sp else 32 * sp
        else -> if (sideways) 16 * sp else 18 * sp
    }

    /**
     * What the space bar says: the language, or its code where the bar is too narrow; on the
     * 12-key pad 空白, and 変換 while a reading is composing, as Gboard's.
     */
    val spaceLabel: String get() = if (page.isFlick) (if (composing) "変換" else "空白") else languageLabel

    /** What the 12-key pad's Enter says while a reading is composing (確定), else null: its icon. */
    val enterLabel: String? get() = if (page.isFlick && composing) "確定" else null

    private var languageLabel = ""

    private fun spaceLabelFor(barWidth: Float): String {
        val full = when (language) {
            "en" -> "English"
            "ja", Options.FLICK -> "日本語"
            else -> resources.getString(R.string.subtype)
        }
        glyph.textSize = 14 * sp
        glyph.typeface = font
        return if (glyph.measureText(full) <= barWidth - 24 * dp) full else LANGUAGE_LABELS[language] ?: language.uppercase()
    }

    private fun spaceBar(r: RectF): RectF {
        val half = minOf(17 * dp, r.height() * 0.3f)
        return RectF(r.left + 4 * dp, r.centerY() - half, r.right - 4 * dp, r.centerY() + half)
    }

    /**
     * A label of Japanese marks (゛゜小, 、。?!), each drawn in a full-width cell with its ink in a
     * corner: set closer, so they read as one label.
     */
    private fun drawTight(canvas: Canvas, text: String, cx: Float, cy: Float, size: Float) {
        glyph.typeface = font
        glyph.textSize = size
        glyph.color = palette.glyph
        val steps = text.map { c -> glyph.measureText(c.toString()) * if (c in "゛゜、。") 0.55f else 1f }
        var x = cx - steps.sum() / 2
        val m = glyph.fontMetrics
        glyph.textAlign = Paint.Align.LEFT
        text.forEachIndexed { i, c ->
            canvas.drawText(c.toString(), x, cy - (m.ascent + m.descent) / 2, glyph)
            x += steps[i]
        }
        glyph.textAlign = Paint.Align.CENTER
    }

    private fun drawLabel(canvas: Canvas, text: String, cx: Float, cy: Float, size: Float, color: Int, tf: Typeface = font) {
        glyph.typeface = tf
        glyph.textSize = size
        glyph.color = color
        val m = glyph.fontMetrics
        canvas.drawText(text, cx, cy - (m.ascent + m.descent) / 2, glyph)
    }

    private fun drawKey(canvas: Canvas, h: Hit, down: Boolean) {
        val r = h.face
        val cx = r.centerX()
        val cy = r.centerY()
        val k = h.key
        if (page.isPad && k.kind != KeyKind.ENTER && k.kind != KeyKind.BLANK) {
            // A pad's keys are tiles, as a dialer's are: big targets for a thumb.
            fill.color = if (down) palette.preview else palette.space
            canvas.drawRoundRect(r.insetBy(4 * dp, 4 * dp), 12 * dp, 12 * dp, fill)
        } else if (page.isFlick && k.kind != KeyKind.ENTER) {
            // The 12-key pad's keys are tiles, as Gboard's: the kana a shade lighter than the rest.
            fill.color = when {
                down -> palette.preview
                k.kind == KeyKind.KANA || k.kind == KeyKind.KANA_MARK -> palette.space
                else -> mix(palette.background, palette.space, 0.45f)
            }
            canvas.drawRoundRect(r.insetBy(3 * dp, 3 * dp), 10 * dp, 10 * dp, fill)
        } else if (down && k.kind != KeyKind.ENTER && k.kind != KeyKind.SPACE && k.kind != KeyKind.BLANK) {
            fill.color = palette.pressed
            canvas.drawRoundRect(r.insetBy(3 * dp, 4 * dp), 8 * dp, 8 * dp, fill)
        }
        when (k.kind) {
            KeyKind.BLANK -> Unit
            KeyKind.CHAR -> {
                drawLabel(canvas, k.label, cx, cy, textSize(k), palette.glyph)
                // On its side the keyboard has no number row: the digit each top letter types held.
                val held = k.hold
                if (sideways && page == Page.LETTERS && held?.singleOrNull()?.isDigit() == true && !k.label.first().isDigit()) {
                    drawLabel(canvas, held, cx + 22 * dp, cy - 11.5f * dp, 10 * sp, palette.dim)
                }
            }
            KeyKind.SYMBOLS, KeyKind.MORE_SYMBOLS, KeyKind.LETTERS ->
                drawLabel(canvas, k.label, cx, cy, textSize(k), palette.glyph)
            KeyKind.COMMA -> {
                drawMark(canvas, k.label, cx, cy + 2 * dp, textSize(k))
                drawGlobe(canvas, cx, r.top + 13 * dp, 6.5f * dp, palette.dim)
            }
            KeyKind.PERIOD -> drawMark(canvas, k.label, cx, cy, textSize(k))
            KeyKind.EMOTICON -> drawLabel(canvas, k.label, cx, cy, 17 * sp, palette.glyph)
            KeyKind.NUMPAD -> {
                // The number pad's key: its digits in a small square.
                drawLabel(canvas, "12", cx, cy - 7 * dp, 12 * sp, palette.glyph)
                drawLabel(canvas, "34", cx, cy + 7 * dp, 12 * sp, palette.glyph)
            }
            KeyKind.KANA -> when {
                // The number pad's digit, with its flicks small under it, as Gboard's.
                page == Page.KANA_NUMBERS && k.label.length == 1 -> {
                    drawLabel(canvas, k.label, cx, cy - 7 * dp, 26 * sp, palette.glyph)
                    drawLabel(canvas, k.flicks.joinToString(""), cx, cy + 17 * dp, 12 * sp, palette.dim)
                }
                k.label.length > 1 -> drawTight(canvas, k.label, cx, cy, 20 * sp)
                else -> drawLabel(canvas, k.label, cx, cy, 26 * sp, palette.glyph)
            }
            KeyKind.KANA_MARK -> drawTight(canvas, k.label, cx, cy, 20 * sp)
            KeyKind.UNDO -> drawUndo(canvas, cx, cy, 10 * dp)
            KeyKind.LEFT -> drawChevron(canvas, cx, cy, 9 * dp, -1)
            KeyKind.RIGHT -> drawChevron(canvas, cx, cy, 9 * dp, 1)
            KeyKind.GLOBE -> drawGlobe(canvas, cx, cy, 10 * dp, palette.glyph, 1.8f * dp)
            KeyKind.SPACE -> if (page.isFlick) {
                drawLabel(canvas, spaceLabel, cx, cy, 16 * sp, palette.glyph)
            } else if (page.isPad) {
                // On a pad's tile: the space mark.
                stroke(palette.glyph, 2f * dp)
                val s = 10 * dp
                canvas.drawLine(cx - s, cy - s * 0.2f, cx - s, cy + s * 0.3f, line)
                canvas.drawLine(cx - s, cy + s * 0.3f, cx + s, cy + s * 0.3f, line)
                canvas.drawLine(cx + s, cy + s * 0.3f, cx + s, cy - s * 0.2f, line)
            } else {
                // A pill that reads as the space bar, with the language in a quiet colour.
                fill.color = if (down) palette.preview else palette.space
                val bar = spaceBar(r)
                canvas.drawRoundRect(bar, bar.height() / 2, bar.height() / 2, fill)
                drawLabel(canvas, spaceLabel, cx, cy, 14 * sp, palette.spaceLabel)
            }
            KeyKind.SHIFT -> drawShift(canvas, cx, cy, 11 * dp)
            KeyKind.BACKSPACE -> drawBackspace(canvas, cx, cy, 12 * dp)
            KeyKind.ENTER -> {
                // A bright disc in the tile's plum, with the field's action as its icon.
                fill.color = if (down) palette.accentPressed else palette.accent
                canvas.drawCircle(cx, cy, minOf(r.height(), r.width()) * 0.36f, fill)
                val label = enterLabel
                if (label != null) drawLabel(canvas, label, cx, cy, 15 * sp, palette.onAccent, fontStrong)
                else drawEnter(canvas, cx, cy, 10 * dp, palette.onAccent)
            }
        }
    }

    /**
     * The comma's or full stop's mark. Japanese 、 and 。 sit low on the left of their square, as
     * they follow a character: moved to the key's middle.
     */
    private fun drawMark(canvas: Canvas, mark: String, cx: Float, cy: Float, size: Float) {
        val wide = mark == "、" || mark == "。"
        val dx = if (wide) 0.25f * size else 0f
        val dy = if (wide) -0.25f * size else 0f
        drawLabel(canvas, mark, cx + dx, cy + dy, size, palette.glyph)
    }

    private fun drawPreview(canvas: Canvas, h: Hit) {
        val r = h.rect
        val w = maxOf(r.width() * 1.1f, 44 * dp)
        val bubble = RectF(r.centerX() - w / 2, r.top - 66 * dp, r.centerX() + w / 2, r.top - 4 * dp)
        if (bubble.left < 0) bubble.offset(-bubble.left, 0f)
        if (bubble.right > width) bubble.offset(width - bubble.right, 0f)
        if (bubble.top < 0) bubble.offset(0f, -bubble.top)
        fill.color = palette.preview
        canvas.drawRoundRect(bubble, 10 * dp, 10 * dp, fill)
        drawLabel(canvas, h.key.label, bubble.centerX(), bubble.centerY(), 38 * sp, palette.glyph)
    }

    private fun stroke(color: Int, width: Float = 1.8f * dp) {
        line.color = color
        line.strokeWidth = width
    }

    private fun drawShift(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val p = Path().apply {
            moveTo(cx, cy - s)
            lineTo(cx + s, cy)
            lineTo(cx + s * 0.45f, cy)
            lineTo(cx + s * 0.45f, cy + s * 0.75f)
            lineTo(cx - s * 0.45f, cy + s * 0.75f)
            lineTo(cx - s * 0.45f, cy)
            lineTo(cx - s, cy)
            close()
        }
        // Off: an outline. Once: filled. Caps lock: filled in the accent, with a bar under it.
        when (shift) {
            Shift.OFF -> {
                stroke(palette.glyph)
                canvas.drawPath(p, line)
            }
            Shift.ONCE -> {
                fill.color = palette.glyph
                canvas.drawPath(p, fill)
            }
            Shift.LOCKED -> {
                fill.color = palette.accent
                canvas.drawPath(p, fill)
                stroke(palette.accent, 2.4f * dp)
                canvas.drawLine(cx - s * 0.5f, cy + s * 1.2f, cx + s * 0.5f, cy + s * 1.2f, line)
            }
        }
    }

    private fun drawBackspace(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        stroke(palette.glyph)
        val p = Path().apply {
            moveTo(cx - s * 1.15f, cy)
            lineTo(cx - s * 0.5f, cy - s * 0.7f)
            lineTo(cx + s, cy - s * 0.7f)
            lineTo(cx + s, cy + s * 0.7f)
            lineTo(cx - s * 0.5f, cy + s * 0.7f)
            close()
        }
        canvas.drawPath(p, line)
        val x0 = cx + s * 0.25f
        val d = s * 0.3f
        canvas.drawLine(x0 - d, cy - d, x0 + d, cy + d, line)
        canvas.drawLine(x0 - d, cy + d, x0 + d, cy - d, line)
    }

    private fun drawEnter(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke(color, 2.2f * dp)
        when (enterAction) {
            EnterAction.NEWLINE -> {
                canvas.drawLine(cx + s * 0.8f, cy - s * 0.7f, cx + s * 0.8f, cy + s * 0.2f, line)
                canvas.drawLine(cx + s * 0.8f, cy + s * 0.2f, cx - s * 0.8f, cy + s * 0.2f, line)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.2f, cx - s * 0.35f, cy - s * 0.25f, line)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.2f, cx - s * 0.35f, cy + s * 0.65f, line)
            }
            EnterAction.SEND -> {
                // A paper plane.
                val plane = Path().apply {
                    moveTo(cx - s * 0.85f, cy - s * 0.75f)
                    lineTo(cx + s * 0.9f, cy)
                    lineTo(cx - s * 0.85f, cy + s * 0.75f)
                    lineTo(cx - s * 0.5f, cy)
                    close()
                }
                fill.color = color
                canvas.drawPath(plane, fill)
            }
            EnterAction.GO -> {
                canvas.drawLine(cx - s * 0.8f, cy, cx + s * 0.8f, cy, line)
                canvas.drawLine(cx + s * 0.8f, cy, cx + s * 0.25f, cy - s * 0.55f, line)
                canvas.drawLine(cx + s * 0.8f, cy, cx + s * 0.25f, cy + s * 0.55f, line)
            }
            EnterAction.NEXT -> {
                canvas.drawLine(cx - s * 0.8f, cy, cx + s * 0.5f, cy, line)
                canvas.drawLine(cx + s * 0.5f, cy, cx - s * 0.05f, cy - s * 0.55f, line)
                canvas.drawLine(cx + s * 0.5f, cy, cx - s * 0.05f, cy + s * 0.55f, line)
                canvas.drawLine(cx + s * 0.85f, cy - s * 0.6f, cx + s * 0.85f, cy + s * 0.6f, line)
            }
            EnterAction.SEARCH -> {
                canvas.drawCircle(cx - s * 0.15f, cy - s * 0.15f, s * 0.55f, line)
                canvas.drawLine(cx + s * 0.25f, cy + s * 0.25f, cx + s * 0.8f, cy + s * 0.8f, line)
            }
            EnterAction.DONE -> {
                canvas.drawLine(cx - s * 0.75f, cy, cx - s * 0.2f, cy + s * 0.55f, line)
                canvas.drawLine(cx - s * 0.2f, cy + s * 0.55f, cx + s * 0.8f, cy - s * 0.55f, line)
            }
        }
    }

    /** ↺: a circle arrow going round anticlockwise, its head on the left. */
    private fun drawUndo(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        stroke(palette.glyph)
        val r = s * 0.8f
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 180f, 270f, false, line)
        val a = s * 0.38f
        canvas.drawLine(cx - r, cy + a * 0.2f, cx - r - a, cy - a * 0.8f, line)
        canvas.drawLine(cx - r, cy + a * 0.2f, cx - r + a, cy - a * 0.8f, line)
    }

    /** ◀ or ▶ ([dir] -1 or 1): a chevron, as the cursor pad's. */
    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, s: Float, dir: Int) {
        stroke(palette.glyph, 2f * dp)
        val x0 = cx - dir * s * 0.35f
        canvas.drawLine(x0, cy - s * 0.7f, x0 + dir * s * 0.7f, cy, line)
        canvas.drawLine(x0 + dir * s * 0.7f, cy, x0, cy + s * 0.7f, line)
    }

    /** [a] and [b] mixed, [t] of the way to [b]. */
    private fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    /**
     * The 12-key pad's guide while a finger is on a kana key, as Gboard draws it: the key's kana
     * in a cross over it, its tap in the middle and its flicks around it, and the one the finger
     * points at on the accent. A flick with nothing there has no cell.
     */
    private fun drawGuide(canvas: Canvas, h: Hit) {
        val r = h.rect
        val cell = minOf(r.width(), r.height()) * 0.78f
        // Kept inside the keyboard: the top row's cross reaches into the strip, not above it.
        val cx = minOf(maxOf(r.centerX(), 1.5f * cell), width - 1.5f * cell)
        val cy = maxOf(r.centerY(), 1.5f * cell)
        val at = listOf(0f to 0f, -1f to 0f, 0f to -1f, 1f to 0f, 0f to 1f)
        val cells = (Flick.TAP..Flick.DOWN).filter { h.key.flick(it).isNotEmpty() }.map { d ->
            val x = cx + at[d].first * cell
            val y = cy + at[d].second * cell
            d to RectF(x - cell / 2, y - cell / 2, x + cell / 2, y + cell / 2).insetBy(dp, dp)
        }
        // A shadow under the whole cross first, so it reads as over the keys.
        fill.color = 0x40000000
        for ((_, c) in cells) canvas.drawRoundRect(RectF(c).apply { offset(0f, 2 * dp) }, 12 * dp, 12 * dp, fill)
        for ((d, c) in cells) {
            val lit = d == flickDirection
            fill.color = if (lit) palette.accent else palette.preview
            canvas.drawRoundRect(c, 12 * dp, 12 * dp, fill)
            drawLabel(canvas, h.key.flick(d), c.centerX(), c.centerY(), 28 * sp, if (lit) palette.onAccent else palette.glyph)
        }
    }

    private fun drawGlobe(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, width: Float = 1.2f * dp) {
        stroke(color, width)
        canvas.drawCircle(cx, cy, r, line)
        canvas.drawOval(cx - r * 0.45f, cy - r, cx + r * 0.45f, cy + r, line)
        canvas.drawLine(cx - r, cy, cx + r, cy, line)
    }

    // The strip -------------------------------------------------------------------------------

    private fun toolSlots(): Int = tools.size

    private fun drawTools(canvas: Canvas) {
        val w = width.toFloat() / toolSlots()
        tools.forEachIndexed { i, t -> drawTool(canvas, t, w * i + w / 2, stripHeight / 2, 10 * dp) }
    }

    private fun drawTool(canvas: Canvas, t: Tool, cx: Float, cy: Float, s: Float) {
        stroke(palette.dim, 1.8f * dp)
        when (t) {
            // The strip's own ≡, where it sits on the strip: the tools give way to it.
            Tool.HIDE -> for (dy in listOf(-5f, 0f, 5f)) canvas.drawLine(cx - 8 * dp, cy + dy * dp, cx + 8 * dp, cy + dy * dp, line)
            Tool.SETTINGS -> {
                // A cog: eight flat teeth around a ring.
                val cog = Path()
                for (i in 0 until 32) {
                    val a = Math.toRadians(i * 360.0 / 32 - 90)
                    val tooth = (i / 2) % 2 == 0
                    val rr = if (tooth) s else s * 0.74f
                    val px = cx + (Math.cos(a) * rr).toFloat()
                    val py = cy + (Math.sin(a) * rr).toFloat()
                    if (i == 0) cog.moveTo(px, py) else cog.lineTo(px, py)
                }
                cog.close()
                canvas.drawPath(cog, line)
                canvas.drawCircle(cx, cy, s * 0.32f, line)
            }
            Tool.CLIPBOARD -> {
                canvas.drawRoundRect(RectF(cx - s * 0.75f, cy - s * 0.85f, cx + s * 0.75f, cy + s), 3 * dp, 3 * dp, line)
                canvas.drawRoundRect(RectF(cx - s * 0.35f, cy - s * 1.1f, cx + s * 0.35f, cy - s * 0.65f), 2 * dp, 2 * dp, line)
            }
            Tool.CURSOR -> {
                canvas.drawLine(cx, cy - s, cx, cy + s, line)
                canvas.drawLine(cx - s * 0.3f, cy - s, cx + s * 0.3f, cy - s, line)
                canvas.drawLine(cx - s * 0.3f, cy + s, cx + s * 0.3f, cy + s, line)
                canvas.drawLine(cx - s * 0.65f, cy, cx - s * 1.0f, cy - s * 0.35f, line)
                canvas.drawLine(cx - s * 0.65f, cy, cx - s * 1.0f, cy + s * 0.35f, line)
                canvas.drawLine(cx + s * 0.65f, cy, cx + s * 1.0f, cy - s * 0.35f, line)
                canvas.drawLine(cx + s * 0.65f, cy, cx + s * 1.0f, cy + s * 0.35f, line)
            }
            Tool.ONE_HAND -> {
                // A keyboard gone narrow: its keys on one side of a line, the other side free.
                canvas.drawRoundRect(RectF(cx - s * 1.15f, cy - s * 0.8f, cx + s * 1.15f, cy + s * 0.8f), s * 0.25f, s * 0.25f, line)
                canvas.drawLine(cx + s * 0.45f, cy - s * 0.8f, cx + s * 0.45f, cy + s * 0.8f, line)
                fill.color = palette.dim
                for (row in 0..1) for (k in 0..2) canvas.drawCircle(cx - s * 0.75f + k * s * 0.4f, cy - s * 0.35f + row * s * 0.38f, 1.2f * dp, fill)
                canvas.drawLine(cx - s * 0.7f, cy + s * 0.42f, cx - s * 0.05f, cy + s * 0.42f, line)
            }
            Tool.EMOJI -> drawSmile(canvas, cx, cy, s)
        }
    }

    /** The chip of a text just copied: a pill after ≡, the clipboard's icon and the text's start. */
    private fun chipRect(s: Strip.Copied): Pair<RectF, String> {
        val side = 48 * dp
        glyph.typeface = font
        glyph.textSize = 15 * sp
        val pad = 12 * dp
        val icon = 16 * dp
        val room = width - 2 * side - 2 * dp - (pad + icon + 8 * dp + pad)
        val shown = ellipsize(s.text.trim().take(200).replace(Regex("\\s+"), " "), maxOf(0f, room))
        val w = pad + icon + 8 * dp + glyph.measureText(shown) + pad
        return RectF(side, 8 * dp, side + w, stripHeight - 8 * dp) to shown
    }

    /** Where the chip of a text just copied is, while the strip shows one (for the tests). */
    val copiedChip: RectF? get() = (strip as? Strip.Copied)?.let { chipRect(it).first }

    private fun drawCopied(canvas: Canvas, s: Strip.Copied) {
        val side = 48 * dp
        val cy = stripHeight / 2
        stroke(palette.dim, 1.8f * dp)
        for (dy in listOf(-5f, 0f, 5f)) canvas.drawLine(side / 2 - 8 * dp, cy + dy * dp, side / 2 + 8 * dp, cy + dy * dp, line)
        drawSmile(canvas, width - side / 2, cy, 10 * dp)
        val (r, shown) = chipRect(s)
        fill.color = palette.space
        canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, fill)
        val ix = r.left + 12 * dp + 8 * dp
        val k = 7 * dp
        stroke(palette.dim, 1.6f * dp)
        canvas.drawRoundRect(RectF(ix - k * 0.75f, cy - k * 0.85f, ix + k * 0.75f, cy + k), 2 * dp, 2 * dp, line)
        canvas.drawRoundRect(RectF(ix - k * 0.35f, cy - k * 1.1f, ix + k * 0.35f, cy - k * 0.65f), 1.5f * dp, 1.5f * dp, line)
        glyph.typeface = font
        glyph.textSize = 15 * sp
        glyph.color = palette.glyph
        glyph.textAlign = Paint.Align.LEFT
        val m = glyph.fontMetrics
        canvas.drawText(shown, ix + 8 * dp + 8 * dp, cy - (m.ascent + m.descent) / 2, glyph)
        glyph.textAlign = Paint.Align.CENTER
    }

    /** ⇤ ([dir] -1) or ⇥ (1): an arrow to a bar, in the strip's quiet colour. */
    private fun drawEdgeArrow(canvas: Canvas, cx: Float, cy: Float, s: Float, dir: Int) {
        stroke(palette.dim, 1.8f * dp)
        val bar = cx + dir * s
        canvas.drawLine(bar, cy - s * 0.8f, bar, cy + s * 0.8f, line)
        canvas.drawLine(cx - dir * s, cy, bar - dir * 2 * dp, cy, line)
        canvas.drawLine(bar - dir * 2 * dp, cy, bar - dir * (2 * dp + s * 0.6f), cy - s * 0.6f, line)
        canvas.drawLine(bar - dir * 2 * dp, cy, bar - dir * (2 * dp + s * 0.6f), cy + s * 0.6f, line)
    }

    private fun drawSmile(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        stroke(palette.dim, 1.8f * dp)
        canvas.drawCircle(cx, cy, s, line)
        fill.color = palette.dim
        canvas.drawCircle(cx - s * 0.35f, cy - s * 0.25f, 1.6f * dp, fill)
        canvas.drawCircle(cx + s * 0.35f, cy - s * 0.25f, 1.6f * dp, fill)
        canvas.drawArc(cx - s * 0.5f, cy - s * 0.3f, cx + s * 0.5f, cy + s * 0.55f, 20f, 140f, false, line)
    }

    /**
     * Where the strip's slots are, between the menu and the emoji button: three, or the places
     * of a row of emoji ([Strip.Candidates.row]), evenly.
     */
    private fun stripSlots(s: Strip.Candidates? = null): List<RectF> {
        val side = 48 * dp
        val n = s?.row?.size?.takeIf { it > 0 } ?: 3
        val w = (width - 2 * side) / n
        return List(n) { RectF(side + it * w, 0f, side + (it + 1) * w, stripHeight) }
    }

    /** A slot's text as drawn: shrunk to fit (a phrase) before it is cut short, and its width. */
    private fun fitted(text: String, r: RectF): Triple<String, Float, Float> {
        glyph.typeface = font
        glyph.textSize = 18 * sp
        val room = r.width() - 8 * dp
        val wide = glyph.measureText(text)
        val size = if (wide > room) maxOf(13 * sp, 18 * sp * room / wide) else 18 * sp
        glyph.textSize = size
        val shown = ellipsize(text, room)
        return Triple(shown, size, glyph.measureText(shown))
    }

    private fun drawCandidates(canvas: Canvas, s: Strip.Candidates) {
        val side = 48 * dp
        val cy = stripHeight / 2
        stroke(palette.dim, 1.8f * dp)
        if (s.resize) {
            // A conversion's phrases: ⇤ shrinks the focused one, ⇥ stretches it.
            drawEdgeArrow(canvas, side / 2, cy, 8 * dp, -1)
            drawEdgeArrow(canvas, width - side / 2, cy, 8 * dp, 1)
        } else {
            for (dy in listOf(-5f, 0f, 5f)) canvas.drawLine(side / 2 - 8 * dp, cy + dy * dp, side / 2 + 8 * dp, cy + dy * dp, line)
            drawSmile(canvas, width - side / 2, cy, 10 * dp)
        }
        if (s.row.isNotEmpty()) {
            // A row of emoji: each in its place, none above the others.
            stripSlots(s).forEachIndexed { i, r ->
                s.row[i]?.let { drawLabel(canvas, it, r.centerX(), cy, 18 * sp, palette.glyph) }
            }
            return
        }
        val slots = stripSlots()
        listOf(s.left, s.centre, s.right).forEachIndexed { i, text ->
            if (text == null) return@forEachIndexed
            val r = slots[i]
            val (shown, size, wide) = fitted(text, r)
            val y = cy - if (i == 1 && s.more) 2 * dp else 0f
            // The candidate the field shows (Japanese, after Space): on the accent, as the panel
            // shows the one under the finger.
            val lit = i == 1 && s.highlight
            if (lit) {
                val half = minOf(r.width() / 2 - 2 * dp, maxOf(wide / 2 + 16 * dp, 30 * dp))
                fill.color = palette.accent
                canvas.drawRoundRect(r.centerX() - half, 7 * dp, r.centerX() + half, stripHeight - 7 * dp, 8 * dp, 8 * dp, fill)
            }
            val colour = if (lit) palette.onAccent else if (i == 1) palette.glyph else palette.dim
            val tf = if (i == 1 && s.bold) fontStrong else font
            val grey = minOf(s.grey.getOrElse(i) { 0 }, shown.length)
            if (grey > 0) drawTwoTone(canvas, shown, grey, r.centerX(), y, size, colour, tf)
            else drawLabel(canvas, shown, r.centerX(), y, size, colour, tf)
        }
        if (s.more) {
            fill.color = if (s.highlight) palette.onAccent else palette.dim
            val r = slots[1]
            for (dx in listOf(-6f, 0f, 6f)) canvas.drawCircle(r.centerX() + dx * dp, stripHeight - 8 * dp, 1.5f * dp, fill)
        }
        // While the panel is open, each word gets a small mark that forgets it.
        if (more != More.CLOSED) for ((_, at) in removeMarks(s)) {
            fill.color = palette.dim
            canvas.drawCircle(at.x, at.y, 6 * dp, fill)
            stroke(palette.strip, 1.4f * dp)
            val d = 2.4f * dp
            canvas.drawLine(at.x - d, at.y - d, at.x + d, at.y + d, line)
            canvas.drawLine(at.x - d, at.y + d, at.x + d, at.y - d, line)
        }
    }

    /** Where each slot's remove mark goes, after its word or phrase and a little above; none on an emoji. */
    private fun removeMarks(s: Strip.Candidates): List<Pair<String, android.graphics.PointF>> {
        val slots = stripSlots()
        return listOf(s.left, s.centre, s.right).mapIndexedNotNull { i, text ->
            if (text == null || !s.removable || text.none { it.isLetter() }) return@mapIndexedNotNull null
            val r = slots[i]
            val (_, _, w) = fitted(text, r)
            val x = minOf(r.centerX() + w / 2 + 8 * dp, r.right - 7 * dp)
            text to android.graphics.PointF(x, stripHeight / 2 - 9 * dp)
        }
    }

    /**
     * A candidate whose first `grey` characters are already in the field ("bạn" of "bạn bè"):
     * those in grey, the rest in the slot's colour, the whole centred on `cx`.
     */
    private fun drawTwoTone(canvas: Canvas, text: String, grey: Int, cx: Float, cy: Float, size: Float, colour: Int, tf: Typeface) {
        glyph.typeface = tf
        glyph.textSize = size
        val head = text.substring(0, grey)
        val tail = text.substring(grey)
        val wHead = glyph.measureText(head)
        val wTail = glyph.measureText(tail)
        val x0 = cx - (wHead + wTail) / 2
        // The side slots are dim already: their typed part is fainter still (dim at 70 %).
        val faint = if (colour == palette.glyph) palette.dim else (palette.dim and 0x00FFFFFF) or (0xB3 shl 24)
        drawLabel(canvas, head, x0 + wHead / 2, cy, size, faint, tf)
        if (tail.isNotEmpty()) drawLabel(canvas, tail, x0 + wHead + wTail / 2, cy, size, colour, tf)
    }

    /** The emoji search: a back arrow, the query with its cursor, then what it finds. */
    private fun drawSearch(canvas: Canvas, s: Strip.Search) {
        val side = 48 * dp
        val cy = stripHeight / 2
        stroke(palette.dim, 2f * dp)
        canvas.drawLine(side / 2 - 8 * dp, cy, side / 2 + 8 * dp, cy, line)
        canvas.drawLine(side / 2 - 8 * dp, cy, side / 2 - 2 * dp, cy - 6 * dp, line)
        canvas.drawLine(side / 2 - 8 * dp, cy, side / 2 - 2 * dp, cy + 6 * dp, line)
        val box = RectF(side, 7 * dp, side + width * 0.32f, stripHeight - 7 * dp)
        fill.color = palette.space
        canvas.drawRoundRect(box, 8 * dp, 8 * dp, fill)
        glyph.textSize = 16 * sp
        glyph.typeface = font
        val q = ellipsize(s.query, box.width() - 24 * dp)
        glyph.textAlign = Paint.Align.LEFT
        glyph.color = palette.glyph
        val m = glyph.fontMetrics
        canvas.drawText(q, box.left + 10 * dp, cy - (m.ascent + m.descent) / 2, glyph)
        glyph.textAlign = Paint.Align.CENTER
        val caret = box.left + 10 * dp + glyph.measureText(q) + 2 * dp
        fill.color = palette.accent
        canvas.drawRect(caret, box.top + 8 * dp, caret + 2 * dp, box.bottom - 8 * dp, fill)
        val w = 44 * dp
        searchResults(s).forEachIndexed { i, e ->
            drawLabel(canvas, e, box.right + 8 * dp + i * w + w / 2, cy, 22 * sp, palette.glyph, Typeface.DEFAULT)
        }
    }

    private fun searchResults(s: Strip.Search): List<String> {
        val room = ((width - (48 * dp + width * 0.32f + 8 * dp)) / (44 * dp)).toInt()
        return s.results.take(maxOf(0, room))
    }

    private fun ellipsize(text: String, max: Float): String {
        if (glyph.measureText(text) <= max) return text
        var t = text
        while (t.length > 1 && glyph.measureText("$t…") > max) t = t.dropLast(1)
        return "$t…"
    }

    // ---- touch --------------------------------------------------------------------------------

    private var pressed: Hit? = null
    private var pressedPointer = -1
    private var holdFired = false
    private var lastShiftTap = 0L

    /** The space bar is moving the cursor. */
    private var sliding = false
    private var anchorX = 0f
    private var anchorY = 0f
    private val cursorStep get() = if (converting) 30 * dp else 10 * dp
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** How far a finger must slide before a key gives way to the one under it: 0.4 of a key. */
    private val slideAway get() = 0.4f * unit

    /** How far a finger must slide along the space bar before it moves the cursor: half a key. */
    private val spaceSlide get() = maxOf(slop.toFloat(), 0.5f * unit)

    /** When the pressed key went down. */
    private var pressedAt = 0L

    /** Where the pressed key's finger is now (where a popup opens around). */
    private var fingerX = 0f
    private var fingerY = 0f

    /** The finger went down on the number row (a swipe there turns its page). */
    private var onNumberRow = false

    /** The 12-key pad: where the finger on a kana key points ([Flick.TAP], [Flick.LEFT] ...). */
    private var flickDirection = Flick.TAP
    private val flickThreshold get() = Flick.THRESHOLD_DP * dp

    /** The 12-key pad's toggle: the kana key tapped last, and when (null: none to step on). */
    private var toggleKey: Key? = null
    private var toggleAt = 0L

    private fun toggling(now: Long = SystemClock.uptimeMillis()) = toggleKey != null && now - toggleAt < Flick.TOGGLE_MILLIS

    /** The 🌐 menu stays open after a tap on 🌐, until a tap on it chooses or one elsewhere closes it. */
    private var menuOpen = false
    private var menuFinger = false

    /** How far a finger must slide to swipe: from Backspace, and along the number row. */
    private val deleteSwipe get() = 1.5f * unit
    private val rowSwipe get() = 2f * unit

    private val hold = Runnable {
        val h = pressed ?: return@Runnable
        when {
            h.key.kind == KeyKind.COMMA -> if (commaHold) {
                holdFired = true
                openMenu(h)
            }
            h.key.variants.isNotEmpty() -> { holdFired = true; openPopup(h) }
        }
        invalidate()
    }

    /** The comma's (and 🌐's) menu over a key, a T ([menuForms]). */
    private fun openMenu(h: Hit) = openPopup(h, menuForms(), menu = true)

    private fun closeMenu() {
        menuOpen = false
        menuFinger = false
        popup = null
        invalidate()
    }

    /** Touches while the 🌐 menu stays open: one on it chooses where it lifts, one elsewhere closes it. */
    private fun menuTouch(e: MotionEvent) {
        val p = popup ?: return closeMenu()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                menuFinger = p.cells.any { it.contains(e.x, e.y) }
                if (menuFinger) {
                    popupChoice = PopupGrid.nearest(p.bounds, e.x, e.y)
                    invalidate()
                } else {
                    closeMenu()
                }
            }
            MotionEvent.ACTION_MOVE -> if (menuFinger) {
                val c = PopupGrid.nearest(p.bounds, e.x, e.y)
                if (c != popupChoice) { popupChoice = c; invalidate() }
            }
            MotionEvent.ACTION_UP -> if (menuFinger) {
                val form = p.forms[popupChoice]
                closeMenu()
                menuChoice(form)
            }
            MotionEvent.ACTION_CANCEL -> closeMenu()
        }
    }

    /** ◀ or ▶ on the 12-key pad: the cursor a character. At the end of a reading ▶ stays put. */
    private fun cursorKey(dx: Int) {
        if (dx > 0 && composing && !converting) return
        listener?.onCursorStart()
        listener?.onCursor(dx)
        listener?.onCursorEnd()
    }

    /** A kana key tapped: its kana, or with the toggle, the next step when it was tapped last, in time. */
    private fun tapKana(k: Key) {
        val now = SystemClock.uptimeMillis()
        when {
            // The number pad's keys type as letters' do, and have no toggle.
            page == Page.KANA_NUMBERS -> listener?.onText(k.text)
            toggleInput && toggleKey == k && toggling(now) -> listener?.onKanaToggle(k.toggle)
            else -> listener?.onKana(k.text)
        }
        toggleKey = if (toggleInput && k.toggle.isNotEmpty()) k else null
        toggleAt = now
    }

    /** A kana key's finger lifted: a tap, or a flick (which ends the toggle). */
    private fun liftKana(k: Key) {
        if (flickDirection == Flick.TAP) {
            tapKana(k)
            return
        }
        toggleKey = null
        k.flick(flickDirection).takeIf { it.isNotEmpty() }?.let { if (page == Page.KANA_NUMBERS) listener?.onText(it) else listener?.onKana(it) }
    }

    private fun startSlide() {
        sliding = true
        holdFired = true
        listener?.onCursorStart()
        invalidate()
    }

    private fun typeChar(text: String) {
        listener?.onText(text)
        if (shift == Shift.ONCE) shift = Shift.OFF
    }

    /** The finger moved while the space bar is held or swiped. */
    private fun moveCursor(x: Float, y: Float) {
        if (!sliding) {
            // A slide, not a thumb's roll on a quick tap: half a key sideways, and more sideways
            // than up or down. At the touch slop (8 dp) a fast Space often lost its space and
            // moved the cursor a character, so the next letters went in the wrong place.
            val dx = Math.abs(x - anchorX)
            if (!spaceSwipe || dx < spaceSlide || dx < Math.abs(y - anchorY)) return
            removeCallbacks(hold)
            startSlide()
            anchorX += if (x > anchorX) spaceSlide else -spaceSlide
        }
        val dx = ((x - anchorX) / cursorStep).toInt()
        if (dx != 0) {
            listener?.onCursor(dx)
            anchorX += dx * cursorStep
        }
    }

    private val repeat = object : Runnable {
        override fun run() {
            when (pressed?.key?.kind) {
                KeyKind.BACKSPACE -> if (SystemClock.uptimeMillis() - pressedAt >= WORDS_AFTER) {
                    listener?.onHeldDeleteWord()
                    postDelayed(this, WORD_MILLIS)
                    return
                } else {
                    listener?.onBackspace()
                }
                KeyKind.LEFT -> cursorKey(-1)
                KeyKind.RIGHT -> cursorKey(1)
                else -> return
            }
            postDelayed(this, 50)
        }
    }

    /**
     * The key a touch is on: the one whose cell holds it, else the nearest key of its row. The
     * home row is inset half a key at each end, and a tap left of a or right of l typed nothing;
     * on the reference (AOSP's keyboard) the end keys reach the screen's edges.
     */
    /** Where the first key labelled [label] is drawn (for the tests). */
    internal fun faceOf(label: String): RectF? = hits.firstOrNull { it.key.label == label }?.face

    private fun hitAt(x: Float, y: Float): Hit? = hits.firstOrNull { it.rect.contains(x, y) }
        ?: hits.filter { y >= it.rect.top && y < it.rect.bottom }.minByOrNull { h ->
            when {
                x < h.rect.left -> h.rect.left - x
                x >= h.rect.right -> x - h.rect.right
                else -> 0f
            }
        }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (menuOpen) {
            menuTouch(e)
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger lands before the first lifts: the first key (or slot) counts.
                if (stripPointer >= 0) finishStrip(true)
                if (pressed != null) release(true)
                // 🌐 counted as a tap: its menu is open and takes the touches from here, this
                // finger's too. Pressed under the menu, a key was never let go (⌫ repeated on).
                if (menuOpen) return true
                val i = e.actionIndex
                val x = e.getX(i)
                val y = e.getY(i)
                if (y < stripHeight) {
                    toggleKey = null
                    if (strip is Strip.Candidates) {
                        // Taken when it lifts: a slide up opens the panel instead.
                        stripPointer = e.getPointerId(i)
                        stripX = x
                        stripY = y
                        stripLeft = false
                    } else {
                        tapStrip(x)
                    }
                    return true
                }
                // A key closes the panel, and types as it would.
                closeMore()
                press(hitAt(x, y), e.getPointerId(i), x, y)
            }
            MotionEvent.ACTION_MOVE -> {
                val si = if (stripPointer >= 0) e.findPointerIndex(stripPointer) else -1
                if (si >= 0) moveStrip(e.getX(si), e.getY(si))
                val i = if (pressedPointer >= 0) e.findPointerIndex(pressedPointer) else -1
                if (i >= 0) movePressed(e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (id == stripPointer) finishStrip(true)
                if (id == pressedPointer) {
                    // A kana key's flick goes where the finger lifted, if no move said so first.
                    if (pressed?.key?.kind == KeyKind.KANA) movePressed(e.getX(e.actionIndex), e.getY(e.actionIndex))
                    release(true)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                finishStrip(false)
                release(false)
            }
        }
        return true
    }

    /** The finger on a key moved. */
    private fun movePressed(x: Float, y: Float) {
        val p = pressed
        fingerX = x
        fingerY = y
        val pop = popup
        when {
            p?.key?.kind == KeyKind.SPACE -> moveCursor(x, y)
            // A kana key: where the finger points, from where it went down. It stays that key's.
            p?.key?.kind == KeyKind.KANA -> {
                val d = Flick.direction(x - anchorX, y - anchorY, flickThreshold)
                if (d != flickDirection) { flickDirection = d; invalidate() }
            }
            pop != null -> {
                val c = PopupGrid.nearest(pop.bounds, x + pop.dx, y + pop.dy)
                if (c != popupChoice) { popupChoice = c; invalidate() }
            }
            // Slid left from Backspace: the word before the cursor, once a swipe.
            p?.key?.kind == KeyKind.BACKSPACE -> if (!holdFired && anchorX - x > deleteSwipe) {
                holdFired = true
                removeCallbacks(repeat)
                listener?.onDeleteWord()
                invalidate()
            }
            // Swiped along the number row: left to the emoticons, right back to the digits.
            onNumberRow && !holdFired && Math.abs(x - anchorX) > rowSwipe && Math.abs(x - anchorX) > Math.abs(y - anchorY) -> {
                removeCallbacks(hold)
                holdFired = true
                emoticonRow = x < anchorX
                invalidate()
            }
            else -> {
                val h = hitAt(x, y)
                val kind = p?.key?.kind
                // Only a slide moves the key: a thumb rolls a little as it taps, and over a key's
                // edge that used to type its neighbour ("e" became "r"). AOSP's keyboard has the
                // same hysteresis.
                val slid = Math.hypot((x - anchorX).toDouble(), (y - anchorY).toDouble()) > slideAway
                // And only onto a key that types as it does: a roll onto ⌫ lost the letter, onto ↵
                // it sent the message, onto the space bar it typed a space.
                val types = { k: KeyKind? -> k == KeyKind.CHAR || k == KeyKind.EMOTICON }
                if (h != null && h !== p && slid && types(kind) && types(h.key.kind) && !holdFired) {
                    removeCallbacks(hold)
                    pressed = h
                    if (h.key.hold != null) postDelayed(hold, holdMillis)
                    invalidate()
                }
            }
        }
    }

    private fun press(h: Hit?, pointer: Int, x: Float = 0f, y: Float = 0f) {
        pressed = h
        pressedAt = SystemClock.uptimeMillis()
        pressedPointer = pointer
        holdFired = false
        anchorX = x
        anchorY = y
        fingerX = x
        fingerY = y
        onNumberRow = h != null && page == Page.LETTERS && numberRow && h.rect.top < stripHeight + 1f
        flickDirection = Flick.TAP
        if (h == null) return
        // Any key but a kana key and ↺ ends the 12-key pad's toggle. ▶ is the key for that: ending
        // one, it moves nothing.
        val toggled = toggling()
        if (h.key.kind != KeyKind.KANA && h.key.kind != KeyKind.UNDO) toggleKey = null
        when (h.key.kind) {
            KeyKind.BACKSPACE -> {
                listener?.onBackspace()
                postDelayed(repeat, holdMillis)
            }
            KeyKind.LEFT, KeyKind.RIGHT -> {
                if (h.key.kind == KeyKind.LEFT) cursorKey(-1) else if (!toggled) cursorKey(1)
                postDelayed(repeat, holdMillis)
            }
            // 🌐: its menu at once; a tap leaves it open.
            KeyKind.GLOBE -> {
                holdFired = true
                openMenu(h)
            }
            KeyKind.COMMA -> postDelayed(hold, holdMillis)
            else -> if (h.key.hold != null) postDelayed(hold, holdMillis)
        }
        invalidate()
    }

    private fun release(act: Boolean) {
        val h = pressed
        removeCallbacks(hold)
        removeCallbacks(repeat)
        pressed = null
        pressedPointer = -1
        val shown = popup
        popup = null
        when {
            sliding -> {
                sliding = false
                listener?.onCursorEnd()
            }
            // 🌐 tapped: the menu stays, for a tap to choose. Held, it is as the comma's.
            shown != null && act && h?.key?.kind == KeyKind.GLOBE && popupChoice == 0 && SystemClock.uptimeMillis() - pressedAt < holdMillis -> {
                popup = shown
                menuOpen = true
            }
            shown != null -> if (act) {
                if (shown.menu) menuChoice(shown.forms[popupChoice]) else typeChar(shown.forms[popupChoice])
            }
            h != null && act && h.key.kind == KeyKind.KANA -> liftKana(h.key)
            h != null && act && !holdFired -> if (!tapLetter(h)) tap(h.key)
        }
        holdFired = false
        invalidate()
    }

    /**
     * A letter key's tap on the letters page, with where the finger landed on it: where it went
     * down, or, when it slid onto this key, where it was last. False for any other key.
     */
    private fun tapLetter(h: Hit): Boolean {
        val k = h.key
        if (k.kind != KeyKind.CHAR || page != Page.LETTERS || k.label.length != 1 || !k.label[0].isLetter()) return false
        val r = h.rect
        if (r.width() <= 0f || r.height() <= 0f) return false
        val down = r.contains(anchorX, anchorY)
        val x = if (down) anchorX else fingerX
        val y = if (down) anchorY else fingerY
        toggleKey = null
        var dx = (x - r.centerX()) / r.width()
        // In the gap between the halves: at the key's edge. A whole key off is where its neighbour
        // would be on an unbroken row, and the models would take the tap for that one.
        if (splitGap > 0f) dx = dx.coerceIn(-0.5f, 0.5f)
        listener?.onLetter(k.label, dx, (y - r.centerY()) / r.height(), r.height() / r.width())
        if (shift == Shift.ONCE) shift = Shift.OFF
        return true
    }

    /** A tap, as the keyboard acts on it (public for the tests and the service). */
    fun tap(k: Key) {
        val l = listener
        if (k.kind != KeyKind.KANA && k.kind != KeyKind.UNDO) toggleKey = null
        when (k.kind) {
            KeyKind.CHAR -> {
                l?.onText(k.label)
                if (shift == Shift.ONCE) shift = Shift.OFF
            }
            KeyKind.COMMA, KeyKind.PERIOD -> l?.onText(k.text)
            KeyKind.EMOTICON -> l?.onEmoticon(k.label)
            KeyKind.NUMPAD -> page = Page.NUMPAD
            KeyKind.SPACE -> {
                l?.onText(" ")
                // After a symbol and a space, the letters (or the field's pad) come back on their own.
                if (page == Page.SYMBOLS || page == Page.MORE_SYMBOLS) page = home
            }
            KeyKind.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                shift = when {
                    shift == Shift.ONCE && now - lastShiftTap < 300 -> Shift.LOCKED
                    shift == Shift.OFF -> Shift.ONCE
                    else -> Shift.OFF
                }
                lastShiftTap = now
            }
            KeyKind.BACKSPACE -> Unit
            // The 12-key pad's ?123: its number pad; that pad's 記号, the symbols.
            KeyKind.SYMBOLS -> page = if (page == Page.KANA) Page.KANA_NUMBERS else Page.SYMBOLS
            KeyKind.MORE_SYMBOLS -> page = Page.MORE_SYMBOLS
            KeyKind.LETTERS -> page = home
            KeyKind.ENTER -> l?.onEnter()
            KeyKind.BLANK -> Unit
            KeyKind.KANA -> tapKana(k)
            KeyKind.KANA_MARK -> l?.onKanaMark()
            KeyKind.UNDO -> {
                l?.onKanaBack()
                // A toggle goes on from the step ↺ went back to.
                if (toggling()) toggleAt = SystemClock.uptimeMillis()
            }
            // On the press, and again while held, as Backspace.
            KeyKind.LEFT, KeyKind.RIGHT -> Unit
            KeyKind.GLOBE -> hits.firstOrNull { it.key == k }?.let {
                openMenu(it)
                menuOpen = true
                invalidate()
            }
        }
    }

    private fun tapStrip(x: Float) {
        when (strip) {
            Strip.Tools -> {
                val i = (x / (width.toFloat() / toolSlots())).toInt().coerceIn(0, toolSlots() - 1)
                listener?.onTool(tools[i])
            }
            is Strip.Copied -> {
                val side = 48 * dp
                val chip = chipRect(strip as Strip.Copied).first
                when {
                    x < side -> listener?.onStripMenu()
                    x > width - side -> listener?.onTool(Tool.EMOJI)
                    x >= chip.left && x <= chip.right -> listener?.onCopiedChip()
                }
            }
            is Strip.Search -> {
                val s = strip as Strip.Search
                val side = 48 * dp
                val start = side + width * 0.32f + 8 * dp
                val i = ((x - start) / (44 * dp)).toInt()
                val shown = searchResults(s)
                when {
                    x < side -> listener?.onSearchClose()
                    x >= start && i in shown.indices -> listener?.onSearchPick(shown[i])
                }
            }
            is Strip.Candidates -> {
                val side = 48 * dp
                val resize = (strip as Strip.Candidates).resize
                when {
                    x < side && resize -> listener?.onResize(-1)
                    x > width - side && resize -> listener?.onResize(1)
                    x < side -> listener?.onStripMenu()
                    x > width - side -> listener?.onTool(Tool.EMOJI)
                    else -> stripSlots(strip as Strip.Candidates).indexOfFirst { x >= it.left && x < it.right }.let {
                        if (it >= 0) listener?.onCandidate(it)
                    }
                }
            }
        }
    }

    // ---- the more-suggestions panel ----------------------------------------------------------

    /**
     * The candidates after the strip's three, in a panel over the strip, as the keyboard the
     * owner came from has them. Slide up from the strip to open it ([More.SLIDING]) and lift on a
     * candidate to take it; slide back down past the strip to close it. Lifting anywhere else
     * leaves it open ([More.OPEN]): then a tap takes a candidate, a word's mark in the strip hides
     * that word, and any key closes it. The dots under the middle only say there are more: a tap
     * there takes the middle word, as anywhere on its slot.
     */
    private enum class More { CLOSED, SLIDING, OPEN }

    private var more = More.CLOSED
    private var panel: MorePanelView? = null
    private var panelWindow: PopupWindow? = null

    /** The finger on the strip of candidates: where it went down, and whether it left the strip. */
    private var stripPointer = -1
    private var stripX = 0f
    private var stripY = 0f
    private var stripLeft = false

    /** How far up from where it went down a finger slides to open the panel. */
    private val slideUp get() = maxOf(slop.toFloat(), 12 * dp)

    /** What the panel offers while it is open, else nothing (for the tests). */
    val moreShown: List<String> get() = if (more == More.CLOSED) emptyList() else panel?.words.orEmpty()

    /** The panel's candidate under the sliding finger, or -1 (for the tests). */
    val moreChosen: Int get() = if (more == More.CLOSED) -1 else panel?.chosen ?: -1

    /** Where a strip word's remove mark is while the panel is open, else null (for the tests). */
    fun removeMark(word: String): android.graphics.PointF? {
        val s = strip as? Strip.Candidates ?: return null
        if (more == More.CLOSED) return null
        return removeMarks(s).firstOrNull { it.first == word }?.second
    }

    private fun extra(): List<String> = (strip as? Strip.Candidates)?.let { it.extra.take(it.most) }.orEmpty()

    private fun panelHeight(n: Int) = MorePanelView.height(n, dp)

    /** The panel's candidate at a point in this view's coordinates (the panel is above it), or -1. */
    private fun panelAt(x: Float, y: Float): Int {
        val n = panel?.words?.size ?: return -1
        val h = panelHeight(n)
        return MorePanelView.cells(n, width.toFloat(), h.toFloat(), 48 * dp, dp).indexOfFirst { it.contains(x, y + h) }
    }

    private fun openMore(mode: More) {
        val words = extra()
        if (words.isEmpty()) return
        val p = panel ?: MorePanelView(context).also { v ->
            v.onPick = { pickMore(it) }
            panel = v
        }
        p.palette = palette
        p.words = words
        p.chosen = -1
        more = mode
        showPanel(p, panelHeight(words.size))
        invalidate()
    }

    /**
     * The panel goes in a window of its own over the app, right above the keyboard (the keyboard's
     * own window ends at the strip). A finger that slid onto it from the strip is still this
     * view's, so the slide is followed here; once it is open, taps on it are the panel's.
     */
    private fun showPanel(p: MorePanelView, h: Int) {
        if (windowToken == null || !isAttachedToWindow) return
        val w = panelWindow ?: PopupWindow(p, width, h, false).also {
            it.isClippingEnabled = false
            it.isTouchable = true
            it.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            it.setBackgroundDrawable(null)
            panelWindow = it
        }
        val at = IntArray(2)
        getLocationInWindow(at)
        if (w.isShowing) {
            w.update(at[0], at[1] - h, width, h)
        } else {
            w.width = width
            w.height = h
            w.showAtLocation(this, Gravity.NO_GRAVITY, at[0], at[1] - h)
        }
    }

    private fun closeMore() {
        if (more == More.CLOSED) return
        more = More.CLOSED
        panel?.chosen = -1
        panelWindow?.dismiss()
        invalidate()
    }

    private fun pickMore(i: Int) {
        val word = panel?.words?.getOrNull(i)
        closeMore()
        if (word != null) listener?.onMorePick(word)
    }

    private fun moveStrip(x: Float, y: Float) {
        if (more == More.OPEN && y < 0) more = More.SLIDING
        when {
            more == More.SLIDING -> {
                if (y > stripHeight) {
                    // Slid back down past the strip: nothing is taken.
                    closeMore()
                    stripLeft = true
                } else {
                    panel?.chosen = panelAt(x, y)
                }
            }
            more == More.CLOSED && !stripLeft && stripY - y > slideUp && extra().isNotEmpty() -> {
                openMore(More.SLIDING)
                panel?.chosen = panelAt(x, y)
            }
            y > stripHeight || y < 0 -> {
                stripLeft = true
                if (more == More.OPEN) closeMore()
            }
        }
    }

    /** The finger on the strip lifted ([act]) or the touch was cancelled. */
    private fun finishStrip(act: Boolean) {
        if (stripPointer < 0) return
        stripPointer = -1
        if (!act) {
            if (more == More.SLIDING) closeMore()
            return
        }
        when (more) {
            More.SLIDING -> {
                val c = panel?.chosen ?: -1
                if (c >= 0) {
                    pickMore(c)
                } else {
                    more = More.OPEN
                    invalidate()
                }
            }
            More.OPEN -> if (!stripLeft) {
                val s = strip as? Strip.Candidates
                val mark = s?.let { removeMarks(it) }?.firstOrNull { (_, at) ->
                    Math.hypot((stripX - at.x).toDouble(), (stripY - at.y).toDouble()) <= 18 * dp
                }
                closeMore()
                if (mark != null) listener?.onRemove(mark.first) else tapStrip(stripX)
            }
            More.CLOSED -> if (!stripLeft) tapStrip(stripX)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            closeMore()
            if (menuOpen) closeMenu()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            closeMore()
            if (menuOpen) closeMenu()
            dropTouch()
        }
    }

    override fun onDetachedFromWindow() {
        closeMore()
        dropTouch()
        super.onDetachedFromWindow()
    }

    /**
     * The keyboard hides (or goes) with a finger down: what it started stops, a held ⌫'s repeat
     * too (the field may still be there), and the keys come back as keys.
     * Nothing acts: a word the cursor's end opened again would be left composing in the field.
     */
    private fun dropTouch() {
        removeCallbacks(hold)
        removeCallbacks(repeat)
        pressed = null
        pressedPointer = -1
        if (!menuOpen) popup = null
        holdFired = false
        sliding = false
        invalidate()
    }

    /** Moved (the one-handed keyboard changed sides): the panel over the strip would stay behind. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) closeMore()
    }

    private fun RectF.insetBy(dx: Float, dy: Float) = RectF(left + dx, top + dy, right - dx, bottom - dy)

    companion object {
        /** The comma menu's first choice: Android's keyboard menu (drawn as a keyboard). */
        const val KEYBOARD_MENU = "⌨"

        /** Backspace held this long (from the press) takes words instead of letters. */
        const val WORDS_AFTER = 2_000L

        /** Between two of those words: about twice as fast through the text as the letters go. */
        const val WORD_MILLIS = 100L

        /** The keys' height on a phone on its side, in dp: four rows of 46.7, 4 over and under them. */
        const val SIDEWAYS_KEYS = 194.8f

        /** The comma menu's label of each language. */
        val LANGUAGE_LABELS = mapOf("vi" to "VI", "en" to "EN", "ja" to "JA", Options.FLICK to "あ")
    }
}

/**
 * The keyboard's colours. Dark slate is the default. The accent is the xrnkey tile's plum
 * (#983A78), lightened on the dark keyboard so Enter stands out from it (3.3:1, and 4:1 for
 * its icon).
 */
data class Palette(
    val background: Int,
    val strip: Int,
    val glyph: Int,
    val dim: Int,
    val space: Int,
    val spaceLabel: Int,
    val pressed: Int,
    val preview: Int,
    val accent: Int,
    val accentPressed: Int,
    val onAccent: Int,
) {
    companion object {
        val DARK = Palette(
            background = 0xFF263238.toInt(),
            strip = 0xFF1E272C.toInt(),
            glyph = 0xFFECEFF1.toInt(),
            dim = 0xFFB0BEC5.toInt(),
            space = 0xFF3E4C53.toInt(),
            spaceLabel = 0xFF95A5A6.toInt(),
            pressed = 0xFF37474F.toInt(),
            preview = 0xFF4F626B.toInt(),
            accent = 0xFFC4579D.toInt(),
            accentPressed = 0xFFA9468A.toInt(),
            onAccent = 0xFFFFFFFF.toInt(),
        )
        val LIGHT = Palette(
            background = 0xFFECEFF1.toInt(),
            strip = 0xFFE3E7EA.toInt(),
            glyph = 0xFF1F2428.toInt(),
            dim = 0xFF5F6B73.toInt(),
            space = 0xFFCFD8DC.toInt(),
            spaceLabel = 0xFF607078.toInt(),
            pressed = 0xFFC5CED3.toInt(),
            preview = 0xFFFFFFFF.toInt(),
            accent = 0xFF983A78.toInt(),
            accentPressed = 0xFF7E2F63.toInt(),
            onAccent = 0xFFFFFFFF.toInt(),
        )
    }
}
