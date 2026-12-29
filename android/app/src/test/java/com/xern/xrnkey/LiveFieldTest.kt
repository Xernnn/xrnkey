package com.xern.xrnkey

import android.content.res.AssetFileDescriptor
import android.inputmethodservice.InputMethodService
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.widget.EditText
import com.xern.xrnkey.ime.XrnkeyService
import com.xern.xrnkey.keyboard.CursorKey
import com.xern.xrnkey.keyboard.EmojiPanelView
import com.xern.xrnkey.keyboard.KeyboardView
import com.xern.xrnkey.keyboard.Strip
import com.xern.xrnkey.keyboard.Tool
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The keyboard in a field that lives as an app's does: it reports every change of the cursor and
 * of the composing region (late, if asked), starts its input again while a word is in progress,
 * writes its own text again, and is tapped in. What was typed must come out as typed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveFieldTest {
    private val packed = TestModels.packed()

    @After
    fun removePack() = packed.close()

    /** `quiet`: the field doesn't say which text is composing, nor where in it the cursor is when asked for what is near (Compose's). */
    private inner class Live(private val late: Int = 0, private val quiet: Boolean = false) : AutoCloseable {
        val s: XrnkeyService
        private val frame: ViewGroup
        val panelOpen: Boolean get() = (0 until frame.childCount).map(frame::getChildAt).single { it is EmojiPanelView }.visibility == View.VISIBLE
        val strip: Strip get() = (0 until frame.childCount).map(frame::getChildAt).filterIsInstance<KeyboardView>().single().strip
        val edit = EditText(RuntimeEnvironment.getApplication()).apply {
            id = 7
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val text: String get() = edit.text.toString()
        val cursor: Int get() = edit.selectionStart
        val composing: Pair<Int, Int> get() = BaseInputConnection.getComposingSpanStart(edit.text) to BaseInputConnection.getComposingSpanEnd(edit.text)

        /** Times the text was changed (an app's watchers run, and Android hides the cursor's handle). */
        var changes = 0

        val selection: Pair<Int, Int> get() = minOf(edit.selectionStart, edit.selectionEnd) to maxOf(edit.selectionStart, edit.selectionEnd)

        /** Arrow keys the app got, and whether each came with Shift. */
        val arrows = ArrayList<Int>()
        val shifted = ArrayList<Boolean>()
        private var told = listOf(0, 0, -1, -1)
        private val reports = ArrayDeque<List<Int>>()

        init {
            XrnkeyService.modelAssets = { name ->
                val (at, length) = packed.places[name] ?: throw java.io.FileNotFoundException(name)
                AssetFileDescriptor(ParcelFileDescriptor.open(packed.file, ParcelFileDescriptor.MODE_READ_ONLY), at, length)
            }
            s = Robolectric.setupService(XrnkeyService::class.java)
            XrnkeyService.modelAssets = null
            edit.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(t: Editable?) {
                    changes++
                }
            })
            frame = s.onCreateInputView() as ViewGroup
            start(restarting = false)
            rest()
        }

        private inner class Connection(target: InputConnection) : InputConnectionWrapper(target, true) {
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                when (event.keyCode) {
                    in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END ->
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            arrows += event.keyCode
                            shifted += event.isShiftPressed
                        }
                    // As the app's window hands it on (there is none here).
                    else -> edit.dispatchKeyEvent(event)
                }
                return true
            }

            override fun getSurroundingText(before: Int, after: Int, flags: Int): SurroundingText? {
                val t = super.getSurroundingText(before, after, flags) ?: return null
                return if (quiet) SurroundingText(t.text, t.selectionStart, t.selectionEnd, -1) else t
            }
        }

        /** The framework gives the keyboard the field, or the same field again. */
        fun start(restarting: Boolean = true) {
            val info = EditorInfo()
            val ic = Connection(edit.onCreateInputConnection(info)!!)
            info.packageName = "com.example.chat"
            info.fieldId = edit.id
            for ((name, value) in listOf("mStartedInputConnection" to ic, "mInputEditorInfo" to info)) {
                InputMethodService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(s, value)
            }
            s.onStartInput(info, restarting)
            s.onStartInputView(info, restarting)
            reports.clear()
            told = listOf(edit.selectionStart, edit.selectionEnd, composing.first, composing.second)
        }

        /** The editor says where the cursor is, if that is news. */
        fun report() {
            val now = listOf(edit.selectionStart, edit.selectionEnd, if (quiet) -1 else composing.first, if (quiet) -1 else composing.second)
            if (now != told) reports += told.take(2) + now
            told = now
            while (reports.size > late) reports.removeFirst().let { s.onUpdateSelection(it[0], it[1], it[2], it[3], it[4], it[5]) }
        }

        /** Every report is in, and the timers run out. */
        fun rest() {
            report()
            while (reports.isNotEmpty()) {
                reports.removeFirst().let { s.onUpdateSelection(it[0], it[1], it[2], it[3], it[4], it[5]) }
                report()
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            report()
        }

        fun type(keys: String) = keys.forEach { key(it) }

        fun key(c: Char) {
            if (c == '<') s.onBackspace() else s.onText(c.toString())
            report()
        }

        fun press(key: CursorKey, times: Int = 1) = repeat(times) {
            s.onCursorKey(key)
            report()
        }

        fun tap(at: Int) {
            edit.setSelection(at)
            rest()
        }

        /** The app writes the field's text again, as it was: the composing mark goes with the old text. */
        fun rewrite() {
            BaseInputConnection.removeComposingSpans(edit.text)
            report()
        }

        override fun close() = s.onDestroy()
    }

    private fun everyField(check: (Live, String) -> Unit) {
        for (late in 0..2) for (quiet in listOf(false, true)) Live(late, quiet).use { check(it, "late $late quiet $quiet") }
    }

    /**
     * A chat box starts its input again at the first letter (its Send button comes up). The first
     * letter was cut off the word: "ddi" gave "ddi", and a fix of the rest doubled it.
     */
    @Test
    fun aWordGoesOnWhenTheFieldStartsItsInputAgain() = everyField { f, where ->
        f.type("d")
        f.start()
        f.type("di")
        assertEquals(where, "đi", f.text)
        f.type(" tie")
        f.start()
        f.type("engs")
        assertEquals(where, "đi tiếng", f.text)
        f.start()
        f.start()
        f.type(" ")
        f.rest()
        assertEquals(where, "đi tiếng ", f.text)
        assertEquals(where, f.text.length, f.cursor)
    }

    /**
     * A symbol after a word picked from the strip joins it in a real field, also one that starts its
     * input again as the word comes in; not after the cursor was put elsewhere and back.
     */
    @Test
    fun aSymbolJoinsAPickedWordInAnyField() = everyField { f, where ->
        fun pick() {
            f.s.onMorePick("chào")
            f.report()
        }
        f.type("xin chao")
        pick()
        assertEquals(where, "xin chào ", f.text)
        f.type(",")
        assertEquals(where, "xin chào,", f.text)
        f.type(" chao")
        pick()
        f.start()
        f.type("!")
        f.rest()
        assertEquals(where, "xin chào, chào!", f.text)
        assertEquals(where, f.text.length, f.cursor)
        f.type(" chao")
        pick()
        f.type("ban ")
        f.rest()
        assertEquals(where, "xin chào, chào! chào ban ", f.text)
        f.type("chao")
        pick()
        f.tap(3)
        f.tap(f.text.length)
        f.type("?")
        assertEquals(where, "xin chào, chào! chào ban chào ?", f.text)
    }

    /** At every letter, as a box that grows with its text may. */
    @Test
    fun aFieldThatStartsAgainAtEveryLetterTakesWhatIsTyped() = everyField { f, where ->
        for (c in "ddaay laf tieengs Vieetj") {
            f.key(c)
            f.start()
        }
        assertEquals(where, "đây là tiếng Việt", f.text)
        f.type("<")
        assertEquals(where, "đây là tiếng Việ", f.text)
    }

    /** The app put the text back to what it was a letter ago, as it started the input again (Compose, with the text kept elsewhere). */
    @Test
    fun aLetterTheAppDroppedWhileStartingAgainIsPutBack() {
        Live().use { f ->
            f.type("xin ddo")
            assertEquals("xin đo", f.text)
            f.edit.setText("xin đ")
            f.edit.setSelection(5)
            f.start()
            assertEquals("xin đo", f.text)
            f.type("s")
            assertEquals("xin đó", f.text)
        }
    }

    /** A message sent: the box is emptied and starts again. Nothing of the word comes back. */
    @Test
    fun aBoxEmptiedAsItStartsAgainStaysEmpty() = everyField { f, where ->
        f.type("hen gap lai")
        f.edit.setText("")
        f.start()
        f.rest()
        assertEquals(where, "", f.text)
        f.type("ok")
        assertEquals(where, "ok", f.text)
    }

    /** The app finished the word itself while starting again (a name it completes): the keys go on from what the box shows. */
    @Test
    fun aWordTheAppChangedWhileStartingAgainIsTakenAsShown() {
        Live().use { f ->
            f.type("xin la")
            f.edit.setText("xin lan")
            f.edit.setSelection(7)
            f.start()
            f.type("s")
            f.rest()
            assertEquals("xin lán", f.text)
        }
    }

    /**
     * An app that writes its text again at each letter (to colour a name, to count) takes the
     * composing mark off it: the next letter went in after the first, "tthe".
     */
    @Test
    fun aWordWhoseMarkTheAppTookOffIsntDoubled() {
        for (late in 0..2) Live(late).use { f ->
            for (c in "tieengs Vieetj the") {
                f.key(c)
                f.rewrite()
            }
            f.rest()
            assertEquals("late $late", "tiếng Việt the", f.text)
            f.type(" ")
            f.rest()
            assertEquals("late $late", "tiếng Việt the ", f.text)
        }
    }

    /** A tap opens the word and changes nothing in the field, so Android keeps its handle and Paste up. */
    @Test
    fun aTapChangesNothingInTheField() = everyField { f, where ->
        f.type("ddaay laf tieengs ")
        f.rest()
        val before = f.text
        f.changes = 0
        for (at in listOf(3, 6, 2, 8, 4, 10, 0, before.length, 11)) {
            f.tap(at)
            assertEquals("$where at $at", at, f.cursor)
        }
        assertEquals(where, before, f.text)
        assertEquals(where, 0, f.changes)
        assertEquals(where, -1 to -1, f.composing)
        // The word there goes on at the next key.
        f.tap(6)
        assertEquals(where, "là", f.s.typist.shown)
        f.type("s")
        assertEquals(where, "đây lá tiếng ", f.text)
        assertEquals(where, 6, f.cursor)
        // And ends as it is, in the middle of the text.
        f.tap(3)
        f.type(" ")
        assertEquals(where, "đây  lá tiếng ", f.text)
        assertEquals(where, 4, f.cursor)
    }

    /**
     * The cursor put at the start of a line, or dragged across it, leaves the lines as they are. The
     * last word of the line above was opened there: its line break went and its first letter stayed
     * twice, "xin chao\n" became "xin cchao".
     */
    @Test
    fun aLinesStartOpensNothingOfTheLineAbove() = everyField { f, where ->
        val text = "xin chao\nban oi\n\nhen gap\n"
        f.edit.setText(text)
        f.rest()
        for (at in text.length downTo 0) f.tap(at)
        assertEquals(where, text, f.text)
        for (at in listOf(text.length, 17, 16, 15, 9)) {
            f.tap(at)
            assertEquals("$where at $at", if (at == 15) "oi" else "", f.s.typist.shown.takeLast(2))
        }
        f.type("a")
        assertEquals(where, "xin chao\naban oi\n\nhen gap\n", f.text)
    }

    /**
     * Paragraphs selected and the selection's handles dragged, a word in progress or not: the
     * keyboard writes nothing, and the selection stays what the finger made it.
     */
    @Test
    fun aSelectionsHandlesAreTheFingersAlone() = everyField { f, where ->
        f.type("mot hai\nba bon\nterms")
        f.rest()
        val text = f.text
        f.changes = 0
        fun select(a: Int, b: Int) {
            f.edit.setSelection(a, b)
            f.report()
            assertEquals("$where $a-$b", a to b, f.selection)
        }
        select(15, text.length)                       // a word held: the one in progress
        for (a in 14 downTo 0) select(a, text.length)  // the left handle, over two lines
        for (b in text.length - 1 downTo 7) select(0, b)  // the right one
        for (b in 8..14) select(0, b)
        f.rest()
        assertEquals(where, 0 to 14, f.selection)
        assertEquals(where, text, f.text)
        assertEquals(where, 0, f.changes)
        assertEquals(where, "", f.s.typist.shown)
        f.type("a")  // in place of what is selected
        assertEquals(where, "a" + text.substring(14), f.text)
    }

    /** With text selected the strip offers the tools: a suggestion tapped took the selection's place. */
    @Test
    fun selectedTextHasTheToolsAboveTheKeysNotSuggestions() {
        Live().use { f ->
            f.type("xin chao ban")
            f.rest()
            f.edit.setSelection(10)  // in a word: its suggestions
            f.report()
            f.rest()
            assertTrue("${f.strip}", f.strip is Strip.Candidates)
            f.edit.setSelection(9, 12)
            f.report()
            f.rest()
            assertEquals(Strip.Tools, f.strip)
        }
    }

    /** The handle dragged along the text: one read when it stops, or at the next key. */
    @Test
    fun aHandleDraggedIsFollowedWhereItStops() {
        Live().use { f ->
            f.type("xin chao ban ")
            f.rest()
            f.changes = 0
            for (at in 12 downTo 8) {
                f.edit.setSelection(at)
                f.report()
            }
            assertEquals(0, f.changes)
            f.type("s")  // no wait: the key reads it
            assertEquals("xin cháo ban ", f.text)
            f.rest()
            for (at in 8 downTo 3) {
                f.edit.setSelection(at)
                f.report()
            }
            f.rest()
            assertEquals("xin", f.s.typist.shown)
            assertEquals("xin cháo ban ", f.text)
        }
    }

    /** A tap away from a word that would have ended as something else leaves the cursor where it was put. */
    @Test
    fun aTapAwayFromAWordInProgressStaysWhereItWas() = everyField { f, where ->
        f.type("xin chao terms")
        val shown = f.text
        f.tap(3)
        assertEquals(where, shown, f.text)
        assertEquals(where, 3, f.cursor)
    }

    /**
     * The space bar's slide moves the cursor in the text, by characters, and stops at its ends: an
     * arrow key there goes to the app's next button, and the keyboard closes.
     */
    @Test
    fun theSpaceBarsSlideStaysInTheField() = everyField { f, where ->
        f.type("xin chao")
        f.rest()
        f.s.onCursorStart()
        repeat(3) {
            f.s.onCursor(1)
            f.report()
        }
        assertEquals(where, 8, f.cursor)
        f.s.onCursor(-2)
        f.s.onCursor(-1)
        f.report()
        assertEquals(where, 5, f.cursor)
        f.s.onCursor(-20)
        f.report()
        assertEquals(where, 0, f.cursor)
        f.s.onCursor(3)
        f.report()
        f.s.onCursorEnd()
        f.rest()
        assertEquals(where, 3, f.cursor)
        assertEquals(where, "xin", f.s.typist.shown)
        assertEquals(where, emptyList<Int>(), f.arrows)
        assertEquals(where, "xin chao", f.text)
        f.type("s")
        assertEquals(where, "xín chao", f.text)
    }

    /** An emoji, skin tone and all, is one step. */
    @Test
    fun aSlideStepsOverAnEmojiWhole() {
        Live().use { f ->
            f.edit.setText("a👍🏽b")
            f.edit.setSelection(6)
            f.rest()
            f.s.onCursorStart()
            f.s.onCursor(-1)
            assertEquals(5, f.cursor)
            f.s.onCursor(-1)
            assertEquals(1, f.cursor)
            f.s.onCursor(1)
            assertEquals(5, f.cursor)
            f.s.onCursor(1)
            assertEquals(6, f.cursor)
            f.s.onCursorEnd()
        }
    }

    /**
     * The cursor panel: the arrows move by characters, Select selects from where the cursor is, back
     * past it too, and an arrow after that goes to the selection's side.
     */
    @Test
    fun theCursorPanelMovesAndSelects() = everyField { f, where ->
        f.type("xin chao ban")
        f.rest()
        f.s.onTool(Tool.CURSOR)
        f.press(CursorKey.LEFT, 4)
        assertEquals(where, 8 to 8, f.selection)
        f.press(CursorKey.SELECT)
        f.press(CursorKey.LEFT, 3)
        assertEquals(where, 5 to 8, f.selection)
        f.press(CursorKey.RIGHT, 5)
        assertEquals(where, 8 to 10, f.selection)
        f.press(CursorKey.SELECT)
        f.press(CursorKey.LEFT)
        assertEquals(where, 8 to 8, f.selection)
        f.tap(3)  // in the text: the arrows go on from there
        f.press(CursorKey.RIGHT)
        assertEquals(where, 4 to 4, f.selection)
        f.press(CursorKey.SELECT)
        f.tap(0)
        f.press(CursorKey.RIGHT, 3)
        assertEquals(where, 0 to 3, f.selection)
        f.press(CursorKey.DELETE)
        assertEquals(where, " chao ban", f.text)
        f.press(CursorKey.RIGHT, 5)
        f.s.onClosePanel()
        f.rest()
        assertEquals(where, "chao", f.s.typist.shown)
        f.type("f")
        assertEquals(where, " chào ban", f.text)
    }

    /** The panel's arrows up and down, Home and End are the field's own keys, with Shift while Select is on. */
    @Test
    fun theCursorPanelsLineKeysAreTheFieldsOwn() {
        Live().use { f ->
            f.s.onTool(Tool.CURSOR)
            f.press(CursorKey.UP)
            f.press(CursorKey.DOWN)
            assertEquals("an empty field gets none: the app would move on", emptyList<Int>(), f.arrows)
            f.s.onClosePanel()
            f.type("xin chao")
            f.rest()
            f.s.onTool(Tool.CURSOR)
            f.press(CursorKey.DOWN)
            f.press(CursorKey.END)
            assertEquals(emptyList<Int>(), f.arrows)
            f.press(CursorKey.UP)
            f.press(CursorKey.HOME)
            assertEquals(listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MOVE_HOME), f.arrows)
            assertEquals(listOf(false, false), f.shifted)
            f.press(CursorKey.SELECT)
            f.press(CursorKey.HOME)
            assertEquals(KeyEvent.KEYCODE_MOVE_HOME, f.arrows.last())
            assertTrue(f.shifted.last())
        }
    }

    /** Select all, copy, cut and paste, and Enter: what is in the field, not what the word in progress was. */
    @Test
    fun theCursorPanelCopiesCutsAndPastes() {
        Live().use { f ->
            f.type("xin chao")
            f.rest()
            f.s.onTool(Tool.CURSOR)
            f.press(CursorKey.ALL)
            assertEquals(0 to 8, f.selection)
            f.press(CursorKey.CUT)
            assertEquals("", f.text)
            f.press(CursorKey.PASTE)
            f.press(CursorKey.PASTE)
            assertEquals("xin chaoxin chao", f.text)
            f.press(CursorKey.ENTER)
            assertEquals("xin chaoxin chao\n", f.text)
            f.s.onClosePanel()
            f.type("ddi")
            assertEquals("xin chaoxin chao\nđi", f.text)
        }
    }

    /** The space bar doesn't select after the panel closed with Select on. */
    @Test
    fun selectEndsWithThePanel() {
        Live().use { f ->
            f.type("xin chao")
            f.rest()
            f.s.onTool(Tool.CURSOR)
            f.press(CursorKey.SELECT)
            f.s.onClosePanel()
            f.s.onCursorStart()
            f.s.onCursor(-3)
            f.s.onCursorEnd()
            assertEquals(5 to 5, f.selection)
        }
    }

    /** Hiding the keyboard, or a slide, after a tap in a word leaves the word as it was. */
    @Test
    fun leavingAWordTappedInLeavesItAsItWas() {
        for (word in listOf("tém", "đ", "wá", "đk", "nượn", "cám")) Live().use { f ->
            f.edit.setText("a $word b")
            f.rest()
            f.tap(2 + word.length)
            f.s.onCursorStart()
            f.s.onCursorEnd()
            f.rest()
            f.s.onFinishInputView(false)
            f.start(restarting = false)
            assertEquals("a $word b", f.text)
        }
    }

    /** The emoji panel stays open over a field that starts again at each emoji, and so does the symbols page. */
    @Test
    fun aPanelStaysOpenWhenTheFieldStartsAgain() {
        Live().use { f ->
            f.type("ok ")
            f.s.onTool(Tool.EMOJI)
            assertTrue(f.panelOpen)
            f.s.onEmoji("👍")
            f.start()
            assertTrue(f.panelOpen)
            assertEquals("ok 👍", f.text)
            f.s.onFinishInputView(false)
            f.start(restarting = false)
            assertTrue(!f.panelOpen)
        }
    }

    /**
     * Words typed into a field that starts again, loses its composing mark and reports late, at
     * random: the same as in a field that does nothing.
     */
    @Test
    fun randomTroubleChangesNothingTyped() {
        val words = listOf(
            "ddaay", "laf", "tieengs", "Vieetj", "khoong", "dduowcj", "ddi", "the", "ok", "vaayj", "nguwowif", "dd", "tee", "quas",
            "ddoojt<t", "chaof<<ao", "anh", "em<", "terms", "hello", "gif", "thees", "naof", "uw", "oo",
        )
        val plain = Live()
        val started = System.nanoTime()
        var runs = 0
        for (seed in 1..400) {
            if (System.nanoTime() - started > 40_000_000_000) break
            runs++
            val r = kotlin.random.Random(seed)
            val keys = List(4) { words.random(r) }.joinToString(" ") + if (r.nextBoolean()) " " else ""
            plain.edit.setText("")
            plain.start(restarting = false)
            plain.type(keys)
            plain.rest()
            val quiet = r.nextInt(3) == 0
            val rewrites = !quiet && r.nextBoolean()
            Live(late = r.nextInt(3), quiet = quiet).use { f ->
                val did = StringBuilder("quiet $quiet rewrites $rewrites: ")
                // An app that writes its text again does so from the first letter on.
                if (rewrites) {
                    f.key('a')
                    f.rewrite()
                    f.rest()
                    f.key('<')
                }
                for (c in keys) {
                    f.key(c)
                    did.append(c)
                    when (r.nextInt(8)) {
                        0 -> { f.start(); did.append("[start]") }
                        1 -> if (rewrites) { f.rewrite(); did.append("[rewrite]") }
                        2 -> { f.rest(); did.append("[rest]") }
                    }
                }
                f.rest()
                assertEquals("seed $seed: $did", plain.text, f.text)
                assertEquals("seed $seed: $did", f.text.length, f.cursor)
            }
        }
        plain.close()
        assertTrue("$runs runs", runs > 50)
    }

    /**
     * The keyboard goes while its keys show (another is picked from Android's menu): Android ends the
     * field's input from inside [XrnkeyService.onDestroy], and the core must still be there to end
     * the word in progress, which is learned and saved like any other. The core's memory used to be
     * freed first, and the word was then ended in what had been freed.
     */
    @Test
    fun aKeyboardThatGoesWhileItShowsEndsItsWordFirst() {
        val f = Live()
        f.type("xin chaof")
        InputMethodService::class.java.getDeclaredField("mInputViewStarted").apply { isAccessible = true }.setBoolean(f.s, true)
        f.s.onDestroy()
        val words = java.io.File(f.s.filesDir, com.xern.xrnkey.ime.OnDevice.WORDS)
        assertTrue(words.isFile)
        assertTrue(words.readText(), words.readLines().any { it.startsWith("chào\t") })
    }

    /**
     * Leaving a field saves what was learned in it without waiting for the disk: up to three files
     * were flushed on the main thread, each with its folder, before the next field's keys could be
     * drawn. What asks for the files next still finds it all in them.
     */
    @Test
    fun leavingAFieldWaitsForNoDisk() {
        val waited = java.util.Collections.synchronizedList(ArrayList<String>())
        val flush = Durable.flush
        Durable.flush = { file, out ->
            if (Looper.myLooper() == Looper.getMainLooper()) waited += file.name
            flush(file, out)
        }
        try {
            Live().use { f ->
                for (c in "chao ban ") f.s.onLetter(c.toString(), 0.1f, 0.1f, 1.4f)
                f.rest()
                f.s.onFinishInputView(false)
                assertEquals(emptyList<String>(), waited)
                com.xern.xrnkey.ime.OnDevice.live()!!.save()
                assertTrue(java.io.File(f.s.filesDir, com.xern.xrnkey.ime.OnDevice.SPOTS).readText().contains("b\t"))
                assertTrue(java.io.File(f.s.filesDir, com.xern.xrnkey.ime.OnDevice.WORDS).readText().contains("ban\t"))
                assertEquals(emptyList<String>(), waited)
            }
        } finally {
            Durable.flush = flush
        }
    }
}
