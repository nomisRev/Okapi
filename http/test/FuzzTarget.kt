package http

import kotlin.jvm.JvmStatic

/**
 * Laws 1, 3 and 4 for Jazzer (issue 42), which runs on the JVM only: `scripts/fuzz.sh`. It needs no API of Jazzer, so it is
 * here with the laws, and a test below gives it a few inputs on every platform so that it keeps compiling and working.
 * The first byte picks the law; the rest is texts, cut at each byte 0x1F.
 */
object FuzzTarget {
    @JvmStatic
    fun fuzzerTestOneInput(data: ByteArray) {
        if (data.isEmpty()) return
        val texts = texts(data, 1)
        when (data[0].toInt() and 3) {
            // Laws 1 and 3 are of scalar values: a lone surrogate is written as U+FFFD, and reads back as that (law 2).
            0 -> readsBack(texts.filterIndexed { i, _ -> i % 3 == 0 }.map(::scalars), texts.filterIndexed { i, _ -> i % 3 != 0 }.map(::scalars).chunked(2).filter { it.size == 2 }.map { it[0] to it[1] })
            1 -> escapesBack(scalars(texts.joinToString("/")))
            else -> neverThrows(texts.firstOrNull() ?: "", texts.drop(1))
        }
    }

    /**
     * The texts in [data] from [from]: UTF-8, where a byte 0xFE before two bytes is that UTF-16 code unit, so that a text can
     * hold a lone surrogate.
     */
    internal fun texts(data: ByteArray, from: Int): List<String> {
        val texts = ArrayList<String>()
        val text = StringBuilder()
        var utf8 = ArrayList<Byte>()
        fun flush() {
            text.append(utf8.toByteArray().decodeToString())
            utf8 = ArrayList()
        }
        var index = from
        while (index < data.size) {
            val byte = data[index]
            when {
                byte == 0x1F.toByte() -> {
                    flush()
                    texts += text.toString()
                    text.clear()
                }
                byte == 0xFE.toByte() && index + 2 < data.size -> {
                    flush()
                    text.append(((data[index + 1].toInt() and 0xFF shl 8) or (data[index + 2].toInt() and 0xFF)).toChar())
                    index += 2
                }
                else -> utf8 += byte
            }
            index++
        }
        flush()
        texts += text.toString()
        return texts
    }

    private fun scalars(text: String): String = buildString {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
                append(char).append(text[index + 1])
                index += 2
                continue
            }
            append(if (char.isSurrogate()) '\uFFFD' else char)
            index++
        }
    }
}
