package http.oauth

import arrow.core.Either
import arrow.core.raise.either
import http.Authentication
import http.Bound
import http.Content
import http.Headers
import http.case
import http.routes
import http.server
import http.with
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Origin
import http.Request
import http.Response
import http.Security
import http.Status
import http.clientCredentials
import http.invoke
import http.ok
import http.requestOrNull
import http.secured
import http.text
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A client whose tokens are bound to its key (RFC 9449). */
class DPoPTest {
    private val basic = ClientAuthentication.Basic("app", "secret")

    private fun json(text: String, status: Status = Status.Ok, nonce: String? = null) =
        Response(status, if (nonce == null) ["Content-Type" to "application/json"] else ["Content-Type" to "application/json", "DPoP-Nonce" to nonce], Content(text))

    /** A server that keeps what it was sent. */
    private class Asked(val answer: suspend (Request, Int) -> Response) {
        val requests = mutableListOf<Request>()
        val http = HttpClient { request: Request ->
            requests += request
            answer(request, requests.size)
        }
        val proofs: List<String?> get() = requests.map { it.headers["DPoP"] }
    }

    private suspend fun read(proof: String?): SelfSigned<JsonObject> = either<JwtProblem, SelfSigned<JsonObject>> { Jwt.selfSigned(proof!!, "dpop+jwt") }.getOrNull()!!

    private fun JsonObject.said(name: String): String? = this[name]?.jsonPrimitive?.content

    @Test
    fun `a client with a key proves it to the token endpoint and says the nonce that the issuer asks for`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        // The issuer asks for its nonce once, and then gives a token that is bound to the key.
        val issuer = Asked { request, number ->
            val nonce = read(request.headers["DPoP"]).claims.said("nonce")
            if (number == 1 || nonce == null) json("""{"error":"use_dpop_nonce"}""", Status.BadRequest, "n-1")
            else json("""{"access_token":"a","token_type":"DPoP","refresh_token":"r"}""", nonce = "n-2".takeIf { number == 2 })
        }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token?tenant=1", authorizationUrl = "https://id.example.com/authorize", dpop = key)
        assertEquals(Either.Right(Tokens("a", "DPoP", refreshToken = "r")), attempt { app.clientCredentials() })

        // Two requests, each with a proof of its own: of this key, about this request, and the second with the nonce (RFC 9449, 4.2 and 8).
        val [first, second] = issuer.proofs.map { read(it) }
        assertEquals(listOf(key.thumbprint(), key.thumbprint()), listOf(first.thumbprint, second.thumbprint))
        assertEquals(setOf("jti", "htm", "htu", "iat"), first.claims.keys)
        assertEquals(listOf("POST", "https://id.example.com/token"), listOf(first.claims.said("htm"), first.claims.said("htu")))
        assertEquals("n-1", second.claims.said("nonce"))
        assertNotEquals(first.claims.said("jti"), second.claims.said("jti"))
        // The client says who it is as before, and the form was sent again as it was.
        assertEquals(listOf("Basic YXBwOnNlY3JldA==", "Basic YXBwOnNlY3JldA=="), issuer.requests.map { it.headers["Authorization"] })
        assertEquals(issuer.requests[0].body, issuer.requests[1].body)

        // The nonce that the issuer gave last is said at once the next time: a refresh is one request.
        assertEquals(Either.Right(Tokens("a", "DPoP", refreshToken = "r")), attempt { app.refresh("r") })
        assertEquals(3, issuer.requests.size)
        assertEquals("n-2", read(issuer.proofs[2]).claims.said("nonce"))

        // A login says the key that its code is for (10).
        val login = app.started("https://app.example.com/callback")
        assertEquals(key.thumbprint(), requestOrNull(GET, "/?" + login.url.substringAfter('?'))!!.query["dpop_jkt"])
        assertFailsWith<IllegalArgumentException> { attempt { app.authorization("https://app.example.com/callback", parameters = ["dpop_jkt" to "x"]) } }

        // A client without a key sends no proof, and does not take a token that it could not use (RFC 6749, 7.1).
        val bound = Asked { _, _ -> json("""{"access_token":"a","token_type":"DPoP"}""") }
        val plain = OAuthClient(bound.http, basic, tokenUrl = "https://id.example.com/token")
        assertEquals(Either.Left(BadResponse("The token type is DPoP, and Bearer is expected.")), attempt { plain.clientCredentials() })
        assertEquals(listOf<String?>(null), bound.proofs)
        // And one with a key takes the token of an issuer that binds nothing (RFC 9449, 5).
        val unbound = Asked { _, _ -> json("""{"access_token":"a","token_type":"Bearer"}""") }
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { OAuthClient(unbound.http, basic, tokenUrl = "https://id.example.com/token", dpop = key).clientCredentials() })
        // A secret proves nothing.
        assertFailsWith<IllegalArgumentException> { OAuthClient(unbound.http, basic, tokenUrl = "https://id.example.com/token", dpop = SigningKey.secret(Algorithm.HS256, ByteArray(32))) }
        // A token endpoint that is a path alone has no URL to sign: such a client is not made, and no request goes without its proof.
        assertFailsWith<IllegalArgumentException> { OAuthClient(unbound.http, basic, dpop = key) }
        assertFailsWith<IllegalArgumentException> { OAuthClient(unbound.http, basic, tokenUrl = "/token", dpop = key) }
        assertEquals(1, unbound.requests.size)
    }

    @Test
    fun `the nonce of an issuer is not the one of an API at its origin and a refusal that is a stream is asked again`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        // The engine gives the body of the refusal as a stream.
        val issuer = Asked { request, _ ->
            if (request.headers["Authorization"]?.startsWith("DPoP ") == true) Response(Status.Ok, ["DPoP-Nonce" to "api-1"])
            else if (read(request.headers["DPoP"]).claims.said("nonce") == null)
                Response(Status.BadRequest, ["Content-Type" to "application/json", "DPoP-Nonce" to "as-1"], Content(flowOf("""{"error":"use_""".encodeToByteString(), """dpop_nonce"}""".encodeToByteString())))
            else json("""{"access_token":"a","token_type":"DPoP"}""")
        }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        assertEquals(Either.Right(Tokens("a", "DPoP")), attempt { app.clientCredentials() })
        assertEquals(listOf(null, "as-1"), issuer.proofs.map { read(it).claims.said("nonce") })

        // The UserInfo endpoint of that issuer is an API (RFC 9449, 9): the nonce of the token endpoint (8) is not said to it,
        // and its own is not said to the token endpoint.
        val byHand = app.proving(issuer.http).at("https://id.example.com/userinfo").http
        byHand(Request(GET, [], headers = ["Authorization" to "DPoP a"]))
        assertEquals(null, read(issuer.proofs.last()).claims.said("nonce"))
        byHand(Request(GET, [], headers = ["Authorization" to "DPoP a"]))
        assertEquals("api-1", read(issuer.proofs.last()).claims.said("nonce"))
        attempt { app.clientCredentials() }
        assertEquals("as-1", read(issuer.proofs.last()).claims.said("nonce"))

        // A 400 that is no refusal of an issuer is not cut: one that says it is long is given as it is, in one chunk or in several,
        // and one that does not say and turns out to be is no answer.
        val long = "x".repeat(70 * 1024).encodeToByteString()
        for (chunks in [listOf(long), List(70) { "x".repeat(1024).encodeToByteString() }]) {
            val wordy = OAuthClient(HttpClient { _: Request -> Response(Status.BadRequest, ["DPoP-Nonce" to "n"], Content(chunks.asFlow(), length = long.size.toLong())) }, basic, tokenUrl = "https://id.example.com/token", dpop = key)
            assertEquals(true, attempt { wordy.clientCredentials() }.leftOrNull() is BadResponse)
            val unsaid = OAuthClient(HttpClient { _: Request -> Response(Status.BadRequest, ["DPoP-Nonce" to "n"], Content(chunks.asFlow())) }, basic, tokenUrl = "https://id.example.com/token", dpop = key)
            assertEquals(Either.Left(BadResponse("The answer of the token endpoint is not the JSON of a token (RFC 6749, 5.1).")), attempt { unsaid.clientCredentials() })
        }
    }

    @Test
    fun `an API of bound tokens alone is never sent a bearer token`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token")).protectedResource("https://api.example.com")
        val dpop = oauth.dpop()
        val users = Endpoint(GET, "users", ok(text())).secured(dpop)
        val api = Asked { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }
        suspend fun call(client: HttpClient): String? = either<Unit, String> { context(client) { users() } }.getOrNull()

        // A token that nothing proves is said as `DPoP`: the API refuses the call for its proof, and no bearer token was on its way (RFC 9449, 7.1).
        call(api.http.with(dpop) { "by-hand" })
        assertEquals(listOf("DPoP by-hand", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()))
        val issuer = Asked { _, _ -> json("""{"access_token":"plain","token_type":"Bearer"}""") }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        // An issuer that binds nothing gave a token that this API takes in no way (7.1): it is not sent, and the call says why.
        val sent = api.requests.size
        assertFailsWith<IllegalStateException> { call(api.http.with(dpop, app.clientCredentialsTokens())) }
        val keyless = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token")
        assertFailsWith<IllegalStateException> { call(api.http.with(dpop, keyless.clientCredentialsTokens())) }
        assertEquals(sent, api.requests.size)

        // An API that takes both is written to as `Bearer`, and a token that is bound goes as `DPoP` with its proof.
        val both = oauth.dpop(orBearer = true)
        val either = Endpoint(GET, "users", ok(text())).secured(both)
        either<Unit, String> { context(api.http.with(both, app.clientCredentialsTokens())) { either() } }
        assertEquals(listOf("Bearer plain", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()))
    }

    @Test
    fun `two clients with a key of their own on one client of an API each prove their own token`() = runTest {
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val a = oauth.protectedResource("https://api.example.com/a").dpop()
        val b = oauth.protectedResource("https://api.example.com/b").dpop(orBearer = true)
        val keys = listOf(SigningKey.generate(Algorithm.ES256), SigningKey.generate(Algorithm.ES256))
        fun app(name: String, key: SigningKey) =
            OAuthClient(Asked { _, _ -> json("""{"access_token":"of-$name","token_type":"DPoP"}""") }.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val api = Asked { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }
        val ofA = Endpoint(GET, "a", ok(text())).secured(a)
        val ofB = Endpoint(GET, "b", ok(text())).secured(b)
        val plain = Security.bearer()
        val other = Endpoint(GET, "c", ok(text())).secured(plain)
        // In both orders: the one that was given last is the outer one.
        for (order in [listOf(0, 1), listOf(1, 0)]) {
            val tokens = listOf(a to app("a", keys[0]).clientCredentialsTokens(), b to app("b", keys[1]).clientCredentialsTokens())
            var client = api.http.with(plain) { "unrelated" }
            for (index in order) client = client.with(tokens[index].first, tokens[index].second)
            either<Unit, String> { context(client) { ofA() } }.getOrNull()!!
            assertEquals(listOf("DPoP of-a", keys[0].thumbprint()), listOf(api.requests.last().headers["Authorization"], read(api.proofs.last()).thumbprint), "$order")
            either<Unit, String> { context(client) { ofB() } }.getOrNull()!!
            assertEquals(listOf("DPoP of-b", keys[1].thumbprint()), listOf(api.requests.last().headers["Authorization"], read(api.proofs.last()).thumbprint), "$order")
            // A bearer token of another credential goes as it was written, by a client that was only ever given bound tokens.
            either<Unit, String> { context(client) { other() } }.getOrNull()!!
            assertEquals(listOf("Bearer unrelated", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()), "$order")
        }
    }

    @Test
    fun `a token of a call that waited through renewals goes as what it is`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        var number = 0
        // The issuer binds the first token, and then none.
        val issuer = Asked { _, _ -> json("""{"access_token":"token-${++number}","token_type":"${if (number == 1) "DPoP" else "Bearer"}","expires_in":0}""") }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val both = Security.oauth2(clientCredentials("https://id.example.com/token")).protectedResource("https://api.example.com").dpop(orBearer = true)
        val tokens = app.clientCredentialsTokens()
        val api = Asked { _, _ -> Response(Status.Ok) }
        val sender = api.http.with(tokens.renewedOnce(Origin("https://api.example.com")))
        val first = attempt { tokens.token() }.getOrNull()!!
        repeat(2) { attempt { tokens.token() } }
        // The bound token of the first call is still sent with its proof, after the issuer gave plain ones.
        sender(Request(GET, ["users"], headers = ["Authorization" to "Bearer $first"]))
        assertEquals(listOf("DPoP token-1", challenge("token-1")), listOf(api.requests.last().headers["Authorization"], read(api.proofs.last()).claims.said("ath")))
        sender(Request(GET, ["users"], headers = ["Authorization" to "Bearer token-3"]))
        assertEquals(listOf("Bearer token-3", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()))
    }

    @Test
    fun `a token that is bound to a key goes to an API with a proof of the call`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        var type = "DPoP"
        var number = 0
        val issuer = Asked { _, _ -> json("""{"access_token":"token-${++number}","token_type":"$type"}""") }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val users = Endpoint(GET, "users", ok(text())).secured(oauth)
        var answer: suspend (Request, Int) -> Response = { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }
        val api = Asked { request, count -> answer(request, count) }
        suspend fun call(client: HttpClient): String? = either<Unit, String> { context(client) { users() } }.getOrNull()

        val calling = api.http.with(oauth, app.clientCredentialsTokens(), Origin("https://api.example.com"))
        assertEquals("hello", call(calling))
        // The token is said as one that is bound, and the proof is about this call and this token (RFC 9449, 7.1 and 4.2).
        assertEquals("DPoP token-1", api.requests[0].headers["Authorization"])
        val proof = read(api.proofs[0])
        assertEquals(key.thumbprint(), proof.thumbprint)
        assertEquals(listOf("GET", "https://api.example.com/users", challenge("token-1")), listOf("htm", "htu", "ath").map { proof.claims.said(it) })

        // An API that asks for a nonce is asked once more, with it (9), and the token is not renewed for that.
        answer = { request, _ ->
            if (read(request.headers["DPoP"]).claims.said("nonce") == "api-1") Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello"))
            else Response(Status.Unauthorized, ["WWW-Authenticate" to """DPoP error="use_dpop_nonce"""", "DPoP-Nonce" to "api-1"])
        }
        assertEquals("hello", call(calling))
        assertEquals(3, api.requests.size)
        assertEquals(1, issuer.requests.size)
        assertEquals("DPoP token-1", api.requests[2].headers["Authorization"])
        // A token that the API refuses is renewed as before, and the new one is proved as well.
        answer = { request, _ -> if (request.headers["Authorization"] == "DPoP token-2") Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) else Response(Status.Unauthorized, ["WWW-Authenticate" to """DPoP error="invalid_token""""]) }
        assertEquals("hello", call(calling))
        assertEquals(challenge("token-2"), read(api.proofs.last()).claims.said("ath"))
        answer = { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }

        // Where the API is, is said by the name of the API when the security has one (RFC 9728), and it has to be said somewhere.
        val named = oauth.protectedResource("https://files.example.com/v1")
        val files = Endpoint(GET, "files", ok(text())).secured(named)
        either<Unit, String> { context(api.http.with(named, app.clientCredentialsTokens())) { files() } }.getOrNull()!!
        assertEquals("https://files.example.com/files", read(api.proofs.last()).claims.said("htu"))
        assertFailsWith<IllegalStateException> { call(api.http.with(oauth, app.clientCredentialsTokens())) }

        // A call that is written by hand, such as the one to the UserInfo endpoint, is proved when it says the token as one that is bound.
        val byHand = app.proving(api.http).at("https://id.example.com/userinfo").http
        byHand(Request(GET, [], headers = ["Authorization" to "DPoP token-1"]))
        assertEquals(listOf("https://id.example.com/userinfo", challenge("token-1")), listOf("htu", "ath").map { read(api.proofs.last()).claims.said(it) })
        byHand(Request(GET, [], headers = ["Authorization" to "Bearer token-1"]))
        assertEquals(null, api.proofs.last())

        // A token that the issuer did not bind goes as it always did, without a proof.
        type = "Bearer"
        assertEquals("hello", call(api.http.with(oauth, app.clientCredentialsTokens())))
        assertEquals(listOf("Bearer token-5", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()))
    }

    private class Now(var instant: Instant) : Clock {
        override fun now(): Instant = instant
    }

    @Test
    fun `an API takes a token of a key with a proof of that key about the call`() = runTest {
        val clock = Now(Instant.parse("2026-12-25T12:00:00Z"))
        val key = SigningKey.generate(Algorithm.ES256)
        val mine = Proofs(key, clock)
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token")).protectedResource("https://api.example.com")
        val dpop = oauth.dpop(clock = clock)
        // The tokens of this API: one of the key, one of another key, and one of no key.
        val keys = mapOf("bound" to key.thumbprint(), "other" to SigningKey.generate(Algorithm.ES256).thumbprint(), "plain" to null)
        var scopes = setOf("read")
        fun authentication(security: http.DPoP) = Authentication(security, scopes = { _: String -> scopes }) { token: String ->
            if (token in keys) Bound(token, keys[token]) else raise(Unit)
        }
        val users = Endpoint(GET, "users", ok(text()), case(Status.Unauthorized)).secured(dpop, "read")
        val api = HttpClient(routes(users.server(authentication(dpop)) { who -> who }))
        val url = "https://api.example.com/users"
        suspend fun call(token: String, vararg proofs: String, scheme: String = "DPoP", on: HttpClient = api): Response =
            on(Request(GET, ["users"], query = ["page" to "2"], headers = proofs.fold<String, Headers>(["Authorization" to "$scheme $token"]) { headers, proof -> headers + ("DPoP" to proof) }))
        suspend fun refused(token: String, vararg proofs: String): String? =
            call(token, *proofs).let { assertEquals(Status.Unauthorized, it.status); it.headers["WWW-Authenticate"] }
        val said = """DPoP algs="RS256 RS384 RS512 PS256 PS384 PS512 ES256 ES384 ES512 EdDSA", resource_metadata="https://api.example.com/.well-known/oauth-protected-resource""""
        val badProof = """$said, error="invalid_dpop_proof""""

        val proof = mine.proof("GET", url, "bound", null)
        assertEquals(Status.Ok, call("bound", proof).status)
        // A proof is of use once (RFC 9449, 11.1).
        assertEquals(badProof, refused("bound", proof))
        // The URL is compared as URLs are, without its query and its fragment (4.3, 9).
        assertEquals(Status.Ok, call("bound", mine.proof("GET", "HTTPS://API.example.com:443/users?page=9#top", "bound", null)).status)

        // One proof, of this method, this URL and this token, by the key of the token, made now (4.3).
        assertEquals(badProof, refused("bound"))
        assertEquals(badProof, refused("bound", mine.proof("GET", url, "bound", null), mine.proof("GET", url, "bound", null)))
        assertEquals(badProof, refused("bound", mine.proof("POST", url, "bound", null)))
        assertEquals(badProof, refused("bound", mine.proof("get", url, "bound", null)))
        assertEquals(badProof, refused("bound", mine.proof("GET", "https://api.example.com/users/7", "bound", null)))
        assertEquals(badProof, refused("bound", mine.proof("GET", "https://evil.example.com/users", "bound", null)))
        assertEquals(badProof, refused("bound", mine.proof("GET", url, null, null)))
        assertEquals(badProof, refused("bound", mine.proof("GET", url, "plain", null)))
        assertEquals(badProof, refused("other", mine.proof("GET", url, "other", null)))
        assertEquals(badProof, refused("bound", "not a proof"))
        assertEquals(badProof, refused("bound", Jwt.sign(JsonObject.serializer(), read(mine.proof("GET", url, "bound", null)).claims, key, "JWT", carryKey = true)))
        val old = mine.proof("GET", url, "bound", null)
        clock.instant += 91.seconds
        assertEquals(badProof, refused("bound", old))
        val early = Proofs(key, Now(clock.instant + 31.seconds)).proof("GET", url, "bound", null)
        assertEquals(badProof, refused("bound", early))
        // A clock that is a little off is no reason.
        assertEquals(Status.Ok, call("bound", Proofs(key, Now(clock.instant - 80.seconds)).proof("GET", url, "bound", null)).status)

        // A token of no key is not one of this scheme, and a token that the API does not know is refused as ever (7.1).
        assertEquals("""$said, error="invalid_token"""", refused("plain", mine.proof("GET", url, "plain", null)))
        assertEquals("""$said, error="invalid_token"""", refused("unknown", mine.proof("GET", url, "unknown", null)))
        // To an API of bound tokens alone, `Bearer` is another scheme: a request without a credential.
        assertEquals(said, call("bound", scheme = "Bearer").let { it.status to it.headers["WWW-Authenticate"] }.second)
        // The scopes are asked as of any token.
        scopes = emptySet()
        assertEquals(
            Status.Forbidden to """$said, error="insufficient_scope", scope="read"""",
            call("bound", mine.proof("GET", url, "bound", null)).let { it.status to it.headers["WWW-Authenticate"] },
        )
        scopes = setOf("read")

        // An API that takes both takes a token of no key as a bearer token, and never one of a key (7.2).
        val both = oauth.dpop(orBearer = true, clock = clock)
        val either = HttpClient(routes(Endpoint(GET, "users", ok(text()), case(Status.Unauthorized)).secured(both, "read").server(authentication(both)) { who -> who }))
        val bearer = """Bearer resource_metadata="https://api.example.com/.well-known/oauth-protected-resource""""
        assertEquals(Status.Ok, call("plain", scheme = "Bearer", on = either).status)
        assertEquals(Status.Ok, call("bound", mine.proof("GET", url, "bound", null), on = either).status)
        assertEquals("""$bearer, error="invalid_token"""", call("bound", scheme = "Bearer", on = either).headers["WWW-Authenticate"])
        assertEquals("$bearer, $said", either(Request(GET, ["users"])).headers["WWW-Authenticate"])

        // Without a store, a proof is of use for as long as it is not too old.
        val forgetful = oauth.dpop(seen = null, clock = clock)
        val open = HttpClient(routes(Endpoint(GET, "users", ok(text()), case(Status.Unauthorized)).secured(forgetful, "read").server(authentication(forgetful)) { who -> who }))
        val twice = mine.proof("GET", url, "bound", null)
        assertEquals(listOf(Status.Ok, Status.Ok), listOf(call("bound", twice, on = open).status, call("bound", twice, on = open).status))
        assertFailsWith<IllegalArgumentException> { oauth.dpop(algorithms = setOf(Algorithm.HS256)) }
        // A proof is taken for a limited time (11.1).
        assertFailsWith<IllegalArgumentException> { oauth.dpop(window = Duration.INFINITE) }
        assertFailsWith<IllegalArgumentException> { oauth.dpop(window = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { oauth.dpop(leeway = (-1).seconds) }
        // At the last moment that a proof is taken, it is still remembered.
        val exact = oauth.dpop(leeway = Duration.ZERO, clock = clock)
        val strict = HttpClient(routes(Endpoint(GET, "users", ok(text()), case(Status.Unauthorized)).secured(exact, "read").server(authentication(exact)) { who -> who }))
        val last = mine.proof("GET", url, "bound", null)
        assertEquals(Status.Ok, call("bound", last, on = strict).status)
        clock.instant += 60.seconds
        assertEquals(Status.Unauthorized, call("bound", last, on = strict).status)
        assertEquals(Status.Ok, call("bound", mine.proof("GET", url, "bound", null), on = strict).status)

        // And the client of this module is let in: its token is of its key, and each call has a proof of its own.
        val issuer = Asked { _, _ -> json("""{"access_token":"bound","token_type":"DPoP"}""") }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key, idTokens = IdTokenChecks(clock = clock))
        val calling = api.with(dpop, app.clientCredentialsTokens(clock = clock))
        assertEquals(listOf("bound", "bound"), listOf(1, 2).map { either<Unit, String> { context(calling) { users() } }.getOrNull() })
    }
}
