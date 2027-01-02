package http.netty

import arrow.fx.coroutines.resourceScope
import http.*
import http.cache.*
import http.engine.TestCertificates
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes

class ConditionalReadTest {
    @Test
    fun `GET and HEAD return an empty 304 over HTTP one and two`() = runBlocking {
        val get = Endpoint(Method.GET, "catalogue", conditional(text())) { conditions() }
        val metadata = CacheMetadata(Validators(EntityTag.weak("v1")), CacheControl.maxAge(1.minutes), ["Accept"])
        val handler = routes(get.server { request -> request.respond(metadata) { "catalogue" } })

        suspend fun check(client: HttpClient) {
            val read = get.client(client)
            val found = assertIs<Conditional.Found<String>>(read(Conditions()))
            assertEquals("catalogue", found.value)
            val check = Conditions.revalidate(found.metadata.validators)
            assertIs<Conditional.NotModified>(read(check))
            for (method in [Method.GET, Method.HEAD]) {
                val response = client(get.encode(check).copy(method = method))
                assertEquals(Status.NotModified, response.status)
                assertEquals(0, response.body.toByteString().size)
                assertNull(response.headers["Content-Length"])
                assertEquals("W/\"v1\"", response.headers["ETag"])
                assertEquals("max-age=60", response.headers["Cache-Control"])
                assertEquals("Accept", response.headers["Vary"])
            }
        }

        NettyEndpointsTest().served(handler, ::check)
        resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", tls = TestCertificates.localhost)
            check(jdkClient(server.port.number))
        }
    }
}
