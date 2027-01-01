@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.Security
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.client
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

// Toolchain runs WasmJS tests in Chrome. Node can send handshake headers.
class BrowserWebSocketTest {
    @Test
    fun `a browser refuses a bound WebSocket before signing`() = runTest {
        val bearer = Security.bearer()
        val chat = WebSocketEndpoint("chat").secured(bearer)
        val client = fetchClient("https://example.com").sending(bearer, {
            WebSocketCredential("bound") { fail("signed a proof the browser cannot send") }
        }) { fail("HTTP request") }
        assertFailsWith<IllegalStateException> { chat.client(client) { fail("opened") } }
    }
}
