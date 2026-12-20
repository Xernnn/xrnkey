package com.xern.xrnkey

import com.xern.xrnkey.engine.TypingState
import com.xern.xrnkey.ime.Typist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TypistTest {
    private fun typist(field: FakeEditor, state: TypingState = TypingState()) =
        Typist(state, field).also { it.reset() }

    @Test
    fun theWordInProgressIsComposingTextAndSpaceCommitsIt() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("chaof")
        assertEquals("", f.committed.toString())
        assertEquals("chào", f.composing)
        t.text(" ")
        assertEquals("chào ", f.text)
        assertEquals("", f.composing)
    }

    @Test
    fun backspaceEditsTheWordThenTheField() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("xin toans")
        t.backspace()
        assertEquals("xin tóa", f.text)  // the tone stays, placed for "toa"
        t.backspace(); t.backspace(); t.backspace()
        assertEquals("xin ", f.text)
        assertEquals("", f.composing)
        t.backspace()
        assertEquals("xin", f.text)  // no word in progress: the field's own Backspace
    }

    @Test
    fun enterCommitsTheWordAndReachesTheFieldInOnePress() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("ddi")
        t.enter()
        assertEquals("đi\n", f.text)
        assertEquals(listOf("compose:d", "compose:đ", "compose:đi", "commit:đi", "enter"), f.log)
    }

    /**
     * Enter as the field's action (Search, Send) puts no new line in: the typist's copy of the
     * field, and so where it expects the cursor, has none either. It counted one, so the editor's
     * report of the commit looked like a change under the keyboard, which opened the word again.
     */
    @Test
    fun anActionEnterLeavesNoNewLineInTheTypistsCopy() {
        val f = FakeEditor().apply { action = true }
        val t = typist(f)
        t.reset(0)
        t.text("ddi")
        t.enter()
        assertEquals("đi", f.text)
        assertEquals(2, t.cursor())
        assertEquals("đi", t.before())
    }

    @Test
    fun digitsAndPunctuationAreTextAndEndTheWord() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("vieetj, 2 laanf.")
        assertEquals("việt, 2 lần.", f.text)
    }

    @Test
    fun aPasswordFieldGetsEveryKeyAsTyped() {
        val f = FakeEditor()
        val t = typist(f)
        t.raw = true
        t.text("aa ddj")
        t.backspace()
        assertEquals("aa dd", f.text)
        assertTrue(f.log.none { it.startsWith("compose") })
    }

    @Test
    fun movingTheCursorEndsTheWordWhereItIs() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("terms")
        assertEquals("tém", f.composing)  // shown as Telex until the word ends
        t.finish()
        assertEquals("terms", f.text)  // the core restores it as it ends
        t.text("vieetj")
        t.finish()
        assertEquals("termsviệt", f.text)
    }

    @Test
    fun theContextIsTheLastWordsOfTheSentence() {
        val f = FakeEditor("Hôm qua đi chơi. Tôi ")
        val t = typist(f)
        assertEquals(listOf("<s>", "Tôi"), t.context())
        t.text("khoong bieets ")
        assertEquals(listOf("Tôi", "không", "biết"), t.context().takeLast(3))
        t.enter()
        assertEquals(listOf("<s>"), t.context())
    }

    @Test
    fun theWordBeforeTheCursorIsTheOneASpaceFollows() {
        val f = FakeEditor("Tôi có ")
        val t = typist(f)
        assertEquals("có", t.wordBefore())
        t.text("mootj")
        assertEquals(null, t.wordBefore())  // a word in progress
        t.text(", ")
        assertEquals(null, t.wordBefore())  // a comma between
        t.text("hai ")
        assertEquals("hai", t.wordBefore())
        t.text(" ")
        assertEquals(null, t.wordBefore())  // two spaces
    }

    @Test
    fun aHeldLettersFormJoinsTheWordInProgress() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("vi"); t.text("ê"); t.text("tj")
        t.text(" ")
        assertEquals("việt ", f.text)
        t.text("đi ")
        assertEquals("việt đi ", f.text)
    }

    @Test
    fun theKeysForEachForm() {
        assertEquals("eej", com.xern.xrnkey.ime.VietKeys.of('ệ', com.xern.xrnkey.engine.TypingState.TELEX))
        assertEquals("uw", com.xern.xrnkey.ime.VietKeys.of('ư', com.xern.xrnkey.engine.TypingState.TELEX))
        assertEquals("OWX", com.xern.xrnkey.ime.VietKeys.of('Ỡ', com.xern.xrnkey.engine.TypingState.TELEX)?.uppercase())
        assertEquals("a8", com.xern.xrnkey.ime.VietKeys.of('ă', com.xern.xrnkey.engine.TypingState.VNI))
        assertEquals("e65", com.xern.xrnkey.ime.VietKeys.of('ệ', com.xern.xrnkey.engine.TypingState.VNI))
        assertEquals("dd", com.xern.xrnkey.ime.VietKeys.of('đ', com.xern.xrnkey.engine.TypingState.TELEX))
        assertEquals(null, com.xern.xrnkey.ime.VietKeys.of('e', com.xern.xrnkey.engine.TypingState.TELEX))
        assertEquals(null, com.xern.xrnkey.ime.VietKeys.of('ç', com.xern.xrnkey.engine.TypingState.TELEX))
    }

    /**
     * Every toned form a held vowel offers goes in as the Telex keys that make it, so the word
     * goes on taking marks: "v" + held "ặ" + "n" is "vặn", a capital as typed.
     */
    @Test
    fun aHeldTonedFormJoinsTheWordInProgress() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("v"); t.text("ặ"); t.text("n")
        t.text(" ")
        t.text("Ữ"); t.text("a")
        t.text(" ")
        assertEquals("vặn Ữa ", f.text)
    }

    /**
     * Backspace that leaves the cursor at the end of a word opens it again, as Laban Key does:
     * Telex goes on marking it ("việt␣⌫s" is "viết"), and a Backspace more edits it like the word
     * in progress it is again.
     */
    @Test
    fun backspaceAfterSpaceOpensTheWordAgain() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("vieetj ")
        t.backspace()
        assertEquals("việt", f.text)
        assertEquals("việt", f.composing)
        t.text("s ")
        assertEquals("viết ", f.text)
        t.text("xin chao ")
        t.backspace(); t.backspace()
        assertEquals("viết xin cha", f.text)
        assertEquals("cha", f.composing)
        assertEquals(listOf("<s>", "viết", "xin"), t.context())
        t.text("f ")
        assertEquals("viết xin chà ", f.text)
    }

    /**
     * Only a whole word opens again, and only as it was: not the end of "don't" or "e-mail", not
     * the start of "don't" or "2nd", not one its keys would make differently ("Đ" + "ượ" ... is
     * fine, an emoji isn't a word).
     */
    @Test
    fun onlyAWholeWordOpensAgain() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("don't ")
        t.backspace()
        assertEquals("don't", f.text)
        assertEquals("", f.composing)
        t.text(" e-mail ")
        t.backspace()
        assertEquals("", f.composing)
        t.text(" 2nd ")
        t.backspace()
        assertEquals("", f.composing)
        f.after = "'t"
        t.text(" don ")
        t.backspace()
        assertEquals("", f.composing)  // the cursor is inside "don't"
        f.after = "nd"
        t.text(" 2 ")
        t.backspace()
        assertEquals("", f.composing)
        f.after = ""
        t.text(" Đượcj ")
        t.backspace()
        assertEquals("", f.composing)  // its keys make "Được" plus a "j": not the same word
    }

    /** The cursor put at `at` in the field (a tap there), as the service then opens a word. */
    private fun tap(f: FakeEditor, t: Typist, at: Int): Boolean {
        t.finish()
        val all = f.text
        f.committed.setLength(0)
        f.committed.append(all.take(at))
        f.after = all.drop(at)
        t.reset(at)
        return t.reopenBefore(f.textAfter(1))
    }

    /**
     * A tap inside a word opens its part before the cursor, as on Laban Key: "ch|ao" is "ch",
     * which Telex goes on with. The whole word is the part and the rest after the cursor, and a
     * pick replaces it all, with the space after it ("xin ch|ao ban" + "chào" is
     * "xin chào |ban"). It used to replace only the part: "xin chào ao ban".
     */
    @Test
    fun aTapInsideAWordOpensItsPartBeforeTheCursor() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("xin chao ban")
        assertTrue(tap(f, t, 6))
        assertEquals("ch", t.shown)
        assertEquals("chao", t.whole())
        assertEquals("xin chao ban", f.text)
        assertEquals(listOf("<s>", "xin"), t.context())
        t.pick("chào")
        assertEquals("xin chào ban", f.text)
        assertEquals("ban", f.after)  // the cursor is before the next word
        assertEquals(listOf("<s>", "xin", "chào"), t.context())
        assertTrue(tap(f, t, 1))
        assertEquals("x", t.shown)
        t.text("a")
        assertEquals("xa", t.shown)
        assertEquals("xain", t.whole())
        assertEquals("xain chào ban", f.text)
        assertEquals(false, tap(f, t, 0))  // nothing before the cursor
        assertEquals(null, t.whole())
    }

    /**
     * A pick inside the last word of the field ends with a space, as any pick does; inside a word
     * before punctuation, with none ("chào|."). A word that runs into a digit or a joiner has no
     * whole, and the field no longer showing the rest leaves it alone: only the part is replaced.
     */
    @Test
    fun aPickInsideAWordReplacesTheWholeWordWhereTheFieldStillShowsIt() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("xin chao")
        assertTrue(tap(f, t, 6))
        t.pick("chào")
        assertEquals("xin chào ", f.text)
        assertEquals("", f.after)

        val g = FakeEditor()
        val u = typist(g)
        u.text("ok chao. ")
        assertTrue(tap(g, u, 5))
        assertEquals("chao", u.whole())
        u.pick("chào")
        assertEquals("ok chào. ", g.text)
        assertEquals(". ", g.after)

        val h = FakeEditor()
        val v = typist(h)
        v.text("chao2 ")
        assertTrue(tap(h, v, 2))
        assertEquals(null, v.whole())
        v.pick("chào")
        assertEquals("chào ao2 ", h.text)

        val k = FakeEditor()
        val w = typist(k)
        w.text("xin chao ban")
        assertTrue(tap(k, w, 6))
        k.after = "o ban"  // the app changed the rest meanwhile
        w.pick("chào")
        assertEquals("xin chào o ban", k.text)
    }

    /** What the field shows after "chào" is picked from the strip and `keys` are typed ('<' is Backspace). */
    private fun afterPick(keys: String, before: String = ""): String {
        val f = FakeEditor()
        val t = typist(f)
        t.text(before + "chao")
        t.pick("chào")
        for (c in keys) if (c == '<') t.backspace() else t.text(c.toString())
        return f.text
    }

    /** The space a pick put in gives way to a symbol that belongs to the word: "chào ," was typed. */
    @Test
    fun aSymbolAfterAPickedWordJoinsIt() {
        for (c in ",.;:!?…)]}'’”»%/") assertEquals("chào$c", afterPick("$c"))
        assertEquals("chào, ban", afterPick(", ban"))
        assertEquals("chào...", afterPick("..."))
        assertEquals("chào?!", afterPick("?!"))
        assertEquals("chào's", afterPick("'s"))
        assertEquals("(chào)", afterPick(")", before = "("))
    }

    /** Letters, digits, dashes and opening brackets come after the space, as ever. */
    @Test
    fun whatStartsAWordComesAfterThePicksSpace() {
        assertEquals("chào ban", afterPick("ban"))
        for (c in "2(-&=@“") assertEquals("chào $c", afterPick("$c"))
    }

    /** A straight quote joins the word when it closes one opened on the line; else it opens one. */
    @Test
    fun aStraightQuoteJoinsThePickedWordOnlyToCloseOne() {
        assertEquals("chào \"", afterPick("\""))
        assertEquals("\"chào\"", afterPick("\"", before = "\""))
        assertEquals("\"a\" chào \"", afterPick("\"", before = "\"a\" "))
    }

    /**
     * A Space after a pick makes the space the owner's own: nothing more goes in, and a symbol
     * stays apart from the word. The next Space makes the full stop, as after any word.
     */
    @Test
    fun aSpaceTypedAfterAPickStays() {
        assertEquals("chào ", afterPick(" "))
        assertEquals("chào ,", afterPick(" ,"))
        assertEquals("chào. ", afterPick("  "))
        assertEquals("chào ,", afterPick(",< ,"))  // the symbol taken back, a Space, the symbol
        assertEquals("chào ban ,", afterPick("ban ,"))  // a word typed, with its Space typed too
    }

    /** "vui :)" is an emoticon after a word, not a colon of the word's. */
    @Test
    fun anEmoticonStaysApartFromThePickedWord() {
        for (face in listOf(":)", ":))", ":(", ":'(", ":-)", ":D", ":P", ";)", ":/", ":*", "=))")) {
            assertEquals("chào $face", afterPick(face))
        }
        assertEquals("chào: ban", afterPick(": ban"))
        assertEquals("chào:ban", afterPick(":ban"))
        assertEquals("chào:2", afterPick(":2"))
    }

    /** Before the rest of a line the space stays, after the symbol: "xin chào |ban". */
    @Test
    fun aSymbolAfterAPickInsideALineKeepsTheSpaceAfterIt() {
        fun picked(keys: String): String {
            val f = FakeEditor()
            val t = typist(f)
            t.text("xin chao ban")
            assertTrue(tap(f, t, 6))
            t.pick("chào")
            t.text(keys)
            return f.committed.toString() + f.composing + "|" + f.after
        }
        assertEquals("xin chào, |ban", picked(","))
        assertEquals("xin chào... |ban", picked("..."))
        assertEquals("xin chào, |ban", picked(", "))
        assertEquals("xin chào (|ban", picked("("))
    }

    /** The words before the next one see the symbol, not the space it took. */
    @Test
    fun theNextWordsContextHasTheJoinedSymbol() {
        val f = FakeEditor()
        val t = typist(f)
        t.reset(0)
        t.text("chao")
        t.pick("chào")
        t.text(".")
        assertEquals("chào.", t.before())
        assertEquals(f.text.length, t.cursor())
        assertEquals(listOf("<s>"), t.context())
        t.text(" ")
        assertTrue(t.atSentenceStart())
    }

    /** A symbol of the emoji panel's page joins the word as the key does; an emoji doesn't. */
    @Test
    fun aSymbolFromThePanelJoinsThePickedWord() {
        for ((put, shown) in listOf("…" to "chào…", "👍" to "chào 👍", ":)" to "chào :)")) {
            val f = FakeEditor()
            val t = typist(f)
            t.text("chao")
            t.pick("chào")
            t.insert(put)
            assertEquals(shown, f.text)
        }
    }

    /**
     * A swipe left from Backspace takes the word before the cursor with the spaces after it, one
     * word a swipe, as on the reference: "xin chao ban" leaves "xin chao ", again "xin ".
     */
    @Test
    fun deleteWordTakesTheWordBeforeTheCursor() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("xin chao ban")          // "ban" still in progress
        t.deleteWord()
        assertEquals("xin chao ", f.text)
        assertEquals("", t.shown)
        t.deleteWord()
        assertEquals("xin ", f.text)
        assertEquals(listOf("<s>", "xin"), t.context())
        t.text("chaof ")                 // the typist's copy of the field is still right
        assertEquals("xin chào ", f.text)
        assertEquals(listOf("<s>", "xin", "chào"), t.context())
        t.deleteWord(); t.deleteWord()
        assertEquals("", f.text)
        assertEquals(listOf("<s>"), t.context())
        t.deleteWord()                   // nothing left: nothing happens
        assertEquals("", f.text)
    }

    @Test
    fun deleteWordTakesPunctuationAndEmojiAsAWordAndANewLineAlone() {
        val f = FakeEditor()
        val t = typist(f)
        t.text("ok!! ")
        t.deleteWord()
        assertEquals("ok", f.text)
        t.insert(" 👍🏽❤️")
        t.deleteWord()
        assertEquals("ok ", f.text)
        t.text("vieetj")
        t.enter()
        t.deleteWord()
        assertEquals("ok việt", f.text)
        t.deleteWord()
        assertEquals("ok ", f.text)
        assertEquals(listOf("<s>", "ok"), t.context())
    }

    @Test
    fun aWordsLengthBeforeTheCursor() {
        fun n(s: String) = Typist.wordBefore(s)
        assertEquals(3, n("xin chao ban"))
        assertEquals(4, n("xin chao ban "))
        assertEquals(6, n("được  "))
        assertEquals(2, n("ok!!"))
        assertEquals(1, n("a\n"))
        assertEquals(2, n("a\n  "))   // the spaces after a new line, not the line
        assertEquals("👍🏽❤️".length, n("hi 👍🏽❤️"))
        assertEquals("tiếng".length, n("tiếng"))
        assertEquals(3, n("   "))
        assertEquals(0, n(""))
    }
}
