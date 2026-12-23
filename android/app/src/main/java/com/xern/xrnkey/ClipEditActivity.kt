package com.xern.xrnkey

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xern.xrnkey.clip.ClipHistory
import com.xern.xrnkey.ime.OnDevice
import com.xern.xrnkey.ime.XrnkeyService
import java.io.File

/**
 * A clip's text, to correct: a card over the app being typed in, its field typed into with the
 * keyboard as any other (the word fixes, the cursor and the selection are all the usual ones, and
 * as in all of xrnkey's own fields nothing is learned). Save puts the corrected text in the clip's
 * place and leaves; the field it was opened from comes back with the text on the strip's chip.
 *
 * The clip is handed over in memory ([opened]), never in the intent, which the system keeps.
 */
class ClipEditActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val old = opened
        if (old == null) {
            // Brought back after the keyboard's process ended: there is nothing to edit any more.
            finish()
            return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent { Editor(old) }
    }

    override fun onDestroy() {
        if (isFinishing) opened = null
        super.onDestroy()
    }

    internal fun save(old: String, text: String) {
        val prefs = Options.prefs(this)
        if (text != old) {
            // Without its images: the keyboard, which reads the history again, looks after those.
            val life = if (Options.load(prefs).clipDay) ClipHistory.DAY else ClipHistory.LIFE
            ClipHistory(File(filesDir, XrnkeyService.CLIPS), clock = XrnkeyService.clock, life = life)
                .edit(old, text, XrnkeyService.clock())
            OnDevice.clipsChanged(prefs)
        }
        XrnkeyService.corrected = text
        finish()
    }

    @Composable
    private fun Editor(old: String) {
        val dark = when (Options.load(Options.prefs(this)).theme) {
            "light" -> false
            "system" -> isSystemInDarkTheme()
            else -> true
        }
        val look = if (dark) DarkLook else LightLook
        val font = FontFamily(Font(R.font.misans_vf, FontWeight.Normal), Font(R.font.misans_vf, FontWeight.SemiBold))
        var value by remember { mutableStateOf(TextFieldValue(old, TextRange(old.length))) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(look.card).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicTextField(
                    value, { value = it },
                    textStyle = TextStyle(color = look.glyph, fontFamily = font, fontSize = 17.sp),
                    cursorBrush = SolidColor(look.accent),
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(min = 48.dp, max = 240.dp)
                        .clip(RoundedCornerShape(10.dp)).background(look.pill).padding(12.dp)
                        .focusRequester(focus).testTag("Clip"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Save", true, look, font) { if (value.text.isNotBlank()) save(old, value.text) }
                    Pill("Cancel", false, look, font) { finish() }
                }
            }
        }
    }

    /** The settings' button. */
    @Composable
    private fun Pill(text: String, on: Boolean, look: Look, font: FontFamily, onClick: () -> Unit) {
        Text(
            text,
            color = if (on) Color.White else look.glyph,
            fontFamily = font,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 15.sp,
            modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) look.accent else look.pill)
                .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    companion object {
        /** The clip's text being edited, from [open] until it is saved or given up. */
        internal var opened: String? = null

        /** Opens the editor on a clip's text, over the app in front. */
        fun open(context: Context, text: String) {
            opened = text
            context.startActivity(
                Intent(context, ClipEditActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
        }
    }
}
