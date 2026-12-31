package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class CollisionTest {
    @Test
    fun `one local Unit can accidentally satisfy both upstream roles`() = runBlocking {
        val upstream = Endpoint.secured(bearer).errors(case(Status.Unauthorized))
            .post { "api" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
        val local = Endpoint.secured(bearer).errors(denied)
            .post { "proxy" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
        val auth = Authentication(bearer, unauthenticated = { Unauthorized }) { it.value }
        var status: Status = Status.Unauthorized
        val call = upstream.client(HttpClient { Response(status) }.with(bearer) { OfficeToken("upstream") })
        val handler = routes(local.server(auth) { _, key -> call(key) })
        val request = local.encode(1, OfficeToken("Ada"))

        // Characterize the bug in the untagged variants. The role variant rejects this call.
        assertEquals(Status.NotFound, handler(request).status)
        status = Status.NotFound
        assertEquals(Status.NotFound, handler(request).status)
        status = Status.NoContent
        assertEquals(Status.NoContent, handler(request).status)
    }
}
