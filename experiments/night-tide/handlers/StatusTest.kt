package tickets

import arrow.core.Either
import arrow.core.raise.context.raise
import arrow.core.raise.either
import http.*
import http.HttpError.Unauthorized as Denied
import http.HttpError.NotFound
import http.HttpError.Conflict
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class StatusTest {
    @Test
    fun `two singleton errors work implicitly across a handler and client`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Denied }) { it.value }
        val release = Endpoint.secured(bearer).errors(Denied)
            .post { "api" / int("key") }.errors(NotFound).returns(Status.NoContent)
        val local = routes(release.server(auth) { subject, key ->
            if (subject == "expired") raise(Denied)
            if (key == 0) raise(NotFound)
        })
        val upstream = release.client(HttpClient(local).with(bearer) { OfficeToken("Ada") })
        val remote = routes(release.server(auth) { _, key -> upstream(key) })
        assertEquals(Status.Unauthorized, local(release.encode(1, OfficeToken("expired"))).status)
        assertEquals(Status.NotFound, remote(release.encode(0, OfficeToken("Ada"))).status)
        assertEquals(Status.NoContent, remote(release.encode(1, OfficeToken("Ada"))).status)
        assertEquals(Status.NotFound, release.errorExample(NotFound).documentation.examples.single().status)
        assertEquals(Status.Unauthorized, release.accessErrorExample(Denied).documentation.examples.single().status)
    }

    @Test
    fun `attempt catches only the local singleton after a round trip`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Denied }) { it.value }
        val confirm = Endpoint.secured(bearer).errors(Denied)
            .post { "holds" / int("key") }.errors(NotFound, Conflict).returns(Status.NoContent)
        val local = routes(confirm.server(auth) { _, key ->
            when (key) {
                1 -> raise(Denied)
                2 -> raise(NotFound)
                3 -> raise(Conflict)
                else -> Unit
            }
        })
        val call = confirm.client(HttpClient(local).with(bearer) { OfficeToken("Ada") })
        suspend fun run(key: Int): Either<Denied, Either<NotFound, Either<Conflict, Unit>>> =
            either { either { call.attempt(key) } }

        assertEquals(Either.Left(Denied), run(1))
        assertEquals(Either.Right(Either.Left(NotFound)), run(2))
        assertEquals(Either.Right(Either.Right(Either.Left(Conflict))), run(3))
        assertEquals(Either.Right(Either.Right(Either.Right(Unit))), run(4))
        assertEquals(Status(404), Status.NotFound)
        assertEquals(Status(499), Status(499))
    }
}
