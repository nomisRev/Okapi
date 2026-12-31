package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class RoleTest {
    private val unitAuth = Authentication(bearer, unauthenticated = { Unit }) { it.value }
    private val secured = Endpoint.secured(bearer).errors(case(Status.Unauthorized))
    private var status: Status = Status.Unauthorized
    private val http = HttpClient { Response(status) }.with(bearer) { OfficeToken("remote") }

    @Test
    fun `two Unit errors survive proxying`() = runBlocking {
        val endpoint = secured.post { "api" / int("key") }
            .errors(case(Status.NotFound)).returns(Status.NoContent)
        val remote = endpoint.client(http)
        val proxy = routes(endpoint.server(unitAuth) { _, key -> remote(key) })
        for (code in listOf(Status.Unauthorized, Status.NotFound, Status.NoContent)) {
            status = code
            assertEquals(code, proxy(endpoint.encode(1, OfficeToken("Ada"))).status)
        }
    }

    @Test
    fun `three Unit errors survive proxying`() = runBlocking {
        val endpoint = secured.post { "api" / int("key") }
            .errors(case(Status.NotFound), case(Status.Conflict)).returns(Status.NoContent)
        val remote = endpoint.client(http)
        val proxy = routes(endpoint.server(unitAuth) { _, key -> remote(key) })
        for (code in listOf(Status.Unauthorized, Status.NotFound, Status.Conflict, Status.NoContent)) {
            status = code
            assertEquals(code, proxy(endpoint.encode(1, OfficeToken("Ada"))).status)
        }
    }

    @Test
    fun `a different access error needs an explicit conversion`() = runBlocking {
        val source = secured.post { "source" / int("key") }
            .errors(case(Status.NotFound)).returns(Status.NoContent)
        val local = Endpoint.secured(bearer).errors(denied)
            .post { "api" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
        val auth = Authentication(bearer, unauthenticated = { Unauthorized }) { it.value }
        val remote = source.client(http) { Unauthorized }
        val proxy = routes(local.server(auth) { _, key -> remote(key) })
        for (code in listOf(Status.Unauthorized, Status.NotFound, Status.NoContent)) {
            status = code
            assertEquals(code, proxy(local.encode(1, OfficeToken("Ada"))).status)
        }
    }
}
