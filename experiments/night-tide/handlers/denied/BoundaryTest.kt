package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class AccessBoundaryTest {
    @Test
    fun `an upstream rejection inside generic business recovery`() = runBlocking {
        val upstream = HoldsProbe.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("expired"))
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val server = routes(HoldsProbe.confirm.server(auth) { _, key ->
            attempt({ upstream.confirm(key) }, { _: Any -> Unit })
        })
        val result = server(HoldsProbe.confirm.encode(1, OfficeToken("Ada")))
        assertEquals(if (wrappedDenials) Status.NoContent else Status.Unauthorized, result.status)
    }

    @Test
    fun `an incoming rejection never enters business recovery`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        var called = false
        val server = routes(HoldsProbe.confirm.server(auth) { _, _ -> called = true })
        val result = server(HoldsProbe.confirm.encode(1, OfficeToken("Ada")).copy(headers = Headers.Empty))
        assertEquals(Status.Unauthorized, result.status)
        assertFalse(called)
    }
}
