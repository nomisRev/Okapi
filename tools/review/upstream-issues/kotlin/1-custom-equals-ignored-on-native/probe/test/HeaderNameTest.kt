package probe

import kotlin.test.Test
import kotlin.test.assertTrue

class HeaderNameTest {
    private val a = HeaderName("Content-Type")
    private val b = HeaderName("content-type")

    @Test fun equalsOperator() = assertTrue(a == b)
    @Test fun whenBranch() = assertTrue(when (b) { a -> true; else -> false })
    @Test fun inList() = assertTrue(b in listOf(a))
    @Test fun inSet() = assertTrue(b in setOf(a))
    @Test fun asAny() = assertTrue((a as Any) == (b as Any))
}
