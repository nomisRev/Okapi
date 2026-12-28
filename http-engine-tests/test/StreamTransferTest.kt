package http.engine

import http.Content
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

class StreamTransferTest {
    @Test fun `a duplicated or reordered piece fails even when the length is correct`() = runTest {
        val n = 251 * 256
        val first = piece(0, n)
        val second = piece(n.toLong(), n)
        val transfer = StreamTransfer(2L * n)
        transfer.verify(Content([first, second].asFlow()), "original")
        for (pieces in [[second, first], [first, first], [first], [first, second, first]]) {
            assertFailsWith<IllegalStateException> {
                transfer.verify(Content(pieces.asFlow()), "changed")
            }
        }
    }

    @Test fun `absolute offsets survive irregular cuts across four GiB`() {
        val at = 1L shl 32
        val bytes = piece(at - 7, 37)
        bytes.verify(at - 7, "crossing")
        assertFailsWith<IllegalStateException> { piece(0, 64).verify(at, "wrapped") }
    }
}
