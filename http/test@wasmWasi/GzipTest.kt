package http

import io.github.yuroyami.archivekodec.ArchiveKodec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class GzipTest {
    @Test
    fun `gzip flushes before the next slice and finishes each collection`() = runTest {
        val coding = gzip()
        val text = "héllo".repeat(30000)
        var emitted = false
        val body = Content(coding.encode(flow {
            emit(text.encodeToByteString())
            assertTrue(emitted)
            emit("more".encodeToByteString())
        }).onEach { emitted = true })
        repeat(2) {
            emitted = false
            val encoded = body.toByteString().toByteArray()
            assertTrue(encoded.size < text.length)
            assertContentEquals((text + "more").encodeToByteArray(), ArchiveKodec.gzip.decompress(encoded))
        }
        val empty = Content(coding.encode(emptyFlow())).toByteString().toByteArray()
        assertContentEquals(ByteArray(0), ArchiveKodec.gzip.decompress(empty))
    }
}
