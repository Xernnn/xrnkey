package com.xern.xrnkey.ime

/**
 * What the service asks of the typist in use: the Latin one ([Typist], Vietnamese and English)
 * or the Japanese one ([KanaTypist]). Both edit the field through an [Editor] and keep track of
 * where their own edits leave the cursor, so the service can tell them from the field changing
 * under them.
 */
interface Input {
    /** What the field shows as composing text ("" for nothing). */
    val shown: String

    /** Where the cursor is after this typist's own edits, as a UTF-16 index (-1: not known). */
    fun cursor(): Int

    /** The editor says where the cursor is, and this typist didn't know: it is there now. */
    fun anchorAt(cursor: Int)

    /**
     * The field is new, or changed under the typist: nothing is in progress, and what is before
     * the cursor is read again.
     */
    fun reset(cursor: Int = -1)

    /**
     * The field started its input again (an app does, as its Send button comes up at the first
     * letter): true when the word in progress is still before the cursor, and goes on from there.
     * [cursor] is where the cursor is, as [reset] takes it.
     */
    fun resume(cursor: Int): Boolean = false

    /**
     * Whether the field has the word in progress before the cursor, after the text it was typed
     * after: 0 if so, -1 if not, or the length of what it showed for it earlier, left in between
     * ("t" and "the", "tthe").
     */
    fun strays(): Int = -1

    /** The field is being left, or the space bar takes the cursor: what is in progress ends. */
    fun finish()

    /**
     * The cursor was put elsewhere: what is in progress ends as the field shows it, with no text
     * written, which would take the cursor back there.
     */
    fun leave() = finish()

    /** The cursor stopped at the end of a word, or inside one: it may open again. */
    fun reopenBefore(after: String): Boolean

    /** Typed text: each character a key. */
    fun text(t: String)

    fun backspace()

    fun enter()

    /** Text from a panel (an emoji, a clip): what is in progress ends as it is, then the text. */
    fun insert(text: String)

    /**
     * A swipe left from Backspace: what is in progress goes, else the word before the cursor.
     * [afterBackspace]: the swipe's own ⌫ press has just deleted a character (the keyboard deletes
     * as ⌫ goes down), so the swipe takes only what is left of the word that character was in.
     */
    fun deleteWord(afterBackspace: Boolean = false)

    /** Nothing is typed yet in the sentence (where auto-capitalise gives Shift). */
    fun atSentenceStart(): Boolean
}
