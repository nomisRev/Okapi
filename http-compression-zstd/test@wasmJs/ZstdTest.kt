package http

import kotlin.test.Test
import kotlin.test.assertFailsWith

class ZstdTest {
    @Test
    fun `a browser without window control rejects zstd at configuration`() {
        assertFailsWith<UnsupportedOperationException> { zstd() }
    }
}
