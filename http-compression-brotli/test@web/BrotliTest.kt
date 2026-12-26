@file:OptIn(ExperimentalWasmJsInterop::class)

package http

import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class BrotliTest {
    @Test
    fun `only a host with zlib lets us choose the Brotli quality`() = runTest {
        assertFailsWith<IllegalArgumentException> { brotli(12) }
        if (!node()) assertFailsWith<UnsupportedOperationException> { brotli(4) }
        if (node() || hasBrotli()) {
            val text = "héllo".repeat(30000)
            val bytes = Content(brotli(if (node()) 4 else -1).encode(flowOf(text.encodeToByteString()))).toByteString()
            val binary = CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()
            assertEquals(text, decode(binary).await().toString())
        } else {
            assertFailsWith<UnsupportedOperationException> { brotli(-1) }
        }
    }
}

private fun node(): Boolean = js("typeof process !== 'undefined' && !!process.getBuiltinModule")

private fun hasBrotli(): Boolean = js(
    """(() => { try { new CompressionStream('brotli'); return true; } catch (e) { return false; } })()""",
)

private fun decode(binary: String): Promise<JsString> = js(
    """(() => {
        const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0));
        if (typeof process !== 'undefined' && process.getBuiltinModule) {
            return Promise.resolve(process.getBuiltinModule('node:zlib').brotliDecompressSync(bytes).toString());
        }
        const input = new Response(bytes).body.pipeThrough(new DecompressionStream('brotli'));
        return new Response(input).text();
    })()""",
)
