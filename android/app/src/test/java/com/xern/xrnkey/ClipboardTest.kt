package com.xern.xrnkey

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import com.xern.xrnkey.clip.Clip
import com.xern.xrnkey.clip.ClipHistory
import com.xern.xrnkey.ime.XrnkeyService
import com.xern.xrnkey.keyboard.ClipboardPanelView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class ClipboardTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The clips below were copied in the minutes before this (ClipHistory.LIFE is an hour). */
    private val soon = { 1_000L }

    @Test
    fun historyIsNewestFirstKeepsPinsAndSurvivesARestart() {
        val f = File(tmp.root, "clips.tsv")
        val h = ClipHistory(f, clock = soon)
        h.add("Hẹn 7 giờ\nở quán cũ", 1)
        h.add("tab\there \\ back", 2)
        h.add("Hẹn 7 giờ\nở quán cũ", 3)  // copied again: to the top, once
        h.add("   ", 4)
        assertEquals(listOf("Hẹn 7 giờ\nở quán cũ", "tab\there \\ back"), h.clips.map { it.text })
        h.pin("tab\there \\ back", true)
        h.clear()
        assertEquals(listOf(Clip("tab\there \\ back", 2, pinned = true)), h.clips)
        h.add("mới", 5)
        assertEquals(h.clips, ClipHistory(f, clock = soon).clips)
        repeat(ClipHistory.MAX + 5) { h.add("clip $it", 10L + it) }
        assertEquals(ClipHistory.MAX + 1, h.clips.size)  // the pinned one stays on top of the limit
        assertTrue(h.clips.any { it.pinned })
        h.delete("tab\there \\ back")
        assertFalse(ClipHistory(f, clock = soon).clips.any { it.pinned })
    }

    /**
     * Unpinned clips go an hour after they were copied, as in Gboard: a one-time code or an
     * account number copied from a chat that doesn't mark it sensitive stayed for weeks (50 texts
     * of history). Pinned clips stay. The times are a made-up clock's.
     */
    @Test
    fun unpinnedClipsGoAnHourAfterTheyWereCopied() {
        val start = 1_700_000_000_000L
        var now = start
        val f = File(tmp.root, "clips.tsv")
        val h = ClipHistory(f, clock = { now })
        h.add("482913", now)  // a made-up one-time code
        h.add("Hẹn 7 giờ", now + 1_000)
        h.pin("Hẹn 7 giờ", true)
        now += 20 * 60_000L
        h.add("0901 234 567", now)
        assertEquals(start + ClipHistory.LIFE, h.nextExpiry())
        now = start + ClipHistory.LIFE - 1
        assertEquals(listOf("0901 234 567", "Hẹn 7 giờ", "482913"), h.clips.map { it.text })
        now += 1
        assertEquals(listOf("0901 234 567", "Hẹn 7 giờ"), h.clips.map { it.text })
        assertFalse(f.readText().contains("482913"))  // gone from the file too
        assertEquals(start + 20 * 60_000L + ClipHistory.LIFE, h.nextExpiry())
        // Read again after a restart, an hour on: only the pinned one.
        now += ClipHistory.LIFE
        assertEquals(listOf("Hẹn 7 giờ"), ClipHistory(f, clock = { now }).clips.map { it.text })
        assertEquals(listOf("Hẹn 7 giờ"), h.clips.map { it.text })
        assertEquals(null, h.nextExpiry())
        // A clip dated more than an hour ahead (the clock was put back since) goes too.
        h.add("ahead", now + 2 * ClipHistory.LIFE)
        assertEquals(listOf("Hẹn 7 giờ"), h.clips.map { it.text })
        // Unpinned, the last one goes on its hour as well.
        h.pin("Hẹn 7 giờ", false)
        assertTrue(h.clips.isEmpty())
    }

    /**
     * Where the settings keep clips a day, an unpinned clip stays past its hour and goes on its
     * day; set back to an hour, it goes at once.
     */
    @Test
    fun unpinnedClipsStayADayWhereTheSettingsSaySo() {
        val start = 1_700_000_000_000L
        var now = start
        val f = File(tmp.root, "clips.tsv")
        val h = ClipHistory(f, clock = { now }).also { it.life = ClipHistory.DAY }
        h.add("482913", now)
        assertEquals(start + ClipHistory.DAY, h.nextExpiry())
        now += 2 * ClipHistory.LIFE
        assertEquals(listOf("482913"), h.clips.map { it.text })
        now = start + ClipHistory.DAY - 1
        assertEquals(listOf("482913"), h.clips.map { it.text })
        now += 1
        assertTrue(h.clips.isEmpty())
        h.add("0901 234 567", now)
        now += 2 * ClipHistory.LIFE
        assertEquals(listOf("0901 234 567"), h.clips.map { it.text })
        h.life = ClipHistory.LIFE
        assertTrue(h.clips.isEmpty())
    }

    /**
     * The keyboard keeps a clip a day where the settings say so, on its own timer too; set back
     * to an hour, the clip goes when the next field starts.
     */
    @Test
    fun theKeyboardKeepsAClipADayWhenSet() {
        var now = 1_700_000_000_000L
        XrnkeyService.clock = { now }
        val prefs = Options.prefs(RuntimeEnvironment.getApplication())
        try {
            Options(clipDay = true).save(prefs)
            val s = service()
            s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            val file = File(s.filesDir, "clips.tsv")
            copy("482913")
            shadowOf(Looper.getMainLooper()).idle()
            now += 2 * ClipHistory.LIFE
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(2))
            assertTrue(file.readText().contains("482913"))
            Options(clipDay = false).save(prefs)
            s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(file.readText().contains("482913"))
            s.onDestroy()
        } finally {
            XrnkeyService.clock = System::currentTimeMillis
            Options().save(prefs)
        }
    }

    /**
     * With "1 day" set, a clip copied two hours ago is still there when the keyboard starts again
     * (HyperOS ends the keyboard's process often) and reads the history from its file. The
     * history used to expire with the hour while it was being read, before the day was set, and
     * wrote the file without it.
     */
    @Test
    fun aClipKeptADayOutlivesTheKeyboardStartingAgain() {
        var now = 1_700_000_000_000L
        XrnkeyService.clock = { now }
        val prefs = Options.prefs(RuntimeEnvironment.getApplication())
        try {
            Options(clipDay = true).save(prefs)
            val s = service()
            s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            val file = File(s.filesDir, "clips.tsv")
            copy("482913")
            shadowOf(Looper.getMainLooper()).idle()
            s.onDestroy()
            now += 2 * ClipHistory.LIFE
            val again = service()
            again.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(file.readText().contains("482913"))
            again.onDestroy()
        } finally {
            XrnkeyService.clock = System::currentTimeMillis
            Options().save(prefs)
        }
    }

    /** A history read from its file with a day's life keeps the clips under a day old. */
    @Test
    fun aHistoryReadWithADaysLifeKeepsItsClips() {
        var now = 1_700_000_000_000L
        val f = File(tmp.root, "clips.tsv")
        ClipHistory(f, clock = { now }, life = ClipHistory.DAY).add("482913", now)
        now += 2 * ClipHistory.LIFE
        assertEquals(listOf("482913"), ClipHistory(f, clock = { now }, life = ClipHistory.DAY).clips.map { it.text })
        assertTrue(f.readText().contains("482913"))
        assertTrue(ClipHistory(f, clock = { now }).clips.isEmpty())
    }

    /**
     * The keyboard drops a clip on its hour though nothing opens the panel: the clip copied at
     * the made-up clock's start is gone from the file once an hour has passed on the keyboard's
     * own timer, and the one copied later stays until its own hour.
     */
    @Test
    fun theKeyboardDeletesAClipOnItsHour() {
        var now = 1_700_000_000_000L
        XrnkeyService.clock = { now }
        try {
            val s = service()
            s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            val file = File(s.filesDir, "clips.tsv")
            copy("482913")
            shadowOf(Looper.getMainLooper()).idle()
            now += 30 * 60_000L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(30))
            copy("0901 234 567")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(file.readText().contains("482913"))
            now += 30 * 60_000L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(30))
            assertFalse(file.readText().contains("482913"))
            assertTrue(file.readText().contains("0901 234 567"))
            now += 30 * 60_000L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(30))
            assertFalse(file.readText().contains("0901 234 567"))
            s.onDestroy()
        } finally {
            XrnkeyService.clock = System::currentTimeMillis
        }
    }

    private fun service(): XrnkeyService = Robolectric.setupService(XrnkeyService::class.java)

    private fun history(s: XrnkeyService) = ClipHistory(File(s.filesDir, "clips.tsv")).clips.map { it.text }

    private fun copy(text: String, sensitive: Boolean = false) {
        val cm = RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("", text)
        if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(XrnkeyService.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
    }

    @Test
    fun sensitiveClipsAndPasswordFieldsStayOutOfTheHistory() {
        val s = service()
        copy("số tài khoản 0000 1111")
        copy("hunter2-made-up", sensitive = true)
        s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, false)
        copy("copied-in-a-password-field")
        s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
        copy("bình thường")
        assertEquals(listOf("bình thường", "số tài khoản 0000 1111"), history(s))
        s.onDestroy()
    }

    /**
     * A copy is left out for a password field only while that field has the input. The keyboard went
     * by "what is typed goes in as it is", which number and phone pads are too, and which stayed so
     * after the field had gone: after a PIN, everything copied with the keyboard away was lost.
     */
    @Test
    fun onlyAPasswordFieldKeepsACopyOutAndOnlyWhileItHasTheInput() {
        fun of(type: Int) = EditorInfo().apply { inputType = type }
        val s = service()
        val pin = of(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        s.onStartInput(pin, false)
        s.onStartInputView(pin, false)
        copy("copied-in-a-pin-field")
        s.onFinishInputView(true)
        s.onFinishInput()
        copy("sau khi nhập PIN")
        val phone = of(InputType.TYPE_CLASS_PHONE)
        s.onStartInput(phone, false)
        s.onStartInputView(phone, false)
        copy("0901 234 567")
        assertEquals(listOf("0901 234 567", "sau khi nhập PIN"), history(s))
        // The password field has the input, though its keyboard was never opened.
        s.onFinishInputView(true)
        s.onFinishInput()
        s.onStartInput(pin, false)
        copy("copied-with-the-keyboard-away")
        assertEquals(listOf("0901 234 567", "sau khi nhập PIN"), history(s))
        s.onDestroy()
    }

    /**
     * A copy goes by the settings as they are when it is made. The keyboard went by what the last
     * field had read: turned off, the history still took what was copied before the next field, and
     * a keyboard just started again (none yet) took it always, and for an hour where a day is set.
     */
    @Test
    fun aCopyGoesByTheSettingsAsTheyAreNow() {
        var now = 1_700_000_000_000L
        XrnkeyService.clock = { now }
        val prefs = Options.prefs(RuntimeEnvironment.getApplication())
        try {
            Options(clipDay = true).save(prefs)
            val s = service()
            val file = File(s.filesDir, "clips.tsv")
            s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
            copy("while it is on")
            Options(clipDay = true, clipboard = false).save(prefs)
            copy("after it was turned off")
            assertEquals(listOf("while it is on"), file.readLines().map { it.substringAfterLast('\t') })
            s.onDestroy()
            val again = service()
            copy("before the first field")
            assertEquals(listOf("while it is on"), file.readLines().map { it.substringAfterLast('\t') })
            Options(clipDay = true).save(prefs)
            now += 2 * ClipHistory.LIFE
            copy("two hours on")
            assertEquals(listOf("two hours on", "while it is on"), file.readLines().map { it.substringAfterLast('\t') })
            again.onDestroy()
        } finally {
            XrnkeyService.clock = System::currentTimeMillis
            Options().save(prefs)
        }
    }

    /**
     * A field that asks for no learning (an incognito tab, a secret chat) leaves nothing behind: a
     * text copied from it is offered as the strip's chip and not kept in the history, and an emoji
     * typed there, or in a password field, is none of the panel's recents. Both were stored.
     */
    @Test
    fun anIncognitoFieldLeavesNoClipAndNoRecentEmoji() {
        val s = service()
        val frame = s.onCreateInputView() as android.view.ViewGroup
        val keys = (0 until frame.childCount).map(frame::getChildAt).filterIsInstance<com.xern.xrnkey.keyboard.KeyboardView>().single()
        val memory = com.xern.xrnkey.ime.EmojiMemory(Options.prefs(RuntimeEnvironment.getApplication()))
        fun start(type: Int, ime: Int = 0) = EditorInfo().apply {
            inputType = type
            imeOptions = ime
        }.let {
            s.onStartInput(it, false)
            s.onStartInputView(it, false)
        }
        start(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        copy("đoạn chat bí mật")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(com.xern.xrnkey.keyboard.Strip.Copied("đoạn chat bí mật"), keys.strip)
        s.onEmoji("🤫", com.xern.xrnkey.keyboard.EmojiTab.EMOJI)
        start(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        s.onEmoji("🔑", com.xern.xrnkey.keyboard.EmojiTab.EMOJI)
        assertEquals(emptyList<String>(), history(s))
        assertEquals(emptyList<String>(), memory.recents())
        start(InputType.TYPE_CLASS_TEXT)
        copy("bình thường")
        s.onEmoji("😀", com.xern.xrnkey.keyboard.EmojiTab.EMOJI)
        assertEquals(listOf("bình thường"), history(s))
        assertEquals(listOf("😀"), memory.recents())
        s.onDestroy()
    }

    @Test
    fun theFilterOnItsOwn() {
        assertTrue(ClipHistory.keep("abc", sensitive = false, fromPasswordField = false))
        assertFalse(ClipHistory.keep("abc", sensitive = true, fromPasswordField = false))
        assertFalse(ClipHistory.keep("abc", sensitive = false, fromPasswordField = true))
        assertFalse(ClipHistory.keep(null, sensitive = false, fromPasswordField = false))
    }

    @Test
    fun thePanelPastesPinsDeletesAndClears() {
        val events = mutableListOf<String>()
        val p = ClipboardPanelView(RuntimeEnvironment.getApplication())
        p.clips = listOf(Clip("một", 3), Clip("hai", 2, pinned = true), Clip("ba", 1))
        p.listener = object : ClipboardPanelView.Listener {
            override fun onPaste(text: String) { events += "paste $text" }
            override fun onPin(text: String, pinned: Boolean) { events += "pin $text $pinned" }
            override fun onDelete(text: String) { events += "delete $text" }
            override fun onEdit(text: String) { events += "edit $text" }
            override fun onClearClips() { events += "clear" }
            override fun onClosePanel() { events += "close" }
        }
        p.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(954, MeasureSpec.EXACTLY))
        p.layout(0, 0, 1080, 954)
        // dp = 3: header 144 px, gap 24, cards 516 x 252, two to a row.
        p.tap(200f, 250f)               // the first card
        p.tap(800f, 250f)               // the second
        p.hold(0)
        p.tap(282f - 156f, 168f + 126f)  // pin, left of the card's centre
        p.hold(0)
        p.tap(282f, 168f + 126f)         // edit, in its middle
        p.hold(2)
        p.tap(282f + 156f, 444f + 126f)  // delete, right of the third card's centre
        p.tap(1040f, 70f)               // clear
        p.tap(30f, 70f)                 // ABC
        assertEquals(listOf("paste một", "paste hai", "pin một true", "edit một", "delete ba", "clear", "close"), events)
    }

    /** An image's card has no pencil, nor any card where texts can't be edited: pin and delete, closer in. */
    @Test
    fun onlyATextWhereItMayBeKeptCanBeEdited() {
        val events = mutableListOf<String>()
        val p = ClipboardPanelView(RuntimeEnvironment.getApplication())
        p.listener = object : ClipboardPanelView.Listener {
            override fun onPin(key: String, pinned: Boolean) { events += "pin" }
            override fun onDelete(key: String) { events += "delete" }
            override fun onEdit(text: String) { events += "edit" }
        }
        p.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(954, MeasureSpec.EXACTLY))
        p.layout(0, 0, 1080, 954)
        fun holdAndTapAll() {
            for (x in listOf(282f - 90f, 282f, 282f + 90f)) {
                p.hold(0)
                p.tap(x, 168f + 126f)
            }
        }
        p.clips = listOf(Clip("", 3, image = "c0ffee.png", mime = "image/png"))
        holdAndTapAll()
        p.clips = listOf(Clip("một", 3))
        p.canEdit = false
        holdAndTapAll()
        assertEquals(listOf("pin", "delete", "pin", "delete"), events)
    }

    /** A corrected text takes its clip's place, at the top and pinned if that was; a blank one changes nothing. */
    @Test
    fun aCorrectedClipTakesItsPlace() {
        val f = File(tmp.root, "clips.tsv")
        val h = ClipHistory(f, clock = soon)
        h.add("Hẹn 7 gờ", 1)
        h.pin("Hẹn 7 gờ", true)
        h.add("hai", 2)
        h.edit("Hẹn 7 gờ", "  ", 3)
        assertEquals(listOf("hai", "Hẹn 7 gờ"), h.clips.map { it.text })
        h.edit("Hẹn 7 gờ", "Hẹn 7 giờ", 3)
        assertEquals(listOf(Clip("Hẹn 7 giờ", 3, pinned = true), Clip("hai", 2)), h.clips)
        assertEquals(h.clips, ClipHistory(f, clock = soon).clips)
        // Corrected to a text there already: once. Its clip gone meanwhile: a new one.
        h.edit("hai", "Hẹn 7 giờ", 4)
        assertEquals(listOf(Clip("Hẹn 7 giờ", 4, pinned = true)), h.clips)
        h.edit("gone", "ba", 5)
        assertEquals(listOf("ba", "Hẹn 7 giờ"), h.clips.map { it.text })
    }

    /** The bin's corner undoes it while the clips can come back: then it is no bin, even with a new clip. */
    @Test
    fun theBinsCornerBringsTheClipsBack() {
        val events = mutableListOf<String>()
        val p = ClipboardPanelView(RuntimeEnvironment.getApplication())
        p.listener = object : ClipboardPanelView.Listener {
            override fun onClearClips() { events += "clear" }
            override fun onPutBackClips() { events += "back" }
        }
        p.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(954, MeasureSpec.EXACTLY))
        p.layout(0, 0, 1080, 954)
        p.tap(1040f, 70f)       // nothing to clear
        p.canPutBack = true
        p.tap(1040f, 70f)
        p.clips = listOf(Clip("mới", 4))
        p.tap(1040f, 70f)
        p.canPutBack = false
        p.tap(1040f, 70f)
        assertEquals(listOf("back", "back", "clear"), events)
    }

    /**
     * Cleared clips come back in their places, around what was copied meanwhile; let go, they
     * don't. They are out of the file at once, so nothing brings them back after a restart.
     */
    @Test
    fun clearedClipsComeBackInTheirPlaces() {
        var now = 1_000L
        val f = File(tmp.root, "clips.tsv")
        val h = ClipHistory(f, clock = { now })
        h.add("một", 1)
        h.add("hai", 2)
        h.pin("hai", true)
        h.add("ba", 3)
        val before = h.clips
        h.setAside()
        assertEquals(listOf("hai"), h.clips.map { it.text })
        assertEquals(listOf("hai"), ClipHistory(f, clock = { now }).clips.map { it.text })
        assertTrue(h.canPutBack)
        h.putBack()
        assertEquals(before, h.clips)
        assertEquals(before, ClipHistory(f, clock = { now }).clips)
        assertFalse(h.canPutBack)
        // One copied again meanwhile is there once, on top.
        h.setAside()
        h.add("một", 9)
        h.putBack()
        assertEquals(listOf("một", "ba", "hai"), h.clips.map { it.text })
        // Let go: gone.
        h.setAside()
        h.letGo()
        h.putBack()
        assertEquals(listOf("hai"), h.clips.map { it.text })
        // Past its hour meanwhile, a clip stays gone.
        h.add("cũ", now)
        h.setAside()
        now += ClipHistory.LIFE
        h.putBack()
        assertEquals(listOf("hai"), h.clips.map { it.text })
        assertFalse(f.readText().contains("cũ"))
    }

    /** The keyboard brings them back for five seconds, and not once another field has it. */
    @Test
    fun theKeyboardsBinCanBeUndoneForFiveSeconds() {
        val s = service()
        fun start() = s.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, false)
        start()
        fun copied(text: String) {
            copy(text)
            shadowOf(Looper.getMainLooper()).idle()
        }
        copied("bình thường")
        s.onClearClips()
        assertEquals(emptyList<String>(), history(s))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4_900))
        s.onPutBackClips()
        assertEquals(listOf("bình thường"), history(s))
        // The first clear's five seconds end nothing after that.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("bình thường"), history(s))
        s.onClearClips()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_100))
        s.onPutBackClips()
        assertEquals(emptyList<String>(), history(s))
        copied("lần nữa")
        s.onClearClips()
        start()
        s.onPutBackClips()
        assertEquals(emptyList<String>(), history(s))
        s.onDestroy()
    }

    /** A finger that stopped the moving list used to paste the card under it into the field. */
    @Test
    fun aTapThatStopsAScrollPastesNothing() {
        val pasted = mutableListOf<String>()
        val p = ClipboardPanelView(RuntimeEnvironment.getApplication())
        p.clips = (40L downTo 1L).map { Clip("clip $it", it) }
        p.listener = object : ClipboardPanelView.Listener {
            override fun onPaste(text: String) { pasted += text }
            override fun onPin(text: String, pinned: Boolean) = Unit
            override fun onDelete(text: String) = Unit
            override fun onClearClips() = Unit
            override fun onClosePanel() = Unit
        }
        p.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(954, MeasureSpec.EXACTLY))
        p.layout(0, 0, 1080, 954)
        var t = 0L
        fun touch(action: Int, y: Float) = MotionEvent.obtain(0, t, action, 200f, y, 0).let { p.onTouchEvent(it); it.recycle() }
        fun tap() {
            touch(MotionEvent.ACTION_DOWN, 500f)
            t += 40
            touch(MotionEvent.ACTION_UP, 500f)
        }
        touch(MotionEvent.ACTION_DOWN, 900f)
        for (i in 1..5) {
            t += 10
            touch(MotionEvent.ACTION_MOVE, 900f - 120f * i)
        }
        touch(MotionEvent.ACTION_UP, 300f)
        t += 50
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        tap()
        assertEquals(emptyList<String>(), pasted)
        // Standing still now, the next one is a tap.
        t += 400
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        tap()
        assertEquals(1, pasted.size)
    }
}
