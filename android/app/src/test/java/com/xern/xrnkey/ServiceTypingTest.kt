package com.xern.xrnkey

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputConnection
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import com.xern.xrnkey.engine.TypingState
import com.xern.xrnkey.ime.StripMaker
import com.xern.xrnkey.ime.Typist
import com.xern.xrnkey.ime.XrnkeyService
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * The keyboard service end to end, as on the phone: its own models (the ones the APK bundles),
 * its settings, its typist, typing into a real text field through an InputConnection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ServiceTypingTest {
    private val packed = TestModels.packed()

    @After
    fun removePack() = packed.close()

    /**
     * A connection that applies a key only after the batch of edits it was sent in, as Compose's
     * text fields do; EditText's applies it at once.
     */
    private class LateKeys(target: InputConnection) : InputConnectionWrapper(target, true) {
        private var depth = 0
        private val keys = ArrayList<KeyEvent>()

        override fun beginBatchEdit(): Boolean {
            depth++
            return super.beginBatchEdit()
        }

        override fun endBatchEdit(): Boolean {
            val r = super.endBatchEdit()
            if (--depth == 0) {
                val late = keys.toList()
                keys.clear()
                late.forEach { super.sendKeyEvent(it) }
            }
            return r
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (depth > 0) {
                keys += event
                return true
            }
            return super.sendKeyEvent(event)
        }
    }

    /**
     * A field as an app's own thread runs it: a key the keyboard sends is queued and lands after
     * the keyboard's batch of edits and after the editor has reported that batch, but before the
     * keyboard's next writes (its reads of the field were answered before the key landed). An
     * action may clear the field the same way, as chat apps do after Send.
     */
    private class AppThread(target: InputConnection, private val edit: EditText) : InputConnectionWrapper(target, true) {
        private var depth = 0
        private val queued = ArrayList<() -> Unit>()
        var clearsOnAction = false
        val actions = ArrayList<Int>()

        /** What the app's thread had queued runs now. */
        fun land() {
            val q = queued.toList()
            queued.clear()
            q.forEach { it() }
        }

        private fun write() {
            if (depth == 0) land()
        }

        override fun beginBatchEdit(): Boolean {
            write()
            depth++
            return super.beginBatchEdit()
        }

        override fun endBatchEdit(): Boolean {
            depth--
            return super.endBatchEdit()
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            write()
            return super.commitText(text, newCursorPosition)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            write()
            return super.setComposingText(text, newCursorPosition)
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            write()
            return super.deleteSurroundingText(beforeLength, afterLength)
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            write()
            return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }

        override fun finishComposingText(): Boolean {
            write()
            return super.finishComposingText()
        }

        /** Enter goes to the field's key listener, which puts in a new line (a multi-line field). */
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            queued += { edit.dispatchKeyEvent(event) }
            return true
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            actions += editorAction
            if (clearsOnAction) queued += { edit.setText("") }
            return true
        }
    }

    /**
     * A field that runs as [AppThread]: `multiLine` gives Enter a new line (the field says no
     * action), else `action` (Search, Send ...).
     */
    private fun appField(multiLine: Boolean, action: Int = EditorInfo.IME_ACTION_DONE): Triple<XrnkeyService, EditText, AppThread> {
        XrnkeyService.modelAssets = { name ->
            val (at, length) = packed.places[name] ?: throw java.io.FileNotFoundException(name)
            AssetFileDescriptor(ParcelFileDescriptor.open(packed.file, ParcelFileDescriptor.MODE_READ_ONLY), at, length)
        }
        val s = Robolectric.setupService(XrnkeyService::class.java)
        XrnkeyService.modelAssets = null
        val edit = EditText(RuntimeEnvironment.getApplication())
        edit.inputType = InputType.TYPE_CLASS_TEXT or if (multiLine) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
        if (!multiLine) edit.imeOptions = action
        val info = EditorInfo()
        val app = AppThread(edit.onCreateInputConnection(info)!!, edit)
        for ((name, value) in listOf("mStartedInputConnection" to app, "mInputEditorInfo" to info)) {
            val f = android.inputmethodservice.InputMethodService::class.java.getDeclaredField(name)
            f.isAccessible = true
            f.set(s, value)
        }
        s.onCreateInputView()
        s.onStartInputView(info, false)
        return Triple(s, edit, app)
    }

    /** Reports the field until it stops changing, the app's queued work landing in between. */
    private fun XrnkeyService.settle(edit: EditText, app: AppThread, old: Int) {
        var at = old
        repeat(4) {
            report(edit, at)
            at = edit.selectionStart
            app.land()
        }
    }

    /**
     * Enter while a word is in progress ends it and starts a new line, in a field whose app
     * applies the Enter key after the keyboard's edits (any EditText): the keyboard read the
     * report of its own commit as a change under it, opened the word again, and its delete and
     * compose landed after the new line, so "hello" ⏎ gave "hhello" with the cursor after it.
     */
    @Test
    fun enterAfterAWordGivesANewLineWhereTheAppAppliesKeysLate() {
        for (word in listOf("hello", "vieetj", "khong")) {
            val (s, edit, app) = appField(multiLine = true)
            s.typeReported(edit, word)
            val shown = edit.text.toString()
            val old = edit.selectionStart
            s.onEnter()
            s.settle(edit, app, old)
            assertEquals(word, "$shown\n", edit.text.toString())
            assertEquals(word, shown.length + 1, edit.selectionStart)
            assertEquals(word, -1, BaseInputConnection.getComposingSpanStart(edit.text))
            // The next word starts on the new line.
            s.typeReported(edit, "ok")
            assertEquals(word, "$shown\nok", edit.text.toString())
            s.onDestroy()
        }
    }

    /**
     * Enter with the cursor put inside a word ("xin ch|ao") ends the part before it as typed and
     * breaks the line there, the rest of the word after the new line.
     */
    @Test
    fun enterInsideAWordBreaksTheLineThere() {
        val (s, edit, app) = appField(multiLine = true)
        s.typeReported(edit, "xin chao")
        edit.setSelection(6)
        s.onUpdateSelection(8, 8, 6, 6, -1, -1)
        s.report(edit, 6)
        assertEquals("ch", s.typist.shown)
        s.onEnter()
        s.settle(edit, app, 6)
        assertEquals("xin ch\nao", edit.text.toString())
        assertEquals(7, edit.selectionStart)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        s.onDestroy()
    }

    /**
     * Enter as the field's action (Search, Go, Done) ends the word and runs the action, with no
     * new line: the word stays as it is, not opened again under the cursor.
     */
    @Test
    fun anActionEnterLeavesTheWordAsItIs() {
        for (action in listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_DONE)) {
            val (s, edit, app) = appField(multiLine = false, action = action)
            s.typeReported(edit, "xin chao")
            val old = edit.selectionStart
            s.onEnter()
            s.settle(edit, app, old)
            assertEquals(listOf(action), app.actions)
            assertEquals("action $action", "xin chao", edit.text.toString())
            assertEquals("action $action", 8, edit.selectionStart)
            assertEquals("action $action", -1, BaseInputConnection.getComposingSpanStart(edit.text))
            s.onDestroy()
        }
    }

    /**
     * Send in a chat app, which clears its box: the message stays gone. The keyboard opened the
     * last word again from what it had read before the box was cleared, and put it back.
     */
    @Test
    fun sendThatClearsTheBoxLeavesItEmpty() {
        val (s, edit, app) = appField(multiLine = false, action = EditorInfo.IME_ACTION_SEND)
        app.clearsOnAction = true
        s.typeReported(edit, "hen gap lai")
        val old = edit.selectionStart
        s.onEnter()
        s.settle(edit, app, old)
        assertEquals(listOf(EditorInfo.IME_ACTION_SEND), app.actions)
        assertEquals("", edit.text.toString())
        s.typeReported(edit, "ok")
        assertEquals("ok", edit.text.toString())
        s.onDestroy()
    }

    private fun field(
        lateKeys: Boolean = false,
        app: String? = null,
        type: Int? = null,
        options: Int = 0,
    ): Pair<XrnkeyService, EditText> {
        // The models the APK bundles (the release build copies them from this folder), opened
        // as on the phone: by descriptor, each at its offset in a file laid out as AGP lays out
        // the APK's assets.
        XrnkeyService.modelAssets = { name ->
            val (at, length) = packed.places[name] ?: throw java.io.FileNotFoundException(name)
            AssetFileDescriptor(ParcelFileDescriptor.open(packed.file, ParcelFileDescriptor.MODE_READ_ONLY), at, length)
        }
        val s = Robolectric.setupService(XrnkeyService::class.java)
        XrnkeyService.modelAssets = null
        val edit = EditText(RuntimeEnvironment.getApplication())
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            packageName = app
        }
        val ic = edit.onCreateInputConnection(info)!!.let { if (lateKeys) LateKeys(it) else it }
        // After the connection, which fills in the text box's own.
        if (type != null) info.inputType = type
        info.imeOptions = info.imeOptions or options
        // What the framework does when a field takes the keyboard.
        val start = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        start.isAccessible = true
        start.set(s, ic)
        s.onCreateInputView()
        s.onStartInputView(info, false)
        return s to edit
    }

    private fun XrnkeyService.type(text: String) = text.forEach { onText(it.toString()) }

    /** Reports the field's selection and composing region now, as the editor does after an edit. */
    private fun XrnkeyService.report(edit: EditText, old: Int) {
        val e = edit.text
        onUpdateSelection(old, old, edit.selectionStart, edit.selectionEnd, BaseInputConnection.getComposingSpanStart(e), BaseInputConnection.getComposingSpanEnd(e))
    }

    /** Types `text` and reports each key's selection update, as the editor does, `late` keys late. */
    private fun XrnkeyService.typeReported(edit: EditText, text: String, late: Int = 0) {
        val updates = ArrayDeque<IntArray>()
        for (c in text) {
            val old = edit.selectionStart
            onText(c.toString())
            val e = edit.text
            updates += intArrayOf(old, edit.selectionStart, BaseInputConnection.getComposingSpanStart(e), BaseInputConnection.getComposingSpanEnd(e))
            while (updates.size > late) updates.removeFirst().let { onUpdateSelection(it[0], it[0], it[1], it[1], it[2], it[3]) }
        }
        while (updates.isNotEmpty()) updates.removeFirst().let { onUpdateSelection(it[0], it[0], it[1], it[1], it[2], it[3]) }
    }

    /**
     * An app clears its box (after Send) without starting the input again: the words before are
     * gone, so "cam" is typed at a sentence's start. The typist kept "meet" as the word before,
     * and the strip read "cam" after an English word.
     */
    @Test
    fun aFieldClearedUnderTheKeyboardIsReadAgain() {
        val (s, edit) = field()
        s.type("meet ")
        assertEquals(listOf("<s>", "meet"), s.typist.context())
        edit.setText("")
        s.onUpdateSelection(5, 5, 0, 0, -1, -1)
        s.type("cam")
        assertEquals(listOf("<s>"), s.typist.context())
        TestModels.best().use { m ->
            val fresh = Typist(TypingState().also { it.useModels(m.models) }, FakeEditor(), m.models).also { it.reset() }
            fresh.text("cam")
            assertEquals(StripMaker(m.models).make(fresh), StripMaker(m.models).make(s.typist))
        }
        s.onDestroy()
    }

    /** The cursor moved to the field's start: no words are before it there. */
    @Test
    fun aCursorMovedToTheStartHasNoWordsBeforeIt() {
        val (s, edit) = field()
        s.type("toi ")
        assertEquals(listOf("<s>", "toi"), s.typist.context())
        edit.setSelection(0)
        s.onUpdateSelection(4, 4, 0, 0, -1, -1)
        assertEquals(listOf("<s>"), s.typist.context())
        assertTrue(s.typist.atSentenceStart())
        s.onDestroy()
    }

    /**
     * A tap that puts the cursor at the end of a word opens it again: it is the composing word,
     * and Telex marks it ("chao" + s is "cháo"). A tap inside a word opens its part before the
     * cursor, as on Laban Key ("ch|ao": "ch").
     */
    @Test
    fun aTapAtTheEndOfAWordOpensItAgain() {
        val (s, edit) = field()
        s.typeReported(edit, "xin chao ban ")
        edit.setSelection(6)
        s.onUpdateSelection(13, 13, 6, 6, -1, -1)
        s.report(edit, 6)
        assertEquals("xin chao ban ", edit.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        assertEquals("ch", s.typist.shown)
        SystemClock.sleep(XrnkeyService.FOLLOW_MILLIS)
        edit.setSelection(8)
        s.onUpdateSelection(6, 6, 8, 8, -1, -1)
        assertEquals("xin chao ban ", edit.text.toString())
        assertEquals("chao", s.typist.shown)
        s.onText("s")
        assertEquals("xin cháo ban ", edit.text.toString())
        assertEquals(4, BaseInputConnection.getComposingSpanStart(edit.text))
        assertEquals(8, BaseInputConnection.getComposingSpanEnd(edit.text))
        s.onDestroy()
    }

    /**
     * A tap inside a word, and a pick from the strip replaces the whole word in the real field,
     * the space after it too: "xin ch|ao ban " and the middle gives "xin <middle> ban ", the cursor
     * before "ban". It used to give "xin <middle>ao ban ". Which word the middle holds depends on
     * the bundled models (the test ones without the trained ones), so it is read from the strip.
     */
    @Test
    fun aPickAfterATapInsideAWordReplacesTheWholeWord() {
        val (s, edit) = tappedInsideChao()
        val middle = s.strip.pick(1)!!.text
        assertTrue(middle, middle != "chao" && middle != "ch")
        s.onCandidate(1)
        assertEquals("xin $middle ban ", edit.text.toString())
        assertEquals("xin $middle ".length, edit.selectionStart)
        s.onDestroy()
    }

    /** With the trained models, the middle for "xin ch|ao" is the word meant: "chào". */
    @Test
    fun theTrainedModelsOfferChaoInsideChao() {
        assumeTrue(TestModels.realAvailable)
        val (s, edit) = tappedInsideChao()
        assertEquals("chào", s.strip.pick(1)?.text)
        s.onCandidate(1)
        assertEquals("xin chào ban ", edit.text.toString())
        s.onDestroy()
    }

    /** "xin chao ban " typed, then a tap between "ch" and "ao", the strip made. */
    private fun tappedInsideChao(): Pair<XrnkeyService, EditText> {
        val (s, edit) = field()
        s.typeReported(edit, "xin chao ban ")
        edit.setSelection(6)
        s.onUpdateSelection(13, 13, 6, 6, -1, -1)
        s.report(edit, 6)
        assertEquals("ch", s.typist.shown)
        assertEquals("chao", s.typist.whole())
        shadowOf(Looper.getMainLooper()).idle()  // the strip follows
        return s to edit
    }

    /**
     * Backspace after a Space opens the word again in any field: in one that applies a key after
     * the edits sent with it (Compose's), the Backspace key came after the word was opened, and
     * "việt␣⌫" gave "vviệ".
     */
    @Test
    fun backspaceOpensTheWordAgainWhereKeysComeLate() {
        for (late in listOf(false, true)) {
            val (s, edit) = field(lateKeys = late)
            s.typeReported(edit, "vieetj ")
            s.onBackspace()
            s.report(edit, 5)
            assertEquals("late $late", "việt", edit.text.toString())
            assertEquals("late $late", "việt", s.typist.shown)
            s.onText("s")
            s.report(edit, 4)
            assertEquals("late $late", "viết", edit.text.toString())
            // An emoji goes whole, skin tone and all.
            s.typeReported(edit, " ")
            s.onEmoji("👍🏽")
            s.report(edit, 5)
            s.onBackspace()
            s.report(edit, 9)
            assertEquals("late $late", "viết ", edit.text.toString())
            s.onDestroy()
        }
    }

    /**
     * With a selection, Backspace goes to the field as the key, which deletes the selection; the
     * connection takes nothing before it (the space before "chao" would go). (The test's field
     * doesn't apply keys, so the selection stays.)
     */
    @Test
    fun backspaceWithASelectionGoesAsTheKey() {
        val (s, edit) = field()
        s.typeReported(edit, "xin chao ban ")
        edit.setSelection(4, 9)
        s.onUpdateSelection(13, 13, 4, 9, -1, -1)
        s.onBackspace()
        assertEquals("xin chao ban ", edit.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        s.onDestroy()
    }

    /**
     * Nothing typed in xrnkey's own fields is learned: trying the keys in its Try-it field
     * taught the personal words what the trying typed. Other apps' fields learn.
     */
    @Test
    fun xrnkeysOwnFieldsLearnNothing() {
        val own = field(app = RuntimeEnvironment.getApplication().packageName).first
        assertEquals(false, own.typist.learnHere)
        own.onDestroy()
        val other = field(app = "com.example.chat").first
        assertEquals(true, other.typist.learnHere)
        other.onDestroy()
    }

    /**
     * What one field leaves behind: the words and pairs the hub's sync would read, where the taps
     * landed, the emoji and the Japanese choices. The field types as any other either way.
     */
    private fun leftBehind(type: Int, options: Int = 0): String {
        val app = RuntimeEnvironment.getApplication()
        app.filesDir.listFiles()!!.forEach { it.delete() }
        Options.prefs(app).edit().clear().commit()
        val (s, edit) = field(app = "com.example.chat", type = type, options = options)
        s.type("tooi khpng ")
        val typed = edit.text.toString()
        "hoom nay ".forEach { c -> if (c == ' ') s.onText(" ") else s.onLetter(c.toString(), 0.1f, 0f, 1.4f) }
        s.onEmoji("🌶️")
        s.type(" serendipity teh ")
        // The fix taken back, and the word kept.
        s.onBackspace()
        s.onText(" ")
        val fixedAndKept = edit.text.endsWith("serendipity teh ")
        s.onFinishInputView(true)
        com.xern.xrnkey.ime.OnDevice.settle()
        val files = listOf(com.xern.xrnkey.ime.OnDevice.WORDS, com.xern.xrnkey.ime.OnDevice.SPOTS, com.xern.xrnkey.ime.OnDevice.JAPANESE)
            .map { java.io.File(s.filesDir, it) }.filter { it.exists() }
        val held = s.typist.personal!!.words().map { it.first }
        s.onDestroy()
        com.xern.xrnkey.ime.OnDevice.settle()
        val emoji = com.xern.xrnkey.ime.EmojiMemory(Options.prefs(app)).recents().take(1).filter { it == "🌶️" }
        // A password and a terminal's keys go in as they are.
        if (type and InputType.TYPE_MASK_VARIATION == 0 && type != InputType.TYPE_NULL) {
            assertEquals("tôi không ", typed)
            assertTrue(fixedAndKept)
        }
        return (files.flatMap { it.readLines() }.filter { !it.startsWith("#") } + held + emoji).joinToString("\n")
    }

    /**
     * A field that asks for no suggestions (a login name, a code, a command) isn't learned from,
     * nor one that asks for no personalised learning, a password in sight or not, or a terminal:
     * no word, pair, tap, kept fix or emoji of it stays, so none goes with the words' sync. A login
     * name typed in one twice was a word of the owner's from then on, on the laptop too.
     */
    @Test
    fun aFieldThatAsksForNoSuggestionsIsNotLearnedFrom() {
        val text = InputType.TYPE_CLASS_TEXT
        val none = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val incognito = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val kept = mapOf(
            "no suggestions" to leftBehind(text or none),
            "no suggestions, many lines" to leftBehind(text or none or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
            "incognito" to leftBehind(text, incognito),
            "incognito page" to leftBehind(text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, incognito),
            "password" to leftBehind(text or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            "page's password" to leftBehind(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            "password in sight" to leftBehind(text or none or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            "terminal" to leftBehind(InputType.TYPE_NULL),
        )
        assertEquals(emptyMap<String, String>(), kept.filterValues { it.isNotEmpty() })
    }

    /**
     * Ordinary fields are still learned from, and so are a web page's whatever they say of
     * suggestions: a browser says it for `autocomplete="off"`, as most search and chat boxes have.
     */
    @Test
    fun aWebPagesSearchBoxIsStillLearnedFrom() {
        val text = InputType.TYPE_CLASS_TEXT
        val web = text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        val none = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        for (type in listOf(text, web, web or none, web or none or InputType.TYPE_TEXT_FLAG_MULTI_LINE)) {
            val left = leftBehind(type).lines()
            for (kept in listOf("serendipity\t1", "tôi không\t1", "🌶️")) assertTrue("$type: $kept in $left", kept in left)
            assertTrue("$type: a tap in $left", left.any { it.startsWith("h\t") })
        }
    }

    /**
     * The space bar moving the cursor opens no word on the way, only the one where it stops:
     * each step used to open (and rewrite) the word it passed.
     */
    @Test
    fun theSpaceBarOpensOnlyTheWordWhereTheCursorStops() {
        val (s, edit) = field()
        s.typeReported(edit, "xin chao ban ")
        s.onCursorStart()
        edit.setSelection(8)
        s.onUpdateSelection(13, 13, 8, 8, -1, -1)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        edit.setSelection(3)
        s.onUpdateSelection(8, 8, 3, 3, -1, -1)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(edit.text))
        s.onCursorEnd()
        assertEquals("xin", s.typist.shown)
        assertEquals("xin chao ban ", edit.text.toString())
        s.onDestroy()
    }

    /**
     * The cursor pad open as the keyboard hides (Back): it ends without acting, and when the
     * keyboard comes back a tap at a word's end opens it again as usual. The pad's slide used to
     * stay "under way", and no tap opened a word until the pad was opened and closed again.
     */
    @Test
    fun aCursorPadCutShortByHidingLeavesTapsOpeningWords() {
        val (s, edit) = field()
        s.typeReported(edit, "xin chao ban ")
        s.onCursorStart()                                  // the tool row's cursor pad
        s.onFinishInputView(false)                         // the keyboard hides with it open
        s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; initialSelStart = 13; initialSelEnd = 13 }, false)
        edit.setSelection(8)
        s.onUpdateSelection(13, 13, 8, 8, -1, -1)
        assertEquals("chao", s.typist.shown)
        assertEquals("xin chao ban ", edit.text.toString())
        s.onDestroy()
    }

    /**
     * The English keyboard types letters as they are, no Telex ("vieetj" stays), and fixes
     * English typos on Space ("teh"); back on Vietnamese, Telex marks again.
     */
    @Test
    fun theEnglishKeyboardTypesWithoutTelex() {
        val (s, edit) = field()
        s.onLanguage("en")
        s.typeReported(edit, "vieetj teh ")
        assertEquals("vieetj the ", edit.text.toString())
        s.onLanguage("vi")
        s.typeReported(edit, "vieetj ")
        assertEquals("vieetj the việt ", edit.text.toString())
        s.onDestroy()
    }

    /**
     * The keyboard's own edits, reported on time or late, read nothing again: the words typed
     * without marks are still one run ("toi khong biet"), which a re-read would have ended.
     */
    @Test
    fun theKeyboardsOwnEditsReadNothingAgain() {
        for (late in listOf(0, 3)) {
            val (s, edit) = field()
            s.typeReported(edit, "toi khong biet", late)
            assertEquals("toi khong biet", edit.text.toString())
            assertEquals(listOf("<s>", "toi", "khong"), s.typist.context())
            assertTrue("late $late", s.typist.phrase() != null)
            s.onDestroy()
        }
    }

    /**
     * What the keyboard does for a swipe left from ⌫: the press deletes a character as the finger
     * goes down, then the slide asks for the word.
     */
    private fun XrnkeyService.swipeFromBackspace(edit: EditText) {
        var old = edit.selectionStart
        onBackspace()
        report(edit, old)
        old = edit.selectionStart
        onDeleteWord()
        report(edit, old)
    }

    /**
     * A swipe left from ⌫ deletes one word, a run of emoji or punctuation counting as one, as the
     * spec has it. When the press took the whole of the last one (one emoji, one letter, one full
     * stop), the swipe takes nothing more. It used to take the word before it too: "ok 👍" and a
     * swipe left nothing, "tôi đi a" left "tôi ".
     */
    @Test
    fun aSwipeFromBackspaceDeletesOneWordWhenThePressTookAWholeOne() {
        for ((typed, left) in listOf(
            "ok 👍" to "ok ",
            "tooi ddi a" to "tôi đi ",
            "ok." to "ok",
            "xin chao ban" to "xin chao ",   // a longer word: the press took a letter, the swipe the rest
            "ok 👍👍" to "ok ",              // a run of emoji is one word
        )) {
            val (s, edit) = field()
            val emoji = typed.indexOf("👍")
            if (emoji >= 0) {
                s.typeReported(edit, typed.substring(0, emoji))
                s.onPaste(typed.substring(emoji))
                s.report(edit, emoji)
            } else {
                s.typeReported(edit, typed)
            }
            s.swipeFromBackspace(edit)
            assertEquals(typed, left, edit.text.toString())
            s.onDestroy()
        }
    }

    /**
     * A swipe left from Backspace goes through the typist: the field loses the word, the typist's
     * copy of the field follows (its cursor is the field's), and the words before stay its context.
     */
    @Test
    fun aSwipedWordDeleteKeepsTheContextRight() {
        val (s, edit) = field()
        s.typeReported(edit, "toi khong biet ")
        val old = edit.selectionStart
        s.onDeleteWord()
        assertEquals("toi khong ", edit.text.toString())
        s.onUpdateSelection(old, old, edit.selectionStart, edit.selectionStart, -1, -1)
        assertEquals(listOf("<s>", "toi", "khong"), s.typist.context())
        assertEquals(edit.selectionStart, s.typist.cursor())
        // A word in progress goes whole.
        s.type("bie")
        s.onDeleteWord()
        assertEquals("toi khong ", edit.text.toString())
        assertEquals("", s.typist.shown)
        assertEquals(edit.selectionStart, s.typist.cursor())
        s.onDestroy()
    }

    /**
     * ⌫ held past two seconds: the letters it took left a part of a word, which goes first, then
     * the words before it one at a time, the typist's cursor and context following the field.
     */
    @Test
    fun aHeldBackspaceTakesTheRestOfItsWordThenTheWordsBefore() {
        val (s, edit) = field()
        s.typeReported(edit, "tooi khoong bieets gif ")
        val left = mutableListOf<String>()
        fun step(block: () -> Unit) {
            val old = edit.selectionStart
            block()
            s.report(edit, old)
            left += edit.text.toString()
        }
        step { s.onBackspace() }
        step { s.onBackspace() }
        repeat(3) { step { s.onHeldDeleteWord() } }
        assertEquals(listOf("tôi không biết gì", "tôi không biết g", "tôi không biết ", "tôi không ", "tôi "), left)
        assertEquals(listOf("<s>", "tôi"), s.typist.context())
        assertEquals(edit.selectionStart, s.typist.cursor())
        // Typing goes on from there, Vietnamese as ever.
        s.typeReported(edit, "ddi ")
        assertEquals("tôi đi ", edit.text.toString())
        s.onDestroy()
    }

    /** A field with no text to read (a terminal) keeps getting the Backspace key while ⌫ is held. */
    @Test
    fun aHeldBackspaceStaysTheKeyWhereThereIsNoTextToRead() {
        val (s, edit) = field()
        val sent = ArrayList<Int>()
        val ic = object : InputConnectionWrapper(edit.onCreateInputConnection(EditorInfo())!!, true) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) sent += event.keyCode
                return true
            }
        }
        val started = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        started.isAccessible = true
        started.set(s, ic)
        repeat(3) { s.onHeldDeleteWord() }
        assertEquals(List(3) { KeyEvent.KEYCODE_DEL }, sent)
        s.onDestroy()
    }

    /** A candidate from the more-suggestions panel replaces the word in progress, with a space. */
    @Test
    fun aCandidateFromThePanelIsTakenWithASpace() {
        val (s, edit) = field()
        s.type("xin cha")
        s.onMorePick("chào")
        assertEquals("xin chào ", edit.text.toString())
        assertEquals(listOf("<s>", "xin", "chào"), s.typist.context())
        s.onDestroy()
    }

    /** An emoticon from the number row's second page goes in whole: its D starts no word. */
    @Test
    fun anEmoticonFromTheNumberRowGoesInWhole() {
        val (s, edit) = field()
        s.type("ok ")
        s.onEmoticon(":D")
        assertEquals("ok :D", edit.text.toString())
        assertEquals("", s.typist.shown)
        s.onDestroy()
    }

    /**
     * A strip slot's remove mark forgets the word from the personal words, as the settings' list
     * does, and hides it with the personal data, so no model offers it either; a phrase is hidden.
     */
    @Test
    fun aRemoveMarkForgetsAndHides() {
        val (s, _) = field()
        val words = s.typist.personal!!
        repeat(3) { words.learn("<s>", "quocc") }
        assertTrue(words.count("<s>", "quocc") > 0)
        s.onRemove("quocc")
        assertEquals(0.0, words.count("<s>", "quocc"), 0.0)
        s.onRemove("cảm ơn")
        val hidden = com.xern.xrnkey.ime.HiddenWords(java.io.File(s.filesDir, com.xern.xrnkey.ime.OnDevice.HIDDEN))
        assertEquals(listOf("quocc", "cảm ơn"), hidden.all)
        s.onDestroy()
    }

    /**
     * A letter tapped reaches the typist with where it landed on its key: Space weighs it to fix
     * a word that is no word, and a word that ends as typed teaches where the taps land.
     */
    @Test
    fun aLettersTouchReachesTheTypist() {
        val (s, edit) = field(app = "com.example.chat")
        s.type("tooi ")
        "kjong".forEachIndexed { i, c -> s.onLetter(c.toString(), if (i == 1) -0.45f else 0f, 0f, 1.4f) }
        assertEquals(-0.45f, s.typist.touchesNow()[1]?.dx)
        s.onText(" ")
        assertEquals("tôi không ", edit.text.toString())
        val spots = s.typist.touchSpots!!
        "khoong".forEach { c -> s.onLetter(c.toString(), 0.1f, 0f, 1.4f) }
        s.onText(" ")
        assertEquals(1, spots.count('k'))
        assertEquals(2, spots.count('o'))
        s.onDestroy()
    }

    @Test
    fun aKnownTypoIsFixedOnSpace() {
        // Only with the bundled models: CI has the small test ones, which the APK doesn't ship.
        assumeTrue(TestModels.realAvailable)
        val (s, edit) = field()
        assertEquals(true, s.hasModels())
        s.type("teh ")
        assertEquals("the ", edit.text.toString())
        s.type("ong ")
        assertEquals("the ong ", edit.text.toString())
        s.onDestroy()
    }

    /**
     * Both models open the way the phone opens them, and the log says so. The English one, at an
     * offset of 4 mod 8 in the APK, used to be refused without a word: "teh" stayed "teh".
     */
    @Test
    fun bothModelsOpenFromTheApkAndTheLogSaysSo() {
        ShadowLog.clear()
        val (s, edit) = field()
        assertEquals(true, s.hasModels())
        val line = ShadowLog.getLogsForTag("xrnkey").map { it.msg }.single { it.startsWith("models: ") }
        assertTrue(line, Regex("vi\\.xklm \\d+ words at \\d+ \\(\\d+ bytes\\); en\\.xklm \\d+ words at").containsMatchIn(line))
        s.type("teh ")
        assertEquals("the ", edit.text.toString())
        s.onDestroy()
    }

    @Test
    fun aModelThatIsntThereIsLogged() {
        ShadowLog.clear()
        XrnkeyService.modelAssets = { name -> throw java.io.FileNotFoundException(name) }
        val s = Robolectric.setupService(XrnkeyService::class.java)
        XrnkeyService.modelAssets = null
        assertEquals(false, s.hasModels())
        val line = ShadowLog.getLogsForTag("xrnkey").map { it.msg }.single { it.startsWith("models: ") }
        assertEquals("models: vi.xklm MISSING (vi.xklm); en.xklm MISSING (en.xklm)", line)
        s.onDestroy()
    }

    @Test
    fun anUpdateWithoutTheComposingRegionDoesntEndTheWord() {
        assumeTrue(TestModels.realAvailable)
        val (s, edit) = field()
        s.type("te")
        s.onUpdateSelection(0, 0, 2, 2, 0, 2)
        s.type("h")
        // The editor reports the cursor at the word's end, without the composing region.
        s.onUpdateSelection(2, 2, 3, 3, -1, -1)
        s.type(" ")
        assertEquals("the ", edit.text.toString())
        // A real move still ends the word where it is.
        s.type("teh")
        s.onUpdateSelection(7, 7, 1, 1, -1, -1)
        assertEquals("the teh", edit.text.toString())
        s.onDestroy()
    }
}
