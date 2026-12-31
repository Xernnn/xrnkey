package com.xern.xrnkey.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.content.res.Configuration
import android.graphics.Bitmap
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.xern.xrnkey.ClipEditActivity
import com.xern.xrnkey.Options
import com.xern.xrnkey.SettingsActivity
import com.xern.xrnkey.clip.Clip
import com.xern.xrnkey.clip.ClipHistory
import com.xern.xrnkey.clip.ClipImages
import com.xern.xrnkey.engine.EmojiIndex
import com.xern.xrnkey.engine.Model
import com.xern.xrnkey.engine.Models
import com.xern.xrnkey.engine.TypingState
import com.xern.xrnkey.engine.warmUpEngine
import com.xern.xrnkey.ja.Converter
import com.xern.xrnkey.ja.Dictionary
import com.xern.xrnkey.ja.JapaneseEmoji
import com.xern.xrnkey.keyboard.ClipboardPanelView
import com.xern.xrnkey.keyboard.CursorKey
import com.xern.xrnkey.keyboard.CursorPanelView
import com.xern.xrnkey.keyboard.EmojiPanelView
import com.xern.xrnkey.keyboard.EmojiTab
import com.xern.xrnkey.keyboard.EnterAction
import com.xern.xrnkey.keyboard.Flick
import com.xern.xrnkey.keyboard.Hand
import com.xern.xrnkey.keyboard.KeyboardFrame
import com.xern.xrnkey.keyboard.KeyboardView
import com.xern.xrnkey.keyboard.Layouts
import com.xern.xrnkey.keyboard.Page
import com.xern.xrnkey.keyboard.Palette
import com.xern.xrnkey.keyboard.Shift
import com.xern.xrnkey.keyboard.Strip
import com.xern.xrnkey.keyboard.Tool
import com.xern.xrnkey.keyboard.isSideways
import java.io.File
import java.io.IOException
import java.text.BreakIterator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The keyboard. The models are memory-mapped straight from the APK (uncompressed assets), so
 * they cost no copy and only the pages in use take RAM. Nothing needs a permission.
 *
 * The input view is a frame: the keys, and the panels that take their place (emoji, clipboard). A panel
 * hides the keys but keeps their height, so the field above doesn't jump.
 */
class XrnkeyService :
    InputMethodService(),
    KeyboardView.Listener,
    EmojiPanelView.Listener,
    CursorPanelView.Listener,
    ClipboardPanelView.Listener {
    private var vi: Model? = null
    private var en: Model? = null
    private var models: Models? = null
    /** The English model alone, for the English keyboard: it suggests and fixes English only. */
    private var english: Models? = null

    /**
     * The emoji index and the strip's keyword table, read once by whoever asks first: the thread
     * that starts with the keyboard ([warmUp]), so that the keys show without waiting for them, or
     * a key typed before it is done, which waits. Without the keywords the strip offers no emoji.
     * Internal, as the next three, for the tests.
     */
    internal val emojiIndex = lazy {
        try {
            val keywords = try {
                assets.open("emoji-keywords.tsv").use { it.readBytes() }
            } catch (e: IOException) {
                null
            }
            assets.open("emoji-index.tsv").use { EmojiIndex.load(it.readBytes(), keywords) }
        } catch (e: IOException) {
            null
        }
    }
    private val emoji: EmojiIndex? get() = emojiIndex.value

    /** What the emoji panel lists, found the same way: asking the fonts for 1,900 emoji held up its first opening. */
    internal val drawableEmoji = lazy { EmojiPanelView.drawable(emoji?.all.orEmpty()) }

    /** The Japanese strip's emoji keywords, read the same way once Japanese is typed; without them it offers no emoji. */
    internal val japaneseEmoji = lazy {
        try {
            assets.open("emoji-ja.tsv").use { JapaneseEmoji.load(it.readBytes()) }
        } catch (e: IOException) {
            null
        }
    }

    /** What the first words need, read and built off the main thread as the keyboard starts. */
    internal var warmUp: Thread? = null
    private var state: TypingState? = null
    /** Internal: the tests read its context. */
    internal lateinit var typist: Typist
        private set

    /** The Japanese dictionary's converter, when the APK has the dictionary. */
    private var converter: Converter? = null

    /** The Japanese keyboard's typist, while Japanese is chosen (internal: the tests read it). */
    internal var kana: KanaTypist? = null
        private set
    private val kanaStrip = KanaStrip()

    /**
     * Where the keys go: the Japanese typist where it types, else the Latin one. Password and
     * address fields get plain letters, in Japanese too.
     */
    private val input: Input get() = kana?.takeIf { !typist.raw && typist.autoCorrect } ?: typist
    private var options = Options()
    /** Internal for the tests, which read what a slot holds before picking it. */
    internal lateinit var strip: StripMaker
    private var keyboard: KeyboardView? = null
    private var emojiPanel: EmojiPanelView? = null
    private var cursorPanel: CursorPanelView? = null
    private var clipPanel: ClipboardPanelView? = null
    private var inputFrame: KeyboardFrame? = null
    private var clips: ClipHistory? = null
    private var onDevice: OnDevice? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onCopied() }

    /** Where the word in progress starts in the field, as the editor last said (-1: not known). */
    private var composingStart = -1

    /**
     * Where this keyboard's own edits put the cursor, oldest first, until the editor reports
     * them. Any other selection update means the field changed under the typist (an app clears
     * its box after Send, select-all and delete, a tap elsewhere): it reads the field again.
     */
    private val expected = ArrayDeque<Int>()

    /**
     * The word in progress while the field has it as plain text, not marked as composing: one the
     * cursor was put in ([Editor.adopt]), or one whose mark the app took off by writing its text
     * again. The next change to it marks it first; null with none.
     */
    private var adopted: String? = null

    /** Where [adopted] ends in the field, as it said right before this edit (-1: it doesn't say). */
    private var adoptedEnd = -1

    /**
     * The app writes the field's text again as it is typed in (to colour a name, to count), which
     * takes the composing mark off the word: each key finds the word first, not the mark.
     */
    private var rewrites = false

    /** The field has a selection, as it last said: Backspace goes to it as the key. */
    private var selected = false

    /** The emoji search's query, while the keys type into it rather than the field. */
    private var searchQuery: String? = null

    /** The text just copied, for the strip's chip. */
    private val justCopied = JustCopied()

    /** The field that has the input is a password field (no chip there, and what is copied from it isn't kept). */
    private var maskedField = false

    /** It asks that nothing typed in it be learned (incognito): what is copied from it isn't kept either. */
    private var incognito = false

    /** What is typed in it isn't learned from: no word, no tap, no emoji ([isUnlearned]). */
    private var unlearned = false

    private fun privacyOf(info: EditorInfo?) {
        maskedField = info != null && isPassword(info)
        incognito = info != null && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        unlearned = info != null && isUnlearned(info)
    }

    /** The field that has the keyboard, as it started: what it takes besides text. */
    private var fieldInfo: EditorInfo? = null

    private val editor = object : Editor {
        override fun setComposing(text: String) {
            claim()
            // A Spannable with no spans of its own gets no underline from the editor's theme.
            currentInputConnection?.setComposingText(if (options.underline) text else SpannableString(text), 1)
        }

        /** A Japanese conversion's phrases, the focused one marked ([phrasesText]). */
        override fun setComposing(text: String, focus: IntRange) {
            claim()
            val accent = (keyboard?.palette ?: savedPalette()).accent
            currentInputConnection?.setComposingText(phrasesText(text, focus, options.underline, accent), 1)
        }

        override fun commit(text: String) {
            val word = adopted
            if (word != null && text.startsWith(word)) {
                // The word ends as the field has it: only what follows goes in.
                finishComposing()
                if (text.length > word.length) currentInputConnection?.commitText(text.substring(word.length), 1)
                return
            }
            claim()
            currentInputConnection?.commitText(text, 1)
        }

        override fun finishComposing() {
            adopted = null
            currentInputConnection?.finishComposingText()
        }

        /**
         * Nothing is written: Android hides the cursor's handle and its Paste menu at any change of
         * the text. A word used to be deleted and put back at each tap in it, so the handle went as
         * it came up and couldn't be dragged, and some apps took the gap for an emptied box.
         */
        override fun adopt(text: String) {
            adopted = text
        }

        /** The adopted word is about to change: the field marks it as the word the change replaces. */
        private fun claim() {
            val word = adopted ?: return
            adopted = null
            val ic = currentInputConnection ?: return
            if (adoptedEnd >= word.length && ic.setComposingRegion(adoptedEnd - word.length, adoptedEnd)) return
            // Compose's fields don't say where the cursor is. They take the batch as one change.
            ic.finishComposingText()
            ic.deleteSurroundingText(word.length, 0)
        }

        override fun backspace(last: String): Boolean {
            val ic = currentInputConnection
            if (ic != null && last.isNotEmpty() && !selected && ic.getSelectedText(0).isNullOrEmpty() &&
                ic.getTextBeforeCursor(last.length, 0)?.toString() == last
            ) {
                ic.deleteSurroundingText(last.length, 0)
                return true
            }
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return false
        }

        override fun deleteBefore(codePoints: Int) {
            currentInputConnection?.deleteSurroundingTextInCodePoints(codePoints, 0)
        }

        override fun deleteAfter(codePoints: Int) {
            currentInputConnection?.deleteSurroundingTextInCodePoints(0, codePoints)
        }

        override fun textBefore(n: Int): String =
            currentInputConnection?.getTextBeforeCursor(n, 0)?.toString() ?: ""

        override fun textAfter(n: Int): String =
            currentInputConnection?.getTextAfterCursor(n, 0)?.toString() ?: ""

        /**
         * The field's action where it has one (an unspecified one too, as Android's own
         * sendKeyChar runs it); else a new line as text, in order with the edits before it, as
         * AOSP's keyboard puts it in. The Enter key went to the app instead, which applied it
         * after the editor had reported the word's commit: the keyboard took that report for a
         * change under it, opened the word again, and its delete and compose landed after the
         * new line, so "hello" ⏎ gave "hhello". Fields with no text (a terminal's TYPE_NULL)
         * still get the key.
         */
        override fun enter(): Boolean {
            val info = currentInputEditorInfo
            val ic = currentInputConnection ?: return false
            val action = info?.let { it.imeOptions and EditorInfo.IME_MASK_ACTION } ?: EditorInfo.IME_ACTION_NONE
            val newLine = info == null || info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 ||
                action == EditorInfo.IME_ACTION_NONE
            return when {
                !newLine -> {
                    ic.performEditorAction(action)
                    false
                }
                info == null || info.inputType == InputType.TYPE_NULL -> {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                    false
                }
                else -> ic.commitText("\n", 1)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val loaded = ArrayList<String>()
        vi = openModel("vi.xklm", loaded)
        en = openModel("en.xklm", loaded)
        // One line, so a model that didn't load shows in logcat (the English one once didn't, and
        // nothing said so: "teh" just stayed "teh").
        Log.i("xrnkey", "models: " + loaded.joinToString("; "))
        converter = openDictionary(JAPANESE)?.let(::Converter)
        kanaStrip.emoji = japaneseEmoji::value
        models = Models(vi, en)
        models?.correction = Models.CORRECT_FLEXIBLE
        english = en?.let { Models(null, it) }
        state = TypingState().also { it.useModels(models) }
        typist = Typist(state, editor, models)
        strip = StripMaker(models, emojiIndex::value)
        // Off the main thread: the first mistyped word waited for the core's tables, and the first
        // keys for the emoji.
        warmUp = thread(name = "xrnkey-tables") {
            emojiIndex.value
            warmUpEngine()
            drawableEmoji.value
        }
        clipboard().addPrimaryClipChangedListener(clipListener)
    }

    /** The models opened from the APK (false when an asset was missing). */
    fun hasModels(): Boolean = vi != null && en != null

    /** The languages the comma's menu offers: Japanese (QWERTY and the 12-key pad) only with its dictionary. */
    private fun languages(): List<String> = Options.LANGUAGES.filter { it !in Options.JAPANESE || converter != null }

    /** The letters' page: the 12-key pad where Japanese is typed on it, else QWERTY. */
    private fun lettersPage(): Page = if (options.language == Options.FLICK && input is KanaTypist) Page.KANA else Page.LETTERS

    /** The Japanese dictionary, mapped in place from the APK as the models are, and how that went. */
    private fun openDictionary(name: String): Dictionary? {
        val (dict, line) = try {
            (modelAssets?.invoke(name) ?: assets.openFd(name)).use { a ->
                try {
                    Dictionary.open(a.fileDescriptor, a.startOffset, a.length) to "at ${a.startOffset} (${a.length} bytes)"
                } catch (e: IllegalArgumentException) {
                    null to "REFUSED (${e.message})"
                }
            }
        } catch (e: IOException) {
            null to "MISSING (${e.message})"
        }
        Log.i("xrnkey", "dictionary: $name $line")
        return dict
    }

    /** A model mapped in place from the APK, and how that went in `loaded`. */
    private fun openModel(name: String, loaded: MutableList<String>): Model? = try {
        (modelAssets?.invoke(name) ?: assets.openFd(name)).use { a ->
            val model = Model.open(a.parcelFileDescriptor.fd, a.startOffset, a.length)
            loaded += "$name " + (model?.let { "${it.vocabulary} words" } ?: "REFUSED") +
                " at ${a.startOffset} (${a.length} bytes)"
            model
        }
    } catch (e: IOException) {
        loaded += "$name MISSING (${e.message})"
        null
    }

    /**
     * The framework's part first: while the keys show, it ends the field's input there
     * ([onFinishInputView]), which ends the word in progress in the core and saves what was
     * learned. After the core's memory was freed, as it was, that wrote and read freed memory.
     */
    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(stripTask)
        handler.removeCallbacks(copiedEnd)
        handler.removeCallbacks(clipsExpire)
        handler.removeCallbacks(clipsLetGo)
        clips?.letGo()
        handler.removeCallbacks(follow)
        worker?.shutdown()
        models?.user = null
        converter?.history = null
        converter?.userWords = null
        typist.personal = null
        typist.shortcuts = null
        onDevice?.close()
        clipboard().removePrimaryClipChangedListener(clipListener)
        state?.close()
        models?.close()
        english?.close()
        warmUp?.join()  // it may still be at the index
        emoji?.close()
        vi?.close()
        en?.close()
    }

    override fun onCreateInputView(): View {
        val frame = KeyboardFrame(this).also { inputFrame = it }
        frame.bar.onFullWidth = { saveOptions(options.copy(oneHanded = false)) }
        frame.bar.onSwitchSide = { saveOptions(options.copy(oneHandSide = if (options.oneHandSide == "left") "right" else "left")) }
        val keys = KeyboardView(this).also {
            it.listener = this
            it.palette = savedPalette()
            keyboard = it
        }
        frame.palette = keys.palette
        val panel = EmojiPanelView(this).also {
            it.listener = this
            it.palette = keys.palette
            it.visibility = View.GONE
            emojiPanel = it
        }
        val clipboard = ClipboardPanelView(this).also {
            it.listener = this
            it.palette = keys.palette
            it.visibility = View.GONE
            clipPanel = it
        }
        val cursor = CursorPanelView(this).also {
            it.listener = this
            it.palette = keys.palette
            it.visibility = View.GONE
            cursorPanel = it
        }
        frame.addView(keys, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        for (v in listOf(panel, clipboard, cursor)) {
            frame.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return frame
    }

    /** Never the full-screen editor in landscape. */
    override fun onEvaluateFullscreenMode() = false

    /** A field has the input, whether or not the keys show: a clip copied meanwhile may be from it. */
    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        privacyOf(info)
    }

    /** No field has the input any more: what is copied from here on isn't from the last one. */
    override fun onFinishInput() {
        super.onFinishInput()
        privacyOf(null)
    }

    /**
     * The field with the keyboard, new or started again. Apps start the same one again as it is
     * typed in (Send comes up at the first letter, the box grows a line): then the word in progress
     * goes on, and the page of keys or the panel that is open stays. Before, each start began
     * afresh: the first letter of a message was cut off its word, and the emoji panel closed at the
     * first emoji.
     */
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val old = fieldInfo
        val again = restarting && old != null && old.packageName == info.packageName &&
            old.fieldId == info.fieldId && old.inputType == info.inputType
        applyOptions(Options.load(prefs()))
        inputFrame?.claimInsets()
        // Numbers, PINs, phone numbers and dates get a pad; what is typed there goes in as it is.
        val home = Layouts.pageFor(info.inputType)
        privacyOf(info)
        fieldInfo = info
        typist.raw = maskedField || home.isPad
        // No auto-correct where words are addresses, not language.
        typist.autoCorrect = !isAddress(info)
        loadOnDevice(info)
        // After a restart the history is read when a field first starts, so clips past the hour
        // go then (and the next one's hour is timed), not when the panel next opens.
        if (clips == null && options.clipboard) showClips()
        expected.clear()
        selected = info.initialSelStart != info.initialSelEnd
        handler.removeCallbacks(follow)
        followed = null
        slide = null
        // A clip corrected in its editor: the field it was opened from is back, and offers it.
        corrected?.let {
            corrected = null
            offerCopied(it)
        }
        // What the old connection left marked as composing is text now: a key would replace it.
        if (restarting) currentInputConnection?.finishComposingText()
        adopted = null
        val writing = input.shown.isNotEmpty()
        val resumed = again && !selected && input.resume(info.initialSelStart)
        if (!again) {
            rewrites = false
            letClipsGo()
        }
        if (!resumed) {
            input.reset(info.initialSelStart)
            // The app wrote in the box while a word was in progress: it goes on as the box has it.
            if (again && writing && !selected) input.reopenBefore(editor.textAfter(1))
        }
        if (again && info.initialSelStart > 0) {
            keyboard?.enterAction = enterActionOf(info)
            if (searchQuery == null) showStrip()
            return
        }
        // A slide the keyboard's hiding cut short (KeyboardView.dropTouch), or the cursor panel, is over.
        phraseSlide = false
        // Emptied (a message sent): the letters again, but the panel stays, for the next emoji.
        if (!again) {
            searchQuery = null
            showKeys()
        }
        movingCursor = cursorPanel?.visibility == View.VISIBLE
        val japanese = input is KanaTypist
        val letters = if (home == Page.LETTERS) lettersPage() else home
        keyboard?.apply {
            kana = japanese
            composing = false
            this.home = letters
            pad = Layouts.padFor(info.inputType, resources.configuration.locales[0])
            page = letters
            shift = Shift.OFF
            enterAction = enterActionOf(info)
            // The number row on Auto: shown in portrait, left out in landscape. On a phone on its
            // side there is no room for it: the digits are on the top letters, held.
            numberRow = when (options.numberRow) {
                "on" -> !resources.configuration.isSideways
                "off" -> false
                else -> resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            }
            strip = idleStrip()
        }
    }

    /**
     * What the strip shows with nothing to suggest: the tool row, or, folded away by its ≡, the
     * bare strip (≡ and emoji), as on Laban Key. A text copied in the last minute, with nothing
     * typed since, takes the place of either as a chip (never in a password field, nor with the
     * clipboard history off, nor while a word is in progress).
     */
    private fun idleStrip(): Strip {
        val copied = justCopied.current()?.takeIf { options.clipboard && !maskedField && input.shown.isEmpty() }
        if (copied != null) return Strip.Copied(copied)
        return if (options.toolsHidden) BARE else Strip.Tools
    }

    /** The keyboard shows: the band is weighed again (the window's insets may have changed). */
    override fun onWindowShown() {
        super.onWindowShown()
        inputFrame?.claimInsets()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        handler.removeCallbacks(follow)
        followed = null
        input.finish()
        onDevice?.saveSoon()
        thumbs.clear()  // up to 400 KB each, and the panel is gone
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selected = newSelStart != newSelEnd
        // The space bar's slide and the cursor panel read the field again where they stop.
        if (movingCursor) {
            if (slide?.passed(newSelStart, newSelEnd) == false) slide = null
            cursorPanel?.hasSelection = selected
            return
        }
        // A report of this keyboard's own edits, on time or late: nothing else moved.
        val active = input
        val cursor = active.cursor()
        if (newSelStart == newSelEnd && cursor >= 0) {
            if (newSelStart == cursor) {
                expected.clear()
                if (candidatesStart >= 0) composingStart = candidatesStart
                // No word marked where there is one: the app wrote its text again and took the mark
                // off (or it is a field that doesn't say). The next letter would go in after it.
                else if (active.shown.isNotEmpty()) unmarked()
                return
            }
            val ours = expected.indexOf(newSelStart)
            if (ours >= 0) {
                repeat(ours + 1) { expected.removeFirst() }
                if (candidatesStart < 0 && active.shown.isNotEmpty()) unmarked()
                return
            }
        }
        // The cursor left the word in progress (a tap elsewhere): the word ends where it is.
        // Some editors (Compose's text fields) report an update without the composing region
        // while the cursor is still at the end of the word: that is not a move, and ending the
        // word there left Space nothing to fix ("teh" stayed "teh" on the phone).
        if (candidatesStart >= 0) composingStart = candidatesStart
        // Where the word ends: as reported, or from where it starts and what it shows now.
        val at = when {
            candidatesStart >= 0 -> candidatesEnd
            composingStart >= 0 -> composingStart + active.shown.length
            else -> -1
        }
        val inWord = at >= 0 && newSelStart == at && newSelEnd == at
        // A report from before the last keys, or the word is in the field with its earlier self.
        if (active.shown.isNotEmpty() && newSelStart == newSelEnd && cursor >= 0 && mend()) return
        if (active.shown.isEmpty()) composingStart = -1
        if (active.shown.isNotEmpty() && !inWord) {
            composingStart = -1
            active.leave()
            moved(newSelStart, reopen = newSelStart == newSelEnd)  // the context is what is before the cursor there
            return
        }
        if (active.shown.isNotEmpty()) return
        // No word in progress, and the field changed in a way this keyboard's edits don't
        // explain (an app cleared it after Send, select-all and delete, a tap elsewhere): what is
        // before the cursor is read again, once.
        if (cursor < 0 && newSelStart == newSelEnd) active.anchorAt(newSelStart) else moved(newSelStart, reopen = newSelStart == newSelEnd)
    }

    /**
     * The word in progress is before the cursor all the same: true, and what it looked like
     * earlier goes from before it. The app wrote its text again between two letters, so the first
     * stayed as text and the word was put in after it ("tthe").
     */
    private fun mend(): Boolean {
        val strays = input.strays()
        if (strays < 0) return false
        unmarked()
        if (strays == 0) return true
        val word = input.shown
        val ic = currentInputConnection ?: return false
        ic.beginBatchEdit()
        ic.finishComposingText()
        ic.deleteSurroundingText(strays + word.length, 0)
        ic.setComposingText(if (options.underline) word else SpannableString(word), 1)
        ic.endBatchEdit()
        composingStart = -1
        return true
    }

    /** The word in progress may have lost its mark: each key looks for the word from here on. */
    private fun unmarked() {
        rewrites = true
        adopted = input.shown
    }

    /** Where the cursor was put last, with whether a word may open there, until the field is read. */
    private var followed: Pair<Int, Boolean>? = null
    private var movedAt = -FOLLOW_MILLIS
    private val follow = Runnable { followNow() }

    /**
     * The cursor is somewhere else. A tap is read at once; a handle dragged through the text, which
     * reports each character it passes, once it rests (or at the next key): reading the field waits
     * for the app, which was drawing the drag.
     */
    private fun moved(cursor: Int, reopen: Boolean) {
        val now = SystemClock.uptimeMillis()
        val dragging = now - movedAt < FOLLOW_MILLIS
        movedAt = now
        followed = cursor to reopen
        handler.removeCallbacks(follow)
        if (dragging) handler.postDelayed(follow, FOLLOW_MILLIS) else followNow()
    }

    private fun followNow() {
        handler.removeCallbacks(follow)
        val (cursor, reopen) = followed ?: return
        refresh(cursor, reopen)
    }

    /**
     * The field changed under the typist: it reads what is before the cursor again. A cursor put
     * at the end of a word, or inside one (a tap there), opens it again, as Backspace into it
     * does. Not while the space bar moves the cursor: each step would open the word it passes.
     */
    private fun refresh(cursor: Int, reopen: Boolean) {
        followed = null
        expected.clear()
        adopted = null
        input.reset(cursor)
        if (reopen && !movingCursor && !selected) input.reopenBefore(editor.textAfter(1))
        showStrip()
    }

    /**
     * Before a key: where the cursor was put last is read if it wasn't yet, and a word adopted since
     * is given up if the field no longer has it there (an app may change its text and say nothing).
     */
    private fun catchUp() {
        followNow()
        val word = adopted ?: return
        adoptedEnd = -1
        val ic = currentInputConnection ?: return
        if (Build.VERSION.SDK_INT >= 31) {
            val near = ic.getSurroundingText(word.length, 0, 0)
            if (near != null && near.offset >= 0 && near.selectionStart == near.selectionEnd &&
                near.text.substring(0, near.selectionStart) == word
            ) {
                adoptedEnd = near.offset + near.selectionStart
                return
            }
        }
        if (editor.textBefore(word.length) == word) return
        adopted = null
        if (selected || input.resume(-1)) return
        input.reset()
        input.reopenBefore(editor.textAfter(1))
    }

    /** The space bar is moving the cursor (from [onCursorStart] to [onCursorEnd]). */
    private var movingCursor = false

    /** The strip has nothing to suggest: the tool row's place ([idleStrip]). */
    private var idle = true

    /**
     * One edit of the field by this keyboard: one selection update from the editor, at the
     * position the typist expects. It ends the chip of a text just copied.
     */
    private inline fun edit(block: () -> Unit) {
        justCopied.clear()
        catchUp()
        val ic = currentInputConnection
        ic?.beginBatchEdit()
        try {
            block()
        } finally {
            ic?.endBatchEdit()
        }
        if (rewrites && input.shown.isNotEmpty()) adopted = input.shown
        input.cursor().takeIf { it >= 0 }?.let {
            expected.addLast(it)
            while (expected.size > EXPECTED) expected.removeFirst()
        }
    }

    // ---- the keyboard's keys ------------------------------------------------------------------

    override fun onText(text: String) {
        val q = searchQuery
        if (q != null) {
            search(q + text)
            return
        }
        edit { input.text(text) }
        showStrip()
    }

    /** A letter tapped, with where on its key: the Latin typist weighs it for its typo fixes. */
    override fun onLetter(text: String, dx: Float, dy: Float, keyHeight: Float) {
        if (searchQuery != null || input !== typist) return onText(text)
        edit { typist.text(text, Touch(dx, dy, keyHeight)) }
        showStrip()
    }

    override fun onBackspace() {
        val q = searchQuery
        if (q != null) {
            search(q.dropLast(1))
            return
        }
        edit { input.backspace() }
        showStrip()
    }

    override fun onEnter() {
        if (searchQuery != null) {
            onSearchClose()
            return
        }
        edit { input.enter() }
        showStrip()
    }

    override fun onCandidate(slot: Int) {
        (input as? KanaTypist)?.let { k ->
            val c = kanaStrip.pick(slot) ?: return
            japaneseEmojiPicked(c.text)
            edit { k.pick(c) }
            showStrip()
            return
        }
        val pick = strip.pick(slot) ?: return
        edit {
            if (pick.emoji) {
                strip.putEmoji(typist, pick)
                addRecent(pick.text)
            } else if (pick.phrase != null) {
                typist.pickPhrase(pick.phrase)
            } else {
                typist.pick(pick.text)
            }
        }
        showStrip()
    }

    /** An emoji the Japanese strip offered was taken: a recent of the emoji panel (not a kaomoji). */
    private fun japaneseEmojiPicked(text: String) {
        if (kanaStrip.isEmoji(text) && emoji?.all?.any { it.text == text } == true) addRecent(text)
    }

    /** One of the panel's recents from here on; not from a field that keeps what is typed in it to itself. */
    private fun addRecent(text: String, tab: EmojiTab = EmojiTab.EMOJI) {
        if (!unlearned) memory.addRecent(text, tab)
    }

    /** A swipe left from Backspace: through the typist, so the words before the cursor stay right. */
    override fun onDeleteWord() {
        val q = searchQuery
        if (q != null) {
            search(q.trimEnd().dropLastWhile { !it.isWhitespace() })
            return
        }
        // The keyboard sends this only from ⌫, after the press's own deletion.
        edit { input.deleteWord(afterBackspace = true) }
        showStrip()
    }

    /**
     * Backspace held on: a word, as the swipe takes one (the first, what the letters left of
     * theirs). Where the field shows no text before the cursor (a terminal), or has a selection,
     * it stays the Backspace it was: a word deletion there did nothing.
     */
    override fun onHeldDeleteWord() {
        if (searchQuery == null && (selected || editor.textBefore(1).isEmpty())) onBackspace() else onDeleteWord()
    }

    /** An emoticon from the number row's second page: whole, as the emoji panel puts one in. */
    override fun onEmoticon(text: String) {
        val q = searchQuery
        if (q != null) {
            search(q + text)
            return
        }
        edit { input.insert(text) }
        showStrip()
    }

    /** A candidate from the more-suggestions panel, as a tap on a slot takes one. */
    override fun onMorePick(text: String) {
        val k = input as? KanaTypist
        if (k != null) {
            val c = kanaStrip.pick(text) ?: return
            japaneseEmojiPicked(c.text)
            edit { k.pick(c) }
        } else {
            edit { typist.pick(text) }
        }
        showStrip()
    }

    /**
     * A strip slot's remove mark: the word is forgotten from the personal words, as the settings'
     * list does it, and hidden, so that no model offers it (or the phrase) either.
     */
    override fun onRemove(text: String) {
        val od = onDevice ?: return
        if (' ' !in text) od.forget(text)
        od.hidden?.hide(text)
        showStrip()
    }

    /** The space bar's slide, or ◀ ▶, moves the focus between a Japanese conversion's phrases. */
    private var phraseSlide = false

    override fun onCursorStart() {
        if ((input as? KanaTypist)?.converting == true) {
            phraseSlide = true
            return
        }
        followNow()
        movingCursor = true
        slide = null
        input.finish()
        keyboard?.strip = idleStrip()
    }

    /**
     * The text the space bar's slide or the cursor panel goes through, from [offset] in the field:
     * where in it the cursor is ([at]), and where the selection began ([from], the same with none).
     */
    private class Slide(val text: String, val offset: Int, var from: Int, var at: Int) {
        private val steps = ArrayDeque<Pair<Int, Int>>().apply { add(place()) }

        private fun place() = offset + minOf(from, at) to offset + maxOf(from, at)

        fun to(from: Int, at: Int) {
            this.from = from
            this.at = at
            steps += place()
        }

        /** The editor says this is selected: a step of this slide, not a tap meanwhile. */
        fun passed(start: Int, end: Int): Boolean {
            val i = steps.indexOf(minOf(start, end) to maxOf(start, end))
            repeat(i) { steps.removeFirst() }
            return i >= 0
        }
    }

    /** Read at a slide's first step, and again after something else moved the cursor (null: to read). */
    private var slide: Slide? = null

    private fun readSlide(ic: InputConnection): Slide? {
        fun of(text: CharSequence, offset: Int, start: Int, end: Int): Slide? {
            if (start !in 0..text.length || end !in 0..text.length) return null
            val back = selecting && offset + end == selectFrom
            return Slide(text.toString(), offset, if (back) end else start, if (back) start else end).also { selectFrom = offset + it.from }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val near = ic.getSurroundingText(SLIDE, SLIDE, 0)
            if (near != null && near.offset >= 0) return of(near.text, near.offset, near.selectionStart, near.selectionEnd)
        }
        val all = ic.getExtractedText(ExtractedTextRequest(), 0)
        return of(all?.text ?: return null, maxOf(0, all.startOffset), all.selectionStart, all.selectionEnd)
    }

    /**
     * `dx` characters along the text, an emoji as one, and no further than its ends; with Select on,
     * the selection goes along, else what was selected ends on that side. False where the field
     * doesn't say where the cursor is.
     */
    private fun slideBy(ic: InputConnection, dx: Int): Boolean {
        val s = slide ?: readSlide(ic)?.also { slide = it } ?: return false
        val to = when {
            selecting || s.from == s.at -> stepped(s.text, s.at, dx)
            dx < 0 -> minOf(s.from, s.at)
            else -> maxOf(s.from, s.at)
        }
        val from = if (selecting) s.from else to
        if (to == s.at && from == s.from) {
            // The end of what was read: the text may go on past it.
            if (s.at == 0 && s.offset > 0 || s.at == s.text.length && s.text.length >= SLIDE) slide = null
            return true
        }
        if (!ic.setSelection(s.offset + from, s.offset + to)) return false
        s.to(from, to)
        return true
    }

    override fun onCursor(dx: Int) {
        if (phraseSlide) {
            kanaEdit { it.moveFocus(dx) }
            return
        }
        val ic = currentInputConnection ?: return
        if (!slideBy(ic, dx)) press(ic, if (dx < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, Math.abs(dx))
    }

    /**
     * An arrow, or Home and End, as the field's own keys (only it knows its lines), with Shift held
     * while Select is on. Not at the text's end: an arrow there is the app's, which goes to its next
     * button, and the keyboard closes.
     */
    private fun press(ic: InputConnection, code: Int, times: Int = 1) {
        val forward = code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_MOVE_END
        if ((if (forward) editor.textAfter(1) else editor.textBefore(1)).isEmpty()) return
        val shift = if (selecting) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        fun send(action: Int, key: Int, meta: Int) {
            val now = SystemClock.uptimeMillis()
            ic.sendKeyEvent(KeyEvent(now, now, action, key, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE))
        }
        if (selecting) send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, shift)
        repeat(times) {
            send(KeyEvent.ACTION_DOWN, code, shift)
            send(KeyEvent.ACTION_UP, code, shift)
        }
        if (selecting) send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        slide = null
    }

    /**
     * The cursor moved: what's before it now is the context for the next word, and the word it
     * stopped at opens, as after a tap.
     */
    override fun onCursorEnd() {
        if (phraseSlide) {
            phraseSlide = false
            return
        }
        movingCursor = false
        val at = slide?.let { it.offset + it.at } ?: -1
        slide = null
        refresh(at, reopen = true)
    }

    /** The strip's ⇤ or ⇥ after Space: the focused phrase shrinks or stretches by a kana. */
    override fun onResize(by: Int) = kanaEdit { it.resize(by) }

    /** The strip's ≡: the tool row. Where it was folded away, it stays out again. */
    override fun onStripMenu() {
        if (idle && options.toolsHidden) saveOptions(options.copy(toolsHidden = false))
        keyboard?.strip = Strip.Tools
    }

    /** The comma's menu, ⌨: Android's keyboard menu. */
    override fun onKeyboardMenu() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    /**
     * The comma's menu, a language, as on Laban Key. The word in progress ends first; the
     * field's text stays as it is, and the new keyboard goes on from the cursor.
     */
    override fun onLanguage(code: String) {
        if (code == options.language || code !in languages()) return
        val at = input.cursor()
        input.finish()
        saveOptions(options.copy(language = code))
        expected.clear()
        input.reset(at)
        keyboard?.apply {
            kana = input is KanaTypist
            // Between QWERTY and the 12-key pad: the letters' page changes (a field's pad stays).
            if (!home.isPad) {
                val onLetters = page == Page.LETTERS || page.isFlick
                home = lettersPage()
                if (onLetters) page = home
            }
        }
        showStrip()
    }

    /** The keyboard's own switches (language, the tool row folded) kept as settings. */
    private fun saveOptions(o: Options) {
        o.save(prefs())
        applyOptions(o)
    }

    override fun onTool(tool: Tool) {
        when (tool) {
            Tool.SETTINGS -> startActivity(
                Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            Tool.HIDE -> {
                saveOptions(options.copy(toolsHidden = true))
                keyboard?.strip = idleStrip()
            }
            Tool.EMOJI -> showEmoji()
            Tool.CLIPBOARD -> showClipboard()
            Tool.CURSOR -> showCursorPanel()
            Tool.ONE_HAND -> saveOptions(options.copy(oneHanded = !options.oneHanded))
        }
    }

    /** One-handed, the side the keys sit against; null at full width (off, or not portrait). */
    private fun handOf(o: Options): Hand? = when {
        !o.oneHanded || !portrait() -> null
        o.oneHandSide == "left" -> Hand.LEFT
        else -> Hand.RIGHT
    }

    private fun portrait() = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    private val handler = Handler(Looper.getMainLooper())
    private val stripTask = Runnable {
        // With text selected, the tools: a suggestion tapped would take the selection's place.
        val made = if (selected) Strip.Tools else (input as? KanaTypist)?.let { kanaStrip.make(it) } ?: strip.make(typist)
        idle = made == Strip.Tools
        keyboard?.strip = if (idle) idleStrip() else made
        autoCapitalise()
    }

    /** With auto-capitalise on: Shift for the first letter of a sentence. */
    private fun autoCapitalise() {
        val k = keyboard ?: return
        val on = options.autoCap == "always" || options.autoCap == "english" && options.language == "en"
        if (on && k.page == Page.LETTERS && k.shift == Shift.OFF && input.atSentenceStart()) k.shift = Shift.ONCE
    }

    /**
     * The strip follows the text, after it: the key's text goes to the field first, and when
     * keys come faster than the strip can follow, only the latest strip is worked out.
     */
    private fun showStrip() {
        keyboard?.composing = input.shown.isNotEmpty()
        keyboard?.converting = (input as? KanaTypist)?.converting == true
        handler.removeCallbacks(stripTask)
        handler.post(stripTask)
    }

    // ---- the 12-key pad (flick input) ---------------------------------------------------------

    override fun onKana(text: String) {
        if (input !is KanaTypist || searchQuery != null) return onText(text)
        kanaEdit { it.flick(text) }
    }

    /** The same key again in time: its kana steps on, or, if the reading changed since, starts anew. */
    override fun onKanaToggle(cycle: String) = kanaEdit { if (!it.step(cycle, 1)) it.flick(cycle.take(1)) }

    override fun onKanaBack() = kanaEdit { k -> k.lastKana?.let(Flick::toggleOf)?.let { k.step(it, -1) } }

    override fun onKanaMark() = kanaEdit { it.mark() }

    /** A 12-key pad's edit of the reading, where the Japanese typist types. */
    private inline fun kanaEdit(block: (KanaTypist) -> Unit) {
        val k = input as? KanaTypist ?: return
        if (searchQuery != null) return
        edit { block(k) }
        showStrip()
    }

    // ---- the cursor panel --------------------------------------------------------------------

    /** Select is on in the cursor panel: what moves the cursor selects, from [selectFrom] in the field. */
    private var selecting = false
        set(value) {
            field = value
            cursorPanel?.selecting = value
        }
    private var selectFrom = 0

    private fun showCursorPanel() {
        val panel = cursorPanel ?: return
        input.finish()
        onCursorStart()
        selecting = false
        panel.hasSelection = selected
        panel.canPaste = getSystemService(ClipboardManager::class.java)?.hasPrimaryClip() == true
        panel.holdMillis = options.holdMillis.toLong()
        emojiPanel?.visibility = View.GONE
        clipPanel?.visibility = View.GONE
        keyboard?.visibility = View.INVISIBLE
        panel.visibility = View.VISIBLE
    }

    override fun onCursorKey(key: CursorKey) {
        val ic = currentInputConnection ?: return
        when (key) {
            CursorKey.LEFT -> onCursor(-1)
            CursorKey.RIGHT -> onCursor(1)
            CursorKey.UP -> press(ic, KeyEvent.KEYCODE_DPAD_UP)
            CursorKey.DOWN -> press(ic, KeyEvent.KEYCODE_DPAD_DOWN)
            CursorKey.HOME -> press(ic, KeyEvent.KEYCODE_MOVE_HOME)
            CursorKey.END -> press(ic, KeyEvent.KEYCODE_MOVE_END)
            CursorKey.SELECT -> {
                slide = null
                if (!selecting) readSlide(ic)
                selecting = !selecting
            }
            CursorKey.ALL -> menu(ic, android.R.id.selectAll)
            CursorKey.COPY -> menu(ic, android.R.id.copy)
            CursorKey.CUT -> menu(ic, android.R.id.cut)
            CursorKey.PASTE -> menu(ic, android.R.id.paste)
            CursorKey.DELETE, CursorKey.ENTER -> {
                // The typist reads what is before the cursor where the panel put it.
                selecting = false
                slide = null
                refresh(-1, reopen = false)
                if (key == CursorKey.DELETE) edit { input.backspace() } else edit { input.enter() }
                input.leave()
            }
        }
    }

    /** One of the field's own menu's choices. */
    private fun menu(ic: InputConnection, choice: Int) {
        selecting = false
        slide = null
        ic.performContextMenuAction(choice)
        if (choice != android.R.id.paste && choice != android.R.id.selectAll) cursorPanel?.canPaste = true
    }

    // ---- the emoji panel ----------------------------------------------------------------------

    private fun showKeys() {
        emojiPanel?.visibility = View.GONE
        clipPanel?.visibility = View.GONE
        thumbs.clear()
        cursorPanel?.visibility = View.GONE
        selecting = false
        keyboard?.visibility = View.VISIBLE
    }

    private fun showEmoji() {
        val panel = emojiPanel ?: return
        for (t in EmojiTab.entries) panel.setRecents(t, memory.recents(t))
        panel.tones = memory.tones()
        if (panel.emoji.isEmpty()) panel.emoji = drawableEmoji.value
        panel.open()
        // The keys stay laid out (invisible), so the panel keeps their height.
        keyboard?.visibility = View.INVISIBLE
        panel.visibility = View.VISIBLE
    }

    override fun onEmoji(text: String, tab: EmojiTab) {
        edit { input.insert(text) }
        addRecent(text, tab)
        emojiPanel?.setRecents(tab, memory.recents(tab))
    }

    override fun onSkinTone(base: String, toned: String) {
        memory.setTone(base, toned)
        emojiPanel?.tones = memory.tones()
    }

    override fun onClosePanel() {
        val cursor = cursorPanel?.visibility == View.VISIBLE
        showKeys()
        if (cursor) onCursorEnd() else showStrip()
    }

    override fun onEmojiSearch() {
        showKeys()
        search("")
    }

    private fun search(query: String) {
        searchQuery = query
        val found = if (query.isBlank()) memory.recents() else emoji?.search(query).orEmpty()
        keyboard?.strip = Strip.Search(query, found)
    }

    override fun onSearchPick(emoji: String) {
        onEmoji(emoji)
    }

    override fun onSearchClose() {
        searchQuery = null
        showEmoji()
    }

    /**
     * The navigation bar over the keyboard: no scrim of its own (the keyboard's colour shows
     * through, as the band below the keys), and buttons that read on that colour.
     */
    private fun navBarButtons(palette: Palette) {
        val w = window?.window ?: return
        if (Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightNavigationBars = palette == Palette.LIGHT
    }

    // ---- personal words and shortcuts --------------------------------------------------------

    /** After the first unlock: the personal words and shortcuts, as the settings left them. */
    private fun loadOnDevice(info: EditorInfo) {
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return
        val od = onDevice ?: OnDevice(filesDir, prefs()).also { onDevice = it }
        od.refresh()
        strip.hidden = od.hidden?.let { h -> { text: String -> text in h } } ?: { false }
        val learning = options.learn
        typist.personal = if (learning) od.words else null
        // On its side the phone is held and reached for differently: taps there don't teach, or
        // follow, where they land upright.
        typist.touchSpots = if (learning && !resources.configuration.isSideways) od.spots else null
        models?.user = if (learning) od.words else null
        typist.shortcuts = if (options.shortcuts) od.shortcuts else null
        // Some fields ask for nothing to be learned, and nothing typed in this app's own fields is
        // (its Try-it field is for trying the keys, its lists hold words already).
        typist.learnHere = !unlearned && info.packageName != packageName
        // The Japanese keyboard's choices: used and learned as the personal words are.
        converter?.history = if (learning) od.japanese else null
        // The owner's own Japanese words: theirs to use whatever is learned.
        converter?.userWords = od.japaneseWords
        kana?.learnHere = typist.learnHere
    }

    // ---- the clipboard ------------------------------------------------------------------------

    private fun clipboard() = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** The history, once the phone has been unlocked (it lives in credential-encrypted storage). */
    private var clipsStamp = -1L

    /** Read again when the settings cleared it. */
    private fun history(): ClipHistory? {
        val stamp = OnDevice.clipsStamp(prefs())
        clips?.let { if (stamp == clipsStamp) return it }
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return null
        clipsStamp = stamp
        thumbs.clear()
        return ClipHistory(File(filesDir, CLIPS), clipImages(), clock, clipLife()).also { clips = it }
    }

    /** How long an unpinned clip stays, as the settings say: an hour or a day. */
    private fun clipLife() = if (options.clipDay) ClipHistory.DAY else ClipHistory.LIFE

    /** The history's images, in credential-encrypted storage beside it. */
    private fun clipImages() = ClipImages(File(filesDir, ClipImages.DIR))

    /** The panel's thumbnails while it is open: read off the main thread, null until they are there. */
    private val thumbs = HashMap<String, Bitmap?>()

    /** Copied images are read and kept off the main thread, one at a time. */
    private var worker: ExecutorService? = null

    private fun background(task: Runnable) {
        imageWork?.let { return it(task) }
        (worker ?: Executors.newSingleThreadExecutor().also { worker = it }).execute(task)
    }

    private fun onCopied() {
        // Whatever was copied before isn't on the clipboard any more: its chip goes, and this
        // copy's comes only if it may.
        justCopied.clear()
        if (keyboard?.strip is Strip.Copied) keyboard?.strip = idleStrip()
        // As the settings are now: the last field may have started before they changed, or none has yet.
        val saved = Options.load(prefs())
        options = options.copy(clipboard = saved.clipboard, clipDay = saved.clipDay)
        if (!options.clipboard) return
        val clip = clipboard().primaryClip ?: return
        val description = clip.description
        val sensitive = description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        val item = clip.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val text = item?.text
        if (ClipHistory.keep(text, sensitive, maskedField)) {
            val kept = text.toString().take(MAX_CLIP)
            // From an incognito field it is offered while it is new, and kept nowhere.
            if (!incognito) {
                history()?.add(kept, clock())
                showClips()
            }
            offerCopied(kept)
            return
        }
        // An image (a screenshot, a picture copied in a browser or gallery): from the system's
        // clipboard only, read through the content URI the app put there.
        val uri = item?.uri ?: return
        val mime = description?.let(::imageType) ?: return
        if (sensitive || maskedField || incognito || history() == null) return
        val images = clipImages()
        background {
            val stored = try {
                contentResolver.openInputStream(uri)?.let { images.store(it, mime) }
            } catch (e: Exception) {
                // Refused (no grant), gone, or not an image after all: not kept.
                null
            }
            if (stored != null) {
                handler.post {
                    if (images.file(stored.name).isFile) {
                        history()?.addImage(stored.name, stored.mime, clock())
                        showClips()
                    }
                }
            }
        }
    }

    /** A text just copied: the strip offers it as a chip, if it has nothing better to show. */
    private fun offerCopied(text: String) {
        justCopied.copied(text)
        handler.removeCallbacks(copiedEnd)
        handler.postDelayed(copiedEnd, JustCopied.LIFE)
        val k = keyboard ?: return
        val chip = idleStrip()
        if (chip is Strip.Copied && searchQuery == null && (k.strip == Strip.Tools || k.strip == BARE || k.strip is Strip.Copied)) k.strip = chip
    }

    /** The chip's minute is up: the strip without it. */
    private val copiedEnd = Runnable {
        if (keyboard?.strip is Strip.Copied) keyboard?.strip = idleStrip()
    }

    /** The strip's chip: the text just copied, pasted. */
    override fun onCopiedChip() {
        val text = justCopied.current() ?: return
        edit { input.insert(text) }
        showStrip()
    }

    /**
     * The panel shows the history as it is now; thumbnails of images gone from it are let go.
     * Reading it drops the unpinned clips past their time (an hour or a day, [ClipHistory.life]),
     * and the next one to go is timed, so a clip goes on time though nothing reads the history then.
     */
    private fun showClips() {
        val history = history()
        val now = history?.clips.orEmpty()
        thumbs.keys.retainAll(now.mapNotNull { it.image }.toSet())
        clipPanel?.clips = now
        clipPanel?.canPutBack = history?.canPutBack == true
        handler.removeCallbacks(clipsExpire)
        history?.nextExpiry()?.let { handler.postDelayed(clipsExpire, (it - clock()).coerceAtLeast(0L)) }
    }

    private val clipsExpire = Runnable { showClips() }

    private fun showClipboard() {
        val panel = clipPanel ?: return
        showClips()
        panel.thumbnail = ::thumbnail
        // Asked for before the panel is first drawn.
        panel.clips.forEach(::thumbnail)
        panel.canPaste = { clip -> clip.image == null || canInsert(fieldInfo, clip.mime) }
        // What is typed while such a field waits is not to be kept, and an edited clip is.
        panel.canEdit = !maskedField && !incognito
        emojiPanel?.visibility = View.GONE
        keyboard?.visibility = View.INVISIBLE
        panel.visibility = View.VISIBLE
    }

    private fun thumbnail(clip: Clip): Bitmap? {
        val name = clip.image ?: return null
        if (name !in thumbs) {
            thumbs[name] = null
            val images = clipImages()
            background {
                val read = images.thumbnail(name)
                handler.post {
                    if (read != null && name in thumbs) {
                        thumbs[name] = read
                        clipPanel?.invalidate()
                    }
                }
            }
        }
        return thumbs[name]
    }

    override fun onPaste(text: String) {
        edit { input.insert(text) }
    }

    /**
     * An image from the history, into the field as content (a FileProvider URI the app is
     * granted to read), where the field takes its type; elsewhere nothing.
     */
    override fun onPasteImage(clip: Clip) {
        val info = fieldInfo ?: return
        val mime = clip.mime ?: return
        val name = clip.image ?: return
        if (!canInsert(info, mime)) return
        val ic = currentInputConnection ?: return
        val file = clipImages().file(name).takeIf { it.isFile } ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName$IMAGES_AUTHORITY", file)
        edit { input.finish() }
        val content = InputContentInfoCompat(uri, ClipDescription("", arrayOf(mime)), null)
        InputConnectionCompat.commitContent(ic, info, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        showStrip()
    }

    override fun onPin(key: String, pinned: Boolean) {
        history()?.pin(key, pinned)
        showClips()
    }

    override fun onDelete(key: String) {
        history()?.delete(key)
        showClips()
    }

    /** The clip's text in an editor of its own; its Save leaves the text in [corrected]. */
    override fun onEdit(text: String) = ClipEditActivity.open(this, text)

    override fun onClearClips() {
        history()?.setAside()
        showClips()
        handler.removeCallbacks(clipsLetGo)
        handler.postDelayed(clipsLetGo, PUT_BACK_MILLIS)
    }

    /** The bin's corner again within [PUT_BACK_MILLIS]: the clips it cleared come back. */
    override fun onPutBackClips() {
        handler.removeCallbacks(clipsLetGo)
        history()?.putBack()
        showClips()
    }

    /** What the bin cleared can't come back any more: the time is up, or another field has the keyboard. */
    private val clipsLetGo = Runnable { letClipsGo() }

    private fun letClipsGo() {
        handler.removeCallbacks(clipsLetGo)
        val h = clips?.takeIf { it.canPutBack } ?: return
        h.letGo()
        showClips()
    }

    // ---- settings -----------------------------------------------------------------------------

    /** Device-protected storage: the keyboard runs before the phone's first unlock. */
    private fun prefs() = createDeviceProtectedStorageContext().getSharedPreferences("keyboard", MODE_PRIVATE)

    private val memory by lazy { EmojiMemory(prefs()) }

    private fun savedPalette(): Palette = when (Options.load(prefs()).theme) {
        "light" -> Palette.LIGHT
        "system" -> if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) Palette.DARK else Palette.LIGHT
        else -> Palette.DARK
    }

    /**
     * The settings, as the settings screen left them: read when a field starts. A new typing
     * method needs a new core state (and a typist around it).
     */
    private fun applyOptions(saved: Options) {
        // Japanese saved, and no dictionary to type it with: Vietnamese.
        val o = if (saved.language in languages()) saved else saved.copy(language = Options().language)
        val languageChanged = o.language != options.language
        options = o
        // A clip's time to go follows the setting at once: past it, it goes now; the next is timed.
        clips?.let { h ->
            if (h.life != clipLife()) {
                h.life = clipLife()
                showClips()
            }
        }
        // The Japanese keyboard: its own typist where it types, plain English letters elsewhere.
        val typesKana = kana != null
        kana = if (o.language in Options.JAPANESE) kana ?: converter?.let { KanaTypist(editor, it) } else null
        // Its emoji are read while the first reading is typed, not at its first letter.
        if (kana != null && !typesKana) thread(name = "xrnkey-ja-emoji") { japaneseEmoji.value }
        kana?.learnHere = typist.learnHere
        kanaStrip.nextWords = o.nextWord
        kanaStrip.emojiSuggestions = o.emojiSuggestions
        val inEnglish = o.language == "en" || o.language in Options.JAPANESE
        // The English keyboard: no marks, and the English model alone.
        val mode = if (inEnglish) TypingState.PLAIN else if (o.vni) TypingState.VNI else TypingState.TELEX
        val scoring = if (inEnglish) english else models
        if (state?.mode != mode) {
            typist.finish()
            state?.close()
            state = TypingState(mode).also { it.useModels(scoring) }
            val old = typist
            typist = Typist(state, editor, scoring).also {
                it.raw = old.raw
                it.autoCorrect = old.autoCorrect
                it.personal = old.personal
                it.touchSpots = old.touchSpots
                it.shortcuts = old.shortcuts
                it.learnHere = old.learnHere
            }
        }
        if (languageChanged) {
            val hidden = strip.hidden
            strip = StripMaker(scoring, emojiIndex::value).also { it.hidden = hidden }
        }
        state?.setOption(TypingState.OPT_MODERN_STYLE, o.modernTones)
        typist.keepForeign = o.keepForeign
        state?.setOption(TypingState.OPT_FREE_MARKING, o.freeMarking)
        state?.setOption(TypingState.OPT_W_SHORTCUT, o.wShortcut)
        // The typo channel inside restoration only works where Space restores every word.
        models?.correction = if (o.tonesOnSpace == Typist.TONES_ALWAYS) o.correction else Models.CORRECT_OFF
        // English words aren't restored, only fixed ("teh" -> "the").
        typist.tonesOnSpace = if (inEnglish) Typist.TONES_OFF else o.tonesOnSpace
        typist.correctWrong = o.correction
        typist.doubleSpace = o.doubleSpace
        typist.english = inEnglish
        strip.suggestions = o.suggestions
        strip.emojiSuggestions = o.emojiSuggestions
        strip.nextWords = o.nextWord
        val palette = savedPalette()
        keyboard?.apply {
            this.palette = palette
            keyPreview = o.keyPopup
            holdMillis = o.holdMillis.toLong()
            holdDigits = o.holdDigits
            spaceSwipe = o.spaceSwipe
            commaHold = o.commaHold
            language = o.language
            languages = languages()
            toggleInput = o.kanaToggle
            heightPercent = o.height
            tools = if (portrait()) Tool.entries else Tool.entries - Tool.ONE_HAND
        }
        inputFrame?.hand = handOf(o)
        emojiPanel?.palette = palette
        clipPanel?.palette = palette
        cursorPanel?.palette = palette
        inputFrame?.palette = palette
        navBarButtons(palette)
    }

    companion object {
        /** The bare strip: ≡ and the emoji button, nothing between. */
        val BARE = Strip.Candidates(null, null, null)

        /** ClipDescription.EXTRA_IS_SENSITIVE (API 33), by name so older phones read it too. */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

        /**
         * For the tests: each model asset by name, as AssetManager.openFd gives it on the phone (a
         * descriptor, an offset and a length), from a file the test lays out. Robolectric's own
         * assets can't be opened that way.
         */
        internal var modelAssets: ((String) -> AssetFileDescriptor)? = null
        const val CLIPS = "clips.tsv"

        /** A clip's text as its editor saved it, until the next field takes it for the strip's chip. */
        internal var corrected: String? = null

        /** How long the clipboard panel's bin can be undone. */
        internal const val PUT_BACK_MILLIS = 5_000L

        /** For the tests: copied images kept right away, not on the worker thread. */
        internal var imageWork: ((Runnable) -> Unit)? = null

        /** The time clips are copied at and go by (ms); the tests set their own. */
        internal var clock: () -> Long = System::currentTimeMillis

        /** The clipboard images' FileProvider, after the package name (the manifest's authority). */
        const val IMAGES_AUTHORITY = ".clips"

        /** The image type a clip names, if it is an image (the file's own bytes have the last word). */
        fun imageType(d: ClipDescription): String? =
            (0 until d.mimeTypeCount).map { d.getMimeType(it) }.firstOrNull { it.startsWith("image/") }

        /** Whether the field takes content of [mime] (EditorInfo.contentMimeTypes, patterns allowed). */
        fun canInsert(info: EditorInfo?, mime: String?): Boolean {
            if (info == null || mime == null) return false
            return EditorInfoCompat.getContentMimeTypes(info).any { ClipDescription.compareMimeTypes(mime, it) }
        }

        /** The Japanese dictionary's asset (data/ja/README.md). */
        const val JAPANESE = "ja.xkdic"

        /**
         * A Japanese conversion's composing text: the focused phrase on a tint of [accent], as
         * Gboard marks it, the whole underlined if [underline]. Framework spans only (they cross
         * to the app), flagged as composing, so the editor drops them with the composing text.
         */
        fun phrasesText(text: String, focus: IntRange, underline: Boolean, accent: Int): SpannableString {
            val s = SpannableString(text)
            val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING
            if (underline) s.setSpan(UnderlineSpan(), 0, text.length, flags)
            if (!focus.isEmpty() && focus.last < text.length) {
                s.setSpan(BackgroundColorSpan((accent and 0x00FFFFFF) or 0x55000000), focus.first, focus.last + 1, flags)
            }
            return s
        }

        /** Edits whose selection updates may still be on their way. */
        private const val EXPECTED = 32

        /** Two moves of the cursor this close are a handle being dragged. */
        internal const val FOLLOW_MILLIS = 120L

        /** How much of the text each side of the cursor a slide reads at a time. */
        internal const val SLIDE = 1_000

        /** `steps` characters from `at` in `text` (back when negative), an emoji as one, within its ends. */
        internal fun stepped(text: String, at: Int, steps: Int): Int {
            val characters = BreakIterator.getCharacterInstance()
            characters.setText(text)
            var i = at
            repeat(Math.abs(steps)) {
                val next = if (steps < 0) characters.preceding(i) else characters.following(i)
                if (next == BreakIterator.DONE) return i
                i = next
            }
            return i
        }
        private const val MAX_CLIP = 20_000

        fun isPassword(info: EditorInfo): Boolean {
            val cls = info.inputType and InputType.TYPE_MASK_CLASS
            val variation = info.inputType and InputType.TYPE_MASK_VARIATION
            return when (cls) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }

        fun isAddress(info: EditorInfo): Boolean {
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            val variation = info.inputType and InputType.TYPE_MASK_VARIATION
            return variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        }

        /**
         * What is typed in the field is not to be learned from: a password, a field that asks for no
         * personalised learning (incognito), an app's field that asks for no suggestions (a login
         * name, a code, a command), and one that takes keys rather than text (a terminal). A web
         * page's field is learned from whatever it says of suggestions: Chromium's browsers and web
         * views say it for `autocomplete="off"`, which is about filling the field in, and search and
         * chat boxes on pages have it.
         */
        fun isUnlearned(info: EditorInfo): Boolean {
            if (isPassword(info) || info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return true
            if (info.inputType == InputType.TYPE_NULL) return true
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            return info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 &&
                info.inputType and InputType.TYPE_MASK_VARIATION != InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        }

        fun enterActionOf(info: EditorInfo): EnterAction {
            if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterAction.NEWLINE
            return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_SEND -> EnterAction.SEND
                EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH
                EditorInfo.IME_ACTION_GO -> EnterAction.GO
                EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT
                EditorInfo.IME_ACTION_DONE -> EnterAction.DONE
                else -> EnterAction.NEWLINE
            }
        }
    }
}
