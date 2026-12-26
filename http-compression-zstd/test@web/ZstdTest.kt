package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class ZstdTest {
    @Test
    fun `zstd needs a host with window control`() = runTest {
        if (hasZstd()) {
            val text = "héllo".repeat(30000)
            val bytes = Content(zstd().encode(flowOf(text.encodeToByteString()))).toByteString()
            val binary = CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()
            assertEquals(text, decode(binary))
        } else {
            assertFailsWith<UnsupportedOperationException> { zstd() }
        }
    }
}

private fun hasZstd(): Boolean = js(
    "typeof process !== 'undefined' && !!process.getBuiltinModule && !!process.getBuiltinModule('node:zlib').createZstdCompress",
)

private fun decode(binary: String): String = js(
    "process.getBuiltinModule('node:zlib').zstdDecompressSync(Uint8Array.from(binary, ch => ch.charCodeAt(0))).toString()",
)
