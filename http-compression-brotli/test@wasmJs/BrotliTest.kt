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
    fun `the browser can only use Brotli at the host default quality`() = runTest {
        assertFailsWith<IllegalArgumentException> { brotli(12) }
        assertFailsWith<UnsupportedOperationException> { brotli(4) }
        if (hasBrotli()) {
            val text = "héllo".repeat(30000)
            val bytes = Content(brotli(-1).encode(flowOf(text.encodeToByteString()))).toByteString()
            val binary = CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()
            assertEquals(text, decode(binary).await().toString())
        } else {
            assertFailsWith<UnsupportedOperationException> { brotli(-1) }
        }
    }
}

private fun hasBrotli(): Boolean = js(
    """(() => { try { new CompressionStream('brotli'); return true; } catch { return false; } })()""",
)

private fun decode(binary: String): Promise<JsString> = js(
    """(() => {
        const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0));
        const input = new Response(bytes).body.pipeThrough(new DecompressionStream('brotli'));
        return new Response(input).text();
    })()""",
)
