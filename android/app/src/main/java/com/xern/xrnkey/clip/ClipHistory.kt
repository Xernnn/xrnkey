package com.xern.xrnkey.clip

import com.xern.xrnkey.Durable
import java.io.File
import kotlin.math.abs

/**
 * One clip: its text, when it was copied (ms), and whether it is pinned. An image's clip has no
 * text: its [image] is a file of [ClipImages], of type [mime].
 */
data class Clip(
    val text: String,
    val time: Long,
    val pinned: Boolean = false,
    val image: String? = null,
    val mime: String? = null,
) {
    /** What pin and delete name it by: the text, or the image's file. */
    val key: String get() = image?.let { IMAGE_KEY + it } ?: text

    companion object {
        /** An image's key starts with a character no copied text keeps. */
        const val IMAGE_KEY = "\u0000image:"
    }
}

/**
 * The clipboard history, kept only on the phone: in a file in the keyboard's own
 * credential-encrypted storage, so it can't be read before the first unlock and never leaves
 * the phone. Newest first; pinned clips stay until deleted, the others go [life] after they were
 * copied (by [clock]), after [MAX] newer texts (or [ClipImages.MAX] newer images), or on [clear].
 * An image's file goes with its clip.
 */
class ClipHistory(
    private val file: File?,
    private val images: ClipImages? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    life: Long = LIFE,
) {
    private val list = mutableListOf<Clip>()

    /**
     * How long an unpinned clip is kept: [LIFE] or [DAY], as the settings say. Given to the
     * constructor, as reading the file expires with it: set afterwards, a day's clips over an
     * hour old were already gone from the file.
     */
    var life: Long = life

    init {
        if (file != null && file.exists()) {
            file.readLines().mapNotNullTo(list) { decode(it) }
        }
        // An image whose file is gone is dropped; a file no clip names (a copy cut short, a
        // history cleared from the settings) is deleted.
        if (images != null) {
            val kept = images.names().toSet()
            if (list.removeAll { it.image != null && it.image !in kept }) save()
            images.keepOnly(list.mapNotNull { it.image }.toSet())
        }
        expire()
    }

    val clips: List<Clip>
        get() {
            expire()
            return list.toList()
        }

    /**
     * Deletes the unpinned clips copied [life] or longer ago, as Gboard does: a code or an
     * account number copied from a chat that doesn't mark it sensitive doesn't stay for weeks.
     * A clip from more than [life] ahead (the clock was put back) goes too.
     */
    fun expire() {
        val now = clock()
        if (drop { !it.pinned && abs(now - it.time) >= life }) save()
    }

    /** When the next unpinned clip is due to go ([clock]'s time), or null with none. */
    fun nextExpiry(): Long? = list.filter { !it.pinned }.minOfOrNull { it.time + life }

    /** A newly copied text: to the top (once), unless it is blank. */
    fun add(text: String, time: Long) {
        if (text.isBlank()) return
        put(Clip(text, time))
    }

    /** A newly copied image, kept by [images] as [name]: to the top (once). */
    fun addImage(name: String, mime: String, time: Long) {
        if (images == null) return
        put(Clip("", time, image = name, mime = mime))
    }

    private fun put(clip: Clip) {
        expire()
        val old = list.firstOrNull { it.key == clip.key }
        list.removeAll { it.key == clip.key }
        list.add(0, clip.copy(pinned = clip.pinned || old?.pinned == true))
        trim()
        save()
    }

    /** The oldest unpinned clips past [MAX] texts and [ClipImages.MAX] images go. */
    private fun trim() {
        var texts = 0
        var pictures = 0
        drop { !it.pinned && if (it.image == null) ++texts > MAX else ++pictures > ClipImages.MAX }
    }

    /**
     * The text of [old] corrected to [text], at [time]: in its place at the top, as a new copy
     * would be, pinned if it was. A blank text changes nothing.
     */
    fun edit(old: String, text: String, time: Long) {
        if (text.isBlank()) return
        val pinned = list.firstOrNull { it.key == old }?.pinned == true
        list.removeAll { it.key == old }
        put(Clip(text, time, pinned))
    }

    /** Pins or unpins the clip of [key] ([Clip.key]: a text's own text). */
    fun pin(key: String, pinned: Boolean) {
        val i = list.indexOfFirst { it.key == key }
        if (i < 0) return
        list[i] = list[i].copy(pinned = pinned)
        save()
    }

    fun delete(key: String) {
        if (drop { it.key == key }) save()
    }

    /** Clears every clip that isn't pinned. */
    fun clear() {
        if (drop { !it.pinned }) save()
    }

    /**
     * What the panel's bin took, until [letGo]: gone from the list and its file already, the
     * images' own files still there, so [putBack] can bring it all back. A keyboard that ends
     * meanwhile leaves only those files, which the next start deletes (no entry names them).
     */
    private var aside: List<Clip> = emptyList()

    /** The clips the bin took can still come back. */
    val canPutBack: Boolean get() = aside.isNotEmpty()

    /** [clear], with the clips kept in memory for [putBack] until [letGo]. */
    fun setAside() {
        letGo()
        expire()
        aside = list.filter { !it.pinned }
        if (list.removeAll(aside.toSet())) save()
    }

    /** The clips [setAside] took, back in their places; one copied again since stays as it is. */
    fun putBack() {
        val back = aside.filter { c ->
            list.none { it.key == c.key } && (c.image == null || images?.file(c.image)?.isFile == true)
        }
        aside = emptyList()
        if (back.isEmpty()) return
        list.addAll(back)
        list.sortByDescending { it.time }
        expire()
        trim()
        save()
    }

    /** What [setAside] took is gone for good, its images' files too (not one copied again since). */
    fun letGo() {
        val gone = aside
        aside = emptyList()
        for (c in gone) c.image?.let { name -> if (list.none { it.image == name }) images?.delete(name) }
    }

    /** Removes the clips [which] picks, and their images' files. */
    private fun drop(which: (Clip) -> Boolean): Boolean {
        val gone = list.filter(which)
        if (gone.isEmpty()) return false
        list.removeAll(gone.toSet())
        for (c in gone) c.image?.let { images?.delete(it) }
        return true
    }

    /** Written whole, flushed to the disk and moved into place ([Durable]): the pinned clips survive a power cut. */
    private fun save() {
        val f = file ?: return
        Durable.writeText(f, list.joinToString("") { encode(it) + "\n" })
    }

    companion object {
        const val MAX = 50

        /** How long an unpinned clip is kept: an hour, as in Gboard. */
        const val LIFE = 60 * 60 * 1000L

        /** Or a day, where the settings say so. */
        const val DAY = 24 * LIFE

        /** A text clip's line: pinned, time, the text escaped. An image's: `img`, pinned, time, file, type. */
        private fun encode(c: Clip): String {
            val pinned = if (c.pinned) 1 else 0
            if (c.image != null) return "$IMAGE\t$pinned\t${c.time}\t${c.image}\t${c.mime}"
            return "$pinned\t${c.time}\t" +
                c.text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        }

        private const val IMAGE = "img"

        /** An image's file name, as [ClipImages] makes them: nothing that leaves the folder. */
        private val IMAGE_NAME = Regex("[0-9a-f]+\\.[a-z]+")

        private fun decode(line: String): Clip? {
            if (line.startsWith("$IMAGE\t")) {
                val p = line.split('\t')
                if (p.size != 5 || !IMAGE_NAME.matches(p[3])) return null
                val time = p[2].toLongOrNull() ?: return null
                return Clip("", time, p[1] == "1", image = p[3], mime = p[4])
            }
            val p = line.split('\t', limit = 3)
            if (p.size != 3) return null
            val time = p[1].toLongOrNull() ?: return null
            val text = StringBuilder()
            var i = 0
            val s = p[2]
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    text.append(
                        when (s[i + 1]) {
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            else -> s[i + 1]
                        },
                    )
                    i += 2
                } else {
                    text.append(c)
                    i++
                }
            }
            return Clip(text.toString(), time, p[0] == "1")
        }

        /**
         * Whether a copied text may go into the history: never one the app marked sensitive
         * (ClipDescription.EXTRA_IS_SENSITIVE, which password managers and banking apps set),
         * never one copied while a password field had the keyboard, never one that isn't text.
         */
        fun keep(text: CharSequence?, sensitive: Boolean, fromPasswordField: Boolean): Boolean =
            !text.isNullOrBlank() && !sensitive && !fromPasswordField
    }
}
