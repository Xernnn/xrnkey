package com.xern.xrnkey.ime

import com.xern.xrnkey.engine.KeyResult
import com.xern.xrnkey.engine.Models
import com.xern.xrnkey.engine.PersonalWords
import com.xern.xrnkey.engine.Shortcuts
import com.xern.xrnkey.engine.TypoFix
import com.xern.xrnkey.engine.TypingState
import java.text.BreakIterator

/**
 * What the keyboard does to the text field, as InputConnection does it: the word in progress
 * is composing text, a commit replaces it.
 */
interface Editor {
    /** Show `text` as the word in progress ("" clears it). */
    fun setComposing(text: String)

    /**
     * Show `text` as the text in progress with the part `focus` marked, as the phrase being
     * changed of a Japanese conversion is (by default, unmarked).
     */
    fun setComposing(text: String, focus: IntRange) = setComposing(text)

    /** Put `text` in the field, in place of the word in progress if there is one. */
    fun commit(text: String)

    /**
     * `text`, right before the cursor, is the word in progress from here on. A field need show
     * nothing of it until the word changes.
     */
    fun adopt(text: String) {
        deleteBefore(text.codePointCount(0, text.length))
        setComposing(text)
    }

    /** Keep the word in progress as it stands, ending it. */
    fun finishComposing()

    /**
     * Backspace with no word in progress. `last` is the character right before the cursor as
     * the typist has it ("" when it doesn't know): it goes through the field's connection when
     * the field shows it there and nothing is selected, in order with the edits after it;
     * otherwise the Backspace key goes to the field (a selection, an empty field). Returns
     * whether `last` went.
     */
    fun backspace(last: String): Boolean

    /** Delete `codePoints` characters right before the cursor (no word in progress). */
    fun deleteBefore(codePoints: Int)

    /**
     * The field's Enter: a new line, or its action (send, search ...). True when a new line went
     * in at the cursor with this edit; false for an action, or a key the field applies later.
     */
    fun enter(): Boolean

    /** Up to `n` characters before the cursor ("" when the field doesn't say). */
    fun textBefore(n: Int): String

    /** Up to `n` characters after the cursor ("" when the field doesn't say). */
    fun textAfter(n: Int): String

    /** Delete `codePoints` characters right after the cursor. */
    fun deleteAfter(codePoints: Int)
}

/**
 * Turns the keyboard's keys into edits through the shared core.
 *
 * A word typed with Telex marks ("dduowcj") is composed by the core and committed as it ends.
 * A word typed without marks ("khong") is restored when Space or punctuation ends it
 * (android/docs/feature-spec.md, "Auto-correct"): its keys and those of the last two such words
 * are decoded together (look-back), so the earlier words may change too ("co gang" becomes
 * "cố gắng"), but only where the field still shows what this keyboard wrote. Backspace right
 * after puts back what was there. In password fields every key goes in as typed. No Android
 * types here, so the tests drive it with a fake editor.
 */
class Typist(
    private val state: TypingState?,
    private val editor: Editor,
    private val models: Models? = null,
) : Input {
    /** Password and similar fields: no Telex, no composing. */
    var raw = false

    /** Restore words typed without marks when they end (off in URL and email fields). */
    var autoCorrect = true

    /** Two spaces after a word give ". " (only where auto-correct is on). */
    var doubleSpace = true

    /**
     * The English keyboard: words typed without their apostrophe get it back ("dont" is "don't",
     * "im" is "I'm"), and "i" alone is "I", as English keyboards do.
     */
    var english = false

    /**
     * What Space and punctuation do to a word typed without marks. [TONES_OFF] keeps it as it
     * was typed, as Laban Key does: the accented reading is in the strip for a tap.
     * [TONES_WHEN_NEEDED] adds the tones only to a word that isn't one as it stands ("khong",
     * "duoc"; never "ong", "ban", or an English word). [TONES_ALWAYS] restores every word,
     * and may rewrite the two before it (look-back).
     */
    var tonesOnSpace = TONES_OFF

    /**
     * Auto-correct of words wrong in both languages ("teh" -> "the", "khpng" -> "không"): 0 off,
     * 1 flexible (a confident fix only), 2 strong (a likelier fix will do).
     */
    var correctWrong = 1

    /**
     * Where the owner's taps land on each letter, learned from the words that end as typed
     * (null: nothing learned here). Set only where the personal words are learned.
     */
    var touchSpots: TouchSpots? = null

    /**
     * A word that isn't Vietnamese, or is a common English word, ends as typed (the core's
     * auto-restore, the settings' "Non-Vietnamese as typed"), except a word holding a form
     * picked from a held key ([held]).
     */
    var keepForeign = true
        set(value) {
            field = value
            applyKeepForeign()
        }

    /**
     * The word in progress holds a form picked from a held key. Its marks were chosen, so it
     * ends as shown, never as its keys: "ò" goes in as "of" and stays "ò".
     */
    private var held = false

    /**
     * [held] only until the next letter: a word opened again ends as shown while it is as it was,
     * and by the setting once it changes ("test␣⌫" is "tét", and an s makes "tests").
     */
    private var heldUntilKey = false

    private fun applyKeepForeign() {
        state?.setOption(TypingState.OPT_AUTO_RESTORE, keepForeign && !held)
    }

    /** The words of this sentence committed as typed without marks since the last pause. */
    private val plain = ArrayList<String>()

    /**
     * Where the words typed are learned (null: nowhere). Only settled words are: a word is
     * learned once look-back can no longer change it, with the word before it. Never in
     * password or address fields, nor those that ask for it ([learnHere]), never from pasted text.
     */
    var personal: PersonalWords? = null

    /** This field may be learned from ([XrnkeyService.isUnlearned] says which may not). */
    var learnHere = true

    /** Abbreviations that expand when their word ends (null: none). */
    var shortcuts: Shortcuts? = null

    /** Committed text whose words are not learned yet, and the word before it. */
    private val pending = StringBuilder()
    private var pendingPrev: String? = "<s>"

    private var composing = ""
        set(value) {
            field = value
            // The word ended (or went): the next one ends by the setting again.
            if (value.isEmpty() && held) {
                held = false
                heldUntilKey = false
                applyKeepForeign()
            }
            if (value.isEmpty()) {
                inside = false
                opened = null
                rest = ""
                touches.clear()
                touchKeys = ""
                states.clear()
            } else if (states.lastOrNull() != value) {
                states += value
            }
        }

    /** What the field has shown for the word in progress, key by key, for [resume]. */
    private val states = ArrayList<String>()

    /**
     * Where each key of the word in progress was touched, one per key of [touchKeys] (null: not
     * a tap on the touch keyboard). They follow [keys]: Backspace takes the touches of the keys
     * it takes, a word opened again has none, and one Backspace opened after a fix has its own back.
     */
    private val touches = ArrayList<Touch?>()
    private var touchKeys = ""

    /** The key height and the spots the models were last given (for the typo fixes). */
    private var keyHeight = 0f
    private var spotsGiven: TouchSpots? = null
    private var spotsVersion = -1

    /** The last typo fix worked out, for the same keys, touches and words before. */
    private var fixFor: String? = null
    private var fixMade: TypoFix? = null

    /** The last list of what the word may be ([typoList]), for the same. */
    private var listFor: String? = null
    private var listMade: List<String> = emptyList()

    /**
     * The word in progress is the part before the cursor of a word the cursor was put inside
     * ([reopenBefore]): Space and Enter end it as typed, never fixed or restored, since the
     * rest of the word is after it.
     */
    private var inside = false

    /**
     * The rest of that word, after the cursor ("ao" of "ch|ao"), as the field showed it when the
     * word opened ("" when not known): with the word in progress, the whole word, which the strip
     * offers fixes of and a pick replaces.
     */
    private var rest = ""

    /** What was committed lately, for the words before the next one. */
    private val tail = StringBuilder()

    /** Whether [tail] reaches back to the field's start (nothing before it was cut off). */
    private var wholeField = true

    /** Where in the field [tail] starts, as a UTF-16 index (-1: not known). */
    private var anchor = -1

    /** A word restoration may still change: its keys, what the field shows, what followed. */
    private data class RunWord(val typed: String, val shown: String, val sep: String)

    /** The words restored since the last pause, oldest first; look-back may rewrite them. */
    private val run = ArrayList<RunWord>()

    /**
     * What the last restoration changed, for Backspace right after it: `after` goes, `before`
     * comes back. After a Space, `reopen` holds the keys of the word Space changed: Backspace
     * takes the change and the space back and opens the word again, as typed.
     */
    private data class Undo(
        val before: String,
        val after: String,
        val reopen: String? = null,
        val touches: List<Touch?>? = null,
        val typo: Boolean = false,
    )
    private var undo: Undo? = null

    /**
     * The keys of a word Backspace opened again after Space changed it: Space keeps it as typed,
     * until the word changes.
     */
    private var refused: String? = null

    /**
     * The keys of a word whose typo fix Backspace took back: when Space then keeps it, it is one of
     * the owner's words from then on, and never fixed again ([learnRefused]).
     */
    private var refusedFix: String? = null

    /**
     * The keys of the last word Space kept as typed after Backspace refused its change: opened
     * again, it is still kept ("khong␣⌫␣⌫␣" stays "khong").
     */
    private var kept: String? = null

    /**
     * The keys of a word opened again after it was left as it stands ([reopenBefore]): its typos
     * are not fixed, as in LatinIME, until it changes.
     */
    private var opened: String? = null

    /**
     * The word in progress is one Backspace opened again, or the part before the cursor of a
     * word: Space and Enter keep it as typed.
     */
    private fun keptAsTyped(): Boolean = inside || refused != null && refused == keys()

    /**
     * The space right before the cursor, when the last thing done put it there: the owner's own
     * after a word (a second one makes the full stop), or the keyboard's, which goes in with a word
     * picked from the strip and gives way to a symbol that belongs to the word ([joinSymbol]).
     */
    private enum class Gap {
        NONE,

        /** A Space typed after a word. */
        TYPED,

        /** The keyboard's, after a picked word. */
        PICKED,

        /** The same before the rest of the line ("xin chào |ban"), where a space must stay. */
        BETWEEN,

        /** None any more: a colon or semicolon took its place, and may yet start an emoticon. */
        COLON,
    }

    private var gap = Gap.NONE

    /**
     * Where the cursor is after this typist's own edits, as a UTF-16 index (-1: not known). A
     * selection update elsewhere means the field changed under it, and [reset] reads it again.
     */
    override fun cursor(): Int = if (anchor < 0) -1 else anchor + tail.length + composing.length

    /** The editor says where the cursor is, and this typist didn't know: it is there now. */
    override fun anchorAt(cursor: Int) {
        if (anchor < 0 && cursor >= 0) anchor = maxOf(0, cursor - tail.length - composing.length)
    }

    /** The word in progress, as shown. */
    override val shown: String get() = composing

    /**
     * The whole word the cursor was put inside, as the field shows it: the word in progress and
     * the rest after the cursor ("chao" for "ch|ao"); null when the cursor isn't inside a word.
     */
    fun whole(): String? = if (inside && rest.isNotEmpty() && composing.isNotEmpty()) composing + rest else null

    /** The keys of the word in progress, as typed ("dduowcj" while it shows "được"). */
    fun keys(): String = state?.keys() ?: composing

    /** The word in progress was typed without marks, so restoration has it. */
    fun restorable(): Boolean =
        models != null && autoCorrect && !raw && composing.isNotEmpty() && keys() == composing &&
            composing.all { it in 'a'..'z' || it in 'A'..'Z' }

    /**
     * The words before the word in progress, oldest first, as accent restoration takes them:
     * "<s>" when they start a sentence, at most the last three, leaving out the last `skip`.
     */
    fun context(skip: Int = 0): List<String> {
        val text = tail.toString()
        val cut = text.indexOfLast { it == '.' || it == '!' || it == '?' || it == '\n' }
        val words = WORD.findAll(text.substring(cut + 1)).map { it.value }.toList().dropLast(skip)
        // The sentence's start is known: a full stop or new line, or the field's own start.
        val start = (cut >= 0 || wholeField) && words.size <= 3
        return (if (start) listOf("<s>") else emptyList()) + words.takeLast(3)
    }

    /**
     * Right after a word and a space (or punctuation and a space), with no word in progress:
     * where the strip offers the next word.
     */
    fun afterWord(): Boolean {
        if (composing.isNotEmpty() || raw || !autoCorrect) return false
        val n = tail.length
        return n >= 2 && tail[n - 1] == ' ' && tail[n - 2] != ' ' && !tail[n - 2].isWhitespace()
    }

    /**
     * The word right before the cursor when only a space is between ("một" in "tôi có một "),
     * else null (after "một, " or ". "): what the strip's phrases after a Space start with.
     */
    fun wordBefore(): String? {
        if (!afterWord()) return null
        var i = tail.length - 1
        while (i > 0 && tail[i - 1].isLetterOrDigit()) i--
        return tail.substring(i, tail.length - 1).takeIf { it.isNotEmpty() }
    }

    /** Nothing typed yet in the sentence: the field's start, or after ". ", "! ", "? " or a new line. */
    override fun atSentenceStart(): Boolean {
        if (composing.isNotEmpty() || raw) return false
        val t = tail.toString()
        if (t.isBlank()) return wholeField
        if (t.last() == '\n') return true
        val trimmed = t.trimEnd()
        return t.length > trimmed.length && trimmed.last() in ".!?"
    }

    /** The expansion of the word in progress, if it is an abbreviation. */
    fun expansion(): String? =
        if (composing.isEmpty() || raw || !autoCorrect) null else shortcuts?.expand(keys())

    /**
     * What Space would commit for the word in progress, when it isn't what the field shows: an
     * abbreviation's expansion, a restored or fixed word, or what the core makes of a word typed
     * with marks when it ends ("meet" shows "mêt" and ends "meet").
     */
    fun preview(): String? {
        if (keptAsTyped()) return null
        expansion()?.let { return it }
        if (!restorable()) {
            if (raw || composing.isEmpty()) return null
            typoFix()?.let { return it }
            return state?.previewFinal()?.takeIf { it.isNotEmpty() && it != composing }
        }
        val typed = keys()
        return when {
            tonesOnSpace == TONES_ALWAYS -> reading()
            else -> typoFix() ?: if (tonesOnSpace == TONES_WHEN_NEEDED && !models!!.plainWord(typed)) {
                reading(lookBack = false)
            } else {
                wrongWordFix(typed)
            }
        }
    }

    /** The best accented reading of the word in progress, in context (and with look-back). */
    fun reading(lookBack: Boolean = true): String? {
        if (!restorable()) return null
        val prior = if (lookBack) run.takeLast(2) else emptyList()
        return models!!.restoreRun(context(prior.size), prior.map { it.typed } + keys())?.last()
    }

    /**
     * The words typed without marks before the word in progress, and with it, accented as one
     * run: ("toi khong biet", "tôi không biết"). Null when there is no such run, or it reads
     * the same.
     */
    fun phrase(): Pair<String, String>? {
        if (plain.isEmpty() || !restorable()) return null
        val typed = plain + keys()
        val restored = models!!.restoreRun(context(plain.size), typed) ?: return null
        if (restored == typed) return null
        return (plain.joinToString(" ") + " " + composing) to restored.joinToString(" ")
    }

    /** The phrase in place of the run it was read from, and a space. Backspace puts the run back. */
    fun pickPhrase(phrase: Pair<String, String>) {
        val (old, new) = phrase
        commit(composing, learnable = false)
        composing = ""
        state?.reset()
        if (replaceBefore(old, new)) {
            commit(" ")
            undo = Undo("$old ", "$new ")
        }
        plain.clear()
        run.clear()
        gap = Gap.PICKED
        state?.setContext(context())
    }

    /**
     * Space's fix of a word that is no word as it stands, Vietnamese or English, from where each
     * of its keys was touched (core/typos.cpp): "khpng" -> "không", "chapf" -> "chào". Null when
     * the word stays: a word, chat, a form picked from a held key, a word Backspace opened again.
     */
    fun typoFix(): String? = typoResult()?.fix

    /**
     * What the typo fix makes of the word in progress; with `search` false (or the fixes off),
     * only whether it is a word, which costs next to nothing.
     */
    private fun typoResult(search: Boolean = true): TypoFix? {
        val s = state ?: return null
        if (models == null || raw || !autoCorrect || composing.isEmpty() || held || keptAsTyped()) return null
        if (personal?.refused(composing) == true) return TypoFix(null, word = true)
        val level = if (search && opened != keys()) maxOf(0, correctWrong) else 0
        followTouches(null)
        giveKeyboard()
        val ctx = context()
        val xs = FloatArray(touches.size) { touches[it]?.dx ?: Float.NaN }
        val ys = FloatArray(touches.size) { touches[it]?.dy ?: Float.NaN }
        val key = "$touchKeys|$level|$spotsVersion|${ctx.joinToString(" ")}|${xs.contentToString()}|${ys.contentToString()}"
        if (key == fixFor) return fixMade
        return s.fixTypo(ctx, xs, ys, level).also {
            fixFor = key
            fixMade = it
        }
    }

    /** The key height of the latest taps, and the owner's spots, to the models when they change. */
    private fun giveKeyboard() {
        val m = models ?: return
        val height = touches.lastOrNull { it != null }?.keyHeight ?: keyHeight
        val spots = touchSpots
        val version = spots?.version ?: -1
        if (height <= 0f || (height == keyHeight && spots === spotsGiven && version == spotsVersion)) return
        keyHeight = height
        spotsGiven = spots
        spotsVersion = version
        m.setKeyboard(height, spots?.sweetX(), spots?.sweetY())
    }

    /**
     * The touches follow the keys of the word in progress: a key typed adds `added` (and nothing
     * for the other keys a form from a held key types); keys Backspace took leave with their
     * touches, wherever in the word they were.
     */
    private fun followTouches(added: Touch?) {
        val now = if (composing.isEmpty()) "" else keys()
        if (now == touchKeys) return
        if (now.startsWith(touchKeys)) {
            repeat(now.length - touchKeys.length - 1) { touches += null }
            touches += added
        } else {
            val kept = ArrayList<Touch?>(now.length)
            var i = 0
            for (c in now) {
                while (i < touchKeys.length && touchKeys[i] != c) i++
                kept += if (i < touchKeys.length) touches[i++] else null
            }
            touches.clear()
            touches += kept
        }
        touchKeys = now
    }

    /**
     * A word that ends as typed and is a word: its taps hit the keys meant, so they teach where
     * the owner's taps land ([touchSpots]), where personal words are learned.
     */
    private fun learnTouches(fix: TypoFix?) {
        val spots = touchSpots ?: return
        if (fix == null || !fix.word || fix.fix != null || raw || !autoCorrect || !learnHere || personal == null) return
        followTouches(null)
        if (touches.any { it != null }) spots.learn(touchKeys, touches)
    }

    /**
     * Space keeps a word as typed after Backspace took its typo fix back: once is enough for it to
     * be one of the owner's words (typed twice, as the models count them), and never to be fixed
     * again, on either keyboard. The count alone didn't do that: the English keyboard asks for no
     * counts (words of Vietnamese chat would stop "im" being "I'm"), the commonest English typos
     * ("teh") are fixed before counts are looked at, and a month's fade took the count back under two.
     */
    private fun learnRefused() {
        if (refusedFix != null && refusedFix == keys() && learnHere) {
            personal?.learn(null, composing)
            personal?.refuse(composing)
            fixFor = null  // worked out before the word was known
            listFor = null
        }
        refusedFix = null
    }

    /**
     * What else the word in progress may be, when it is no word as it stands: the words a slip or
     * two away, the likeliest first ("đợy": đợt, đợi), whether or not Space would take one.
     */
    fun typoList(): List<String> {
        val s = state ?: return emptyList()
        if (models == null || raw || !autoCorrect || composing.isEmpty() || correctWrong <= 0) return emptyList()
        // Space's fix looked through them already. Not where Space leaves the word whatever it is.
        if (opened != keys()) typoResult()?.let { found -> return found.others.filter { it != composing } }
        followTouches(null)
        giveKeyboard()
        val ctx = context()
        val xs = FloatArray(touches.size) { touches[it]?.dx ?: Float.NaN }
        val ys = FloatArray(touches.size) { touches[it]?.dy ?: Float.NaN }
        val key = "$touchKeys|$spotsVersion|${ctx.joinToString(" ")}|${xs.contentToString()}|${ys.contentToString()}"
        if (key != listFor) {
            listMade = s.typoList(ctx, xs, ys)
            listFor = key
        }
        return listMade.filter { it != composing }
    }

    /** The touches of the word in progress, for the tests. */
    internal fun touchesNow(): List<Touch?> {
        followTouches(null)
        return touches.toList()
    }

    private fun wrongWordFix(typed: String): String? {
        if (correctWrong <= 0 || !autoCorrect || opened == typed || personal?.refused(typed) == true) return null
        if (english) CONTRACTIONS[typed.lowercase()]?.let { fix ->
            return if (typed.first().isUpperCase() && fix.first().isLowerCase()) fix.replaceFirstChar { it.uppercase() } else fix
        }
        // A capital in mid-sentence is the owner's own: a name ("Minsu" was "Mini").
        if (correctWrong < 2 && typed.firstOrNull()?.isUpperCase() == true && context().any { it != "<s>" }) return null
        val fix = models?.fixWrongWord(typed, strong = correctWrong >= 2) ?: return null
        return if (typed.firstOrNull()?.isUpperCase() == true) fix.replaceFirstChar { it.uppercase() } else fix
    }

    /** Typed text: each character is a key. */
    override fun text(t: String) = text(t, null)

    /**
     * A key tapped on the touch keyboard, and where on it ([touch]: null when not known), which
     * Space's typo fixes weigh.
     */
    fun text(t: String, touch: Touch?) {
        val s = state
        // A letter's Vietnamese form (held on its key) goes in as the keys that make it, so the
        // word goes on taking marks: "vi" + "ê" + "tj" is "việt".
        val keys = if (s != null && !raw && t.length == 1) VietKeys.of(t[0], s.mode) ?: t else t
        if (keys != t && (!held || heldUntilKey)) {
            held = true
            heldUntilKey = false
            applyKeepForeign()
        }
        for (c in keys) {
            key(c)
            followTouches(if (keys.length == 1) touch else null)
        }
    }

    private fun key(c: Char) {
        val before = gap
        gap = Gap.NONE
        undo = null
        if (!isSeparator(c)) {  // the word changes: Space may change it again
            refused = null
            refusedFix = null
            if (heldUntilKey) {
                held = false
                heldUntilKey = false
                applyKeepForeign()
            }
        }
        val s = state
        if (raw || s == null) {
            commit(c.toString())
            return
        }
        if (composing.isEmpty() && joinSymbol(c, before)) return
        // A Space after a picked word is the owner's own: the one there is theirs from now on, so a
        // symbol stays apart from the word, and the next Space makes the full stop.
        if (c == ' ' && (before == Gap.PICKED || before == Gap.BETWEEN)) {
            if (before == Gap.PICKED) gap = Gap.TYPED
            return
        }
        // "vui:" and then ")" is "vui :)": an emoticon is no part of the word.
        if (before == Gap.COLON && c in FACES) {
            val colon = tail.last().toString()
            replaceBefore(colon, " $colon")
        }
        if (c == ' ' && composing.isEmpty() && before == Gap.TYPED && doubleSpace && autoCorrect) {
            replaceBefore(" ", ". ")
            run.clear()
            s.setContext(context())
            return
        }
        if (isSeparator(c) && !keptAsTyped() && expansion() != null) {
            val shown = composing
            val typed = keys()
            val e = expansion()!!
            commit(e + c)
            composing = ""
            s.reset()
            run.clear()
            undo = if (c == ' ') Undo("", e + c, reopen = typed) else Undo(shown + c, e + c)
            if (c == ' ') gap = Gap.TYPED
            s.setContext(context())
            return
        }
        if (isSeparator(c) && restorable()) {
            val typed = keys()
            val fixed = if (keptAsTyped()) null else typoResult(search = tonesOnSpace != TONES_ALWAYS)
            when {
                keptAsTyped() -> {
                    if (!inside) kept = typed
                    learnRefused()
                    endAsTyped(c, null)
                }
                tonesOnSpace == TONES_ALWAYS -> {
                    learnTouches(fixed)
                    endRestored(c, lookBack = true)
                }
                fixed?.fix != null -> endAsTyped(c, fixed.fix)
                tonesOnSpace == TONES_WHEN_NEEDED && !models!!.plainWord(typed) -> endRestored(c, lookBack = false)
                else -> {
                    val fix = wrongWordFix(typed)
                    if (fix == null) learnTouches(fixed)
                    endAsTyped(c, fix)
                }
            }
            if (c == ' ') gap = Gap.TYPED
            return
        }
        // A word typed with marks that is no word, fixed ("chapf" is "chào"); or one that is, whose
        // taps teach where the owner's land.
        if (isSeparator(c) && composing.isNotEmpty() && !raw) {
            learnRefused()
            val fixed = typoResult()
            if (fixed?.fix != null) {
                endAsTyped(c, fixed.fix)
                if (c == ' ') gap = Gap.TYPED
                return
            }
            learnTouches(fixed)
        }
        val hadWord = composing.isNotEmpty()
        // A number ends like a word: two spaces after "1" give "1. ", as Laban Key does.
        val afterNumber = !hadWord && tail.isNotEmpty() && tail.last().isDigit()
        val shown = composing
        val typed = if (hadWord) keys() else ""
        val r = s.key(c.code)
        apply(r) { commit(c.toString()) }
        // The core ended the word as something else than it showed (its keys as English: "wá"
        // ends "was"): Backspace right after brings back what was shown, open again after a
        // Space ("was␣⌫" is "wá"), and the next Space keeps it.
        if (hadWord && isSeparator(c) && composing.isEmpty() && r.commit.endsWith(c) && r.commit != shown + c) {
            undo = if (c == ' ') Undo("", r.commit, reopen = typed) else Undo(shown + c, r.commit)
        }
        // A word the core finished (typed with marks), or a key that is not a letter, ends the
        // run; the letters of the next word do not.
        if (r.commit.isNotEmpty() || !r.consumed || !c.isLetter()) {
            run.clear()
            plain.clear()
        }
        if (c == ' ' && (hadWord || afterNumber)) gap = Gap.TYPED
    }

    /**
     * A symbol that belongs to the word before it (a comma, a closing bracket, an apostrophe), right
     * after a word picked from the strip: it takes the place of the space the pick put in
     * ("chào |" and "," is "chào,|"). Before the rest of a line the space stays, after the symbol
     * ("xin chào |ban": "xin chào, |ban"). False when `c` is none, or the space isn't there.
     */
    private fun joinSymbol(c: Char, space: Gap): Boolean {
        if (space != Gap.PICKED && space != Gap.BETWEEN || !joinsWord(c)) return false
        if (!replaceBefore(" ", if (space == Gap.BETWEEN) "$c " else c.toString())) return false
        gap = if (space == Gap.BETWEEN) space else if (c == ':' || c == ';') Gap.COLON else Gap.NONE
        state?.setContext(context())
        return true
    }

    /** A straight quote belongs to the word before it when it closes one opened on the line. */
    private fun joinsWord(c: Char): Boolean =
        if (c == '"') tail.substring(tail.lastIndexOf("\n") + 1).count { it == '"' } % 2 == 1 else c in JOINED

    /**
     * Space or punctuation ends a word typed without marks and kept: as typed, or as the fix
     * of a word wrong in both languages (Backspace right after puts back what was typed).
     */
    private fun endAsTyped(c: Char, fix: String?) {
        val shown = composing
        val typed = keys()
        followTouches(null)
        val tapped = touches.toList()
        commit((fix ?: shown) + c)
        composing = ""
        state?.reset()
        run.clear()
        if (fix != null) {
            undo = if (c == ' ') {
                Undo("", fix + c, reopen = typed, touches = tapped, typo = true)
            } else {
                Undo(shown + c, fix + c)
            }
            plain.clear()
        } else {
            plain += shown
        }
        if (c != ' ') plain.clear()
        state?.setContext(context())
    }

    /** Space or punctuation ends a word typed without marks: restore it, with look-back. */
    private fun endRestored(c: Char, lookBack: Boolean = true) {
        plain.clear()
        val typed = keys()
        val prior = if (lookBack) run.takeLast(2) else emptyList()
        val next = when (c) {
            ',', ';', ':' -> "<p>"
            '.', '!', '?' -> "</s>"
            else -> null
        }
        val result = models!!.restoreRun(context(prior.size), prior.map { it.typed } + typed, next)
        val word = result?.last() ?: typed
        val sep = c.toString()
        // The word in progress first, as restored.
        commit(word + sep)
        composing = ""
        state?.reset()
        // Then the earlier words of the run, where look-back changed them.
        val oldPrior = prior.joinToString("") { it.shown + it.sep }
        val newPrior = prior.mapIndexed { i, w -> (result?.get(i) ?: w.shown) + w.sep }.joinToString("")
        var priorNow = oldPrior
        if (result != null && newPrior != oldPrior && replaceBefore(oldPrior + word + sep, newPrior + word + sep)) {
            priorNow = newPrior
            prior.forEachIndexed { i, w -> run[run.size - prior.size + i] = w.copy(shown = result[i]) }
        }
        val before = oldPrior + typed + sep
        val after = priorNow + word + sep
        undo = when {
            before == after -> null
            c == ' ' -> Undo(oldPrior, after, reopen = typed)
            else -> Undo(before, after)
        }
        run += RunWord(typed, word, sep)
        while (run.size > 2) run.removeAt(0)
        if (c != ' ' || !lookBack) run.clear()  // a pause or a sentence end: what came before stays
        state?.setContext(context())
    }

    override fun backspace() {
        gap = Gap.NONE
        swipeRest = null
        val u = undo
        undo = null
        refused = null
        val s = state
        if (raw || s == null) {
            editor.backspace("")
            return
        }
        if (composing.isEmpty()) plain.clear()
        // Right after a restoration: put back what was there. After a Space, the space goes too
        // and the word is open again as it was typed ("teh␣" Backspace is "teh"), as Laban Key
        // does; the next Space keeps it.
        if (u != null && composing.isEmpty() && replaceBefore(u.after, u.before)) {
            run.clear()
            s.setContext(context())
            u.reopen?.let { keys ->
                for (k in keys) apply(s.key(k.code))
                refused = keys
                refusedFix = keys.takeIf { u.typo }
                // Its taps come back with it, so a change to the word is weighed as before.
                followTouches(null)
                u.touches?.takeIf { it.size == touches.size }?.let {
                    touches.clear()
                    touches += it
                }
                // Its marks came back with it: it ends as shown, never as its keys.
                if (composing != keys) {
                    held = true
                    heldUntilKey = true
                    applyKeepForeign()
                }
            }
            return
        }
        val composed = composing
        // The word, run or new line a swipe would have taken, before this press takes from it.
        val unit = if (composed.isEmpty()) wordBefore(tail.toString()) else 0
        var deleted = false
        var gone = 0
        apply(s.key(TypingState.BACKSPACE)) {
            // Backspace takes a character (an emoji with its skin tone or joined parts is one).
            // It goes through the field's connection, not as a key: some editors (Compose's)
            // apply a key after the edits sent with it, and opening the word before it then
            // went wrong there ("việt␣⌫" gave "vviệ").
            val n = tail.length
            val last = lastCharacter(tail)
            deleted = editor.backspace(last)
            if (deleted) gone = last.length
            val units = maxOf(1, last.length)
            when {
                n > 0 -> tail.setLength(n - units)
                !wholeField && anchor > 0 -> anchor -= 1  // a character before what the tail holds
            }
            if (pending.isNotEmpty()) pending.setLength(maxOf(0, pending.length - units))
            run.clear()
        }
        swipeRest = when {
            composed.isNotEmpty() -> if (composing.isEmpty()) 0 else null
            deleted && unit > 0 -> unit - gone
            else -> null
        }
        // Backspace may have left the cursor at the end of a word: it is open again (not after
        // the key itself, which the field may apply later).
        if (deleted) reopenBefore(editor.textAfter(1))
    }

    /**
     * What a swipe from ⌫ may still take after its press's own deletion (UTF-16 units of the word
     * it deleted from): 0 when the press took the whole word, emoji run, punctuation run or new
     * line; null when not known (the swipe then takes the word before the cursor, as ever).
     */
    private var swipeRest: Int? = null

    /**
     * The cursor is at the end of a word (Backspace took what followed it, or a tap put it
     * there): that word is the word in progress again, as on Laban Key, so Telex goes on
     * marking it ("việt␣⌫s" is "viết") and the strip offers its suggestions. The core takes the
     * keys that make it, as for a form picked from a held key, or its letters where those would make
     * something else ("of", "test"), and Space leaves it as it is until it changes. `after` is what follows
     * the cursor. A letter there means the cursor is inside a word: its part before the cursor
     * opens, as on Laban Key ("ch|ao": "ch"), and ends as typed; the rest is read from the field,
     * so the strip offers fixes of the whole word ([whole]) and a pick replaces it all. Not
     * before a digit or inside "don't" or "e-mail". Returns whether a word was opened.
     */
    override fun reopenBefore(after: String): Boolean {
        val s = state ?: return false
        if (raw || !autoCorrect || composing.isNotEmpty()) return false
        val next = if (after.isEmpty()) -1 else after.codePointAt(0)
        if (Character.isDigit(next) || after.firstOrNull()?.let { it in JOINERS } == true) return false
        val inWord = Character.isLetter(next)
        val m = WORD_END.find(tail) ?: return false
        val start = m.range.first
        if (start == 0 && !wholeField) return false  // it may begin before what the typist holds
        val word = m.value
        tail.setLength(start)
        s.reset()
        s.setContext(context())
        if (!s.openWord(word)) {
            s.reset()
            tail.append(word)
            s.setContext(context())
            return false
        }
        val keys = s.keys()
        editor.adopt(word)
        composing = word
        inside = inWord
        // The rest of the word, when it is letters to its end (not "ch|ao2", "do|n't").
        rest = if (inWord) restOfWord(editor.textAfter(REST)) ?: "" else ""
        // Its marks were typed and kept: it ends as shown, never as its keys.
        if (keys != word) {
            held = true
            heldUntilKey = true
            applyKeepForeign()
        }
        if (pending.endsWith(word)) pending.setLength(pending.length - word.length)
        undo = null
        refused = kept?.takeIf { it == keys }
        opened = keys
        run.clear()
        plain.clear()
        gap = Gap.NONE
        return true
    }

    /**
     * A swipe left from Backspace: the word in progress goes, or else the word before the cursor
     * with the spaces after it ("xin chao ban" and "xin chao ban " both leave "xin chao "). A run
     * of punctuation or emoji goes as one word; a new line goes alone. One word a call. What the
     * field shows is read for it, and the typist's own copy follows, so the words before the
     * cursor stay its context.
     */
    override fun deleteWord(afterBackspace: Boolean) {
        val rest = swipeRest.takeIf { afterBackspace }
        swipeRest = null
        // The swipe's press already took the whole of the last word ("ok 👍": the 👍): one word a
        // swipe, so nothing more goes. It used to take "ok " as well.
        if (rest == 0) return
        gap = Gap.NONE
        undo = null
        plain.clear()
        run.clear()
        val s = state
        if (composing.isNotEmpty()) {
            editor.setComposing("")
            composing = ""
            s?.reset()
            s?.setContext(context())
            return
        }
        val before = editor.textBefore(TAIL)
        val n = wordBefore(before)
        if (n == 0) return
        val gone = before.substring(before.length - n)
        editor.deleteBefore(gone.codePointCount(0, gone.length))
        val inTail = minOf(n, tail.length)
        tail.setLength(tail.length - inTail)
        if (n > inTail && anchor > 0) anchor = maxOf(0, anchor - (n - inTail))
        pending.setLength(maxOf(0, pending.length - n))
        s?.setContext(context())
    }

    /** Enter ends the word, then reaches the field: one press does both. */
    override fun enter() {
        gap = Gap.NONE
        undo = null
        val s = state
        if (!raw && s != null) {
            val fix = if (tonesOnSpace == TONES_ALWAYS && restorable()) null else typoFix()
            if (restorable()) {
                val typed = keys()
                val restore = tonesOnSpace == TONES_ALWAYS ||
                    tonesOnSpace == TONES_WHEN_NEEDED && !models!!.plainWord(typed)
                val r = when {
                    keptAsTyped() -> composing
                    fix != null -> fix
                    restore -> models!!.restoreRun(context(), listOf(typed), "</s>")?.last() ?: composing
                    else -> wrongWordFix(typed) ?: composing
                }
                commit(r)
                composing = ""
                s.reset()
            } else if (fix != null) {
                commit(fix)
                composing = ""
                s.reset()
            } else {
                apply(s.key(TypingState.RETURN))
            }
        }
        run.clear()
        plain.clear()
        refused = null
        // Only a new line the field now shows: an action (Search, Send) leaves the text as it
        // was, and this typist's copy, and so where it expects the cursor, must match it.
        if (editor.enter()) {
            tail.append('\n')
            pending.append('\n')
        }
        learnSettled(all = true)
    }

    /**
     * The cursor moved, or the field is being left: end the word as a boundary would (the core
     * may restore it, "tém" to "terms") and keep it in the field.
     */
    override fun finish() {
        val s = state ?: return
        val r = s.flush()
        when {
            r.commit.isNotEmpty() && r.commit != composing -> commit(r.commit)
            composing.isNotEmpty() -> {
                editor.finishComposing()
                tail.append(composing)
                pending.append(composing)
            }
        }
        composing = ""
        s.reset()
        run.clear()
        undo = null
        refused = null
        gap = Gap.NONE
        learnSettled(all = true)
    }

    /** The cursor was put elsewhere (a tap): the word stays as the field shows it. */
    override fun leave() {
        val s = state ?: return
        if (composing.isNotEmpty()) {
            // "tém" that would have ended "terms": the keys meant another word, so neither is learned.
            val r = s.flush()
            editor.finishComposing()
            tail.append(composing)
            if (r.commit.isEmpty() || r.commit == composing) pending.append(composing)
        }
        composing = ""
        s.reset()
        run.clear()
        undo = null
        refused = null
        gap = Gap.NONE
        learnSettled(all = true)
    }

    /**
     * The same text as before, through a new connection: the word in progress goes on if the field
     * shows it before the cursor, or an earlier state of it, when the last keys went to the old
     * connection after the app had closed it (those are put in now). Before, its first letter stayed
     * behind as text and the next began a word of its own: "dd" never became "đ".
     */
    override fun resume(cursor: Int): Boolean {
        if (composing.isEmpty() || raw || state == null) return false
        val word = composing
        val before = editor.textBefore(TAIL)
        val shown = states.lastOrNull { it.isNotEmpty() && before.endsWith(it) && follows(before.dropLast(it.length), before.length < TAIL) } ?: return false
        val lead = before.dropLast(shown.length)
        tail.clear()
        tail.append(lead)
        wholeField = before.length < TAIL
        anchor = when {
            cursor >= 0 -> maxOf(0, cursor - before.length)
            wholeField -> 0
            else -> -1
        }
        editor.adopt(shown)
        if (shown != word) editor.setComposing(word)
        return true
    }

    override fun strays(): Int {
        if (composing.isEmpty() || raw) return -1
        val before = editor.textBefore(TAIL)
        if (!before.endsWith(composing)) return -1
        val lead = before.dropLast(composing.length)
        val whole = before.length < TAIL
        fun from(end: Int, depth: Int): Int {
            if (follows(lead.substring(0, end), whole)) return end
            if (depth == 0) return -1
            for (s in states) {
                if (s.isEmpty() || s.length > end || !lead.startsWith(s, end - s.length)) continue
                val at = from(end - s.length, depth - 1)
                if (at >= 0) return at
            }
            return -1
        }
        val at = from(lead.length, STRAYS)
        return if (at < 0) -1 else lead.length - at
    }

    /**
     * `lead`, what the field shows before the word in progress, is what this typist has there.
     * `whole`: it starts at the field's start.
     */
    private fun follows(lead: String, whole: Boolean): Boolean = when {
        whole && wholeField -> lead.contentEquals(tail)
        lead.length >= tail.length -> lead.endsWith(tail)
        else -> !whole && tail.endsWith(lead)
    }

    /**
     * A new field, or the field changed in a way this typist's edits don't explain (cleared after
     * Send, select-all and delete, the cursor moved): nothing is in progress, and what is before
     * the cursor is the field's text, read once. `cursor` is where the editor says the cursor
     * is (-1: not known).
     */
    override fun reset(cursor: Int) {
        plain.clear()
        learnSettled(all = true)
        state?.reset()
        composing = ""
        run.clear()
        undo = null
        refused = null
        val had = tail.toString()
        tail.clear()
        val before = editor.textBefore(TAIL)
        tail.append(before)
        // A chat box may start its input again when the picked word comes in: the space is still the
        // keyboard's where nothing before the cursor changed.
        if (gap == Gap.TYPED || had.isEmpty() || !before.endsWith(had)) gap = Gap.NONE
        wholeField = before.length < TAIL
        anchor = when {
            cursor >= 0 -> maxOf(0, cursor - before.length)
            wholeField -> 0
            else -> -1
        }
        pending.clear()
        pendingPrev = context().lastOrNull()
        state?.setContext(context())
    }

    /** Text from a panel (an emoji, a clip): the word in progress ends as it is, then the text. */
    override fun insert(text: String) {
        plain.clear()
        if (composing.isNotEmpty()) finish()
        undo = null
        if (text.length == 1 && joinSymbol(text[0], gap)) return  // a symbol of the panel's page
        gap = Gap.NONE
        run.clear()
        learnSettled(all = true)
        commit(text, learnable = false)
        pendingPrev = "<p>"
        state?.setContext(context())
    }

    /**
     * A candidate from the strip, in place of the word in progress, and a space, which
     * a symbol after it takes the place of ([joinSymbol]). Inside a word
     * ("xin ch|ao ban"), in place of the whole word: the rest after the cursor goes too, where the
     * field still shows it, and so does the space after it ("xin chào |ban"); before other
     * punctuation, no space is added ("chào|.").
     */
    fun pick(word: String) {
        plain.clear()
        val after = whole()?.let { rest.takeIf { editor.textAfter(it.length + 1).startsWith(it) } }
        if (after != null) {
            val next = editor.textAfter(after.length + 1).drop(after.length)
            val space = next == " "
            editor.deleteAfter(after.codePointCount(0, after.length) + if (space) 1 else 0)
            commit(if (space || next.isEmpty()) "$word " else word)
            gap = if (space) Gap.BETWEEN else if (next.isEmpty()) Gap.PICKED else Gap.NONE
        } else {
            commit("$word ")
            gap = Gap.PICKED
        }
        composing = ""
        state?.reset()
        run.clear()
        undo = null
        state?.setContext(context())
    }

    /** What was committed lately, right before the word in progress (at most 120 characters). */
    fun before(): String = tail.toString()

    /**
     * An emoji from the strip in place of what it stands for, with no space after it: the word in
     * progress ("cam" -> "🍊"), and `typed` right before it where the field still shows that (the
     * "cà " of "cà phê", or an emoticon typed with symbols, ":)" -> "🙂").
     */
    fun replaceWith(text: String, typed: String = "") {
        plain.clear()
        run.clear()
        undo = null
        gap = Gap.NONE
        if (composing.isNotEmpty()) {
            editor.setComposing("")
            composing = ""
            state?.reset()
        }
        if (typed.isEmpty() || !replaceBefore(typed, text)) commit(text, learnable = false)
        learnSettled(all = true)
        pendingPrev = "<p>"
        state?.setContext(context())
    }

    private fun commit(text: String, learnable: Boolean = true) {
        refused = null
        editor.commit(text)
        tail.append(text)
        if (tail.length > TAIL) {
            val cut = tail.length - TAIL
            tail.delete(0, cut)
            if (anchor >= 0) anchor += cut
            wholeField = false
        }
        if (learnable) {
            pending.append(text)
            learnSettled(all = false)
        }
    }

    /**
     * Learns the words of [pending] that look-back and Backspace can no longer change (all of
     * them at a new line, or when the field is left or the cursor moves), each with the word before
     * it: "<s>" at a sentence's start, "<p>" after other punctuation.
     */
    private fun learnSettled(all: Boolean) {
        val p = personal
        if (p == null || raw || !autoCorrect || !learnHere) {
            pending.clear()
            return
        }
        val text = pending.toString()
        val words = WORD.findAll(text).toList()
        val n = words.size - if (all) 0 else SETTLE
        if (n <= 0) return
        var prev = pendingPrev
        var at = 0
        for (i in 0 until n) {
            val m = words[i]
            val gap = text.substring(at, m.range.first)
            prev = when {
                gap.any { it in SENTENCE_END } -> "<s>"
                gap.any { it != ' ' } -> "<p>"
                else -> prev
            }
            p.learn(prev, m.value)
            prev = m.value
            at = m.range.last + 1
        }
        pending.delete(0, at)
        pendingPrev = prev
    }

    /**
     * Replace `old`, right before the cursor, with `new`, if the field still shows exactly
     * `old` there; otherwise leave the field alone. True when it was replaced.
     */
    private fun replaceBefore(old: String, new: String): Boolean {
        if (editor.textBefore(old.length) != old) return false
        editor.deleteBefore(old.codePointCount(0, old.length))
        if (tail.endsWith(old)) tail.setLength(tail.length - old.length)
        if (pending.endsWith(old)) pending.setLength(pending.length - old.length)
        if (new.isNotEmpty()) commit(new)
        return true
    }

    private inline fun apply(r: KeyResult, passThrough: () -> Unit = {}) {
        if (r.commit.isNotEmpty()) {
            commit(r.commit)
            composing = ""
        }
        if (r.preedit != composing) {
            editor.setComposing(r.preedit)
            composing = r.preedit
        }
        if (!r.consumed) passThrough()
    }

    companion object {
        /** How much committed text is kept: enough for three words and where the sentence began. */
        private const val TAIL = 120
        
        /** How many earlier states of a word [strays] looks for. */
        private const val STRAYS = 8
        private val WORD = Regex("[\\p{L}\\p{N}]+")

        /**
         * The word the cursor is at the end of: letters (and their marks) after a space, an
         * opening bracket or quote, or the field's start; never part of "don't", "e-mail",
         * "2nd" or an address. Its end is the text's own (\z): a `$` is met before a last line break
         * too, and the word of the line above was taken for one at the cursor.
         */
        private val WORD_END = Regex("(?<![^\\s(\\[{\"“«])\\p{L}[\\p{L}\\p{M}]*\\z")

        /**
         * English words typed without their apostrophe, and "i": only those that are no word
         * themselves ("its", "ill", "were", "well", "lets", "hell" stay).
         */
        private val CONTRACTIONS = mapOf(
            "i" to "I", "im" to "I'm", "ive" to "I've",
            "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't", "isnt" to "isn't",
            "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't", "cant" to "can't",
            "couldnt" to "couldn't", "shouldnt" to "shouldn't", "wouldnt" to "wouldn't",
            "wont" to "won't", "havent" to "haven't", "hasnt" to "hasn't", "hadnt" to "hadn't",
            "mustnt" to "mustn't", "neednt" to "needn't", "aint" to "ain't",
            "youre" to "you're", "theyre" to "they're", "youve" to "you've", "theyve" to "they've",
            "weve" to "we've", "youll" to "you'll", "theyll" to "they'll", "youd" to "you'd",
            "theyd" to "they'd", "thats" to "that's", "whats" to "what's", "theres" to "there's",
            "heres" to "here's", "wheres" to "where's", "whos" to "who's", "hows" to "how's",
            "shes" to "she's", "hes" to "he's", "itll" to "it'll", "thatll" to "that'll",
        )

        /** Characters that join letters into one word: no word opens right before them. */
        private const val JOINERS = "'’-_@"

        /** How much after the cursor is read for the rest of a word the cursor was put inside. */
        private const val REST = 48

        /**
         * The letters (and their marks) at the start of `after` when they end the word there: at
         * the text's end, or before a space or punctuation; null before a digit or a joiner
         * ("ch|ao2", "do|n't") or when the word runs on past what was read.
         */
        internal fun restOfWord(after: String): String? {
            var i = 0
            while (i < after.length) {
                val cp = after.codePointAt(i)
                if (!Character.isLetter(cp) && Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) break
                i += Character.charCount(cp)
            }
            if (i == 0) return null
            if (i == after.length) return if (after.length < REST) after else null
            val next = after[i]
            if (Character.isDigit(next) || next in JOINERS) return null
            return after.substring(0, i)
        }

        /**
         * The symbols that belong to the word before them, with no space between. Not a dash, "&" or
         * "=", which stand between words, nor an opening bracket or quote.
         */
        private const val JOINED = ",.;:!?…)]}'’”»›%‰/"

        /**
         * What makes a colon or semicolon an emoticon: ":)", ":(", ":*", ":|", ":/", ":'(", ":-)",
         * ":D", ":P", ":O". A small letter starts a word.
         */
        private const val FACES = ")(*|/'-DPO"

        private fun isSeparator(c: Char) = c == ' ' || c in ",.;:!?"

        /** Marks, joiners, variation selectors and skin tones: part of the character before them. */
        private fun joins(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(),
            Character.FORMAT.toInt(), Character.MODIFIER_SYMBOL.toInt() -> true
            else -> false
        }

        private fun wordChar(cp: Int) = Character.isLetterOrDigit(cp)

        /** The last character of `t` as a reader sees one: "👍🏽", "👨‍👩‍👧" and "ệ" whole ("" when empty). */
        internal fun lastCharacter(t: CharSequence): String {
            if (t.isEmpty()) return ""
            val s = t.substring(maxOf(0, t.length - 32))
            val it = BreakIterator.getCharacterInstance()
            it.setText(s)
            val start = it.preceding(s.length)
            return s.substring(if (start == BreakIterator.DONE) 0 else start)
        }

        /**
         * How many UTF-16 units at the end of `t` a word deletion takes: the spaces at the end,
         * then the word (letters and digits) or the run of other characters before them, never
         * past a new line; a new line right at the end alone.
         */
        internal fun wordBefore(t: String): Int {
            var i = t.length
            while (i > 0 && (t[i - 1] == ' ' || t[i - 1] == '\t')) i--
            if (i == 0) return t.length
            if (t[i - 1] == '\n') return if (i < t.length) t.length - i else 1
            // The run's kind is the kind of its last character that isn't a mark on another.
            var j = i
            var base = t.codePointBefore(j)
            while (joins(base) && j - Character.charCount(base) > 0) {
                j -= Character.charCount(base)
                base = t.codePointBefore(j)
            }
            val word = wordChar(base)
            while (i > 0) {
                val cp = t.codePointBefore(i)
                if (cp == ' '.code || cp == '\t'.code || cp == '\n'.code) break
                if (!joins(cp) && wordChar(cp) != word) break
                i -= Character.charCount(cp)
            }
            return t.length - i
        }

        private const val SENTENCE_END = ".!?\n"

        const val TONES_OFF = 0
        const val TONES_WHEN_NEEDED = 1
        const val TONES_ALWAYS = 2

        /** Words kept back from learning: the look-back window (two) and the newest. */
        private const val SETTLE = 3
    }
}
