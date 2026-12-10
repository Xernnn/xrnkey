package com.xern.xrnkey.sync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserManager
import com.xern.xrnkey.Options
import com.xern.xrnkey.ime.OnDevice
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The words the keyboard learned, for the owner's flashcards app (xrncards), which offers to make cards
 * of them (android/docs/feature-spec.md, "Words for cards"). Only to be read, and only while "Learn
 * words" and "Share with xrncards" are both on; else there are no rows.
 *
 *     query(content://com.xern.xrnkey.learned/words)
 *       lang     "ja" or "en"
 *       word     as it is written
 *       reading  Japanese: in hiragana. English: ""
 *       count    how often it was taken, at least 1
 *       last     the higher, the later it was last used; 0 for English, where it isn't known
 *
 * Only xrncards gets in: [PERMISSION] is a signature permission, and a caller must also be its
 * package, signed with this app's own key. Both apps declare the permission, so either may be
 * installed first; the one that did not come first is ignored by Android, and both are signed alike.
 *
 * A query comes in on a thread of its own. The keyboard's only saves what it learned since the last
 * save, which it does anyway whenever it is put away; the rows are read from the files ([LearnedWords]).
 */
class LearnedProvider : ContentProvider() {
    override fun onCreate() = true

    private fun enforce() {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return
        val app = context!!
        val holds = app.checkCallingPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        val caller = if (holds) callingPackage else null
        if (!Gate.allows(uid, Process.myUid(), holds, caller, Gate.CARDS) ||
            app.packageManager.checkSignatures(app.packageName, Gate.CARDS) != PackageManager.SIGNATURE_MATCH
        ) {
            throw SecurityException("Only xrncards may read the learned words")
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        enforce()
        require(uri.pathSegments.singleOrNull() == WORDS_PATH) { "only $WORDS_PATH" }
        val rows = MatrixCursor(COLUMNS)
        val app = context!!
        val on = Options.load(Options.prefs(app)).let { it.learn && it.shareWords }
        // Before the phone's first unlock the words can't be read, nor are there any learned.
        if (!on || !app.getSystemService(UserManager::class.java).isUserUnlocked) return rows
        saveLearned()
        val words = LearnedWords.japanese(File(app.filesDir, OnDevice.JAPANESE)) + LearnedWords.english(File(app.filesDir, OnDevice.WORDS))
        for (w in words) rows.addRow(arrayOf<Any>(w.lang, w.word, w.reading, w.count, w.last))
        return rows
    }

    /** What the keyboard in use learned goes into its files, on its own thread. Where that is busy, the rows are those of its last save. */
    private fun saveLearned() {
        if (OnDevice.live() == null) return
        val save = FutureTask { OnDevice.live()?.save() }
        if (Looper.myLooper() == Looper.getMainLooper()) return save.run()
        Handler(Looper.getMainLooper()).post(save)
        try {
            save.get(SAVE_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            save.cancel(false)
        } catch (_: ExecutionException) {
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = throw UnsupportedOperationException()

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = throw FileNotFoundException("no files here")

    companion object {
        const val AUTHORITY = "com.xern.xrnkey.learned"
        const val PERMISSION = "com.xern.xrnkey.permission.READ_LEARNED"
        const val WORDS_PATH = "words"
        val COLUMNS = arrayOf("lang", "word", "reading", "count", "last")

        /** xrncards waits five seconds, and the reading after this takes some too. */
        private const val SAVE_WAIT_MS = 700L
    }
}
