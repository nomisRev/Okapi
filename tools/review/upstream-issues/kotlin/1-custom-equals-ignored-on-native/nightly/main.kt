package probe

// The same five comparisons as a program, for compilers that the Kotlin Toolchain cannot load.
// No @JvmInline: on native it may only appear in common sources.
value class HeaderName(val text: String) {
    fun equals(other: HeaderName): Boolean = text.equals(other.text, ignoreCase = true)
    override fun hashCode(): Int {
        var hash = 0
        for (c in text) hash = 31 * hash + c.lowercaseChar().code
        return hash
    }
}

fun main() {
    val a = HeaderName("Content-Type")
    val b = HeaderName("content-type")
    println("==      ${a == b}")
    println("when    ${when (b) { a -> true; else -> false }}")
    println("list    ${b in listOf(a)}")
    println("set     ${b in setOf(a)}")
    println("as Any  ${(a as Any) == (b as Any)}")
}
