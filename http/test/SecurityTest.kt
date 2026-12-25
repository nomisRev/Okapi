package http

import arrow.core.Either
import arrow.core.Tuple4
import arrow.core.Tuple9
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.ensure
import http.Method.DELETE
import http.Method.GET
import http.Method.POST
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SecurityTest {
    private enum class Refusal { Unauthorized, Forbidden }

    @OptIn(GeneratedApi::class)
    private val refusal: Output<Refusal> = oneOf(listOf(only(case(Status.Unauthorized), Refusal.Unauthorized), only(case(Status.Forbidden), Refusal.Forbidden))) { it.ordinal }

    private val whoAmI = Endpoint(GET, "me", ok(json<String>()), refusal)

    /** A server that answers with the credential that it was sent. */
    private fun <C> echo(security: Security<C, Security.Required>): HttpHandler {
        val anyone = Authentication(security, unauthenticated = { Refusal.Unauthorized }) { credential -> credential.toString() }
        return routes(whoAmI.secured(security).server(anyone) { who -> who })
    }

    private val aladdin = "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ=="

    // ---- A scheme.

    @Test
    fun `a scheme reads back the credential that it writes`() = runTest {
        suspend fun <C> sent(security: Security<C, Security.Required>, credential: C): Pair<Request, Either<Refusal, String>> {
            val secured = whoAmI.secured(security)
            val call = secured.client(HttpClient(echo(security))) { credential }
            return secured.encode(Unit, credential) to either { call() }
        }
        assertEquals(Request(GET, listOf("me"), headers = ["Authorization" to "Bearer abc", acceptsJson]) to Either.Right("abc"), sent(Security.bearer(), "abc"))
        // OAuth 2 writes its token as a bearer does. Its authentication says the scopes of a principal: none here, and the endpoint asks for none.
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val token = whoAmI.secured(oauth)
        val anyToken = Authentication(oauth, granted = { emptySet() }, unauthenticated = { Refusal.Unauthorized }) { credential -> credential }
        val callWithToken = token.client(HttpClient(routes(token.server(anyToken) { who -> who }))) { "abc" }
        assertEquals(
            Request(GET, listOf("me"), headers = ["Authorization" to "Bearer abc", acceptsJson]) to Either.Right("abc"),
            token.encode(Unit, "abc") to either<Refusal, String> { callWithToken() },
        )
        // The example of RFC 7617. The text of the credentials does not show the password.
        assertEquals(
            Request(GET, listOf("me"), headers = ["Authorization" to aladdin, acceptsJson]) to Either.Right("BasicCredentials(user=Aladdin, password=***)"),
            sent(Security.basic(), BasicCredentials("Aladdin", "open sesame")),
        )
        assertEquals(Request(GET, listOf("me"), headers = ["X-Api-Key" to "k1", acceptsJson]) to Either.Right("k1"), sent(Security.apiKey(Header.string("X-Api-Key")), "k1"))
        assertEquals(Request(GET, listOf("me"), query = ["key" to "7"], headers = [acceptsJson]) to Either.Right("7"), sent(Security.apiKey(Query.int("key")), 7))

        // A password can have a colon in it, and a user name cannot: it ends at the first one.
        val basic = Security.basic()
        val message = Outgoing().also { basic.write(BasicCredentials("ada", "a:b"), it) }
        assertEquals(BasicCredentials("ada", "a:b"), basic.read(Incoming(emptyMap(), [], message.headers.build(), Content.Empty)))
        assertFailsWith<IllegalArgumentException> { BasicCredentials("a:b", "c") }
    }

    @Test
    fun `a request without a credential or with one that cannot be read is answered and never verified`() = runTest {
        val security = Security.bearer()
        var verified = 0
        val counted = Authentication(security, unauthenticated = { Refusal.Unauthorized }) { token ->
            verified++
            token
        }
        val bearer = routes(whoAmI.secured(security).server(counted) { who -> who })
        val notLetIn = Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"])
        // None, or one of another scheme: a 401 (RFC 9110, 15.5.2), with no error code (RFC 6750, 3.1).
        val without: List<Headers> = listOf([], ["Authorization" to aladdin])
        for (headers in without) assertEquals(notLetIn, bearer(Request(GET, listOf("me"), headers = headers)), headers.toString())
        // One that cannot be read is a request that cannot be read: a 400 (RFC 9110, 15.5.1), and `invalid_request` (RFC 6750, 3.1).
        val broken: List<Headers> = listOf(
            ["Authorization" to "Bearer"],
            ["Authorization" to "Bearer   "],
            ["Authorization" to "Bearer a", "authorization" to "Bearer b"],
            // A token is token68 (RFC 6750, 2.1): not `a b c`.
            ["Authorization" to "Bearer a b c"],
            ["Authorization" to "Bearer a,b"],
            ["Authorization" to "Bearer =="],
        )
        for (headers in broken) {
            val answer = bearer(Request(GET, listOf("me"), headers = headers))
            assertEquals(Status.BadRequest to "Bearer error=\"invalid_request\"", answer.status to answer.headers["WWW-Authenticate"], headers.toString())
        }
        assertEquals(0, verified)
        // The name of the header and the name of the scheme are the same names in any case.
        assertEquals(jsonResponse(Status.Ok, "\"abc\""), bearer(Request(GET, listOf("me"), headers = ["authorization" to "bearer abc"])))
        assertEquals(1, verified)

        // A 401 names the scheme, when the scheme has a name for it.
        val basic = echo(Security.basic("staff"))
        assertEquals(
            Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Basic realm=\"staff\", charset=\"UTF-8\""]),
            basic(Request(GET, listOf("me"), headers = ["Authorization" to "Bearer abc"])),
        )
        // Basic has no error code (RFC 7617), so its 400 says nothing in `WWW-Authenticate`.
        for (value in listOf("Basic !!!", "Basic bm9jb2xvbg==")) {
            val answer = basic(Request(GET, listOf("me"), headers = ["Authorization" to value]))
            assertEquals(Status.BadRequest to null, answer.status to answer.headers["WWW-Authenticate"], value)
        }
        // `dTr/` is `u:` and the byte 0xFF, which is not UTF-8: it is read as U+FFFD, and verified as any password.
        val latin = Incoming(emptyMap(), [], ["Authorization" to "Basic dTr/"], Content.Empty)
        assertEquals(BasicCredentials("u", "\uFFFD"), Security.basic().read(latin))
        // A client does not send a token that a server cannot read.
        assertFailsWith<IllegalArgumentException> { whoAmI.secured(security).encode(Unit, "a b") }

        val key = echo(Security.apiKey(Query.int("key")))
        assertEquals(Response(Status.Unauthorized), key(Request(GET, listOf("me"))))
        assertEquals(Status.BadRequest, key(Request(GET, listOf("me"), query = ["key" to "x"])).status)

        // Which error answers such a request is for the API to say. Only a 401 names the scheme.
        val hidden = Authentication(security, unauthenticated = { Refusal.Forbidden }) { token -> token }
        assertEquals(Response(Status.Forbidden), routes(whoAmI.secured(security).server(hidden) { who -> who })(Request(GET, listOf("me"))))
    }

    @Test
    fun `an optional security tells a credential that is not there from one that cannot be read`() = runTest {
        fun <C> anyone(security: Security<C?, Security.Optional>): HttpHandler =
            routes(whoAmI.secured(security).server(Authentication(security) { credential -> credential.toString() }) { who -> who })
        suspend fun HttpHandler.status(vararg headers: Pair<String, String>, query: QueryParameters = []) =
            this(Request(GET, listOf("me"), query = query, headers = Headers.of(*headers))).status

        // None, or one of another scheme, is nobody.
        val bearer = anyone(Security.bearer().optional())
        assertEquals(jsonResponse(Status.Ok, "\"null\""), bearer(Request(GET, listOf("me"))))
        assertEquals(Status.Ok, bearer.status("Authorization" to aladdin))
        assertEquals(Status.Ok, bearer.status("Authorization" to "Bearerish abc"))
        // One that is there and cannot be read is not let in as nobody: the client is told.
        for (headers in listOf(
            arrayOf("Authorization" to "Bearer"),
            arrayOf("Authorization" to "Bearer a b c"),
            arrayOf("Authorization" to "Bearer a", "Authorization" to "Bearer b"),
            arrayOf("Authorization" to "Bearer a", "Authorization" to aladdin),
        )) assertEquals(Status.BadRequest, bearer.status(*headers), headers.toList().toString())

        val basic = anyone(Security.basic().optional())
        assertEquals(Status.Ok, basic.status())
        for (value in listOf("Basic !!!", "Basic bm9jb2xvbg==")) assertEquals(Status.BadRequest, basic.status("Authorization" to value), value)

        val key = anyone(Security.apiKey(Query.int("key")).optional())
        assertEquals(Status.Ok, key.status())
        assertEquals(Status.BadRequest, key.status(query = ["key" to "x"]))
        assertEquals(Status.BadRequest, key.status(query = ["key" to "1", "key" to "2"]))
    }

    @Test
    fun `a request without a credential is answered with the plain 401 when the authentication says no other error`() = runTest {
        val bearer = Security.bearer()
        val named = Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"])
        fun sent(vararg headers: Pair<String, String>) = Request(GET, listOf("me"), headers = Headers.of(*headers))

        // The error type is what `verify` raises. The 401 for a request without a credential is not an error of the API: the route answers it.
        val sessions = Authentication(bearer) { token -> if (token == "abc") "ada" else raise(Refusal.Forbidden) }
        val me = routes(whoAmI.secured(bearer).server(sessions) { who -> who })
        assertEquals(named, me(sent()))
        assertEquals(Response(Status.Forbidden), me(sent("Authorization" to "Bearer xyz")))
        assertEquals(jsonResponse(Status.Ok, "\"ada\""), me(sent("Authorization" to "Bearer abc")))

        // So the errors of the endpoint need no case with that status, and an endpoint without errors is secured as well.
        @OptIn(GeneratedApi::class)
        val forbids = Endpoint(GET, "me", ok(json<String>()), only(case(Status.Forbidden), Refusal.Forbidden)).secured(bearer)
        assertEquals(named, routes(forbids.server(sessions) { who -> who })(sent()))
        val total = Endpoint(GET, "me", ok(json<String>())).secured(bearer)
        // An authentication that refuses no credential raises nothing. Written where it is used, it has the error type of the endpoint.
        val open = routes(total.server(Authentication(bearer) { token -> token }) { who -> who })
        assertEquals(named, open(sent()))
        assertEquals(jsonResponse(Status.Ok, "\"abc\""), open(sent("Authorization" to "Bearer abc")))

        // A scheme without a name for `WWW-Authenticate` answers with the status alone.
        val key = Security.apiKey(Header.string("X-Api-Key"))
        val keys = Authentication(key) { sent -> if (sent == "k1") "ci" else raise(Refusal.Forbidden) }
        assertEquals(Response(Status.Unauthorized), routes(whoAmI.secured(key).server(keys) { who -> who })(sent()))

        // With parts the credential is asked for first. A request that has one and lacks a part is a request that cannot be read.
        val xero = bearer.with(Header.string("Xero-Tenant-Id"))
        val tenants = Authentication(xero) { [token, tenant] -> if (token == "abc") tenant else raise(Refusal.Forbidden) }
        val tenant = routes(whoAmI.secured(xero).server(tenants) { who -> who })
        assertEquals(named, tenant(sent("Xero-Tenant-Id" to "acme")))
        assertEquals(Status.BadRequest, tenant(sent("Authorization" to "Bearer abc")).status)
        assertEquals(jsonResponse(Status.Ok, "\"acme\""), tenant(sent("Authorization" to "Bearer abc", "Xero-Tenant-Id" to "acme")))
    }

    @Test
    fun `an endpoint asks for a stronger or a more recent login than the rest of the API`() = runTest {
        val oauth = Security.oauth2(authorizationCode("https://id.example.com/authorize", "https://id.example.com/token"))
        val now = Clock.System.now()
        val logins = mapOf(
            "password" to Login("urn:example:pwd", now - 1.minutes),
            "mfa" to Login("urn:example:mfa", now - 1.minutes),
            "old" to Login("urn:example:mfa", now - 1.hours),
            "silent" to Login(null, null),
        )
        val tokens = Authentication(oauth, granted = { ["pay"] }, login = { it }) { token -> logins[token] ?: raise(Refusal.Unauthorized) }
        val stepUp = StepUp(acr = ["urn:example:mfa", "urn:example:hardware"], maxAge = 5.minutes)
        val pay = Endpoint(POST, "pay", ok(json<Int>()), refusal).secured(oauth, "pay").stepUp(stepUp)
        val recent = Endpoint(POST, "recent", ok(json<Int>()), refusal).secured(oauth).stepUp(StepUp(maxAge = 5.minutes))
        val balance = Endpoint(GET, "balance", ok(json<Int>()), refusal).secured(oauth, "pay")
        assertEquals(listOf(stepUp, null), listOf(pay.stepUp, balance.stepUp))
        val server = routes(pay.server(tokens) { 1 }, recent.server(tokens) { 2 }, balance.server(tokens) { 3 })
        suspend fun answer(method: Method, path: String, token: String): Response =
            server(Request(method, listOf(path), headers = ["Authorization" to "Bearer $token"]))

        // An endpoint that asks for nothing takes every login, and the other takes one of its classes that is recent enough.
        for (token in logins.keys) assertEquals(jsonResponse(Status.Ok, "3"), answer(GET, "balance", token), token)
        assertEquals(jsonResponse(Status.Ok, "1"), answer(POST, "pay", "mfa"))
        // Another class, a login too long ago and a token that says neither are answered with what to ask for (RFC 9470, 3).
        val both = "Bearer error=\"insufficient_user_authentication\", acr_values=\"urn:example:mfa urn:example:hardware\", max_age=\"300\""
        for (token in ["password", "old", "silent"]) {
            assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to both]), answer(POST, "pay", token), token)
        }
        assertEquals(jsonResponse(Status.Ok, "2"), answer(POST, "recent", "password"))
        val age = "Bearer error=\"insufficient_user_authentication\", max_age=\"300\""
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to age]), answer(POST, "recent", "old"))
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to age]), answer(POST, "recent", "silent"))
        // A token that is refused is still told that, and not which login the endpoint asks for.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer error=\"invalid_token\""]), answer(POST, "pay", "nobody"))

        // The client is told what to ask the authorization server for, though the endpoint declares an error for a 401.
        val asked = assertFailsWith<StepUpRequired> { either<Refusal, Int> { pay.client(HttpClient(server)) { "password" }() } }
        assertEquals(stepUp, asked.stepUp)
        assertEquals(Either.Left(Refusal.Unauthorized), either<Refusal, Int> { pay.client(HttpClient(server)) { "nobody" }() })
        assertEquals(Either.Right(1), either<Refusal, Int> { pay.client(HttpClient(server)) { "mfa" }() })

        // An authentication that does not say the login of a principal cannot serve the endpoint: the route is not made.
        val silent = Authentication(oauth, granted = { ["pay"] }) { token -> logins[token] ?: raise(Refusal.Unauthorized) }
        assertFailsWith<IllegalStateException> { pay.server(silent) { 1 } }
        balance.server(silent) { 3 }
        // The error of the API in the place of the plain 401, with the same header, and it is told what the endpoint asks for.
        var told: StepUp? = null
        val own = Authentication(oauth, granted = { ["pay"] }, login = { it }, insufficientLogin = { asked -> told = asked; Refusal.Unauthorized }) { token -> logins[token] ?: raise(Refusal.Unauthorized) }
        val answered = routes(pay.server(own) { 1 })(Request(POST, listOf("pay"), headers = ["Authorization" to "Bearer old"]))
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to both]), answered)
        assertEquals(stepUp, told)
        // A scheme without a challenge of its own, such as a cookie, has no words for it: its 401 is the plain one.
        val cookie = Security.apiKey(Cookie.string("session"))
        val page = Endpoint(GET, "page", ok(json<Int>()), refusal).secured(cookie).stepUp(StepUp(maxAge = 5.minutes))
        val sessions = Authentication(cookie, login = { it }) { id -> logins[id] ?: raise(Refusal.Unauthorized) }
        suspend fun visit(id: String): Response = routes(page.server(sessions) { 4 })(Request(GET, listOf("page"), headers = ["Cookie" to "session=$id"]))
        assertEquals(jsonResponse(Status.Ok, "4"), visit("mfa"))
        assertEquals(Response(Status.Unauthorized), visit("old"))
        assertFailsWith<IllegalArgumentException> { StepUp() }
        assertFailsWith<IllegalArgumentException> { StepUp(acr = ["two words"]) }
    }

    @Test
    fun `the challenge of a step-up is read as tokens and as quoted strings`() {
        fun asked(vararg fields: String): StepUp? = StepUp.asked(Headers.of(*fields.map { "WWW-Authenticate" to it }.toTypedArray()))
        assertEquals(StepUp(["a", "b"], 5.minutes), asked("Bearer error=\"insufficient_user_authentication\", error_description=\"More\", acr_values=\"a b\", max_age=300"))
        assertEquals(StepUp(["myACR"]), asked("Basic realm=\"x\"", "Bearer error=insufficient_user_authentication,acr_values=myACR"))
        assertEquals(StepUp(maxAge = 5.seconds), asked("Bearer error=\"insufficient_user_authentication\", max_age=\"5\""))
        assertEquals(null, asked("Bearer error=\"invalid_token\", acr_values=\"a\""))
        assertEquals(null, asked("Bearer"))
        assertEquals(null, asked())
    }

    @Test
    fun `the principal is made before the input is read`() = runTest {
        val bearer = Security.bearer()
        val create = Endpoint(POST, "notes", created(json<String>()), refusal) { json<Int>() }.secured(bearer)
        val sessions = Authentication(bearer, unauthenticated = { Refusal.Unauthorized }) { token -> if (token == "abc") "ada" else raise(Refusal.Unauthorized) }
        val server = routes(create.server(sessions) { who, number -> "$who $number" })
        val letIn: Headers = ["Authorization" to "Bearer abc"]
        // A caller that is not let in learns nothing about the body.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), server(Request(POST, listOf("notes"), body = Content("x"))))
        assertEquals(Status.BadRequest, server(Request(POST, listOf("notes"), headers = letIn, body = Content("x"))).status)
        assertEquals(jsonResponse(Status.Created, "\"ada 7\""), server(Request(POST, listOf("notes"), headers = letIn, body = Content("7"))))
    }

    @Test
    fun `the scopes of an endpoint are compared with those of its token`() = runTest {
        val oauth = Security.oauth2(authorizationCode("https://id.example.com/authorize", "https://id.example.com/token"))
        val granted = mapOf("reader" to setOf("notes:read"), "writer" to setOf("notes:read", "notes:write"))
        val tokens = Authentication(oauth, granted = { it }, unauthenticated = { Refusal.Unauthorized }) { token -> granted[token] ?: raise(Refusal.Unauthorized) }
        val read = Endpoint(GET, "notes", ok(json<Int>()), refusal).secured(oauth, "notes:read")
        val clear = Endpoint(DELETE, "notes", ok(json<Int>()), refusal).secured(oauth, "notes:read", "notes:write")
        val ping = Endpoint(GET, "ping", ok(json<Int>()), refusal).secured(oauth)
        assertEquals(listOf(setOf("notes:read"), setOf("notes:read", "notes:write"), emptySet()), listOf(read.scopes, clear.scopes, ping.scopes))

        val server = routes(read.server(tokens) { has -> has.size }, clear.server(tokens) { has -> has.size }, ping.server(tokens) { has -> has.size })
        suspend fun answer(method: Method, path: String, token: String): Response =
            server(Request(method, listOf(path), headers = ["Authorization" to "Bearer $token"]))
        assertEquals(jsonResponse(Status.Ok, "1"), answer(GET, "notes", "reader"))
        assertEquals(jsonResponse(Status.Ok, "2"), answer(DELETE, "notes", "writer"))
        assertEquals(jsonResponse(Status.Ok, "1"), answer(GET, "ping", "reader"))
        // A token without the scopes is known, so the answer is not a 401: it says which scopes the endpoint asks for (RFC 6750, 3.1).
        val lacking = "Bearer error=\"insufficient_scope\", scope=\"notes:read notes:write\""
        assertEquals(Response(Status.Forbidden, headers = ["WWW-Authenticate" to lacking]), answer(DELETE, "notes", "reader"))
        // A token that is refused is told so, and a request without one is told no error.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer error=\"invalid_token\""]), answer(GET, "notes", "nobody"))
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), server(Request(GET, listOf("notes"))))
        // The error of the API in the place of the plain 403, with the same header, and it is told what is missing.
        var missed: Set<String> = []
        val own = Authentication(oauth, granted = { it }, insufficient = { missing -> missed = missing; Refusal.Forbidden }) { token -> granted[token] ?: raise(Refusal.Unauthorized) }
        val told = routes(clear.server(own) { has -> has.size })(Request(DELETE, listOf("notes"), headers = ["Authorization" to "Bearer reader"]))
        assertEquals(Response(Status.Forbidden, headers = ["WWW-Authenticate" to lacking]), told)
        assertEquals(setOf("notes:write"), missed)
    }

    @Test
    fun `an authentication of another security is refused when the route is created`() {
        val key = Security.apiKey(Header.string("X-Api-Key"))
        val keys = Authentication(key, unauthenticated = { Refusal.Unauthorized }) { it }
        val refused = assertFailsWith<IllegalStateException> { whoAmI.secured(Security.bearer()).server(keys) { who -> who } }
        assertEquals("GET /me is secured with bearer, and this authentication verifies apiKey in header X-Api-Key.", refused.message)
        // A scheme that is declared twice is one scheme.
        whoAmI.secured(Security.apiKey(Header.string("x-api-key"))).server(keys) { who -> who }
        whoAmI.secured(Security.basic("staff")).server(Authentication(Security.basic("staff"), unauthenticated = { Refusal.Unauthorized }) { it.user }) { who -> who }
        assertFailsWith<IllegalStateException> {
            whoAmI.secured(Security.basic("staff")).server(Authentication(Security.basic("guests"), unauthenticated = { Refusal.Unauthorized }) { it.user }) { who -> who }
        }

        // So is a security with parts, and one with another part is another security.
        val tenants = Authentication(key.with(Header.string("X-Tenant")), unauthenticated = { Refusal.Unauthorized }) { [key, tenant] -> "$key for $tenant" }
        whoAmI.secured(key.with(Header.string("x-tenant"))).server(tenants) { who -> who }
        val other = assertFailsWith<IllegalStateException> { whoAmI.secured(key.with(Header.string("X-Region"))).server(tenants) { who -> who } }
        assertEquals(
            "GET /me is secured with apiKey in header X-Api-Key with header X-Region, and this authentication verifies apiKey in header X-Api-Key with header X-Tenant.",
            other.message,
        )
    }

    @Test
    fun `what a request would have twice is refused when the value is created`() {
        val inInput = assertFailsWith<IllegalStateException> {
            Endpoint(GET, "me", ok(json<String>()), refusal) { Header.string("authorization") }.secured(Security.bearer())
        }
        assertEquals("GET /me: the security and the input together: the request reads the header 'Authorization' twice.", inInput.message)
        val inPart = assertFailsWith<IllegalStateException> {
            Endpoint(GET, "me", ok(json<String>()), refusal) { Header.string("x-tenant") }.secured(Security.bearer().with(Header.string("X-Tenant")))
        }
        assertEquals("GET /me: the security and the input together: the request reads the header 'X-Tenant' twice.", inPart.message)
        val inSecurity = assertFailsWith<IllegalStateException> { Security.bearer().with(Header.string("authorization")) }
        assertEquals("The security 'bearer with header authorization' reads the header 'Authorization' twice.", inSecurity.message)
    }

    @Test
    fun `a body and a capture of a path are input and a security refuses them when it is created`() {
        val body = assertFailsWith<IllegalStateException> { Security.bearer().with(json<Int>()) }
        assertEquals("bearer: a security takes a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint.", body.message)
        val user = Endpoint(GET, "users" / Path.int("id"), ok(json<String>()), refusal)
        val capture = assertFailsWith<IllegalStateException> { Security.bearer().with(user.input) }
        assertEquals(
            "bearer: a security takes a header or a query parameter, and this part is the capture 'id' of a path. A capture is the input of the endpoint with that path.",
            capture.message,
        )
    }

    @Test
    fun `a secured endpoint is an operation like any other and says its security`() {
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val api: List<Operation> = listOf(whoAmI, whoAmI.secured(Security.bearer()), whoAmI.secured(oauth, "notes:read", "notes:write"))
        assertEquals(listOf("GET /me", "GET /me", "GET /me"), api.map { "${it.method} ${it.path}" })
        val plain = whoAmI.describe().lines()
        assertEquals(plain.take(1) + "  security: bearer" + plain.drop(1), api[1].describe().lines())
        assertEquals(plain.take(1) + "  security: oauth2 (notes:read, notes:write)" + plain.drop(1), api[2].describe().lines())
        assertEquals("  security: apiKey in query key", whoAmI.secured(Security.apiKey(Query.string("key"))).describe().lines()[1])

        // What a security has with its scheme is said after it, as the parts of an input are.
        val xero = oauth.with(Header.string("Xero-Tenant-Id"), Query.string("region").optional())
        assertEquals(
            plain.take(1) + "  security: oauth2 (notes:read)" + "  header Xero-Tenant-Id: string" + "  query region: string (optional)" + plain.drop(1),
            whoAmI.secured(xero, "notes:read").describe().lines(),
        )
        assertEquals("  security: bearer, optional", whoAmI.secured(Security.bearer().optional()).describe().lines()[1])
        assertEquals(
            listOf("  security: oauth2, optional", "  header Xero-Tenant-Id: string (optional)"),
            whoAmI.secured(oauth.with(Header.string("Xero-Tenant-Id")).optional()).describe().lines().subList(1, 3),
        )
    }

    // ---- A security with parts: `oauth.with(tenant)`.

    private data class User(val name: String, val tenants: Set<String>)

    /** What a handler wants: who calls, and for which tenant, with the one checked against the other. */
    private data class Organisation(val tenant: String, val user: User)

    private val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
    private val tenant = Header.string("Xero-Tenant-Id")

    // An authentication is made of plain functions, as a handler is. Nothing composes them but a call.
    private val reads: Set<String> = ["accounting.read"]

    private fun Raise<Refusal>.user(token: String): User {
        ensure(token == "t-ada") { Refusal.Unauthorized }
        return User("Ada", setOf("acme"))
    }

    private fun Raise<Refusal>.organisation(user: User, tenant: String): Organisation {
        ensure(tenant in user.tenants) { Refusal.Forbidden }
        return Organisation(tenant, user)
    }

    private fun request(vararg path: String, headers: Headers = []): Request = Request(GET, path.toList(), headers = headers)

    private val ada: Headers = ["Authorization" to "Bearer t-ada"]

    @Test
    fun `a scheme and a header are one security that a client gives once and a server verifies once`() = runTest {
        // Said once for the API: what every request has.
        val xero = oauth.with(tenant)
        val invoices = Endpoint(GET, "invoices", ok(json<List<String>>()), refusal).secured(xero, "accounting.read")
        val invoice = Endpoint(GET, "invoices" / Path.string("id"), ok(json<String>()), refusal).secured(xero, "accounting.read")

        // Said once for the server: what a handler gets for it.
        val organisations = Authentication(xero, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, tenant] -> organisation(user(token), tenant) }
        val server = routes(
            invoices.server(organisations) { organisation -> listOf("${organisation.tenant}/1") },
            invoice.server(organisations) { organisation, id -> "${organisation.tenant}/$id" },
        )

        // Said once for a client: who calls, and for whom. The functions take what is left: the input.
        val http = HttpClient(server)
        val acme = suspend { "t-ada" to "acme" }
        val list = invoices.client(http, acme)
        val one = invoice.client(http, acme)
        val other = invoice.client(http) { "t-ada" to "globex" }
        val answers: List<Either<Refusal, Any>> = listOf(either { list() }, either { one("7") }, either { other("7") })
        assertEquals(listOf(Either.Right(listOf("acme/1")), Either.Right("acme/7"), Either.Left(Refusal.Forbidden)), answers)
        assertEquals(
            Request(GET, listOf("invoices", "7"), headers = ["Authorization" to "Bearer t-ada", "Xero-Tenant-Id" to "acme", acceptsJson]),
            invoice.encode("7", "t-ada" to "acme"),
        )
    }

    @Test
    fun `a caller without a credential is told that and nothing else`() = runTest {
        val xero = oauth.with(tenant)
        val invoice = Endpoint(GET, "invoices" / Path.string("id"), ok(json<String>()), refusal).secured(xero, "accounting.read")
        val organisations = Authentication(xero, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, tenant] -> organisation(user(token), tenant) }
        val server = routes(invoice.server(organisations) { organisation, id -> "${organisation.tenant}/$id" })

        // Nothing at all: the 401 of the API with the challenge of the scheme, and no word about the header.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), server(request("invoices", "7")))
        // Let in, and the header is missing: a request that cannot be read.
        val incomplete = server(request("invoices", "7", headers = ada))
        assertEquals(Status.BadRequest to true, incomplete.status to ("Xero-Tenant-Id" in incomplete.body.decodeToString()))
        // What the authentication refuses: a token that is there and is wrong, and a tenant that is not the caller's.
        assertEquals(Status.Unauthorized, server(request("invoices", "7", headers = ["Authorization" to "Bearer t-eve", "Xero-Tenant-Id" to "acme"])).status)
        assertEquals(Status.Forbidden, server(request("invoices", "7", headers = ada + ("Xero-Tenant-Id" to "globex"))).status)
        assertEquals(Status.Ok, server(request("invoices", "7", headers = ada + ("Xero-Tenant-Id" to "acme"))).status)
        // It is read whole and then verified, so a wrong token with a missing header is a 400 and not a 401.
        assertEquals(Status.BadRequest, server(request("invoices", "7", headers = ["Authorization" to "Bearer t-eve"])).status)
        // Another path is another path, with or without a credential.
        assertEquals(Status.NotFound, server(request("nothing")).status)
    }

    @Test
    fun `what a security reads grows flat whether parts are added one by one or two in one call`() = runTest {
        val region = Query.string("region")
        val version = Header.int("Api-Version")
        // The types are written out here to show them. Each line would not compile if `with` nested its pairs.
        val three: Security<Triple<String, String, String>, Security.RequiredScoped> = oauth.with(tenant).with(region)
        val threeAtOnce: Security<Triple<String, String, String>, Security.RequiredScoped> = oauth.with(tenant, region)
        val four: Security<Tuple4<String, String, String, Int>, Security.RequiredScoped> = three.with(version)
        val fourAtOnce: Security<Tuple4<String, String, String, Int>, Security.RequiredScoped> = oauth.with(tenant).with(region, version)
        // Written twice, each is one security.
        assertEquals(listOf(three, four), listOf(threeAtOnce, fourAtOnce))

        val invoice = Endpoint(GET, "invoices" / Path.string("id"), ok(json<String>()), refusal).secured(four, "accounting.read")
        val versioned = Authentication(fourAtOnce, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, tenant, region, version] ->
            Triple(organisation(user(token), tenant), region, version)
        }
        val server = routes(invoice.server(versioned) { [organisation, region, version], id -> "${organisation.tenant}/$region/v$version/$id" })

        val one = invoice.client(HttpClient(server)) { Tuple4("t-ada", "acme", "eu", 2) }
        val answer: Either<Refusal, String> = either { one("7") }
        assertEquals(Either.Right("acme/eu/v2/7"), answer)
        // Let in, and three parts are missing: all of them are told.
        val incomplete = server(request("invoices", "7", headers = ada)).body.decodeToString()
        assertEquals(listOf(true, true, true), listOf("Xero-Tenant-Id", "region", "Api-Version").map { it in incomplete }, incomplete)
    }

    @Test
    fun `a security takes parts up to nine values and pairs the nine with a tenth`() = runTest {
        val n = (1..8).map { Header.int("N$it") }
        val oneByOne: Security<Tuple9<String, Int, Int, Int, Int, Int, Int, Int, Int>, Security.RequiredScoped> =
            oauth.with(n[0]).with(n[1]).with(n[2]).with(n[3]).with(n[4]).with(n[5]).with(n[6]).with(n[7])
        val atOnce: Security<Tuple9<String, Int, Int, Int, Int, Int, Int, Int, Int>, Security.RequiredScoped> =
            oauth.with(n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7])
        val inGroups: Security<Tuple9<String, Int, Int, Int, Int, Int, Int, Int, Int>, Security.RequiredScoped> =
            oauth.with(n[0], n[1]).with(n[2], n[3], n[4]).with(n[5], n[6], n[7])
        assertEquals(listOf(oneByOne, oneByOne), listOf(atOnce, inGroups))

        val digits = Endpoint(GET, "digits", ok(json<String>()), refusal).secured(oneByOne)
        val all = Authentication(inGroups, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, a, b, c, d, e, f, g, h] -> "$token$a$b$c$d$e$f$g$h" }
        val call = digits.client(HttpClient(routes(digits.server(all) { read -> read }))) { Tuple9("t", 1, 2, 3, 4, 5, 6, 7, 8) }
        val answer: Either<Refusal, String> = either { call() }
        assertEquals(Either.Right("t12345678"), answer)
        assertEquals(
            Headers.of("Authorization" to "Bearer t", *(1..8).map { "N$it" to "$it" }.toTypedArray(), acceptsJson),
            digits.encode(Unit, Tuple9("t", 1, 2, 3, 4, 5, 6, 7, 8)).headers,
        )

        // Past nine it is a pair of what was there and the new part.
        val ten: Security<Pair<Tuple9<String, Int, Int, Int, Int, Int, Int, Int, Int>, String>, Security.RequiredScoped> = oneByOne.with(tenant)
        assertEquals(10, ten.docs.size)
    }

    @Test
    fun `a larger security is made of a smaller one and its authentication calls the same functions`() = runTest {
        val xero = oauth.with(tenant)
        val organisations = Authentication(xero, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, tenant] -> organisation(user(token), tenant) }

        // Some endpoints ask one thing more. It is the same security with a part more, and it reads a triple.
        val audited = xero.with(Header.string("X-Reason"))
        val audits = Authentication(audited, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { [token, tenant, reason] ->
            ensure(reason.isNotBlank()) { Refusal.Forbidden }
            organisation(user(token), tenant) to reason
        }

        // A group of endpoints is a function of Kotlin. The library has nothing for it, and needs nothing.
        fun <I, O> Endpoint<I, Refusal, O>.audited() = secured(audited, "accounting.read")
        val void = Endpoint(GET, "voids" / Path.string("id"), ok(json<String>()), refusal).audited()
        val read = Endpoint(GET, "invoices" / Path.string("id"), ok(json<String>()), refusal).secured(xero, "accounting.read")
        val server = routes(
            read.server(organisations) { organisation, id -> "${organisation.tenant}/$id" },
            void.server(audits) { [organisation, reason], id -> "${organisation.tenant}/$id voided: $reason" },
        )

        val http = HttpClient(server)
        val voided = void.client(http) { Triple("t-ada", "acme", "duplicate") }
        val silent = void.client(http) { Triple("t-ada", "acme", " ") }
        val stranger = void.client(http) { Triple("t-ada", "globex", "duplicate") }
        val answers: List<Either<Refusal, String>> = listOf(either { voided("7") }, either { silent("7") }, either { stranger("7") })
        assertEquals(listOf(Either.Right("acme/7 voided: duplicate"), Either.Left(Refusal.Forbidden), Either.Left(Refusal.Forbidden)), answers)
        // Nobody is let in without a credential, whatever else the request has.
        assertEquals(Status.Unauthorized, server(request("voids", "7", headers = ["X-Reason" to "duplicate"])).status)
    }

    private data class XeroCall(val token: String, val tenant: String) {
        init {
            require(tenant.isNotBlank()) { "a tenant has a name" }
        }
    }

    @Test
    fun `a security with names is a class`() = runTest {
        val xero = oauth.with(tenant).transform({ [token, tenant] -> XeroCall(token, tenant) }, { it.token to it.tenant })
        val invoice = Endpoint(GET, "invoices" / Path.string("id"), ok(json<String>()), refusal).secured(xero, "accounting.read")
        val organisations = Authentication(xero, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { call -> organisation(user(call.token), call.tenant) }
        val server = routes(invoice.server(organisations) { organisation, id -> "${organisation.tenant}/$id" })

        val one = invoice.client(HttpClient(server)) { XeroCall(token = "t-ada", tenant = "acme") }
        val answer: Either<Refusal, String> = either { one("7") }
        assertEquals(Either.Right("acme/7"), answer)
        assertEquals(Status.Unauthorized, server(request("invoices", "7")).status)
        // What the class refuses is a request that cannot be read, as for a part.
        val blank = server(request("invoices", "7", headers = ada + ("Xero-Tenant-Id" to " ")))
        assertEquals(Status.BadRequest to true, blank.status to ("a tenant has a name" in blank.body.decodeToString()))
    }

    @Test
    fun `a scheme without scopes is verified without them`() = runTest {
        val service = Security.apiKey(Header.string("X-Api-Key")).with(tenant)
        val status = Endpoint(GET, "status", ok(json<String>()), refusal).secured(service)
        val services = Authentication(service, unauthenticated = { Refusal.Unauthorized }) { [key, tenant] ->
            ensure(key == "k-1") { Refusal.Unauthorized }
            tenant
        }
        val server = routes(status.server(services) { tenant -> tenant })
        assertEquals(jsonResponse(Status.Ok, "\"acme\""), server(request("status", headers = ["X-Api-Key" to "k-1", "Xero-Tenant-Id" to "acme"])))
        // A key has no name in `WWW-Authenticate`, so its 401 has no challenge.
        assertEquals(Response(Status.Unauthorized), server(request("status", headers = ["Xero-Tenant-Id" to "acme"])))
        assertEquals(Response(Status.Unauthorized), server(request("status", headers = ["X-Api-Key" to "k-2", "Xero-Tenant-Id" to "acme"])))
    }

    // ---- A credential that may be missing: `oauth.optional()`.

    @Test
    fun `a credential that must be there and one that may be there are two types`() = runTest {
        val visitor = oauth.optional()
        val me = Endpoint(GET, "me", ok(json<String>()), refusal).secured(oauth, "accounting.read")
        val home = Endpoint(GET, "home", ok(json<String>()), refusal).secured(visitor, "accounting.read")

        // Must be there: the authentication gets a token and makes a user. A caller without a token never reaches it.
        val users: Authentication<String, User, Refusal> = Authentication(oauth, granted = { reads }, unauthenticated = { Refusal.Unauthorized }) { token -> user(token) }
        // May be there: the authentication gets a token or null and makes a user or null. It calls the same function.
        val visitors: Authentication<String?, User?, Refusal> = Authentication(visitor, granted = { user -> user?.let { reads } }) { token -> token?.let { user(it) } }
        val server = routes(
            me.server(users) { user: User -> user.name },
            home.server(visitors) { user: User? -> user?.name ?: "stranger" },
        )

        // A client of the first cannot give null, and a client of the second can.
        val http = HttpClient(server)
        val mine = me.client(http) { "t-ada" }
        val asAda = home.client(http) { "t-ada" }
        val asNobody = home.client(http) { null }
        val asEve = home.client(http) { "t-eve" }
        val answers: List<Either<Refusal, String>> = listOf(either { mine() }, either { asAda() }, either { asNobody() }, either { asEve() })
        assertEquals(listOf(Either.Right("Ada"), Either.Right("Ada"), Either.Right("stranger"), Either.Left(Refusal.Unauthorized)), answers)
        assertEquals(Request(GET, listOf("home"), headers = [acceptsJson]), home.encode(Unit, null))

        // Nobody: the first answers the 401 of the API with the challenge, and the second answers.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), server(request("me")))
        assertEquals(jsonResponse(Status.Ok, "\"stranger\""), server(request("home")))
        // A token that is there and wrong is refused by the authentication in both, and that 401 names the scheme and says so (RFC 6750, 3.1).
        val eve: Headers = ["Authorization" to "Bearer t-eve"]
        for (path in listOf("me", "home")) {
            assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer error=\"invalid_token\""]), server(request(path, headers = eve)), path)
        }
    }

    @Test
    fun `a credential keeps its type in a larger security and a whole security can be the one that may be missing`() = runTest {
        // The credential may be missing and the tenant may not: a catalogue of a tenant that anybody reads.
        val catalogue: Security<Pair<String?, String>, Security.OptionalScoped> = oauth.optional().with(tenant)
        // The credential and the tenant are there together, or the caller is nobody.
        val member: Security<Pair<String, String>?, Security.OptionalScoped> = oauth.with(tenant).optional()

        val shop = Endpoint(GET, "shop", ok(json<String>()), refusal).secured(catalogue)
        val desk = Endpoint(GET, "desk", ok(json<String>()), refusal).secured(member)
        val readers: Authentication<Pair<String?, String>, Pair<String, User?>, Refusal> =
            Authentication(catalogue, granted = { reads }) { [token, tenant] -> tenant to token?.let { user(it) } }
        val members: Authentication<Pair<String, String>?, Organisation?, Refusal> =
            Authentication(member, granted = { reads }) { call -> call?.let { [token, tenant] -> organisation(user(token), tenant) } }
        val server = routes(
            shop.server(readers) { [tenant, user] -> "$tenant for ${user?.name ?: "anybody"}" },
            desk.server(members) { organisation: Organisation? -> organisation?.tenant ?: "nobody" },
        )
        suspend fun answer(path: String, vararg headers: Pair<String, String>): Pair<Status, String> =
            server(request(path, headers = Headers.of(*headers))).let { it.status to it.body.decodeToString() }

        val acme = "Xero-Tenant-Id" to "acme"
        val asAda = "Authorization" to "Bearer t-ada"
        assertEquals(Status.Ok to "\"acme for anybody\"", answer("shop", acme))
        assertEquals(Status.Ok to "\"acme for Ada\"", answer("shop", acme, asAda))
        assertEquals(Status.BadRequest, answer("shop").first)
        assertEquals(Status.Ok to "\"nobody\"", answer("desk"))
        assertEquals(Status.Ok to "\"nobody\"", answer("desk", acme))
        assertEquals(Status.Ok to "\"acme\"", answer("desk", acme, asAda))
        assertEquals(Status.BadRequest, answer("desk", asAda).first)
        // The two are two securities, also when they read the same of a request.
        assertEquals(listOf("optional oauth2 with header Xero-Tenant-Id", "optional (oauth2 with header Xero-Tenant-Id)"), listOf(catalogue.toString(), member.toString()))
    }

    // ---- A credential that a client is given once.

    @Test
    fun `a client is given the credential of a security once and every call of that security sends it`() = runTest {
        val bearer = Security.bearer()
        val me = whoAmI.secured(bearer)
        val asked = ArrayList<String>()
        val http = HttpClient(echo(bearer)).with(bearer) { "t-ada".also { asked += it } }
        // No call is told the credential.
        val answers: Either<Refusal, List<String>> = either { context(http) { listOf(me(), me()) } }
        assertEquals(Either.Right(listOf("t-ada", "t-ada")), answers)
        // It is asked for every call, so a token that has run out is renewed there.
        assertEquals(listOf("t-ada", "t-ada"), asked)
        // A function that is made with a credential of its own sends that one.
        val asGrace = me.client(http) { "t-grace" }
        assertEquals(Either.Right("t-grace"), either<Refusal, String> { asGrace() })
        // A middleware under the client keeps what the client was given, and a second credential takes the place of the first.
        val unchanged: Middleware = { next -> next }
        assertEquals(Either.Right("t-ada"), either<Refusal, String> { context(http.with(unchanged)) { me() } })
        assertEquals(Either.Right("t-grace"), either<Refusal, String> { context(http.with(bearer) { "t-grace" }) { me() } })
    }

    @Test
    fun `a credential that sends its calls sees only the calls of its security and sends one again`() = runTest {
        val bearer = Security.bearer()
        val key = Security.apiKey(Header.string("X-Api-Key"))
        val mine = Endpoint(GET, "mine", ok(json<String>())).secured(bearer)
        val keyed = Endpoint(GET, "keyed", ok(json<String>())).secured(key)
        val maybe = Endpoint(GET, "maybe", ok(json<String>())).secured(bearer.optional())
        val sent = ArrayList<String>()
        val seen = ArrayList<String>()
        val server: HttpHandler = { request ->
            val token = request.headers["Authorization"]
            sent += "${request.path.joinToString("/")} ${token ?: request.headers["X-Api-Key"]}"
            if (token == "Bearer old") Response(Status.Unauthorized) else Response(Status.Ok, ["Content-Type" to "application/json"], Content("\"ok\""))
        }
        val http = HttpClient(server).with(key) { "k" }.sending(bearer) { call ->
            // What goes around a call sees the request with the credential that was written for it.
            val first = call.send("old") { next -> { request -> seen += request.headers["Authorization"]!!; next(request) } }
            if (first.status == Status.Unauthorized) call.send("new") else first
        }
        assertEquals(Either.Right("ok"), either<Nothing, String> { context(http) { mine() } })
        assertEquals(listOf("mine Bearer old", "mine Bearer new"), sent)
        assertEquals(listOf("Bearer old"), seen)
        // A call of another security, and a request by hand, are not the block's to send.
        sent.clear()
        assertEquals(Either.Right("ok"), either<Nothing, String> { context(http) { keyed() } })
        assertEquals(Status.Unauthorized, http(Request(GET, ["mine"], headers = ["Authorization" to "Bearer old"])).status)
        assertEquals(listOf("keyed k", "mine Bearer old"), sent)
        // A security that may be missing is sent as the one that it is of.
        sent.clear()
        assertEquals(Either.Right("ok"), either<Nothing, String> { context(http) { maybe() } })
        assertEquals(listOf("maybe Bearer old", "maybe Bearer new"), sent)
    }

    @Test
    fun `a client that was given no credential for a security cannot call its endpoints`() = runTest {
        val bearer = Security.bearer()
        val me = whoAmI.secured(bearer)
        // The compiler does not see what a client was given: it is said when the call is made.
        val http = HttpClient(echo(bearer)).with(Security.apiKey(Header.string("X-Api-Key"))) { "k-ada" }
        val refused = assertFailsWith<IllegalStateException> { either<Refusal, String> { context(http) { me() } } }
        assertEquals("GET /me is secured with bearer, and this client was given no credential for it: `client.with(security) { … }`.", refused.message)
    }

    @Test
    fun `a security with parts is given to a client as the one value that it reads`() = runTest {
        val key = Security.apiKey(Header.string("X-Api-Key")).with(Header.string("X-Tenant"))
        val me = whoAmI.secured(key)
        val both = Authentication(key, unauthenticated = { Refusal.Unauthorized }) { [key, tenant] -> "$key for $tenant" }
        val http = HttpClient(routes(me.server(both) { who -> who })).with(key) { "k-ada" to "acme" }
        assertEquals(Either.Right("k-ada for acme"), either<Refusal, String> { context(http) { me() } })
    }

    @Test
    fun `a credential that may be missing is sent by a client that was given it and by no other`() = runTest {
        val bearer = Security.bearer()
        val visitor = bearer.optional()
        val home = Endpoint(GET, "home", ok(json<String>()), refusal).secured(visitor)
        val anyone: Authentication<String?, String?, Refusal> = Authentication(visitor) { token -> token }
        val http = HttpClient(routes(home.server(anyone) { who: String? -> who ?: "stranger" }))
        val answers: List<Either<Refusal, String>> = listOf(
            // Given nothing: nobody is refused for not having a credential, so none is sent.
            either { context(http) { home() } },
            // Given the credential of the security that may be missing: it is there, so it is sent.
            either { context(http.with(bearer) { "t-ada" }) { home() } },
            // Given one for the optional security itself, which says for each call whether there is one.
            either { context(http.with(bearer) { "t-ada" }.with(visitor) { null }) { home() } },
        )
        assertEquals(listOf(Either.Right("stranger"), Either.Right("t-ada"), Either.Right("stranger")), answers)

        // With a part that must be there, nothing can be sent for a client that was given nothing.
        val tenant = Endpoint(GET, "tenant", ok(json<String>()), refusal).secured(visitor.with(Header.string("X-Tenant")))
        assertFailsWith<IllegalStateException> { either<Refusal, String> { context(http.with(bearer) { "t-ada" }) { tenant() } } }
    }

    @Test
    fun `a 401 of an API that is named says where its metadata is`() = runTest {
        val flow = clientCredentials("https://id.example.com/token")
        val api = Security.oauth2(flow).protectedResource("https://example.com/billing")
        assertEquals("https://example.com/billing", api.resource)
        assertEquals(false, api == Security.oauth2(flow))
        val where = "Bearer resource_metadata=\"https://example.com/.well-known/oauth-protected-resource/billing\""
        val logins = mapOf("fresh" to Login("mfa", Clock.System.now()), "old" to Login("mfa", Clock.System.now() - 1.hours))
        val tokens = Authentication(api, granted = { ["read"] }, login = { it }) { token -> logins[token] ?: raise(Refusal.Unauthorized) }
        val server = routes(
            Endpoint(GET, "invoices", ok(json<Int>()), refusal).secured(api, "read").server(tokens) { 1 },
            Endpoint(POST, "invoices", ok(json<Int>()), refusal).secured(api, "write").server(tokens) { 2 },
            Endpoint(GET, "recent", ok(json<Int>()), refusal).secured(api).stepUp(StepUp(maxAge = 5.minutes)).server(tokens) { 3 },
        )
        suspend fun answer(method: Method, path: String, vararg headers: Pair<String, String>): Pair<Status, String?> =
            server(Request(method, listOf(path), headers = Headers.of(*headers))).let { it.status to it.headers["WWW-Authenticate"] }

        // Without a token, and with every error that a bearer token is told (RFC 9728, 5.1; RFC 6750, 3.1; RFC 9470, 3).
        assertEquals(Status.Unauthorized to where, answer(GET, "invoices"))
        assertEquals(Status.Unauthorized to "$where, error=\"invalid_token\"", answer(GET, "invoices", "Authorization" to "Bearer nobody"))
        assertEquals(Status.BadRequest to "$where, error=\"invalid_request\"", answer(GET, "invoices", "Authorization" to "Bearer"))
        assertEquals(Status.Forbidden to "$where, error=\"insufficient_scope\", scope=\"write\"", answer(POST, "invoices", "Authorization" to "Bearer fresh"))
        assertEquals(Status.Unauthorized to "$where, error=\"insufficient_user_authentication\", max_age=\"300\"", answer(GET, "recent", "Authorization" to "Bearer old"))
        assertEquals(StepUp(maxAge = 5.minutes), StepUp.asked(Headers.of("WWW-Authenticate" to "$where, error=\"insufficient_user_authentication\", max_age=\"300\"")))
        assertEquals(Status.Ok to null, answer(GET, "invoices", "Authorization" to "Bearer fresh"))

        // Where the metadata of a name is (RFC 9728, 3.1).
        assertEquals("https://api.example.com/.well-known/oauth-protected-resource", resourceMetadataUrl("https://api.example.com"))
        assertEquals("https://api.example.com/.well-known/oauth-protected-resource", resourceMetadataUrl("https://api.example.com/"))
        assertEquals("https://api.example.com:8443/.well-known/oauth-protected-resource/a/b?tenant=1", resourceMetadataUrl("https://api.example.com:8443/a/b?tenant=1"))
        // A name is a URL without a fragment (1.2).
        for (name in ["billing", "https://example.com/#a", "https://example.com/a b", "https://example.com/\"a"]) {
            assertFailsWith<IllegalArgumentException>(name) { Security.oauth2(flow).protectedResource(name) }
        }
    }
}
