package com.xern.xrnkey

import com.xern.xrnkey.clip.ClipHistory
import com.xern.xrnkey.ime.HiddenWords
import com.xern.xrnkey.ime.Touch
import com.xern.xrnkey.ime.TouchSpots
import com.xern.xrnkey.ja.UserDictionary
import com.xern.xrnkey.ja.UserHistory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * What the owner keeps on the phone besides the personal words (pinned clips, hidden suggestions,
 * their own Japanese words, the Japanese choices, where their taps land) is on the disk before it
 * replaces the old file, so a power cut right after a save leaves one version or the other, never
 * an empty file.
 */
class DurableTest {
    private val dir: File = Files.createTempDirectory("durable").toFile()
    private val normal = Durable.flush

    @After
    fun tearDown() {
        Durable.flush = normal
        dir.deleteRecursively()
    }

    @Test
    fun aFileReachesTheDiskBeforeItReplacesTheOldOne() {
        val file = File(dir, "kept.txt").apply { writeText("old\n") }
        val seen = mutableListOf<String>()
        Durable.flush = { target, out ->
            out.fd.sync()
            seen += target.readText() // flushed while the old file still stands
        }
        assertTrue(Durable.writeText(file, "new\n"))
        assertEquals(listOf("old\n"), seen)
        assertEquals("new\n", file.readText())
        assertFalse(File(dir, "kept.txt.tmp").exists())
    }

    @Test
    fun aFileThatCantBeWrittenLeavesTheOldOne() {
        val file = File(dir, "kept.txt").apply { writeText("old\n") }
        assertFalse(Durable.write(file) { throw java.io.IOException("disk full") })
        assertEquals("old\n", file.readText())
        assertFalse(File(dir, "kept.txt.tmp").exists())
    }

    @Test
    fun everyStoreOfTheOwnersIsFlushedBeforeItReplacesItsFile() {
        val flushed = mutableListOf<String>()
        Durable.flush = { target, out ->
            out.fd.sync()
            flushed += target.name
        }
        ClipHistory(File(dir, "clips.tsv")).add("made-up clip", 1_000L)
        HiddenWords(File(dir, "hidden.txt")).hide("con ong")
        val spots = TouchSpots()
        spots.learn("ab", listOf(Touch(0.1f, 0.1f, 100f), Touch(0.1f, 0.1f, 100f)))
        assertTrue(spots.save(File(dir, "spots.tsv")))
        val words = UserDictionary()
        assertTrue(words.add("tanaka", "田仲"))
        assertTrue(words.save(File(dir, "ja-words.tsv")))
        assertTrue(UserHistory().save(File(dir, "ja-history.tsv")))
        assertEquals(listOf("clips.tsv", "hidden.txt", "spots.tsv", "ja-words.tsv", "ja-history.tsv"), flushed)
    }
}
