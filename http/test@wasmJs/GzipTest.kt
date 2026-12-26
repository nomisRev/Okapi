@file:OptIn(ExperimentalWasmJsInterop::class)

package http

import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class GzipTest {
    @Test
    fun `the browser decompresses both empty and multi slice responses`() = runTest {
        val text = "héllo".repeat(30000)
        val coding = gzip()
        val body = Content(coding.encode(flowOf(text.encodeToByteString(), "more".encodeToByteString())))
        repeat(2) { assertEquals(text + "more", body.decoded()) }
        assertEquals("", Content(coding.encode(emptyFlow())).decoded())
    }

    private suspend fun Content.decoded(): String {
        val bytes = toByteString()
        return gunzip(CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()).await().toString()
    }
}

private fun gunzip(binary: String): Promise<JsString> = js(
    """(() => {
        const bytes = Uint8Array.from(binary, ch => ch.charCodeAt(0));
        const input = new Response(bytes).body.pipeThrough(new DecompressionStream('gzip'));
        return new Response(input).text();
    })()""",
)
