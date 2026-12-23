package com.xern.xrnkey

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import com.xern.xrnkey.clip.Clip
import com.xern.xrnkey.clip.ClipHistory
import com.xern.xrnkey.ime.OnDevice
import com.xern.xrnkey.ime.XrnkeyService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A clip's editor: its text, the cursor at its end; Save changes the clip, Cancel nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w432dp-h960dp-400dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipEditTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun app() = RuntimeEnvironment.getApplication()
    private fun history() = ClipHistory(File(app().filesDir, XrnkeyService.CLIPS), clock = { 1_000L })

    @After
    fun forget() {
        XrnkeyService.clock = System::currentTimeMillis
        XrnkeyService.corrected = null
        ClipEditActivity.opened = null
    }

    private fun edit(text: String, block: (ActivityScenario<ClipEditActivity>) -> Unit) {
        XrnkeyService.clock = { 1_000L }
        ClipEditActivity.opened = text
        ActivityScenario.launch(ClipEditActivity::class.java).use(block)
    }

    @Test
    fun saveChangesTheClipAndHandsItToTheKeyboard() {
        history().add("Hẹn 7 giờ", 5)
        history().add("hai", 6)
        val before = OnDevice.clipsStamp(Options.prefs(app()))
        edit("Hẹn 7 giờ") {
            rule.onNodeWithTag("Clip").assertIsFocused()
            rule.onNodeWithTag("Clip").performTextInput(" tối")   // at the end, where the cursor is
            rule.onNodeWithTag("Clip").assertTextEquals("Hẹn 7 giờ tối")
            // An emptied text is no clip: Save waits.
            rule.onNodeWithTag("Clip").performTextReplacement(" ")
            rule.onNodeWithText("Save").performClick()
            assertNull(XrnkeyService.corrected)
            rule.onNodeWithTag("Clip").performTextReplacement("Hẹn 8 giờ")
            rule.onNodeWithText("Save").performClick()
            rule.waitForIdle()
        }
        assertEquals(listOf(Clip("Hẹn 8 giờ", 1_000), Clip("hai", 6)), history().clips)
        assertEquals("Hẹn 8 giờ", XrnkeyService.corrected)
        // The keyboard reads the history again.
        assertTrue(OnDevice.clipsStamp(Options.prefs(app())) != before)
    }

    @Test
    fun cancelChangesNothing() {
        history().add("một", 5)
        edit("một") {
            rule.onNodeWithTag("Clip").performTextInput(" hai")
            rule.onNodeWithText("Cancel").performClick()
            rule.waitForIdle()
        }
        assertEquals(listOf("một"), history().clips.map { it.text })
        assertNull(XrnkeyService.corrected)
    }

    @Test
    fun theShots() {
        val dir = File(System.getProperty("xrnkey.shots") ?: return)
        dir.mkdirs()
        val long = (1..14).joinToString("\n") { "Dòng $it: hẹn 7 giờ tối thứ Sáu ở quán cũ nhé" }
        for ((name, theme, text) in listOf(
            Triple("dark", "dark", "Địa chỉ: 12 Đường Hoa Sữa,\nPhường 1, Quận 3"),
            Triple("light", "light", "0901 234 567"),
            Triple("long", "dark", long),
        )) {
            Options(theme = theme).save(Options.prefs(app()))
            edit(text) { s ->
                rule.waitForIdle()
                s.onActivity { a ->
                    val root = a.window.decorView
                    val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                    root.draw(Canvas(bmp))
                    File(dir, "clip-edit-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
        Options().save(Options.prefs(app()))
    }
}
