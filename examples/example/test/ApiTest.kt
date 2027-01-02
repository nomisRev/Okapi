package example


import arrow.core.Either
import example.ApiError.Invalid
import example.ApiError.NotFound
import example.ApiError.Unauthorized
import example.Saved.Created
import example.Saved.Updated
import arrow.core.raise.either
import http.Content
import http.Headers
import http.HttpClient
import http.HttpHandler
import http.Method.DELETE
import http.Method.GET
import http.Method.POST
import http.Method.PUT
import http.Request
import http.Response
import http.Status
import http.client
import http.decodeToString
import http.invoke
import http.Endpoint
import http.routes
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The example API on the wire: the client of the server of a function is that function, and a message is laid out as declared. */
class ApiTest {
    // A body says its media type, and a client says which ones it reads in the responses of the endpoint.
    private val asJson = "Content-Type" to "application/json"
    private val acceptsJson = "Accept" to "application/json"

    private fun json(status: Status, body: String, vararg headers: Pair<String, String>) = Response(status, Headers.of(*headers) + asJson, Content(body))

    /** The API where no access token is sent: its issuer is never asked for its keys. */
    private fun app(): HttpHandler = app(issuer = HttpClient { Response(Status.ServiceUnavailable) })

    @Test
    fun `every kind of endpoint round trips`() = runTest {
        val save = SaveUser(1, "v1", NewUser("y"))
        assertTrue(UserApi.save.roundTrips(save, Either.Right(Created(User(1, "y"), "/users/1"))))
        assertTrue(UserApi.save.roundTrips(save, Either.Right(Updated(User(1, "y")))))
        assertTrue(UserApi.save.roundTrips(save.copy(ifMatch = null), Either.Left(Invalid(["a"]))))
        assertTrue(UserApi.save.roundTrips(save, Either.Left(NotFound("user 1"))))
        assertTrue(UserApi.save.roundTrips(save, Either.Left(Unauthorized)))
        assertTrue(UserApi.get.roundTrips(7, Either.Right(User(7, "x"))))
        assertTrue(UserApi.list.roundTrips(Page(3, 5), Either.Right([User(1, "Ada")])))
        assertTrue(UserApi.list.roundTrips(Page(), Either.Right([])))
        assertTrue(UserApi.rename.roundTrips(2 to NewUser("z"), Either.Right(User(2, "z"))))
        assertTrue(RepositoryApi.branches.roundTrips(Branches("a", "b"), Either.Right(["x"])))
        assertTrue(RepositoryApi.tags.roundTrips(Tags(Owner("a"), Repository("b")), Either.Right(["x"])))
        assertTrue(RepositoryApi.stars.roundTrips(Owner("a") to Repository("b"), Either.Right(3)))
        val since = Instant.parse("2026-12-19T10:15:30Z")
        assertTrue(events.roundTrips(Events(7, since, [Level.Warning, Level.Error], Uuid.parse("123e4567-e89b-12d3-a456-426614174000")), Either.Right(["x"])))
        assertTrue(events.roundTrips(Events(7), Either.Right([])))
        assertTrue(search.roundTrips(Search("ada", Page(2, 5)), Either.Right([])))
        assertTrue(health.roundTrips(Unit, Either.Right("up")))
    }

    @Test
    fun `a request is laid out as declared`() {
        assertEquals(
            Request(PUT, ["users", "1"], headers = ["If-Match" to "Ada", asJson, acceptsJson], body = Content("""{"name":"Ada"}""")),
            UserApi.save.encode(SaveUser(1, ifMatch = "Ada", user = NewUser("Ada"))),
        )
        // A default and an absent optional are not sent.
        assertEquals(Request(GET, ["users"], headers = [acceptsJson]), UserApi.list.encode(Page()))
        assertEquals(Request(PUT, ["users", "1"], headers = [asJson, acceptsJson], body = Content("""{"name":"Ada"}""")), UserApi.save.encode(SaveUser(1, user = NewUser("Ada"))))
        // Each capture goes where the path has it, whatever the order of the properties.
        assertEquals(
            Request(GET, ["repos", "kotlin", "kotlinx.coroutines", "branches"], query = ["prefix" to "dev"], headers = [acceptsJson]),
            RepositoryApi.branches.encode(Branches(owner = "kotlin", name = "kotlinx.coroutines", prefix = "dev")),
        )
        assertEquals(Request(POST, ["search"], query = ["page" to "2"], headers = [asJson, acceptsJson], body = Content("\"ada\"")), search.encode(Search("ada", Page(2))))
        // A parameter that comes more than once, and a path value under a prefix.
        assertEquals(
            Request(GET, ["audit", "users", "7", "events"], query = ["since" to "2026-12-19T10:15:30Z", "level" to "Warning", "level" to "Error"], headers = [acceptsJson]),
            events.encode(Events(7, Instant.parse("2026-12-19T10:15:30Z"), [Level.Warning, Level.Error])),
        )
        assertEquals(Request(GET, ["repos", "kotlin", "kotlinx.coroutines", "stars"], headers = [acceptsJson]), RepositoryApi.stars.encode(Owner("kotlin") to Repository("kotlinx.coroutines")))
        // The responses of an endpoint say what a client accepts: text here, and nothing for a response without a body.
        assertEquals(Request(GET, ["health"], headers = ["Accept" to "text/plain"]), health.encode(Unit))
    }

    @Test
    fun `a response is laid out as declared`() = runTest {
        val server = app()
        assertEquals(json(Status.Ok, """{"id":1,"name":"Ada"}"""), server(Request(PUT, ["users", "1"], body = Content("""{"name":"Ada"}"""))))
        assertEquals(
            // The parts of a response write in the order of the record: the body with its media type, then the header.
            Response(Status.Created, [asJson, "Location" to "/users/8"], Content("""{"id":8,"name":"Hedy"}""")),
            server(Request(PUT, ["users", "8"], body = Content("""{"name":"Hedy"}"""))),
        )
        assertEquals(json(Status.NotFound, """{"what":"user 9"}"""), server(Request(GET, ["users", "9"])))
        assertEquals(Response(Status.Ok, ["Content-Type" to "text/plain; charset=utf-8"], Content("up")), server(Request(GET, ["health"])))
    }

    @Test
    fun `a stream is a flow on the server and on the client`() = runTest {
        val server = app()
        // Each user on a line of its own. The response is not all here when the handler returns.
        val exported = server(UserApi.export.encode(Unit))
        assertEquals(Status.Ok to Headers.of("Content-Type" to "application/x-ndjson"), exported.status to exported.headers)
        assertEquals("{\"id\":1,\"name\":\"Ada\"}\n{\"id\":2,\"name\":\"Grace\"}\n{\"id\":3,\"name\":\"Edsger\"}\n", exported.body.decodeToString())
        val export = UserApi.export.client(HttpClient(server))
        assertEquals([User(1, "Ada"), User(2, "Grace"), User(3, "Edsger")], export { users -> users.toList() })

        // Bytes as they arrive, of any size: more than a body that is read whole can have.
        val avatar = UserApi.avatar.client(HttpClient(server))
        val megabyte = ByteString(ByteArray(1 shl 20))
        val uploaded: Either<ApiError, Long> = either { avatar(1 to flowOf(megabyte, megabyte, megabyte)) }
        assertEquals(Either.Right(3L shl 20), uploaded)
        // The error is raised before anything of the stream is read.
        var read = false
        val unknown: Either<ApiError, Long> = either { avatar(9 to flow { read = true }) }
        assertEquals(Either.Left(NotFound("user 9")), unknown)
        assertEquals(false, read)
        // Another media type is a request that cannot be read: this API said that such a request is its 422.
        assertEquals(
            json(Status.UnprocessableContent, """{"problems":["body: is image/gif, and image/png is expected"]}"""),
            server(Request(PUT, ["users", "1", "avatar"], headers = ["Content-Type" to "image/gif"], body = Content("GIF89a"))),
        )
    }

    @Test
    fun `a secured endpoint answers the caller that its scheme lets in`() = runTest {
        val issuer = Issuer(SigningKey.generate(Algorithm.ES256, kid = "2026-12"))
        val server = app(HttpClient(issuer.http))
        // No credential: a 401 that names the scheme. The authentication is not asked.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), server(Request(DELETE, ["users", "1"])))
        assertEquals(Request(DELETE, ["users", "1"], headers = ["Authorization" to "Bearer s3cret", acceptsJson]), UserApi.delete.encode(1, "s3cret"))
        assertEquals(Response(Status.NoContent), server(UserApi.delete.encode(1, "s3cret")))
        // No input: the handler has the principal alone.
        assertEquals(json(Status.Ok, """{"id":0,"name":"root"}"""), server(Request(GET, ["me"], headers = ["Authorization" to "Bearer s3cret"])))
        // A token is asked for the scopes of the endpoint: without them it is known and not allowed.
        assertEquals(json(Status.Ok, "2"), server(purge.encode(2, issuer.token("ci", "audit:read", "audit:write"))))
        assertEquals(
            Response(Status.Forbidden, headers = ["WWW-Authenticate" to "Bearer error=\"insufficient_scope\", scope=\"audit:write\""]),
            server(purge.encode(2, issuer.token("dashboard", "audit:read"))),
        )
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer error=\"invalid_token\""]), server(purge.encode(2, "nobody")).copy(body = http.Content.Empty))
        // A token of another issuer, signed with a key of the same name.
        val another = Issuer(SigningKey.generate(Algorithm.ES256, kid = "2026-12"))
        assertEquals(Status.Unauthorized, server(purge.encode(2, another.token("ci", "audit:write"))).status)
        // While the issuer cannot be asked for its keys, no token is let in.
        assertEquals(Status.Unauthorized, app().invoke(purge.encode(2, issuer.token("ci", "audit:write"))).status)
        assertEquals(
            ["DELETE /audit/users/{id}/events", "  security: oauth2 (audit:write)"],
            purge.describe().lines().take(2),
        )
    }

    @Test
    fun `every problem of a malformed request is reported`() = runTest {
        val server = app()
        assertEquals(
            Response(Status.BadRequest, ["Content-Type" to "text/plain; charset=utf-8"], Content("""query 'page': "x" is not an integer; query 'size': "y" is not an integer""")),
            server(Request(GET, ["users"], query = ["page" to "x", "size" to "y"])),
        )
        // With `malformed`, the answer is one of the declared errors.
        assertEquals(Status.UnprocessableContent, server(Request(PUT, ["users", "8"], body = Content("{}"))).status)
        // A body of another media type is such a request too.
        assertEquals(
            json(Status.UnprocessableContent, """{"problems":["body: is text/xml, and application/json is expected"]}"""),
            server(Request(PUT, ["users", "8"], headers = ["Content-Type" to "text/xml"], body = Content("<user/>"))),
        )
    }

    @Test
    fun `a capture that does not parse is another path`() = runTest {
        assertEquals(Response(Status.NotFound), app()(Request(GET, ["users", "one"])))
        // The same for a value that `transform` refuses: `Repository` requires a name.
        assertEquals(Response(Status.NotFound), app()(Request(GET, ["repos", "kotlin", " ", "tags"])))
        assertEquals(json(Status.Ok, """["kotlin/arrow@1.0"]"""), app()(Request(GET, ["repos", "kotlin", "arrow", "tags"])))
    }
}

/** The law, for one input and one result: the server sees [input], and the client gets [result] back. In memory, through the public client. */
private suspend fun <I, E, O> Endpoint<I, E, O>.roundTrips(input: I, result: Either<E, O>): Boolean {
    var seen: Any? = null
    val call = client(HttpClient(routes(server { seen = it; result.bind() })))
    return either { call(input) } == result && seen == input
}
