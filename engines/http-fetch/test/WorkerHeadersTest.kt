@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import kotlin.test.Test
import kotlin.test.assertEquals

class WorkerHeadersTest {
    @Test
    fun `restore original Worker preferences only on a host rewrite`() {
        fun accept(header: String, original: String?) = requestHeaders(incoming(header, original))["Accept-Encoding"]
        assertEquals("", accept("br, gzip", ""))
        assertEquals("zstd", accept("br, gzip", "zstd"))
        assertEquals("br, gzip", accept("br, gzip", null))
        assertEquals("identity", accept("identity", "zstd"))
    }
}

private fun incoming(header: String, original: String?): JsAny =
    js("({ headers: new Headers({'Accept-Encoding': header}), cf: original == null ? undefined : {clientAcceptEncoding: original} })")
