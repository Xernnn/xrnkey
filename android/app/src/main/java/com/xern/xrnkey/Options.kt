package com.xern.xrnkey

import android.content.Context
import android.content.SharedPreferences

/**
 * The keyboard's settings, with the owner's choices as the defaults. They live in the
 * keyboard's device-protected preferences, which the keyboard can read before the phone's
 * first unlock; the settings screen writes them, and the keyboard reads them when a field
 * starts.
 */
data class Options(
    val vni: Boolean = false,
    val modernTones: Boolean = false,
    /** Telex: tone and mark keys may come after the final consonant (toans). */
    val freeMarking: Boolean = true,
    /** Telex: w alone is ư. Off, as in Laban Key's simple Telex: a w with no vowel to mark stays w ("wá"); uw, ow, aw still mark. */
    val wShortcut: Boolean = false,
    val underline: Boolean = false,
    val suggestions: Boolean = true,
    val emojiSuggestions: Boolean = true,
    /**
     * What Space does to a word typed without marks (Typist.TONES_*): off by default, as Laban
     * Key does. A new setting, so every install starts off (0.3 restored every word).
     */
    val tonesOnSpace: Int = 0,
    /** Shift for a sentence's first letter. */
    /**
     * Shift for a sentence's first letter: "off", "english" (on the English keyboard only, the
     * default: the owner has it off for Vietnamese, as on Laban Key) or "always".
     */
    val autoCap: String = "english",
    /** The next word in the strip after a Space. */
    val nextWord: Boolean = true,
    val learn: Boolean = true,
    /**
     * The personal words go to the owner's hub app, which syncs them with the laptop through the
     * owner's server (sync/WordsProvider.kt). Off until the owner turns it on, and nothing goes while
     * [learn] is off.
     */
    val syncWords: Boolean = false,
    /**
     * The owner's flashcards app may read the words learned, the Japanese ones too, to offer cards of
     * them (sync/LearnedProvider.kt). Off until the owner turns it on, and nothing is read while
     * [learn] is off.
     */
    val shareWords: Boolean = false,
    /** 0 off, 1 flexible, 2 strong (Models.CORRECT_*). */
    val correction: Int = 1,
    val keepForeign: Boolean = true,
    val doubleSpace: Boolean = true,
    /** "auto" (shown in portrait), "on" or "off". */
    val numberRow: String = "auto",
    val holdDigits: Boolean = true,
    val keyPopup: Boolean = true,
    val holdMillis: Int = 400,
    val spaceSwipe: Boolean = true,
    /** Holding the comma switches between Vietnamese and English, as on Laban Key. */
    val commaHold: Boolean = true,
    /** Keyboard height, in percent. */
    val height: Int = 100,
    /** One-handed (portrait only): the keys narrowed against [oneHandSide]'s edge. */
    val oneHanded: Boolean = false,
    /** "left" or "right": where the one-handed keyboard sits, kept while it is off. */
    val oneHandSide: String = "right",
    val clipboard: Boolean = true,
    /** Unpinned clips are kept a day, not an hour. */
    val clipDay: Boolean = false,
    val shortcuts: Boolean = true,
    /** "dark", "light" or "system". */
    val theme: String = "dark",
    /** The tool row is folded away (its ≡): the bare strip, ≡ and emoji, shows instead. */
    val toolsHidden: Boolean = false,
    /**
     * The keyboard's language, chosen from the comma's menu: "vi" (Telex or VNI), "en" (no
     * marks, English words only), "ja" (romaji to kana to kanji, where the APK has the Japanese
     * dictionary), "ja-flick" (the same Japanese, typed on the 12-key kana pad).
     */
    val language: String = "vi",
    /** The 12-key pad: the same key tapped again in time steps its kana (あ い う), as Gboard's. */
    val kanaToggle: Boolean = true,
) {
    fun save(p: SharedPreferences) {
        p.edit()
            .putBoolean("vni", vni)
            .putBoolean("modern_tones", modernTones)
            .putBoolean("free_marking", freeMarking)
            .putBoolean("w_shortcut", wShortcut)
            .putBoolean("next_word", nextWord)
            .putBoolean("underline", underline)
            .putBoolean("suggestions", suggestions)
            .putBoolean("emoji_suggestions", emojiSuggestions)
            .putInt("tones_on_space", tonesOnSpace)
            .putString("auto_cap_mode", autoCap)
            .putBoolean("learn", learn)
            .putBoolean("sync_words", syncWords)
            .putBoolean("share_words", shareWords)
            .putInt("correction", correction)
            .putBoolean("keep_foreign", keepForeign)
            .putBoolean("double_space", doubleSpace)
            .putString("number_row", numberRow)
            .putBoolean("hold_digits", holdDigits)
            .putBoolean("key_popup", keyPopup)
            .putInt("hold_ms", holdMillis)
            .putBoolean("space_swipe", spaceSwipe)
            .putBoolean("comma_hold", commaHold)
            .putInt("height", height)
            .putBoolean("one_handed", oneHanded)
            .putString("one_hand_side", oneHandSide)
            .putBoolean("clipboard", clipboard)
            .putBoolean("clip_day", clipDay)
            .putBoolean("shortcuts", shortcuts)
            .putString("palette", theme)
            .putBoolean("tools_hidden", toolsHidden)
            .putString("language", language)
            .putBoolean("kana_toggle", kanaToggle)
            .apply()
    }

    companion object {
        val HOLD_CHOICES = listOf(200, 300, 400, 500, 600)

        /** Auto-capitalise's choices, in Settings' order. */
        val AUTO_CAPS = listOf("off", "english", "always")

        /** Japanese on the 12-key kana pad: its own choice in the comma's menu, after QWERTY's "ja". */
        const val FLICK = "ja-flick"

        /** The keyboard's languages, as the comma's menu offers them (Japanese with its dictionary). */
        val LANGUAGES = listOf("vi", "en", "ja", FLICK)

        /** The languages the Japanese typist types: on QWERTY (romaji) and on the 12-key pad. */
        val JAPANESE = setOf("ja", FLICK)
        val HEIGHT_CHOICES = listOf(80, 90, 100, 110, 120)

        fun prefs(context: Context): SharedPreferences =
            context.createDeviceProtectedStorageContext().getSharedPreferences("keyboard", Context.MODE_PRIVATE)

        fun load(p: SharedPreferences): Options {
            val d = Options()
            return Options(
                vni = p.getBoolean("vni", d.vni),
                modernTones = p.getBoolean("modern_tones", d.modernTones),
                freeMarking = p.getBoolean("free_marking", d.freeMarking),
                wShortcut = p.getBoolean("w_shortcut", d.wShortcut),
                nextWord = p.getBoolean("next_word", d.nextWord),
                underline = p.getBoolean("underline", d.underline),
                suggestions = p.getBoolean("suggestions", d.suggestions),
                emojiSuggestions = p.getBoolean("emoji_suggestions", d.emojiSuggestions),
                tonesOnSpace = p.getInt("tones_on_space", d.tonesOnSpace).coerceIn(0, 2),
                // Before 0.11 it was on or off, for every language: on stays on everywhere.
                autoCap = p.getString("auto_cap_mode", null)?.takeIf { it in AUTO_CAPS }
                    ?: if (p.getBoolean("auto_cap", false)) "always" else d.autoCap,
                learn = p.getBoolean("learn", d.learn),
                syncWords = p.getBoolean("sync_words", d.syncWords),
                shareWords = p.getBoolean("share_words", d.shareWords),
                correction = p.getInt("correction", d.correction).coerceIn(0, 2),
                keepForeign = p.getBoolean("keep_foreign", d.keepForeign),
                doubleSpace = p.getBoolean("double_space", d.doubleSpace),
                numberRow = p.getString("number_row", d.numberRow)!!.takeIf { it in listOf("auto", "on", "off") } ?: d.numberRow,
                holdDigits = p.getBoolean("hold_digits", d.holdDigits),
                keyPopup = p.getBoolean("key_popup", d.keyPopup),
                holdMillis = p.getInt("hold_ms", d.holdMillis).coerceIn(150, 1000),
                spaceSwipe = p.getBoolean("space_swipe", d.spaceSwipe),
                commaHold = p.getBoolean("comma_hold", d.commaHold),
                height = p.getInt("height", d.height).coerceIn(70, 130),
                oneHanded = p.getBoolean("one_handed", d.oneHanded),
                oneHandSide = p.getString("one_hand_side", d.oneHandSide)!!.takeIf { it in listOf("left", "right") } ?: d.oneHandSide,
                clipboard = p.getBoolean("clipboard", d.clipboard),
                clipDay = p.getBoolean("clip_day", d.clipDay),
                shortcuts = p.getBoolean("shortcuts", d.shortcuts),
                theme = p.getString("palette", d.theme)!!.takeIf { it in listOf("dark", "light", "system") } ?: d.theme,
                toolsHidden = p.getBoolean("tools_hidden", d.toolsHidden),
                // 0.7.0 kept only whether it was English.
                language = p.getString("language", null)?.takeIf { it in LANGUAGES }
                    ?: if (p.getBoolean("english", false)) "en" else d.language,
                kanaToggle = p.getBoolean("kana_toggle", d.kanaToggle),
            )
        }
    }
}
