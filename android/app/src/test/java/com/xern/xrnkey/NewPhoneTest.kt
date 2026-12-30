package com.xern.xrnkey

import android.content.Context
import android.content.pm.ApplicationInfo
import com.xern.xrnkey.clip.ClipImages
import com.xern.xrnkey.ime.EmojiMemory
import com.xern.xrnkey.ime.OnDevice
import com.xern.xrnkey.ime.XrnkeyService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * What a move to a new phone takes along (res/xml/data_extraction_rules.xml), read by Android's own
 * reader of the rules and gone through as its BackupAgent does. Made-up words and clips.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewPhoneTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** Where filesDir is on a phone, by the name the rules' reader knows it; Robolectric makes two folders of the one. */
    private val filesDir get() = (Context::class.java.getMethod("createCredentialProtectedStorageContext").invoke(app) as Context).filesDir

    /** Everything the keyboard keeps, as files where it keeps them. */
    private fun fill(): Set<File> {
        val files = listOf(
            OnDevice.WORDS, OnDevice.JAPANESE, OnDevice.JAPANESE_WORDS, OnDevice.SHORTCUTS, OnDevice.HIDDEN, OnDevice.SPOTS,
            OnDevice.FADED, "words-sync-id", XrnkeyService.CLIPS, ClipImages.DIR + "/1.png",
            OnDevice.WORDS + ".tmp", OnDevice.WORDS + ".sync", XrnkeyService.CLIPS + ".tmp",
        ).map { File(filesDir, it) }
        files.forEach {
            it.parentFile!!.mkdirs()
            it.writeText("made up")
        }
        Options(syncWords = true).save(Options.prefs(app))
        EmojiMemory(Options.prefs(app)).addRecent("🌱")
        Options.prefs(app).edit().commit() // on the disk now, not in a moment
        val shared = File(app.createDeviceProtectedStorageContext().dataDir, "shared_prefs/keyboard.xml")
        assertTrue(shared.isFile)
        return files.toSet() + shared
    }

    /** The rules the app's manifest names; 0 for none. Robolectric's reader of the manifest leaves them out. */
    private fun rules(): Int = app.assets.openXmlResourceParser("AndroidManifest.xml").use { xml ->
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == XmlPullParser.START_TAG && xml.name == "application") {
                return xml.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "dataExtractionRules", 0)
            }
        }
        0
    }

    /** The files [destination] is given, as BackupAgent.onFullBackup picks them from the rules. */
    private fun taken(destination: Int, all: Set<File>): Set<File> {
        ApplicationInfo::class.java.getField("dataExtractionRulesRes").setInt(app.applicationInfo, rules())
        val scheme = Class.forName("android.app.backup.FullBackup\$BackupScheme")
            .getDeclaredConstructor(Context::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(app, destination)
        fun ask(name: String) = scheme.javaClass.getMethod(name).apply { isAccessible = true }.invoke(scheme)
        fun path(rule: Any?) = File(rule!!.javaClass.getMethod("getPath").apply { isAccessible = true }.invoke(rule) as String)
        val includes = (ask("maybeParseAndGetCanonicalIncludePaths") as Map<*, *>?).orEmpty().values.flatMap { it as Set<*> }.map(::path)
        val excludes = (ask("maybeParseAndGetCanonicalExcludePaths") as Set<*>?).orEmpty().map(::path)
        return all.filterTo(HashSet()) { file ->
            val f = file.canonicalFile
            (includes.isEmpty() || includes.any(f::startsWith)) && excludes.none(f::startsWith)
        }
    }

    @Test
    fun aNewPhoneIsGivenTheWordsAndNothingElse() {
        val all = fill()
        assertEquals(
            setOf("personal-words.tsv", "japanese-history.tsv", "japanese-words.tsv"),
            taken(DEVICE_TRANSFER, all).map { it.relativeTo(filesDir).path }.toSet(),
        )
    }

    @Test
    fun aCloudBackupIsGivenNothing() {
        assertEquals(emptySet<File>(), taken(CLOUD, fill()))
    }

    private companion object {
        /** BackupAnnotations.BackupDestination. */
        const val CLOUD = 0
        const val DEVICE_TRANSFER = 1
    }
}
