package com.xern.xrnkey.sync

import com.xern.xrnkey.ja.UserHistory
import java.io.File
import java.util.PriorityQueue
import kotlin.math.roundToInt

/**
 * The learned words as the owner's flashcards app gets them ([LearnedProvider]), read from the files the
 * keyboard saves. Nothing is kept after a read, and the engine isn't asked: the table goes by a
 * buffer's worth at a time, and only the words that could be among [MOST] are made into text. No
 * Android types here, so it is tested on the JVM.
 */
object LearnedWords {
    /** A row. [last]: the higher, the later it was last used; 0 where that isn't known. */
    data class Word(val lang: String, val word: String, val reading: String, val count: Int, val last: Long)

    /** Rows of each language. */
    const val MOST = 5000

    /** Characters in a word; longer ones are left out. */
    const val LONGEST = 100

    /** What was chosen on the Japanese keyboard (not the pairs), the latest first. */
    fun japanese(history: File): List<Word> =
        UserHistory().also { it.load(history) }.all().asSequence()
            .filter { it.surface.length <= LONGEST }
            .take(MOST)
            .map { Word("ja", it.surface, it.reading, it.count, it.last) }
            .toList()

    private class Counted(val word: String, val count: Double)

    /** The most used first; of two used alike, the one earlier in the alphabet, as the settings list them. */
    private val ORDER = compareByDescending<Counted> { it.count }.thenBy { it.word }

    /**
     * The personal words ([WordsTable] says how the file is made up) that are written with a–z, ' and -
     * alone, the most used first. No pairs, and nothing with a Vietnamese letter.
     */
    fun english(words: File, most: Int = MOST): List<Word> {
        if (!words.isFile) return emptyList()
        val best = PriorityQueue(most + 1, ORDER.reversed()) // the least of them at its head
        val key = ByteArray(LONGEST)
        val number = ByteArray(32)
        words.inputStream().buffered(1 shl 16).use { file ->
            var c = file.read()
            while (c >= 0) {
                var n = 0
                var letters = false
                // A space (a pair), a capital, an accent: not a word for here, and its line is skipped.
                while (n < LONGEST && (c in LETTERS || c == '\''.code || c == '-'.code)) {
                    letters = letters || c in LETTERS
                    key[n++] = c.toByte()
                    c = file.read()
                }
                if (c == '\t'.code && letters) {
                    var digits = 0
                    c = file.read()
                    while (digits < number.size && c >= 0 && c != '\n'.code) {
                        number[digits++] = c.toByte()
                        c = file.read()
                    }
                    val count = String(number, 0, digits, Charsets.ISO_8859_1).trim().toDoubleOrNull()
                    if ((c < 0 || c == '\n'.code) && count != null && count > 0.0 && count <= MAX_COUNT) {
                        if (best.size < most || count >= best.peek()!!.count) {
                            best += Counted(String(key, 0, n, Charsets.ISO_8859_1), count)
                            if (best.size > most) best.poll()
                        }
                    }
                }
                while (c >= 0 && c != '\n'.code) c = file.read()
                if (c >= 0) c = file.read()
            }
        }
        return best.sortedWith(ORDER).map { Word("en", it.word, "", it.count.roundToInt().coerceAtLeast(1), 0L) }
    }

    private val LETTERS = 'a'.code..'z'.code
    private const val MAX_COUNT = 1e9
}
