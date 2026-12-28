package com.xern.xrnkey

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import com.xern.xrnkey.clip.Clip
import com.xern.xrnkey.engine.EmojiIndex
import com.xern.xrnkey.keyboard.ClipboardPanelView
import com.xern.xrnkey.keyboard.CursorPanelView
import com.xern.xrnkey.keyboard.EmojiPanelView
import com.xern.xrnkey.keyboard.EmojiTab
import com.xern.xrnkey.keyboard.KeyboardView
import com.xern.xrnkey.keyboard.Layouts
import com.xern.xrnkey.keyboard.Page
import com.xern.xrnkey.keyboard.Strip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The keyboard on a phone on its side, against Laban Key's measured there (2400 × 1080 at 2.5 px a
 * dp): x 104 to 2400 (the camera's side is left free), y 364 to 960, so over half the screen's
 * height is the app's. Ours had the upright rows and covered y 104 to 940, the field with it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h432dp-land-400dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidewaysTest {
    private val typed = mutableListOf<String>()
    private val out = File(System.getProperty("xrnkey.shots") ?: "build/shots")
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun <T : View> laidOut(v: T, height: Int = 0): T {
        val h = if (height == 0) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        v.measure(MeasureSpec.makeMeasureSpec(2296, MeasureSpec.EXACTLY), h)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private fun keyboard(setup: KeyboardView.() -> Unit = {}): KeyboardView {
        val v = KeyboardView(activity)
        v.numberRow = false
        v.setup()
        v.listener = object : KeyboardView.Listener {
            override fun onText(text: String) { typed += text }
            override fun onLetter(text: String, dx: Float, dy: Float, keyHeight: Float) { typed += "$text %.1f".format(java.util.Locale.ROOT, dx) }
            override fun onBackspace() { typed += "⌫" }
            override fun onEnter() { typed += "⏎" }
            override fun onKeyboardMenu() = Unit
            override fun onLanguage(code: String) { typed += code }
            override fun onCursorStart() = Unit
            override fun onCursor(dx: Int) = Unit
            override fun onCursorEnd() = Unit
            override fun onDeleteWord() = Unit
            override fun onEmoticon(text: String) = Unit
            override fun onCandidate(slot: Int) = Unit
            override fun onMorePick(text: String) = Unit
            override fun onRemove(text: String) = Unit
        }
        return laidOut(v)
    }

    /** A tap at a point of the screen. */
    private fun tap(v: KeyboardView, x: Int, y: Int): String {
        typed.clear()
        for ((t, action) in listOf(0L to MotionEvent.ACTION_DOWN, 60L to MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, t, action, x - 104f, y - 364f, 0)
            v.onTouchEvent(e)
            e.recycle()
        }
        return typed.joinToString("")
    }

    @Test
    fun theKeyboardIsAsTallAsLabansAndLeavesTheFieldInView() {
        val height = keyboard().height
        assertTrue("$height", height in 594..598)
        // The Height setting still counts, but the keys never take more than half the screen.
        assertTrue(keyboard { heightPercent = 80 }.height < height)
        assertTrue("${keyboard { heightPercent = 120 }.height}", keyboard { heightPercent = 120 }.height <= 110 + 540)
    }

    @Test
    fun eachKeyIsWhereLabansIs() {
        val v = keyboard()
        val rows = listOf(
            542 to listOf("q" to 189, "w" to 362, "e" to 534, "r" to 706, "t" to 879, "y" to 1625, "u" to 1797, "i" to 1969, "o" to 2141, "p" to 2313),
            659 to listOf("a" to 276, "s" to 448, "d" to 620, "f" to 792, "g" to 964, "h" to 1711, "j" to 1883, "k" to 2055, "l" to 2227),
            775 to listOf("z" to 448, "x" to 620, "c" to 792, "v" to 965, "b" to 1711, "n" to 1883, "m" to 2055),
        )
        for ((y, keys) in rows) for ((key, x) in keys) assertTrue("$key: ${tap(v, x, y)}", tap(v, x, y) in listOf("$key 0.0", "$key -0.0"))
        assertEquals("⌫", tap(v, 2285, 775))
        for (x in listOf(560, 1250, 1940)) assertEquals("$x", " ", tap(v, x, 891))
        assertEquals(",", tap(v, 448, 891))
        assertEquals(".", tap(v, 2057, 891))
        assertEquals("⏎", tap(v, 2270, 891))
    }

    /**
     * A thumb that reaches past its half types the key at the edge, as a tap on that edge: further
     * off the key, the models would take it for the other half's first key.
     */
    @Test
    fun aTapInTheGapIsTheNearestKeysEdge() {
        val v = keyboard()
        assertEquals("t 0.5", tap(v, 1100, 542))
        assertEquals("y -0.5", tap(v, 1400, 542))
        assertEquals("g 0.5", tap(v, 1150, 659))
        assertEquals("b -0.5", tap(v, 1500, 775))
    }

    /** The digits are on the top letters, held: there is no room for their row. */
    @Test
    fun theSymbolsSplitTheSameWayAndTheDigitsAreOnTheTopLetters() {
        val top = Layouts.rows(Page.LETTERS, numberRow = false).first().keys
        assertEquals(listOf("1", "0"), listOf(top.first().hold, top.last().hold))
        val s = keyboard { page = Page.SYMBOLS }
        for ((key, x, y) in listOf(Triple("1", 189, 542), Triple("5", 879, 542), Triple("6", 1625, 542), Triple("0", 2313, 542), Triple("&", 879, 659), Triple("-", 1625, 659), Triple(":", 965, 775), Triple(";", 1711, 775), Triple("_", 1883, 891))) {
            assertEquals(key, tap(s, x, y))
        }
    }

    /** The number row set to On too: Laban Key's, on as well, goes when the phone is turned. */
    @Test
    fun theServicesKeyboardHasNoNumberRowWhateverItsSetting() {
        for (setting in listOf("auto", "on", "off")) {
            val s = Robolectric.setupService(com.xern.xrnkey.ime.XrnkeyService::class.java)
            s.createDeviceProtectedStorageContext().getSharedPreferences("keyboard", android.content.Context.MODE_PRIVATE).edit().putString("number_row", setting).commit()
            val frame = s.onCreateInputView() as android.view.ViewGroup
            s.onStartInputView(android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT }, false)
            frame.measure(MeasureSpec.makeMeasureSpec(2296, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.AT_MOST))
            assertTrue("$setting: ${frame.measuredHeight}", frame.measuredHeight in 594..598)
            s.onDestroy()
        }
    }

    /** The number pad is a grid, so it stays whole: 1, 2 and 3 side by side. */
    @Test
    fun theNumberPadIsNotSplit() {
        val v = keyboard { page = Page.NUMPAD }
        val w = 2296 / 10f
        for ((i, key) in listOf("1", "2", "3").withIndex()) assertEquals(key, tap(v, (104 + w * (3 + 2 * i)).toInt(), 542))
    }

    /** Where taps land is learned upright, and kept for upright: the halves are reached for differently. */
    @Test
    fun tapsSidewaysAreNotLearnedWithTheUprightOnes() {
        val s = Robolectric.setupService(com.xern.xrnkey.ime.XrnkeyService::class.java)
        s.onCreateInputView()
        val info = android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT }
        s.onStartInputView(info, false)
        assertEquals(null, s.typist.touchSpots)
        assertTrue(s.typist.personal != null)  // loaded, and words are still learned
        s.onDestroy()
    }

    private fun hold(v: KeyboardView, x: Int, y: Int) {
        v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x - 104f, y - 364f, 0))
        shadowOf(Looper.getMainLooper()).idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** The comma's menu: its cells a key wide, as upright, so the same small slides choose. */
    @Test
    fun theCommasMenuOpensOverTheCommaSideways() {
        val v = keyboard { languages = listOf("vi", "en", "ja", Options.FLICK) }
        activity.setContentView(v)
        laidOut(v)
        hold(v, 448, 891)
        assertEquals(listOf("EN", "あ", "JA", KeyboardView.KEYBOARD_MENU), v.popupForms)
        assertEquals("EN", v.popupChosen)
        shot("menu", v)
        v.onTouchEvent(MotionEvent.obtain(0, 500, MotionEvent.ACTION_UP, 344f, 527f, 0))
        assertEquals(listOf("en"), typed)
        hold(v, 534, 542)
        shot("hold", v)
        v.onTouchEvent(MotionEvent.obtain(0, 500, MotionEvent.ACTION_CANCEL, 430f, 178f, 0))
    }

    private fun shot(name: String, v: View) {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        out.mkdirs()
        File(out, "sideways-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun everyPageAndPanelFitsTheLowerKeyboard() {
        shot("letters", keyboard())
        shot("strip", keyboard { strip = Strip.Candidates("người", "người ta", "👤") })
        shot("symbols", keyboard { page = Page.SYMBOLS })
        shot("numbers", keyboard { page = Page.NUMPAD })
        shot("kana", keyboard { home = Page.KANA; page = Page.KANA; language = Options.FLICK })
        val h = keyboard().height
        val emoji = EmojiPanelView(activity)
        emoji.emoji = EmojiIndex.load(File(System.getProperty("xrnkey.emojiIndex")!!).readBytes())!!.use { EmojiPanelView.drawable(it.all) }
        laidOut(emoji, h)
        emoji.open()
        shot("emoji", emoji)
        // Two rows whole and the top of the third.
        val room = emoji.gridBottom() - emoji.gridTop()
        assertTrue(emoji.rowHeight() * 2 < room && emoji.rowHeight() * 3 > room)
        emoji.tab = EmojiTab.EMOTICONS
        shot("faces", emoji)
        shot("cursor", laidOut(CursorPanelView(activity), h))
        shot("clips", laidOut(ClipboardPanelView(activity).apply { clips = listOf(Clip("Hẹn 7 giờ ở quán cũ", 1), Clip("12 Hoa Sữa", 2)) }, h))
    }
}
