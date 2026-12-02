package com.xern.xrnkey

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * The owner's files, written whole or not at all: beside the old one, flushed to the disk, renamed
 * over it, and the folder flushed. A rename alone can reach the disk before the data it names, so a
 * power cut or a hard reboot right after a save could leave an empty file where the pinned clips,
 * the hidden suggestions or the owner's Japanese words were. The personal words are written the
 * same way (sync/WordsProvider.kt, core/learn.cpp).
 */
object Durable {
    /** What flushes a written file to the disk, before it replaces [target]; the tests watch it. */
    internal var flush: (target: File, out: FileOutputStream) -> Unit = { _, out -> out.fd.sync() }

    /**
     * [file] as [body] writes it, through a file named [file] + [suffix] beside it. False, the old
     * file kept and the temporary one gone, when it couldn't be written.
     */
    fun write(file: File, suffix: String = ".tmp", body: (OutputStream) -> Unit): Boolean {
        val tmp = File(file.path + suffix)
        try {
            FileOutputStream(tmp).use { out ->
                body(out)
                out.flush()
                flush(file, out)
            }
        } catch (e: IOException) {
            tmp.delete()
            return false
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            return false
        }
        try {
            // The rename itself, best effort: not every platform opens a folder to flush it.
            FileChannel.open(file.absoluteFile.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: Exception) {
        }
        return true
    }

    /** [text] as [file], in UTF-8 ([write]). */
    fun writeText(file: File, text: String, suffix: String = ".tmp"): Boolean =
        write(file, suffix) { it.write(text.toByteArray(Charsets.UTF_8)) }
}
