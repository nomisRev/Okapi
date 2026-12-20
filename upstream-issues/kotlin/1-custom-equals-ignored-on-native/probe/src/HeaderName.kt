package probe

import kotlin.jvm.JvmInline

/** A name that equals another when they differ only in case. */
@JvmInline
value class HeaderName(val text: String) {
    fun equals(other: HeaderName): Boolean = text.equals(other.text, ignoreCase = true)

    override fun hashCode(): Int {
        var hash = 0
        for (c in text) hash = 31 * hash + c.lowercaseChar().code
        return hash
    }
}
