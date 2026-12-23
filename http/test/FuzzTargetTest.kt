package http

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class FuzzTargetTest {
    @Test
    fun `the fuzz target reads texts and checks its laws`() {
        assertEquals(listOf("a", "é\uD800", ""), FuzzTarget.texts(byteArrayOf(0, 'a'.code.toByte(), 0x1F, 0xC3.toByte(), 0xA9.toByte(), 0xFE.toByte(), 0xD8.toByte(), 0, 0x1F), 1))
        val random = Random(42)
        repeat(300) { FuzzTarget.fuzzerTestOneInput(random.nextBytes(random.nextInt(40))) }
    }
}
