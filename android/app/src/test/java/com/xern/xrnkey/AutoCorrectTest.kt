package com.xern.xrnkey

import com.xern.xrnkey.engine.Models
import com.xern.xrnkey.engine.PersonalWords
import com.xern.xrnkey.engine.TypingState
import com.xern.xrnkey.ime.StripMaker
import com.xern.xrnkey.ime.Typist
import com.xern.xrnkey.keyboard.Strip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Space and punctuation restoring words typed without marks, with look-back and Revert
 * (android/docs/feature-spec.md, "Auto-correct"), against the small test models.
 */
class AutoCorrectTest {
    private fun <T> typing(field: String = "", correction: Int = Models.CORRECT_FLEXIBLE,
                           tones: Int = Typist.TONES_ALWAYS,
                           body: (Typist, FakeEditor, Models) -> T): T =
        TestModels.test().use { m ->
            m.models.correction = correction
            TypingState().use { s ->
                s.useModels(m.models)
                val f = FakeEditor(field)
                val t = Typist(s, f, m.models).also { it.tonesOnSpace = tones; it.reset() }
                body(t, f, m.models)
            }
        }

    /**
     * A form picked from a held key is the typist's choice: its word ends as shown, though its
     * keys spell a common English word ("ò" goes in as "of", "í" as "is", "á" as "as"). The
     * same keys typed stay English, and the word after it ends by the setting again ("cups",
     * not "cúp").
     */
    @Test
    fun aHeldFormIsKeptThoughItsKeysSpellAnEnglishWord() = typing(tones = Typist.TONES_OFF) { t, f, _ ->
        t.text("ò"); t.text(" ")
        t.text("í"); t.text(",")
        t.text(" of ")
        assertEquals("ò í, of ", f.text)
        t.text("á")
        t.finish()
        t.text(" cups ")
        assertEquals("ò í, of á cups ", f.text)
    }

    /**
     * A word that opens again ends as it did. Backspace right after a Space brings back what was
     * shown before it: "of" showed "ò" until Space made it English, so "ò" comes back and stays.
     * Once that moment has passed, "of" opens as "of", letters that go on as typed ("off"); it
     * stayed closed, since its keys make "ò". A picked "ò" opens as "ò" and stays "ò".
     */
    @Test
    fun aWordOpensAgainOnlyAsItWas() = typing(tones = Typist.TONES_OFF) { t, f, _ ->
        t.text("of ")
        t.backspace()
        assertEquals("ò", f.composing)
        t.text(" ")
        assertEquals("ò ", f.text)
        t.text("of x")
        t.backspace(); t.backspace()
        assertEquals("ò of", f.text)
        assertEquals("of", f.composing)
        t.text(" ò"); t.text(" ")
        t.backspace()
        assertEquals("ò", f.composing)
        t.text(" ")
        assertEquals("ò of ò ", f.text)
    }

    /** With "Non-Vietnamese as typed" off, a held form's word leaves it off for the next. */
    @Test
    fun aHeldFormLeavesTheForeignWordsSettingAsItWas() = typing(tones = Typist.TONES_OFF) { t, f, _ ->
        t.keepForeign = false
        t.text("cups ")
        t.text("ó"); t.text(" ")
        t.text("cups ")
        assertEquals("cúp ó cúp ", f.text)
    }

    /**
     * Chat words and laughs stay as typed on Space: with the phone's models the wrong-word fix
     * made "hehe" "here" and "oke" "one". A slip is still fixed.
     */
    @Test
    fun chatWordsAndLaughsStayAsTyped() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            TypingState().use { s ->
                s.useModels(m.models)
                val f = FakeEditor()
                val t = Typist(s, f, m.models).also { it.reset() }
                t.text("hehe oke hahaha hjhj teh ")
                assertEquals("hehe oke hahaha hjhj the ", f.text)
            }
        }
    }

    /**
     * "hix" (a sob) and "hixhix" end as typed, as Laban Key keeps them, whatever Space does to
     * words typed without marks. The core made them "hĩ" and "hihix" (the second x took the first
     * x's tone back), and "mixmix" "mimix". "hixhix" now shows its keys, so Space takes it as a
     * word typed without marks: neither the fixes nor restoration change it.
     */
    @Test
    fun hixAndHixhixEndAsTyped() {
        for (tones in listOf(Typist.TONES_OFF, Typist.TONES_WHEN_NEEDED, Typist.TONES_ALWAYS)) {
            typing(tones = tones) { t, f, _ ->
                t.text("hixhix")
                assertEquals("hixhix", f.composing)
                t.backspace()
                assertEquals("hixhi", f.composing)
                t.text("x hix mixmix ")
                assertEquals("hixhix hix mixmix ", f.text)
            }
        }
    }

    /** The same with the phone's own models, and "hĩ" where the word before wants it (hậu hĩ). */
    @Test
    fun hixEndsAsTypedWithThePhonesModelsUnlessTheWordBeforeWantsHi() {
        assumeTrue(TestModels.realAvailable)
        TestModels.real().use { m ->
            m.models.correction = Models.CORRECT_FLEXIBLE
            TypingState().use { s ->
                s.useModels(m.models)
                val f = FakeEditor()
                val t = Typist(s, f, m.models).also { it.reset() }
                t.text("hix hixhix mixmix haaju hix ")
                assertEquals("hix hixhix mixmix hậu hĩ ", f.text)
            }
        }
    }

    @Test
    fun spaceRestoresAWordTypedWithoutMarks() = typing { t, f, _ ->
        t.text("khong ")
        assertEquals("không ", f.text)
        t.text("Toi khong biet ")
        assertEquals("không Tôi không biết ", f.text)
    }

    @Test
    fun backspaceRightAfterPutsBackWhatWasTyped() = typing { t, f, _ ->
        t.text("khong ")
        t.backspace()
        // The restoration and the space go, and the word is open again as typed (Laban Key's
        // "teh␣⌫" is "teh"); it used to come back as "khong " with its space.
        assertEquals("khong", f.text)
        assertEquals("khong", f.composing)
        t.text(" ")
        assertEquals("khong ", f.text)  // the next Space keeps it as typed
        t.backspace()
        assertEquals("khong", f.text)  // then Backspace opens it again, still kept as typed
        assertEquals("khong", f.composing)
        t.text(" ")
        assertEquals("khong ", f.text)
    }

    /**
     * The part of a word before the cursor, opened by a tap there, ends as typed: Space splits
     * the word and restores nothing, since the rest of it is after the cursor. At the word's end,
     * Space restores it as usual.
     */
    @Test
    fun aWordOpenedInsideEndsAsTyped() = typing(field = "khong") { t, f, _ ->
        f.after = "x"
        t.reset()
        assertTrue(t.reopenBefore(f.textAfter(1)))
        t.text(" ")
        assertEquals("khong x", f.text)
        f.after = ""
        t.backspace()
        assertEquals("khong", f.composing)
        t.text(" ")
        assertEquals("không ", f.text)
    }

    /**
     * Chat's spellings stay as typed, marks and all, as on Laban Key: "đơu" (đâu), "zậy" (vậy),
     * "kái" (cái), "ngèo" (nghèo) fell back to their keys, as English words do, once the
     * spelling went outside quốc ngữ.
     */
    @Test
    fun chatSpellingsKeepTheirMarks() = typing(tones = Typist.TONES_OFF) { t, f, _ ->
        t.text("ddowu zaayj dzaayj kais ngeof ")
        assertEquals("đơu zậy dzậy kái ngèo ", f.text)
    }

    /**
     * A word whose marks Space took away (its keys are English: "wá" ends "was") comes back as
     * shown with Backspace right after, open to go on with, and the next Space keeps it. After
     * punctuation, Backspace puts the word back as shown, the punctuation kept.
     */
    @Test
    fun backspaceAfterSpaceBringsBackTheMarks() = TestModels.test().use { m ->
        TypingState().use { s ->
            s.useModels(m.models)
            s.setOption(TypingState.OPT_W_SHORTCUT, false)
            val f = FakeEditor()
            val t = Typist(s, f, m.models).also { it.tonesOnSpace = Typist.TONES_OFF; it.reset() }
            t.text("was ")
            assertEquals("was ", f.text)
            t.backspace()
            assertEquals("wá", f.composing)
            assertEquals("wá", f.text)
            t.text(" ")
            assertEquals("wá ", f.text)
            // After a Vietnamese word the same keys are chat's "wá" (quá) from the start.
            t.text("it was,")
            assertEquals("wá it was,", f.text)
            t.backspace()
            assertEquals("wá it wá,", f.text)
        }
    }

    /**
     * The English keyboard: no marks, English fixes only. Words typed without their apostrophe
     * get it back, "i" is "I", and a Vietnamese word typed there is left alone or read as
     * English, never accented.
     */
    @Test
    fun theEnglishKeyboardFixesEnglishOnly() = TestModels.test().use { m ->
        Models(null, m.en).use { en ->
            TypingState(TypingState.PLAIN).use { s ->
                s.useModels(en)
                val f = FakeEditor()
                val t = Typist(s, f, en).also { it.english = true; it.reset() }
                t.text("i dont think im ok, Dont vieetj ")
                assertEquals("I don't think I'm ok, Don't vieetj ", f.text)
                t.backspace()
                assertEquals("vieetj", f.composing)
            }
        }
    }

    /** A field on the English keyboard, with the owner's [words]. */
    private fun english(m: TestModels.Opened, words: PersonalWords?, learnHere: Boolean = true, body: (Typist, FakeEditor) -> Unit) =
        Models(null, m.en).use { en ->
            TypingState(TypingState.PLAIN).use { s ->
                s.useModels(en)
                val f = FakeEditor()
                body(Typist(s, f, en).also { it.english = true; it.personal = words; it.learnHere = learnHere; it.reset() }, f)
            }
        }

    /**
     * One Backspace after a fix, and Space, teaches the English keyboard the word as it does the
     * Vietnamese one: it was fixed again every time, a common typo ("teh"), a missing apostrophe
     * ("dont") or "i". The next field, a restart and years of the monthly fade change nothing;
     * the word stays in the settings' list, and removing it there has it fixed again.
     */
    @Test
    fun anEnglishFixTakenBackOnceIsNotMadeAgain() = TestModels.test().use { m ->
        val file = java.io.File.createTempFile("personal", ".tsv").also { it.deleteOnExit() }
        PersonalWords().use { words ->
            for ((typed, fixed) in listOf("teh" to "the", "dont" to "don't", "i" to "I")) {
                english(m, words) { t, f ->
                    t.text("$typed ")
                    assertEquals("$fixed ", f.text)
                    t.backspace()
                    t.text(" $typed ")
                    assertEquals("$typed $typed ", f.text)
                    t.enter()
                }
                english(m, words) { t, f ->
                    t.text(typed)
                    assertEquals(null, t.preview())  // nor does the strip say Space will
                    t.text(" im ")
                    assertEquals("$typed I'm ", f.text)  // the others are fixed as ever
                    t.enter()
                    t.text(typed)
                    t.enter()
                    assertEquals("$typed I'm \n$typed\n", f.text)
                }
            }
            repeat(60) { words.decay(0.9) }
            assertTrue(words.save(file))
        }
        PersonalWords().use { words ->
            words.load(file)
            english(m, words) { t, f ->
                t.text("teh dont i ")
                assertEquals("teh dont i ", f.text)
            }
            assertEquals(setOf("teh", "dont", "i"), words.words().map { it.first }.toSet())
            words.forget("teh")
            english(m, words) { t, f ->
                t.text("teh dont ")
                assertEquals("the dont ", f.text)
            }
        }
    }

    /**
     * Only a fix taken back stops it: words of Vietnamese chat typed often ("im", quiet) don't stop
     * "I'm" on the English keyboard. And where nothing is learned, no refusal is kept either.
     */
    @Test
    fun wordsTypedOftenDontStopTheEnglishKeyboardsFixes() = TestModels.test().use { m ->
        PersonalWords().use { words ->
            repeat(9) { words.learn("<s>", "im") }
            english(m, words) { t, f ->
                t.text("im ")
                assertEquals("I'm ", f.text)
            }
            english(m, words, learnHere = false) { t, f ->
                t.text("teh ")
                t.backspace()
                t.text(" ")
                assertEquals("teh ", f.text)
            }
            assertEquals(listOf("im"), words.words().map { it.first })
            english(m, words) { t, f ->
                t.text("teh ")
                assertEquals("the ", f.text)
            }
        }
    }

    @Test
    fun backspaceAfterPunctuationKeepsThePunctuation() = typing { t, f, _ ->
        t.text("khong,")
        assertEquals("không,", f.text)
        t.backspace()
        assertEquals("khong,", f.text)
    }

    @Test
    fun aLaterWordFixesAnEarlierOneAndBackspaceUndoesThat() = typing { t, f, _ ->
        t.text("co ")
        assertEquals("có ", f.text)
        t.text("gang ")
        assertEquals("cố gắng ", f.text)
        t.backspace()
        assertEquals("có gang", f.text)  // as it was before that Space, the word open again
        assertEquals("gang", f.composing)
    }

    @Test
    fun lookBackLeavesAloneTextThisKeyboardDidNotWrite() = typing { t, f, _ ->
        t.text("co ")
        f.committed.insert(0, "x")  // the app changed the field meanwhile ...
        f.committed.setLength(f.committed.length - 1)
        f.committed.append("! ")  // ... "có " is now "xcó! "
        t.text("gang ")
        assertEquals("xcó! gắng ", f.text)
    }

    @Test
    fun theSentenceEndPicksTheReadingThatEndsIt() {
        typing("Bạn ") { t, f, _ ->
            t.text("kha nhe ")
            assertEquals("Bạn khá nhẹ ", f.text)
        }
        typing("Bạn ") { t, f, _ ->
            t.text("kha nhe.")
            assertEquals("Bạn khá nhé.", f.text)
        }
        typing("Bạn ") { t, f, _ ->
            t.text("kha nhe")
            t.enter()
            assertEquals("Bạn khá nhé\n", f.text)
        }
    }

    @Test
    fun wordsTypedWithMarksAndEnglishStayAsTheCoreGivesThem() = typing { t, f, _ ->
        t.text("dduowcj ")
        assertEquals("được ", f.text)
        t.text("we can chat ")
        assertEquals("được we can chat ", f.text)
    }

    @Test
    fun aSlipToANeighbouringKeyIsFixed() = typing("Tôi ") { t, f, _ ->
        t.text("khonh ")
        assertEquals("Tôi không ", f.text)
    }

    @Test
    fun twoSpacesAfterAWordGiveAFullStop() = typing { t, f, _ ->
        t.text("khong  ")
        assertEquals("không. ", f.text)
        t.text("  ")
        assertEquals("không.   ", f.text)  // only right after a word
    }

    @Test
    fun anAddressFieldGetsNoAutoCorrect() = typing { t, f, _ ->
        t.autoCorrect = false
        t.text("khong  ")
        assertEquals("khong  ", f.text)
    }

    @Test
    fun theStripCentreIsWhatSpaceCommits() = typing { t, f, m ->
        val strip = StripMaker(m)
        t.text("co ")
        t.text("gang")
        val shown = strip.make(t) as Strip.Candidates
        assertEquals("gắng", shown.centre)
        t.text(" ")
        assertEquals("cố gắng ", f.text)
    }
}
