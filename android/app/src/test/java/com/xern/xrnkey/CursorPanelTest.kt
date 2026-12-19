package com.xern.xrnkey

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.xern.xrnkey.keyboard.CursorKey
import com.xern.xrnkey.keyboard.CursorPanelView
import com.xern.xrnkey.keyboard.Palette
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The cursor panel's keys: where they are, which act, and what a finger on them does. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class CursorPanelTest {
    private val events = ArrayList<String>()

    private fun panel(palette: Palette = Palette.DARK): CursorPanelView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val v = CursorPanelView(activity)
        v.palette = palette
        v.listener = object : CursorPanelView.Listener {
            override fun onCursorKey(key: CursorKey) { events += key.name }
            override fun onClosePanel() { events += "close" }
        }
        activity.setContentView(v, ViewGroup.LayoutParams(1080, 1032))
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1032, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 1032)
        return v
    }

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(0, 0, action, x, y, 0)
        v.onTouchEvent(e)
        e.recycle()
    }

    private fun tap(v: CursorPanelView, k: CursorKey) {
        val r = v.rectOf(k)
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        touch(v, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
    }

    @Test
    fun everyKeyHasItsPlace() {
        val v = panel()
        for (a in CursorKey.entries) {
            val r = v.rectOf(a)
            assertTrue("$a", r.left >= 0 && r.right <= 1080 && r.top >= 144 && r.bottom <= 1032)
            // Big enough for a thumb: 48 dp each way.
            assertTrue("$a is ${r.width()} by ${r.height()}", r.width() >= 144 && r.height() >= 144)
            for (b in CursorKey.entries) if (a != b) assertFalse("$a over $b", android.graphics.RectF.intersects(r, v.rectOf(b)))
        }
    }

    @Test
    fun aTapActsOnceAndAnArrowGoesOnWhileHeld() {
        val v = panel()
        v.hasSelection = true
        v.canPaste = true
        for (k in CursorKey.entries) tap(v, k)
        assertEquals(CursorKey.entries.map { it.name }, events)
        events.clear()
        val r = v.rectOf(CursorKey.LEFT)
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(620))
        touch(v, MotionEvent.ACTION_UP, r.centerX(), r.centerY())
        assertEquals(List(6) { "LEFT" }, events)  // at once, then from 400 ms every 50
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(6, events.size)
        events.clear()
        // Held as the keyboard hides: it stops.
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        v.onVisibilityAggregated(false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertEquals(listOf("LEFT"), events)
    }

    @Test
    fun whatHasNothingToTakeDoesNothing() {
        val v = panel()
        for (k in listOf(CursorKey.COPY, CursorKey.CUT, CursorKey.PASTE)) tap(v, k)
        assertEquals(emptyList<String>(), events)
        touch(v, MotionEvent.ACTION_DOWN, 90f, 70f)
        touch(v, MotionEvent.ACTION_UP, 90f, 70f)
        assertEquals(listOf("close"), events)
        // A finger that slides off a key lets it go.
        events.clear()
        val r = v.rectOf(CursorKey.ALL)
        touch(v, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY())
        touch(v, MotionEvent.ACTION_UP, r.centerX(), r.bottom + 60)
        assertEquals(emptyList<String>(), events)
    }

    /** With -Pxrnkey.shots=<dir>: how it looks. */
    @Test
    fun shots() {
        val dir = File(System.getProperty("xrnkey.shots") ?: return)
        dir.mkdirs()
        for ((name, p) in listOf("dark" to Palette.DARK, "light" to Palette.LIGHT)) for (on in listOf(false, true)) {
            val v = panel(p)
            v.selecting = on
            v.hasSelection = on
            v.canPaste = on
            val bmp = Bitmap.createBitmap(1080, 1032, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            File(dir, "cursor-panel-$name${if (on) "-select" else ""}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
