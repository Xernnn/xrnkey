package com.xern.xrnkey.engine

/**
 * The shared core (core/xrnkey.h) through the JNI bridge (src/main/cpp/jni.cpp). Text crosses
 * as UTF-8 bytes; handles are the core's pointers. Use [Engine]'s classes, not this.
 */
internal object Native {
    init {
        System.loadLibrary("xrnkey_jni")
    }

    external fun lmOpenPath(path: ByteArray): Long
    external fun lmOpenFd(fd: Int, offset: Long, length: Long): Long
    external fun lmFree(lm: Long)
    external fun lmVocabSize(lm: Long): Int

    external fun warmUp()

    external fun modelsNew(vi: Long, en: Long): Long
    external fun modelsFree(models: Long)
    external fun modelsSetCorrection(models: Long, level: Int)

    external fun stateNew(mode: Int): Long
    external fun stateFree(state: Long)
    external fun stateSetModels(state: Long, models: Long)
    external fun stateSetOption(state: Long, option: Int, value: Int)
    external fun stateReset(state: Long)

    /** [commit, preedit]; out[0] = consumed, out[1] = delete_before. */
    external fun stateKey(state: Long, keysym: Int, out: IntArray): Array<ByteArray>
    external fun stateFlush(state: Long, out: IntArray): Array<ByteArray>
    external fun stateKeys(state: Long): ByteArray
    external fun statePreviewFinal(state: Long): ByteArray
    external fun stateOpenWord(state: Long, word: ByteArray): Boolean
    external fun stateSetContext(state: Long, words: Array<ByteArray>)

    external fun restoreRun(models: Long, context: Array<ByteArray>, typed: Array<ByteArray>, next: ByteArray?): Array<ByteArray>?
    external fun restoreWord(models: Long, context: Array<ByteArray>, typed: ByteArray, max: Int, types: IntArray, scores: FloatArray): Array<ByteArray>

    external fun emojiLoad(text: ByteArray): Long
    external fun emojiFree(db: Long)
    external fun emojiCount(db: Long): Int
    external fun emojiAt(db: Long, index: Int, skin: IntArray): Array<ByteArray>?
    external fun emojiSearch(db: Long, query: ByteArray, max: Int): Array<ByteArray>
    external fun emojiSuggest(db: Long, words: Array<ByteArray>, max: Int): Array<ByteArray>
    external fun emojiLoadKeywords(db: Long, text: ByteArray): Int
    external fun emojiKeyword(db: Long, words: Array<ByteArray>, max: Int, info: IntArray): Array<ByteArray>

    external fun userNew(): Long
    external fun userFree(user: Long)
    external fun userCopy(user: Long): Long
    external fun userLoad(user: Long, path: ByteArray): Int
    external fun userSave(user: Long, path: ByteArray): Int
    external fun userLearn(user: Long, prev: ByteArray?, word: ByteArray)
    external fun userRefuse(user: Long, word: ByteArray)
    external fun userRefused(user: Long, word: ByteArray): Boolean
    external fun userCount(user: Long, prev: ByteArray?, word: ByteArray): Double
    external fun userForget(user: Long, word: ByteArray)
    external fun userDecay(user: Long, factor: Double)
    external fun modelsSetUser(models: Long, user: Long)
    external fun shortcutsNew(): Long
    external fun shortcutsFree(sc: Long)
    external fun shortcutsLoad(sc: Long, path: ByteArray): Int
    external fun shortcutsSave(sc: Long, path: ByteArray): Int
    external fun shortcutsImport(sc: Long, text: ByteArray, apply: Boolean, counts: IntArray): Int
    external fun shortcutsSet(sc: Long, abbr: ByteArray, expansion: ByteArray): Boolean
    external fun shortcutsRemove(sc: Long, abbr: ByteArray)
    external fun shortcutsAll(sc: Long): Array<ByteArray>
    external fun shortcutsExpand(sc: Long, typed: ByteArray): ByteArray?
    external fun predict(models: Long, context: Array<ByteArray>, max: Int): Array<ByteArray>
    external fun userList(user: Long): ByteArray?
    external fun plainWord(models: Long, typed: ByteArray, ratio: Float): Boolean
    external fun fixWrongWord(models: Long, typed: ByteArray, margin: Float): ByteArray?
    external fun predictScored(models: Long, context: Array<ByteArray>, scores: FloatArray): Array<ByteArray>
    external fun complete(models: Long, context: Array<ByteArray>, typed: ByteArray, scores: FloatArray): Array<ByteArray>
    external fun stateTypos(state: Long, context: Array<ByteArray>, touchX: FloatArray, touchY: FloatArray, level: Int, found: IntArray, max: Int): Array<ByteArray>
    external fun stateTypoList(state: Long, context: Array<ByteArray>, touchX: FloatArray, touchY: FloatArray, max: Int): Array<ByteArray>
    external fun modelsSetKeyboard(models: Long, height: Float, sweetX: FloatArray?, sweetY: FloatArray?)
    external fun wordLanguages(models: Long, context: Array<ByteArray>, word: ByteArray, out: FloatArray)
}
