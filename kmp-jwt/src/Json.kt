package io.github.nomisrev.jwt

/**
 * Whether [text] is a JSON text by the grammar of RFC 8259, 2 to 7, and nothing more than that.
 *
 * RFC 7515, 10.12: "any JSON inputs not conforming to the JSON-text syntax defined in RFC 7159 MUST be rejected in their
 * entirety by JSON parsers". kotlinx.serialization reads the text, and when it builds a tree it reads more than the grammar
 * has, whatever `isLenient` says: a value without quotes (`abc`, `01`, `NaN`, `0x10`, `'x'`) and a control character in a
 * string. So the grammar is checked here before it reads, and nothing else is done: no value is built.
 *
 * Without recursion: how deep a text nests is the choice of its sender.
 */
internal fun isJson(text: String): Boolean {
    var at = 0
    // The arrays and objects that are open, the innermost last: '[' or '{'.
    val open = StringBuilder()

    fun space() {
        while (at < text.length && (text[at] == ' ' || text[at] == '\t' || text[at] == '\n' || text[at] == '\r')) at++
    }
    fun take(c: Char): Boolean = (at < text.length && text[at] == c).also { if (it) at++ }
    fun word(word: String): Boolean = text.startsWith(word, at).also { if (it) at += word.length }
    fun digits(): Boolean {
        val from = at
        while (at < text.length && text[at] in '0'..'9') at++
        return at > from
    }

    // RFC 8259, 6: number = [ minus ] int [ frac ] [ exp ], and an int that is not zero does not start with one.
    fun number(): Boolean {
        take('-')
        if (!take('0') && !digits()) return false
        if (take('.') && !digits()) return false
        if (take('e') || take('E')) {
            if (!take('+')) take('-')
            if (!digits()) return false
        }
        return true
    }

    // RFC 8259, 7: a control character is written as an escape, and these are the escapes.
    fun string(): Boolean {
        if (!take('"')) return false
        while (at < text.length) {
            val c = text[at++]
            when {
                c == '"' -> return true
                c < ' ' -> return false
                c == '\\' -> when (text.getOrNull(at++)) {
                    '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                    'u' -> {
                        if (at + 4 > text.length) return false
                        repeat(4) { if (!text[at++].let { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return false }
                    }
                    else -> return false
                }
            }
        }
        return false
    }

    while (true) {
        // A value. An array or an object that is not empty is left open, and its first value is next.
        space()
        when (text.getOrNull(at)) {
            '{' -> {
                at++
                space()
                if (!take('}')) {
                    open.append('{')
                    if (!string()) return false
                    space()
                    if (!take(':')) return false
                    continue
                }
            }
            '[' -> {
                at++
                space()
                if (!take(']')) {
                    open.append('[')
                    continue
                }
            }
            '"' -> if (!string()) return false
            't' -> if (!word("true")) return false
            'f' -> if (!word("false")) return false
            'n' -> if (!word("null")) return false
            else -> if (!number()) return false
        }
        // The value is complete. What is open ends here, or goes on with its next value.
        while (true) {
            space()
            if (open.isEmpty()) return at == text.length
            val inObject = open.last() == '{'
            if (take(',')) {
                if (inObject) {
                    space()
                    if (!string()) return false
                    space()
                    if (!take(':')) return false
                }
                break
            }
            if (!take(if (inObject) '}' else ']')) return false
            open.setLength(open.length - 1)
        }
    }
}
