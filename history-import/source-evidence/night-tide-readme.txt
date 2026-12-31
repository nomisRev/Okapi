# Night Tide

A working ticket office for a fictional Brussels show. Start with [the contracts](api/src/Api.kt), [the office](festival/src/BoxOffice.kt) and [the storefront](festival/src/Storefront.kt). All three compile from common Kotlin. The [JVM host](night/src/Main.kt) runs four separate HTTP listeners in one process.

The [implementation plan](../../issues/69-http-app.md) maps this experiment to the root modules. The session and handler APIs here are comparison cases for that plan.

## Try it

Run from the repository root with Python 3, `patch` and the repository's Kotlin toolchain.

```sh
python3 experiments/night-tide/run.py
```

Open [the box office](http://127.0.0.1:8080/) at the exact address printed by the launcher. Set `NIGHT_PORT=8090` to change the port. The other three listeners ask the OS for ports. The first run may download dependencies.

1. Open a second window in a private browsing session. Both windows receive the same availability stream.
2. Select two tickets, sign in as Mira and hold the tickets. Watch the second window drop from 24 to 22 available.
3. Release the tickets or wait two minutes. The count returns to 24 even if nobody reloads.
4. Sign in as Noah in the second window and confirm a booking. Reload to retrieve the receipt. Each account can have one current booking.

Use Ctrl+C to stop the demo. All state lives in memory. Restart to reset the show.

## Follow one request

The browser uses [plain HTML](night/resources/index.html), [CSS](night/resources/show.css) and [JavaScript](night/resources/show.js). There is no separate frontend build. The storefront keeps the access token in a server-side session. It binds the generated office client to the office origin and adds the buyer's bearer credential there. The price client has no buyer credential.

```kotlin
val pricing = Prices.client(prices)
val office = Office.client(officeOrigin)

live.server(office.updates)
reserve.server(buyers) { buyer, order ->
    office.with(buyer.token).holds.reserve(order)
}
```

`Office` is the group. The [host](night/src/Main.kt) supplies `officeOrigin` after binding a port. The [generator](ksp/ClientProcessor.kt) produces two views of the same API. The receiver of `with` determines which credential to supply.

| Expression | Result | Operations |
| --- | --- | --- |
| `Prices.client(prices)` | `PricesClient` | `quote` |
| `Office.client(officeOrigin)` | `OfficePublicClient` | `updates` |
| `office.with(buyer.token)` | `OfficeClient` | `updates`, `account`, `holds.reserve`, `holds.confirm`, `holds.release` |
| `office.with { currentToken() }` | `OfficeClient` | Same operations, with a suspending provider called for each protected request |

Passing an explicit `HttpClient` instead of an origin also gives the public view. A raw transport carries no static proof of its credential configuration. A public-only group has no credential overload. An entirely protected group exposes only the binding step before credentials are supplied.

The [office contract](api/src/Api.kt) names its credential type once. A cookie string cannot be passed to `office.with`. The client still has to handle an expired or rejected token.

```kotlin
@JvmInline
value class OfficeToken(val value: String) {
    override fun toString() = "******"
}

val bearer = Security.bearer().transform(::OfficeToken, OfficeToken::value)
private val authorized = Endpoint.secured(bearer).errors(denied)
```

The [storefront](festival/src/Storefront.kt) wraps the access token at login. Binding it creates client wrappers over the existing transport. The buyer remains ordinary session data. Concurrent calls never change a shared current buyer.

### Where type checking stops

The processor reads each endpoint's first type argument for the credential, including nested groups. It rejects different credential types in one group. Kotlin types alone cannot distinguish two independent security values that both consume `String`. At public client construction, [clientSecurity](http/Outbound.kt) checks that the protected operations all reference the same security object, before reading credentials or doing I/O. Share the declaration or make separate clients for separate schemes. This prototype does not combine independent credentials in one generated client.

Requiring a credential on every generated method also makes missing credentials a type error, but requires passing it again to each step of checkout. A context parameter would make the active buyer implicit across calls. Binding the client keeps that choice visible in the handler and leaves `checkout` independent of token handling.

### Separate HTTP contracts

The office uses an ordinary `class Holds(root: String) : Group()`. The browser declares three cookie-protected endpoints locally. They share domain data and individual error outputs. Each side can change its own paths or response types.

```kotlin
// Office
val confirm by authorized.post { root / int("key") / "confirm" }
    .errors(missing, expired)
    .returns(ticket)

// Storefront
val confirm by signedIn.post { "api/holds" / int("key") / "confirm" }
    .errors(missing)
    .returns(ok(json<Confirmation>()))
```

For a status alone, `.returns(Status.NoContent)` means `.returns(case(Status.NoContent))` with output type `Unit`. The same shorthand works for `.errors(Status.NotFound)`. Use an output when the response carries headers, a body or a typed error value.

[Typed examples](../../http/src/Examples.kt) use the endpoint codecs. The office reservation declares `.requestExample(Order(2), "two seats")` and `.errorExample(Refusal.SoldOut, "sold out")`. On confirmation, `accessErrorExample(Unauthorized)`, `sharedErrorExample(Missing)` and `errorExample(Expired)` select the 401, 404 and 409 cases respectively. Examples are copied with the contract when the property delegate supplies the operation ID.

### Handler experiment

The [office](festival/src/BoxOffice.kt) verifies a bearer token. Only the verifier can
reject that token. An ordinary release handler can raise `Missing`.

```kotlin
Office.holds.release.server(buyers) { subject, key ->
    inventory.release(subject, key)
}
```

The [storefront](festival/src/Storefront.kt) verifies a browser session. Its handler
can still encounter an expired token at the office. The experiment opts in to
that second source of access failures once, when binding the verifier.

```kotlin
val buyers = sessions.authentication(Unauthorized).propagateAccessErrors()

reserve.server(buyers) { buyer, order -> office.with(buyer.token).holds.reserve(order) }
confirm.server(buyers) { buyer, key -> office.with(buyer.token).checkout(key) }
release.server(buyers) { buyer, key -> office.with(buyer.token).holds.release(key) }
```

Both bindings run the same authentication and decode the input only after the
caller is admitted. A missing session stops the request locally. A rejected
office token returns the declared 401 through the handler. Only the handlers
make outbound calls and choose which credential to send.

The [binding](http/SecuredDsl.kt) supplies `Raise<Unauthorized>` alongside
the operation errors. This **also permits directly raising** `Unauthorized`
in an opted-in handler. Giving both contexts to every handler would remove
the opt-in and allow business handlers to do the same. This choice is still
open for E2.

Use distinct error types for implicit calls. Two statuses with no body both
use `Unit`, so Kotlin cannot select between two `Raise<Unit>` contexts.
[HandlerTest](night/test/HandlerTest.kt) shows how a function reference
with explicit `access: Raise<Unit>` and `local: Raise<Unit>` parameters
keeps those paths distinct. For a function declared with Kotlin context
parameters, use a lambda such as `{ buyer, key -> checkout(buyer, key) }`
so the contexts are available at the call.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Missing>)
private suspend fun OfficeClient.checkout(key: Int): Confirmation =
    when (val result = holds.confirm.attempt(key)) {
        is Either.Right -> Confirmation(result.value, false)
        is Either.Left -> Confirmation(account().ticket, true)
    }
```

Here the inferred type is `Either<Expired, Ticket>`. A late confirmation gets a fresh account snapshot, including any newer hold. A missing or foreign key still returns 404. A rejected credential still returns 401.

[Inventory](festival/src/Inventory.kt) quotes outside its mutex, then checks ownership, capacity and expiry together. Repeating an active order with the same quantity returns the same ticket. Repeating a confirmation returns the existing receipt. The office remembers only the most recent expired key per buyer. An older key can return 404.

## Application dependencies

[The application context](app/src/Context.kt) exposes `clock` and `httpClient` to custom integrations. The [identity helpers](app-oidc/src/Identity.kt) use the same clock for session storage, session expiry and ID token validation. The OIDC dependency lives in `app-oidc` so users of `app` can omit it.

```kotlin
val sessions = sessions<Buyer>(InMemorySessions(), lifetime = 25.minutes)
val buyers = sessions.authentication(Unauthorized).propagateAccessErrors()
val identity = openIdClient<StandardClaims>(issuer, ClientAuthentication.Public("night"))
val login = OAuthLogin(identity, callback, sessions)
```

The same `Sessions<Buyer>` supports an anonymous visitor on the listing, an OAuth callback, logout and protected writes. `sessions.read(cookie)` gives the listing a nullable buyer. `sessions.authentication(unauthenticated = Unauthorized)` builds a verifier for protected routes. It reuses the same store. A missing, invalid or expired session produces the specified error before the handler runs. The endpoint's `denied` output defines how that error is encoded.

Cookies default to secure. The demo opts out on its HTTP loopback callback. The store is required. [InMemorySessions](../../http-oauth/src/Sessions.kt) uses the application clock via a context factory. Outside a clock context pass a clock explicitly, for example `InMemorySessions<Buyer>(Clock.System)`. Supply `sessions(store = sharedStore)` when replicas share sessions and pending logins. A store controls its own persistence, serialization and expiry.

## Browser policies and assets

The storefront and demo issuer both install the same response middleware.

```kotlin
.with(
    securityHeaders(),
    cacheControl(CacheControl.NoStore),
    referrerPolicy(ReferrerPolicy.NoReferrer),
)
```

The cache and referrer policies supply defaults. A handler's own header wins, including on the OAuth token response. The two public files opt into revalidation with `files.around { cacheControl(CacheControl.NoCache) }`. They have stable URLs and no validators, so revalidation currently transfers the full file. See [RFC 9111 §5.2.2](https://www.rfc-editor.org/rfc/rfc9111.html#section-5.2.2).

Use `asset("show.css", assets.styles)` for a single embedded file. The overloads accept UTF-8 text or bytes and share MIME inference with `staticFiles`. The latter owns an entire path prefix and accepts a directory or a map of embedded assets. The HTML page still has a typed endpoint.

An application can mount a public directory with the existing middleware. For example, with a `java.nio.file.Path` on JVM or a supported `kotlinx.io.files.Path` in common code, the browser can request `/assets/fonts/show.woff2`. The resolver receives the last filename.

```kotlin
val program = web.with(
    staticFiles(["assets"], directory) { name ->
        if (name.endsWith(".plan")) MediaType("application/vnd.night-tide")
        else fileType(name)
    }
)
```

Only mount a dedicated public tree. The prefix owns misses, including a request for the directory itself. There are no listings or implicit indexes. The JVM directory overload requires `SecureDirectoryStream`. For embedded files, supply a map of relative segments to bytes. For one file, `asset("show.plan", content, MediaType("application/vnd.night-tide"))` bypasses inference.

The [generated table](http/MediaTypes.kt) covers all 1,239 distinct extensions in [mime-db 1.54.0](https://github.com/jshttp/mime-db/tree/v1.54.0) plus three additions. Extensions can be ambiguous. The [generator](generate_media_types.py) records precedence and overrides. Unknown names use `application/octet-stream`. To regenerate, pass the pinned npm archive to `python3 generate_media_types.py` from this directory. The regular build reads the checked-in table offline. See [the database license](mime-db.LICENSE).

## Streaming and lifecycle

`GET /api/live` forwards the generated `Office.updates` streaming call. Each NDJSON line contains a complete public availability snapshot. A slow reader may skip intermediate counts. Reconnecting always starts with the latest count. The consumer stays inside the client's response block. Closing the browser stream cancels the upstream collection.

```kotlin
live.server(office.updates)
```

A `Streaming` value scopes access to one response per invocation. [`asFlow()`](http/Streams.kt) is the cold adapter. Each collection, including a second collection of the same flow, opens a new request. An input-bearing stream takes `asFlow(input)`. The same `server(stream)` overload works for both. The adapter uses a rendezvous channel to cross coroutine contexts without an extra queue.

By default a declared failure ends the stream without values. Supply `onError` to emit a fallback, for example `target.server(source) { failure -> flowOf(snapshotFor(failure)) }`. Cancellation, decoding exceptions and transport failures still propagate. The outgoing status is already selected at collection time. If a failure needs to change the downstream status, handle it before returning a stream.

The [host](app/src/Lifecycle.kt) closes the listener, cancels and joins application workers, then releases application resources and the outbound client. The expiry worker is owned by `server.launch(CoroutineName(...))`. The storefront checks the price service at `/health/ready`. The office checks its expiry worker. Both expose `/health/live`.

## Identity and scope

The [local issuer](night/src/DemoIssuer.kt) stands in for a provider. The two shared demo accounts have no passwords. The flow uses discovery, a one-use authorization code, [S256 PKCE](https://www.rfc-editor.org/rfc/rfc7636.html#section-4.6), signed ID tokens, JWKS and [OIDC nonce validation](https://openid.net/specs/openid-connect-core-1_0.html#IDTokenValidation). The repository's OAuth and OIDC modules handle the client, callback and session. The office validates opaque access tokens against the fixture's in-process store.

Keep this on loopback. The sites share a host and cookies are visible across ports. The demo uses plain HTTP, has no payment processor, and logout ends the local session. A deployment needs a real identity provider, HTTPS, durable storage and a token validation policy for the office.

## Test and inspect

```sh
python3 experiments/night-tide/run.py --test
python3 experiments/night-tide/run.py --check-types
python3 experiments/night-tide/run.py --platform wasmJs
python3 experiments/night-tide/run.py --platform macosArm64
```

* [Rejected](checks/Rejected.kt) is compiled separately. Each marked line must be rejected, including a raw token, missing store, missing clock and access through a public client.
* [HandlerTest](night/test/HandlerTest.kt) compares both bindings, including callable references, scoped OAuth, step-up, request decoding, and recovery from expiry alone.
* [OfficeTest](night/test/OfficeTest.kt) runs in memory. It checks which failures reach `attempt`, parentage of server, business and client spans, the typed counter, stream completion and teardown after a failed bind. The default instruments are no-ops. The recorder retains operation identities and error types without storing credentials or payloads.
* [ForwardTest](night/test/ForwardTest.kt) exercises credential isolation, inventory of operations, typed rejection after login, collection lifetime, streaming inputs and fallback.
* [AssetsTest](night/test/AssetsTest.kt) checks an actual JVM directory, MIME overrides and individual embedded routes.
* [FestivalTest](night/test/FestivalTest.kt) uses independent JDK clients against real Netty sockets. It covers sign-in, a modified PKCE challenge, callback replay, foreign origins, ownership, expiry under a controlled clock, live updates, release, repeat confirmation, logout and a race for the final seat.
* The platform commands compile the portable services and generated clients. The runnable host, identity fixture and socket tests use the JVM.

[run.py](run.py) creates a disposable build from the current checkout. It overlays [the HTTP changes](http), adds [the client generator](ksp/ClientProcessor.kt) alongside the existing parts and cases generator, and assembles [app](app/src), [app-oidc](app-oidc/src), [app-test](app-test/src), [api](api/src), [festival](festival/src) and [night](night/src). It has no dependency on another experiment. The patches track the current library sources and may need rebasing as those evolve. The root build and published modules stay unchanged.

## First design boundary

The prototype uses the checkout's HTTP, OAuth and OIDC sources. It keeps shared contracts independent of the host, credentials explicit at the client boundary, and feature handlers free of application resource management. The JVM demo chooses Netty. Common code owns the setup and uses the existing HTTP exchange lifetime. Coroutine builder benchmarks and the private OpenAPI body experiments remain separate.

One security declaration per generated client hierarchy is enough for the first design. Revisit nominal identities or multiple credentials with a concrete API that needs them. The middleware issues below can be planned independently.

## Middleware planning

These are open issues. Each links to implementation evidence and includes decisions to test before adopting a default.

| Issue | Question for the storefront |
| --- | --- |
| [59 · Request IDs](../../issues/59-request-ids.md) | How can support correlate a checkout with its upstream attempts? |
| [60 · Trusted proxies](../../issues/60-trusted-proxies.md) | Which origin is authoritative after TLS termination? |
| [61 · Access logging](../../issues/61-access-logging.md) | How do we report a disconnected stream without logging customer data? |
| [62 · Request deadlines](../../issues/62-request-deadlines.md) | How much time can pricing spend on a request? |
| [63 · Rate limiting](../../issues/63-rate-limits.md) | Where is a buyer's quota enforced across replicas? |
| [64 · Concurrency limits](../../issues/64-concurrency-limits.md) | Should a slow reader occupy a seat reservation worker? |
| [71 · Conditional responses](../../issues/71-conditional-responses.md) | How do validators vary with the representation served? |
| [66 · Body limits](../../issues/66-body-limits.md) | Which limits apply at the edge, engine and decoder? |
| [67 · Unexpected failures](../../issues/67-unexpected-failures.md) | What can we send after a response has started? |
| [68 · Client resilience](../../issues/68-client-resilience.md) | When is retrying an upstream call safe? |
