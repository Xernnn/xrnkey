package com.xern.xrnkey

import android.content.ContentValues
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.Signature
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.UserManager
import com.xern.xrnkey.engine.PersonalWords
import com.xern.xrnkey.ime.OnDevice
import com.xern.xrnkey.ja.Converter
import com.xern.xrnkey.sync.Gate
import com.xern.xrnkey.sync.LearnedProvider
import com.xern.xrnkey.sync.LearnedWords
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import java.io.File
import java.io.FileNotFoundException

/**
 * The learned words' door for the owner's flashcards app: who gets in, when, and what it answers. The
 * cases are in learned-words.json, which xrnlrn has too. Made-up words only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearnedProviderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Options.prefs(app)
    private val words = Uri.parse("content://${LearnedProvider.AUTHORITY}/words")
    private val wordsFile get() = File(app.filesDir, OnDevice.WORDS)
    private val japaneseFile get() = File(app.filesDir, OnDevice.JAPANESE)
    private var keyboard: OnDevice? = null
    private lateinit var provider: LearnedProvider

    private fun turn(learn: Boolean = true, share: Boolean = true) =
        prefs.edit().putBoolean("learn", learn).putBoolean("share_words", share).commit()

    @Before
    fun on() {
        turn()
        provider = Robolectric.buildContentProvider(LearnedProvider::class.java).create(LearnedProvider.AUTHORITY).get()
    }

    @After
    fun off() {
        keyboard?.close()
        ShadowBinder.reset()
    }

    private fun Cursor.rows(): List<List<Any>> = use { c ->
        val at = listOf("lang", "word", "reading", "count", "last").map(c::getColumnIndexOrThrow)
        buildList { while (c.moveToNext()) add(listOf(c.getString(at[0]), c.getString(at[1]), c.getString(at[2]), c.getInt(at[3]), c.getLong(at[4]))) }
    }

    /** As xrnlrn asks. */
    private fun read() = app.contentResolver.query(words, arrayOf("lang", "word", "reading", "count", "last"), null, null, null)!!.rows()

    // ---- what it answers -----------------------------------------------------------------------

    @Test
    fun theCasesXrnlrnHasToo() {
        val fixture = JSONObject(javaClass.getResource("/learned-words.json")!!.readText())
        val cases = fixture.getJSONArray("cases")
        assertTrue(cases.length() > 4)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            listOf("words" to wordsFile, "japanese" to japaneseFile).forEach { (key, file) ->
                val lines = case.optJSONArray(key)
                if (lines == null) file.delete() else file.writeText(lines.texts().joinToString("") { "$it\n" })
            }
            turn(case.getBoolean("learn"), case.getBoolean("share"))
            val rows = case.getJSONArray("rows")
            val wanted = List(rows.length()) { r -> rows.getJSONArray(r).let { listOf(it.getString(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4)) } }
            assertEquals(case.getString("name"), wanted, read())
            app.contentResolver.query(words, null, null, null, null)!!.use {
                assertEquals(fixture.getJSONArray("columns").texts(), it.columnNames.toList())
                if (it.moveToFirst()) {
                    val types = List(it.columnCount) { c -> it.getType(c) }
                    val (text, number) = Cursor.FIELD_TYPE_STRING to Cursor.FIELD_TYPE_INTEGER
                    assertEquals(listOf(text, text, text, number, number), types)
                }
            }
        }
    }

    private fun JSONArray.texts() = List(length()) { getString(it) }

    @Test
    fun selectionAndOrderChangeNothingAndAnotherPathIsRefused() {
        wordsFile.writeText("idempotent\t4\nubiquitous\t2\n")
        val all = read()
        assertEquals(2, all.size)
        assertEquals(all, app.contentResolver.query(words, null, "count > ?", arrayOf("3"), "word DESC")!!.rows())
        for (path in listOf("", "/shortcuts", "/words/1", "/personal-words.tsv")) {
            assertThrows(path, IllegalArgumentException::class.java) { provider.query(Uri.parse("content://${LearnedProvider.AUTHORITY}$path"), null, null, null, null) }
        }
    }

    @Test
    fun whatWasLearnedSinceTheLastSaveIsInIt() {
        val od = OnDevice(app.filesDir, prefs).also { keyboard = it }
        od.refresh()
        assertEquals(emptyList<Any>(), read())
        repeat(2) { od.words!!.learn("<s>", "idempotent") }
        od.japanese!!.learn(null, listOf(Converter.Segment("直す", "なおす", 700)))
        assertEquals(listOf(listOf("ja", "直す", "なおす", 1, 1L), listOf("en", "idempotent", "", 2, 0L)), read())
        assertEquals(0, od.words!!.unsaved)
    }

    /** The keyboard's thread is busy: a caller on another one gets what was saved, and doesn't wait for it. */
    @Test
    fun aBusyKeyboardIsNotWaitedFor() {
        wordsFile.writeText("idempotent\t4\n")
        val od = OnDevice(app.filesDir, prefs).also { keyboard = it }
        od.refresh()
        od.words!!.learn("<s>", "ubiquitous")
        var got: List<List<Any>>? = null
        val start = System.nanoTime()
        val caller = Thread { got = provider.query(words, null, null, null, null).rows() }
        caller.start()
        caller.join(10_000) // and the main looper never runs
        assertEquals(listOf(listOf("en", "idempotent", "", 4, 0L)), got)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
        // The save it gave up on doesn't come later, in the middle of a word.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, od.words!!.unsaved)
    }

    @Test
    fun wordsClearedInTheSettingsDontComeBack() {
        wordsFile.writeText("idempotent\t4\n")
        val od = OnDevice(app.filesDir, prefs).also { keyboard = it }
        od.refresh()
        od.words!!.learn("<s>", "ubiquitous")
        OnDevice.clearWords(app.filesDir, prefs)
        assertEquals(emptyList<Any>(), read())
    }

    @Test
    fun thereAreNoRowsBeforeTheFirstUnlock() {
        wordsFile.writeText("idempotent\t4\n")
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(false)
        assertEquals(emptyList<Any>(), read())
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        assertEquals(1, read().size)
    }

    @Test
    fun sharingIsOffUntilTheOwnerTurnsItOn() {
        wordsFile.writeText("idempotent\t4\n")
        prefs.edit().clear().commit()
        assertFalse(Options().shareWords)
        assertEquals(emptyList<Any>(), read())
        // The hub's switch is another.
        prefs.edit().putBoolean("sync_words", true).commit()
        assertEquals(emptyList<Any>(), read())
        Options(shareWords = true).save(prefs)
        assertTrue(Options.load(prefs).shareWords)
        assertEquals(1, read().size)
    }

    /** The most there can be of both: 50,000 words, 200,000 pairs and a full Japanese history. */
    @Test
    fun aFullTableGivesItsMostUsedFiveThousandAndSoon() {
        val letters = ('a'..'z').toList()
        fun word(n: Int) = "w" + generateSequence(n) { it / 26 }.take(4).map { letters[it % 26] }.joinToString("")
        wordsFile.bufferedWriter().use { out ->
            for (i in 0 until 50_000) out.write("${word(i)}\t${i + 1}\n")
            for (i in 0 until 200_000) out.write("${word(i % 50_000)} ${word(i / 7)}\t3\n")
        }
        japaneseFile.bufferedWriter().use { out -> for (i in 0 until 3_000) out.write("w\tかな\t漢$i\t1\t1\t2\n") }
        val rows = read()
        assertEquals(3_000 + LearnedWords.MOST, rows.size)
        assertEquals(listOf("ja", "漢2999", "かな", 2, 3000L), rows.first())
        assertEquals((50_000 downTo 45_001).toList(), rows.drop(3_000).map { it[3] })
        val start = System.nanoTime()
        read()
        val ms = (System.nanoTime() - start) / 1_000_000
        println("a full table: $ms ms")
        assertTrue("$ms ms", ms < 1_000)
    }

    /** The same words as the engine reads in its own file. */
    @Test
    fun theTableIsReadAsTheEngineWritesIt() {
        val typed = listOf("Serendipity", "ubiquitous", "ubiquitous", "phở", "don't", "well-known", "A", "b2b")
        PersonalWords().use { w ->
            typed.forEach { w.learn("<s>", it) }
            w.save(wordsFile)
            val plain = w.words().filter { (word, _) -> word.all { it in 'a'..'z' || it == '\'' || it == '-' } }
            assertTrue("$plain", plain.map { it.first }.containsAll(listOf("serendipity", "ubiquitous", "a")))
            assertEquals(plain.map { it.first to it.second.toInt() }, read().map { it[1] to it[3] })
        }
    }

    @Test
    fun wordsTooLongForACardAreLeftOut() {
        val (fits, long) = "a".repeat(LearnedWords.LONGEST) to "b".repeat(LearnedWords.LONGEST + 1)
        wordsFile.writeText("$long\t9\n$fits\t2") // and the last line has no end
        japaneseFile.writeText("w\tあ\t${"亜".repeat(LearnedWords.LONGEST + 1)}\t1\t1\t1\nw\tあ\t亜\t1\t1\t1\n")
        assertEquals(listOf("亜", fits), read().map { it[1] })
    }

    // ---- who gets in ---------------------------------------------------------------------------

    @Test
    fun thePermissionIsASignatureOneAndGuardsTheReading() {
        val info = app.packageManager.getPermissionInfo(LearnedProvider.PERMISSION, 0)
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, info.protection)
        assertEquals(0, info.protectionFlags)
        val door = app.packageManager.resolveContentProvider(LearnedProvider.AUTHORITY, 0)!!
        assertTrue(door.exported)
        assertEquals(LearnedProvider.PERMISSION, door.readPermission)
        assertNull(door.writePermission) // there is nothing to write, for anyone
        assertFalse(door.grantUriPermissions)
    }

    @Test
    fun onlyXrnlrnSignedAlikeAndHoldingThePermissionGetsIn() {
        wordsFile.writeText("idempotent\t4\n")
        ShadowBinder.setCallingUid(WordsSyncTest.OTHER_UID)
        ShadowBinder.setCallingPid(WordsSyncTest.OTHER_PID)
        fun ask() = provider.query(words, null, null, null, null)
        fun refused() = assertThrows(SecurityException::class.java) { ask() }
        install(Gate.CARDS, "aa")
        install(app.packageName, "aa")
        shadowOf(provider).setCallingPackage(Gate.CARDS)
        refused() // without the permission
        shadowOf(app).grantPermissions(LearnedProvider.PERMISSION)
        // The flashcards app's id until it was renamed: that app is being replaced, and isn't let in any more.
        install("com.xern.xrncards", "aa")
        for (other in listOf(null, "com.example.other", Gate.HUB, "com.xern.xrncards")) {
            shadowOf(provider).setCallingPackage(other)
            refused()
        }
        shadowOf(provider).setCallingPackage("com.xern.xrnlrn")
        assertEquals(1, ask().count)
        // Called the same, but signed by someone else.
        install(Gate.CARDS, "bb")
        refused()
    }

    @Suppress("DEPRECATION")
    private fun install(name: String, key: String) {
        val here = if (name == app.packageName) app.packageManager.getPackageInfo(name, PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS) else PackageInfo().apply { packageName = name }
        shadowOf(app.packageManager).installPackage(here.apply { signatures = arrayOf(Signature(key)) })
    }

    @Test
    fun nothingIsWrittenThroughIt() {
        wordsFile.writeText("idempotent\t4\n")
        val unsupported = UnsupportedOperationException::class.java
        assertThrows(unsupported) { provider.insert(words, ContentValues()) }
        assertThrows(unsupported) { provider.update(words, ContentValues(), null, null) }
        assertThrows(unsupported) { provider.delete(words, null, null) }
        assertThrows(unsupported) { provider.call("state", null, null) }
        for (mode in listOf("r", "w", "rw")) assertThrows(FileNotFoundException::class.java) { provider.openFile(words, mode) }
        assertEquals("idempotent\t4\n", wordsFile.readText())
    }
}
