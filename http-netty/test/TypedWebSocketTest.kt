package http.netty

import arrow.fx.coroutines.resourceScope
import http.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

class TypedWebSocketTest {
    @Test
    fun `a typed socket authenticates and exchanges text and binary over either HTTP version`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val bearer = Security.bearer()
                val socket = WebSocketEndpoint("chat").secured(bearer).messages(json<Int>(), bytes())
                val route = socket.server(Authentication(bearer) { it }) { user ->
                    send("$user ${receive()}".encodeToByteString())
                }
                for (h2c in [false, true]) {
                    val server = nettyServer(routes(route), host = "127.0.0.1", h2c = h2c)
                    val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c).with(bearer) { "Ada" }
                    val result = socket.client(http) { send(42); receive() }
                    assertEquals(SocketResult.Value("Ada 42".encodeToByteString()), result)
                }
            }
        }
    }
}
