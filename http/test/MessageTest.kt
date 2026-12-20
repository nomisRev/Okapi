package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

class MessageTest {
    @Test
    fun `a stream that is discarded is begun and then left`() = runTest {
        val seen = ArrayList<String>()
        // It waits for its first byte for ever: discarding it does not.
        Content(flow<ByteString> {
            seen += "begun"
            try {
                awaitCancellation()
            } finally {
                seen += "left"
            }
        }).discard()
        assertEquals(listOf("begun", "left"), seen)
    }

    @Test
    fun `a stream without an end is discarded at its first chunk`() = runTest {
        var chunks = 0
        Content(flow {
            while (true) {
                chunks++
                emit("x".encodeToByteString())
            }
        }).discard()
        assertEquals(1, chunks)
    }

    @Test
    fun `a stream that fails while it is discarded is discarded all the same`() = runTest {
        Content(flow<ByteString> { throw ConnectionFailed("The connection ended before the body did") }).discard()
        // What is not a stream holds nothing.
        Content.Empty.discard()
        Content("text").discard()
    }

    @Test
    fun `the path of one empty segment is the path of none`() {
        // Both are the target `/`: one target has one path, so a request arrives as it was sent.
        assertEquals(listOf(), Request(Method.GET, listOf("")).path)
        assertEquals(Request(Method.GET, listOf()), Request(Method.GET, listOf("")))
        assertEquals(Request(Method.GET, listOf()).hashCode(), Request(Method.GET, listOf("")).hashCode())
        assertEquals(listOf(), Request(Method.GET, listOf("a")).copy(path = listOf("")).path)
        // An empty segment beside another is not the same target: `/a/` and `//`.
        assertEquals(listOf("a", ""), Request(Method.GET, listOf("a", "")).path)
        assertEquals(listOf("", ""), Request(Method.GET, listOf("", "")).path)
    }
}
