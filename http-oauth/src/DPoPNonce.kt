package http.oauth

import http.Headers

// RFC 9449, 8 and 9. One opaque nonce of 1*NQCHAR (RFC 6749, Appendix A).
internal fun Headers.dpopNonce(): String? = all("DPoP-Nonce").singleOrNull()?.takeIf { value ->
    value.isNotEmpty() && value.all { it == '!' || it in '#'..'[' || it in ']'..'~' }
}

// RFC 9110, 5.2, 11.2–3 and 11.6.1. Commas separate both challenges and their parameters.
// Look for the error only in a DPoP challenge, never in another scheme or in a quoted description.
internal fun Headers.asksDPoPNonce(): Boolean =
    Challenges(all("WWW-Authenticate").joinToString(", ")).asksNonce()

private class Challenges(private val field: String) {
    private var i = 0

    fun asksNonce(): Boolean {
        var found = false
        while (true) {
            spaces()
            if (i == field.length) return found
            if (take(',')) continue
            val scheme = token() ?: return false
            // RFC 9110, 5.6.1 and 11.3. A bare scheme may end with OWS. Parameters require SP.
            val separated = take(' ')
            spaces()
            if (i == field.length || take(',')) continue
            if (!separated) return false
            if (token68()) continue
            val dpop = scheme.equals("DPoP", ignoreCase = true)
            val names = mutableSetOf<String>()
            while (i < field.length) {
                val start = i
                val name = token()?.lowercase() ?: return false
                spaces()
                if (!take('=')) {
                    // A scheme starts the next challenge. Read it again in the outer loop.
                    if (names.isEmpty()) return false
                    i = start
                    break
                }
                if (!names.add(name)) return false
                spaces()
                val value = if (take('"')) quoted() else token()
                if (value == null) return false
                if (dpop && name == "error" && value == "use_dpop_nonce") found = true
                spaces()
                if (i == field.length) break
                if (!take(',')) return false
                do { spaces() } while (take(','))
            }
        }
    }

    private fun take(c: Char): Boolean {
        if (field.getOrNull(i) != c) return false
        i++
        return true
    }

    private fun spaces() {
        while (take(' ') || take('\t')) {}
    }

    // Some other schemes use a single token68 instead of parameters (RFC 9110, 11.2).
    private fun token68(): Boolean {
        val start = i
        while (i < field.length && (field[i].asciiAlphanumeric() || field[i] in "-._~+/")) i++
        if (i == start) return false
        while (take('=')) {}
        spaces()
        if (i == field.length || field[i] == ',') return true
        i = start
        return false
    }

    private fun token(): String? {
        val start = i
        while (i < field.length && (field[i].asciiAlphanumeric() || field[i] in "!#$%&'*+-.^_`|~")) i++
        return if (i == start) null else field.substring(start, i)
    }

    private fun Char.asciiAlphanumeric() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    // RFC 9110, 5.6.4. Unescape quoted pairs before comparing the value.
    private fun quoted(): String? {
        val value = StringBuilder()
        while (i < field.length) {
            if (take('"')) return value.toString()
            if (take('\\') && i == field.length) return null
            val c = field[i++]
            if (c != '\t' && c !in ' '..'~' && c !in '\u0080'..'\u00ff') return null
            value.append(c)
        }
        return null
    }
}
