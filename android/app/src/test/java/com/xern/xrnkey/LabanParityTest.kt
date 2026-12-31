package com.xern.xrnkey

import com.xern.xrnkey.engine.PersonalWords
import com.xern.xrnkey.engine.TypingState
import com.xern.xrnkey.ime.StripMaker
import com.xern.xrnkey.ime.Touch
import com.xern.xrnkey.ime.Typist
import com.xern.xrnkey.keyboard.Strip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Laban Key's behaviour, measured on the owner's phone (Laban 26.09.01, set up as the owner
 * uses it: auto-correct Flexible, non-Vietnamese words without marks, full Telex), each entry
 * typed with real key taps and a space: what xrnkey does by default. Laban never adds tones on
 * Space; the accented reading waits in the strip.
 */
class LabanParityTest {
    private fun typed(text: String, opened: TestModels.Opened, setup: Typist.() -> Unit = {}): String =
        typed(text, opened, false, setup)

    /** With [simple] Telex, as the owner has it, a w alone stays a w. */
    private fun typed(text: String, opened: TestModels.Opened, simple: Boolean, setup: Typist.() -> Unit = {}): String {
        TypingState().use { s ->
            s.useModels(opened.models)
            if (simple) s.setOption(TypingState.OPT_W_SHORTCUT, false)
            val f = FakeEditor()
            val t = Typist(s, f, opened.models).also { it.setup(); it.reset() }
            t.text("$text ")
            return f.text
        }
    }

    /** The rows that come out the same with any model: kept as typed, or Telex's own. */
    private val asTyped = listOf(
        "ong", "ban", "chao", "toi", "ma", "co", "nha", "khong", "duoc", "nguoi", "viet", "nhieu",
        "truong", "thuong", "chuyen", "cung", "hello", "meeting", "ok", "file", "free", "good",
        "love", "email", "thanks", "deadline", "google", "toi khong biet", "cam on ban",
        "hom nay troi dep lam", "meeting luc ba gio", "gui file cho anh", "ok nhe", "con ong",
    )

    @Test
    fun spaceKeepsWhatWasTyped() = TestModels.test().use { m ->
        for (w in asTyped) assertEquals(w, "$w ", typed(w, m))
        // Telex marks typed by the owner are applied, as in Laban.
        assertEquals("tiếng việt ", typed("tieengs vieejt", m))
        // A word wrong in both languages, with one clear fix.
        assertEquals("the ", typed("teh", m))
        assertEquals("The ", typed("Teh", m))
    }

    @Test
    fun theWholeTableWithTheRealModels() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for (w in asTyped) assertEquals(w, "$w ", typed(w, m))
            assertEquals("tiếng việt ", typed("tieengs vieejt", m))
            assertEquals("the ", typed("teh", m))
            // Laban keeps "helo" too: help, held and hello are all one edit away.
            assertEquals("helo ", typed("helo", m))
            // Laban's Telex turns these into "tét", "cofee", "sổ", "sê" and "sory". xrnkey keeps
            // the English words it knows as they were typed: deliberately better ("test" was
            // "tét" on 0.3.1 too, from restoring every word).
            assertEquals("coffee ", typed("coffee", m))
            assertEquals("door ", typed("door", m))
            assertEquals("see ", typed("see", m))
            assertEquals("sorry ", typed("sorry", m))
            assertEquals("test ", typed("test", m))
        }
    }

    /**
     * Laban keeps chat abbreviations, letters with no vowel and contractions typed without the
     * apostrophe as they were typed; xrnkey's English typo fix used to turn "thx" into "the",
     * "fff" into "off", "strs" into "stars", "youre" into "your", "theyre" into "there" and
     * "isnt" into "isn". They stay as typed, as on Laban, rather than gaining an apostrophe:
     * "cant", "wont", "ill" and "well" are words too, so the apostrophe could not be added
     * everywhere, and adding it to some would be a surprise.
     */
    private val chat = listOf("thx", "fff", "strs", "pls", "youre", "theyre", "isnt", "dont", "didnt", "weve", "rofl")

    @Test
    fun spaceKeepsChatAndContractionsAsTyped() {
        TestModels.test().use { m -> for (w in chat) assertEquals(w, "$w ", typed(w, m)) }
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for (w in chat) assertEquals(w, "$w ", typed(w, m))
            assertEquals("the ", typed("teh", m))  // a slip in a word is still fixed
        }
    }

    /**
     * Vietnamese chat written as initials and a syllable: "bnhieu" (bao nhiêu), "qtam" and "wtam"
     * (quan tâm). Laban keeps them; the real models read the first letter as a slip and made
     * them "nhiều" and "tâm".
     */
    @Test
    fun spaceKeepsVietnameseChatAbbreviationsAsTyped() {
        val abbreviations = listOf("bnhieu", "qtam", "wtam")
        TestModels.test().use { m -> for (w in abbreviations) assertEquals(w, "$w ", typed(w, m)) }
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for (w in abbreviations) assertEquals(w, "$w ", typed(w, m))
            assertEquals("Bnhieu ", typed("Bnhieu", m))
            assertEquals("nhiều ", typed("nhieeuf", m))  // the word itself, typed with its marks
        }
    }

    /** Laban: a digit stops Telex for its word ("tooi2" stays); it used to end as "tôi2". */
    @Test
    fun aDigitKeepsTheWordAsTyped() = TestModels.test().use { m ->
        assertEquals("tooi2 ", typed("tooi2", m))
        assertEquals("tieeng1 ", typed("tieeng1", m))
        assertEquals("abc123 ", typed("abc123", m))
        assertEquals("2tiếng ", typed("2tieengs", m))  // a digit before the word is text of its own
    }

    /** Laban: two spaces after a number give ". ", as after a word; xrnkey used to keep "1  ". */
    @Test
    fun twoSpacesAfterANumberGiveAFullStop() = TestModels.test().use { m ->
        assertEquals("1. ", typed("1 ", m))
        assertEquals("Lúc 10. ", typed("Lusc 10 ", m))
        assertEquals("1 2 ", typed("1 2", m))
    }

    /** Laban: "teh␣⌫" takes the fix and the space back, and the word is open as typed. */
    @Test
    fun backspaceAfterASpaceFixOpensTheWordAgain() = TestModels.test().use { m ->
        TypingState().use { s ->
            s.useModels(m.models)
            val f = FakeEditor("ok ")
            val t = Typist(s, f, m.models).also { it.reset() }
            t.text("teh ")
            assertEquals("ok the ", f.text)
            t.backspace()
            assertEquals("ok teh", f.text)
            assertEquals("teh", f.composing)
            t.backspace()
            assertEquals("ok te", f.text)  // the word in progress loses a letter
            t.text("h ")
            assertEquals("ok the ", f.text)  // typed again, it is fixed again
            t.backspace()
            t.text(" ")
            assertEquals("ok teh ", f.text)  // Space after the undo keeps what was typed
        }
    }

    @Test
    fun onlyWhenNeededTonesTheWordsThatArentWordsAsTheyStand() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            val needed: Typist.() -> Unit = { tonesOnSpace = Typist.TONES_WHEN_NEEDED }
            for (w in listOf("ong", "ban", "chao", "ma", "co", "nha", "cung", "toi", "meeting", "file", "ok")) {
                assertEquals(w, "$w ", typed(w, m, needed))
            }
            assertEquals("không ", typed("khong", m, needed))
            assertEquals("được ", typed("duoc", m, needed))
            assertEquals("người ", typed("nguoi", m, needed))
            assertEquals("việt ", typed("viet", m, needed))
            // No look-back: an earlier word stays as it was committed.
            assertEquals("con ong ", typed("con ong", m, needed))
        }
    }

    @Test
    fun alwaysIsTheOldBehaviour() = TestModels.test().use { m ->
        assertEquals("tôi không biết ", typed("toi khong biet", m) { tonesOnSpace = Typist.TONES_ALWAYS })
    }

    @Test
    fun theMiddleSlotIsBoldOnlyWhenSpaceCommitsIt() = TestModels.test().use { m ->
        TypingState().use { s ->
            s.useModels(m.models)
            val t = Typist(s, FakeEditor(), m.models).also { it.reset() }
            val strip = StripMaker(m.models)
            t.text("khong")
            val off = strip.make(t) as Strip.Candidates
            // The reading, for a tap: alone, or with the word that nearly always follows it at a
            // sentence's start in the test text ("Không được").
            assertTrue(off.centre == "không" || off.centre!!.startsWith("không "))
            assertFalse(off.bold)  // Space keeps "khong"
            t.tonesOnSpace = Typist.TONES_ALWAYS
            val always = strip.make(t) as Strip.Candidates
            assertEquals("không", always.centre)
            assertTrue(always.bold)
        }
    }

    @Test
    fun thePhraseSlotAccentsTheWholeRunAndBackspaceUndoesIt() = TestModels.test().use { m ->
        TypingState().use { s ->
            s.useModels(m.models)
            val f = FakeEditor()
            val t = Typist(s, f, m.models).also { it.reset() }
            val strip = StripMaker(m.models)
            t.text("toi khong biet")
            val shown = strip.make(t) as Strip.Candidates
            assertEquals("tôi không biết", shown.left)
            val pick = strip.pick(0)!!
            t.pickPhrase(pick.phrase!!)
            assertEquals("tôi không biết ", f.text)
            t.backspace()
            assertEquals("toi khong biet ", f.text)
            // A symbol after a picked phrase joins its last word, as after a picked word.
            val h = FakeEditor()
            val v = Typist(s, h, m.models).also { it.reset() }
            v.text("toi khong biet")
            strip.make(v)
            v.pickPhrase(strip.pick(0)!!.phrase!!)
            v.text("!")
            assertEquals("tôi không biết!", h.text)
            // One word is not a run: no phrase.
            val g = FakeEditor()
            val u = Typist(s, g, m.models).also { it.reset() }
            u.text("khong")
            assertEquals(null, u.phrase())
        }
    }

    /** Types `keys` ('<' is Backspace) with Laban's settings; what the field shows after each. */
    private fun shows(keys: String, m: TestModels.Opened, before: String = ""): List<String> = TypingState().use { s ->
        s.useModels(m.models)
        s.setOption(TypingState.OPT_W_SHORTCUT, false)
        val f = FakeEditor(before)
        val t = Typist(s, f, m.models).also { it.reset() }
        keys.map { c ->
            if (c == '<') t.backspace() else t.text(c.toString())
            f.text
        }
    }

    /**
     * A wrong letter leaves the word its marks, and Backspace and the right one are enough, as on
     * Laban Key: "đợ" and a y went back to "ddowjy", and stayed letters after Backspace, so the
     * whole word had to be deleted and typed again.
     */
    @Test
    fun aWrongLetterLeavesTheWordItsMarks() = TestModels.test().use { m ->
        assertEquals("đợy", shows("ddowjy", m).last())
        assertEquals("đợt", shows("ddowjy<t", m).last())
        assertEquals("đợt ", shows("ddowjy<t ", m).last())
        assertEquals("việt", shows("vieejy<t", m).last())
        // Space leaves it so, and Backspace opens it again to be put right.
        assertEquals("đợy ", shows("ddowjy ", m).last())
        assertEquals("đợt ", shows("ddowjy <<t ", m).last())
        assertEquals("text", shows("text", m).last())
        assertEquals("tex", shows("text<", m).last())
    }

    /** Any word before the cursor opens again and is changed in place, English ones too. */
    @Test
    fun anyWordOpensAgainToBeChanged() = TestModels.test().use { m ->
        assertEquals("tests ", shows("test <s ", m).last())
        assertEquals("the tes", shows("the test a<<<", m).last())
        assertEquals("off ", shows("of x<<f ", m).last())
        assertEquals("tói ", shows("test <<<ois ", m).last())
    }

    /** A word opened again and left as it is stays, though Space would fix it typed anew. */
    @Test
    fun aWordOpenedAgainIsNotFixed() = TestModels.test().use { m ->
        assertEquals("the ", shows("teh ", m).last())
        assertEquals("teh ", shows(" ", m, before = "teh").last())
        TypingState().use { s ->
            s.useModels(m.models)
            val f = FakeEditor("teh")
            val t = Typist(s, f, m.models).also { it.reset() }
            assertTrue(t.reopenBefore(""))
            assertEquals("teh", f.composing)
            t.text(" ")
            assertEquals("teh ", f.text)
        }
    }

    /** One Backspace after a fix teaches the word: it is never fixed again. */
    @Test
    fun aFixTakenBackOnceIsNotMadeAgain() = TestModels.test().use { m ->
        PersonalWords().use { words ->
            m.models.user = words
            TypingState().use { s ->
                s.useModels(m.models)
                val f = FakeEditor()
                val t = Typist(s, f, m.models).also { it.reset(); it.personal = words }
                t.text("tooi khpng ")
                assertEquals("tôi không ", f.text)
                t.backspace()
                t.text(" ")
                assertEquals("tôi khpng ", f.text)
                t.enter()
                t.text("tooi khpng ")
                assertEquals("tôi khpng \ntôi khpng ", f.text)
            }
            m.models.user = null
        }
    }

    /** `typed` fixed once, taken back and kept, then `later`, then typed again: what the field shows. */
    private fun takenBack(typed: String, fixed: String, later: (PersonalWords) -> Unit = {}): String = TestModels.test().use { m ->
        PersonalWords().use { words ->
            m.models.user = words
            TypingState().use { s ->
                s.useModels(m.models)
                val f = FakeEditor()
                val t = Typist(s, f, m.models).also { it.reset(); it.personal = words }
                t.text("$typed ")
                assertEquals("$fixed ", f.text)
                t.backspace()
                t.text(" ")
                t.enter()
                later(words)
                t.text("$typed ")
                f.text
            }.also { m.models.user = null }
        }
    }

    /** The same for the commonest English typos, fixed whatever has been typed: "teh" came back every time. */
    @Test
    fun aCommonTyposFixTakenBackIsNotMadeAgain() = assertEquals("teh \nteh ", takenBack("teh", "the"))

    /**
     * And for good: a month's fade took a word typed twice under the two uses that make it the
     * owner's, and its fix was back.
     */
    @Test
    fun aFixTakenBackStaysAwayAfterTheFade() =
        assertEquals("tôi khpng \ntôi khpng ", takenBack("tooi khpng", "tôi không") { it.decay(0.9) })

    /** Loanwords every chat has, also those whose keys spell a rare syllable: "momo" was "môm". */
    @Test
    fun spaceKeepsModernLoanwords() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for (w in listOf("wifi", "momo", "manga", "messenger", "buffet", "matcha", "canva", "otp", "visa", "checkin", "kpop")) {
                assertEquals(w, "tôi có $w ", shows("$w ", m, before = "tôi có ").last())
            }
            for ((keys, word) in listOf("gif" to "gì", "teen" to "tên", "moms" to "móm", "aa" to "â", "zoo" to "zô")) {
                assertEquals(keys, "$word ", shows("$keys ", m).last())
            }
        }
    }

    /**
     * A name is left alone: a capital in mid-sentence is the owner's own ("Minsu" was "Mini"). At a
     * sentence's start the keyboard wrote it, and a slip there is fixed as anywhere.
     */
    @Test
    fun spaceLeavesNames() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for (w in listOf("Minsu", "Jinah", "Melbourme", "Sakurai")) {
                assertEquals(w, "gặp $w ", shows("$w ", m, before = "gặp ").last())
            }
            assertEquals("Meeting ", shows("Meetimg ", m).last())
            assertEquals("the meeting ", shows("meetimg ", m, before = "the ").last())
            assertEquals("tôi Không ", shows("Khpng ", m, before = "tôi ").last())  // no name
        }
    }

    /** The strip puts a slip right with one tap, also where Space leaves the word. */
    @Test
    fun theStripOffersWhatASlipMayBe() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            TypingState().use { s ->
                s.useModels(m.models)
                s.setOption(TypingState.OPT_W_SHORTCUT, false)
                val f = FakeEditor("cho tôi ")
                val t = Typist(s, f, m.models).also { it.reset() }
                "nuwownj".forEachIndexed { i, c -> t.text(c.toString(), Touch(if (i == 0) 0.45f else 0f, 0f, 1.4f)) }
                assertEquals("nượn", f.composing)
                val rare = StripMaker(m.models).make(t) as Strip.Candidates
                assertEquals("mượn", rare.centre)
                assertFalse(rare.bold)  // Space keeps "nượn"
                t.pick(rare.centre!!)
                assertEquals("cho tôi mượn ", f.text)
                t.text("ddowjy")
                val slip = StripMaker(m.models).make(t) as Strip.Candidates
                assertEquals("đợt", slip.centre)
                assertTrue(slip.bold)  // Space takes it
            }
        }
    }

    /** "ddc" and "ddt" are the English model's too (DDC, DDT): they must still end as the đ they show. */
    @Test
    fun abbreviationsKeepTheirBar() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for ((keys, want) in listOf("ddc" to "đc", "ddt" to "đt", "ddg" to "đg", "ddh" to "đh", "ddd" to "dd")) {
                assertEquals(keys, "$want ", typed(keys, m))
            }
        }
    }

    /** Words chat has and no dictionary does, as Laban Key keeps them. */
    private val chatWords = listOf(
        "sddt" to "sđt", "gdd" to "gđ", "hdd" to "hđ",
        "ngta" to "ngta", "trmuas" to "trmúa", "bmej" to "bmẹ", "nhmaf" to "nhmà", "zaayj" to "zậy",
        "asap" to "asap", "sus" to "sus", "homie" to "homie", "ghosted" to "ghosted", "finna" to "finna",
        "randoms" to "randoms", "ngta nois" to "ngta nói", "ddepj was" to "đẹp wá", "it was" to "it was",
        "nay ddi ddc ko" to "nay đi đc ko", "thawngf nayf sus lawms" to "thằng này sus lắm", "haauj hix" to "hậu hĩ",
    )

    @Test
    fun chatWordsEndAsTyped() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            for ((keys, want) in chatWords) assertEquals(keys, "$want ", typed(keys, m, true))
        }
    }

    @Test
    fun abbreviationsTakeTheirBarWithAnyModel() = TestModels.test().use { m ->
        for (keys in listOf("ddc", "ddt", "sddt", "gdd", "hdd")) {
            assertEquals(keys, keys.replace("dd", "đ") + " ", typed(keys, m))
        }
    }
}
