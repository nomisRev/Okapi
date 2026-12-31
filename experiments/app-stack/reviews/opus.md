# Review of the application edge prototype (`app-proto`)

Each claim is tagged **[ran]** (executed in `review-opus/`), **[compiled]**, or **[read]**. My probes and the two sample apps are in `review-opus/review/`: `src/Simple.kt`, `src/Complex.kt`, `test/ProbeTest.kt`, `test/ComplexTest.kt`. `./kotlin test -m review` gives 4 of 4 passing, and the original `invitations` tests still pass (2 of 2) **[ran]**.

## 1. The three findings that matter most

**F1. Telemetry has to be wired in three places, and each one fails silently when you miss it.** An app has to (a) wrap its code in `observed(t) { }` so the client and `span` see `t`, (b) pass `t` a second time to `routes(…, t)` so the server sees it, and (c) keep every component inside the `observed` block. `serverApp` puts `Telemetry.None` and the plain client in the context (`App.kt:192`). So anything outside `observed`, or a `routes(x)` without `t`, compiles and reports nothing. I checked the shadowing: inside `observed`, the inner `HttpClient` and `Telemetry` win, and the same `ping()` just outside the block is not reported (`ProbeTest` "observed shadows…") **[ran]**. That is correct Kotlin, but it means the telemetry an app gets depends on where each line sits, and the types say nothing about it. A complex app will lose instrumentation without anyone noticing.

**F2. What `main` wires up cannot be tested, so every test rebuilds it.** The block of `serverApp` is a lambda inside `main`. `AppTest` copies main's wiring by hand: the pool, `JdbcTelemetry`, `observed` and `routes(…, telemetry)` (`AppTest.kt:116-121`). A test that runs green says nothing about `main`. In the complex app I had to pull out `ApplicationScope.app(config, deps, telemetry)` and a `Dependencies` class myself before a test could build the same app (`Complex.kt:166-183`) **[compiled, ran]**. Simon's "dependencies as 1st-class citizens" has no shape yet. Today a dependency is a local `val` in a lambda.

**F3. One `HttpClient` in the context stops working once there is a second upstream service.** Context parameters are looked up by type, so a JWKS issuer, a directory service and a token endpoint cannot all be "the client in the context". Each extra service needs a wrapper class plus `context(http) { Endpoint(...) }` re-shadowing (`Complex.kt:123-127`). Tests have to send every upstream through one in-memory handler, which only works because `routes` ignores the origin (`ComplexTest.kt:33-37`) **[compiled, ran]**. The out-of-the-box use Simon described, "automatically use it for JWT, OAuth", has two real gaps:
- `Jwt.verifier` throws for any issuer whose URL has a path (Keycloak, Okta custom servers, Entra ID): `App.kt:207-215` with `Origin(issuer)` **[ran: `ProbeTest`]**.
- No client-credentials client exists, so I wrote one by hand: a mutex, a token cache and clock arithmetic (`Complex.kt:129-139`).

## 2. Bugs, ranked

1. **The readiness `limit` does not bound a blocking check.** `withTimeoutOrNull` (`App.kt:112`) waits for `withContext(IO) { blocking }` to return. A 2 s limit on a 3 s JDBC check answered 503 after 3.04 s **[ran]**. The checks also run one after another (`App.kt:126`): N checks can take N × 2 s, while Kubernetes' default probe timeout is 1 s. The exception is swallowed, so nothing says why the app is not ready (`App.kt:115`).
2. **Readiness never starts false, and on an admin port it says yes before the app listens.** `serverApp` starts the main server only after the block returns (`App.kt:193`). An admin server started with `serve` inside the block answers `/health/ready` 200 before that **[read]**. Issue 32 requires "starts false".
3. **A finished body that was discarded is reported as a failure.** `Content.discard()` (`Message.kt:68`) starts the stream and cancels it. `onEnd` (`Telemetry.kt:55`) then passes the `CancellationException`, so:
   - OTel ends the span with an error (`Otel.kt:118`);
   - Micrometer tags `exception=JobCancellationException` while `outcome=SUCCESS` (`Micrometer.kt:40`).

   This hits every HEAD on a streaming route, every 204 or 304 with a stream, and every client that stops reading early with `first()` **[read]**.
4. **`routes(routes, telemetry)` scans every route on every request.** `told.any { … path.matches … }` (`Telemetry.kt:70`) undoes the router's tree and is O(routes) per request. On a HEAD, the router calls the GET route with `request.copy(method = GET)` (`Readings.kt:257`), so the telemetry reports `http.request.method=GET` **[read]**.
5. **The server hook wraps routes, not the handler.** Middleware outside the routes (CORS refusals, auth middleware, request logs) runs outside the span and is never counted. Responses it short-circuits are missing from `http.server.requests` **[read]**.
6. **Streamed client calls carry no operation.** `Streaming.call` still calls `exchange(encode(input))` (`Client.kt:277`), so the span is named `GET` and Micrometer uses `uri=none` **[read]**.
7. **Shared state is not thread-safe, and shutdown has no overall budget.**
   - `draining` is a plain `var` written by the shutdown thread and read by Netty threads. `checks` and `servers` are `ArrayList`s that can be changed while `/health/ready` iterates them (`App.kt:98-100`).
   - `SuspendApp` takes a `timeout` (javap: `SuspendApp-exY8QGI(context, uncaught, long, block)`), but `serverApp` passes none. A job stuck in blocking JDBC holds `cancelAndJoin` (`App.kt:141`) until SIGKILL, so the OTel SDK never flushes (issue 30: "outer shutdown budget") **[read]**.
8. **A failed job disappears.** The purge loop (`Main.kt:124`) dies on its first exception. It leaves only a line on stderr, and readiness stays green **[read]**.
9. **Smaller problems** **[read]**:
   - `netty()` does not pass the app's `clock` to `nettyServer(clock = …)` (`App.kt:162`).
   - Servers are stopped with `ExitCase.Completed` even on failure (`App.kt:139`).
   - Inside a `serve { }` lambda, `health` from the `ApplicationScope` receiver does not resolve ("cannot be called in this context with an implicit receiver"), so I moved it out of the lambda **[compiled]**.
10. **Under the agent, server spans work:** `run-agent.log` shows Netty's span with `http.route` set and the JDBC span in the same trace. I did not measure whether the agent's Netty client span and ours double up.

## 3. The abstraction (`Telemetry`)

The cut is close but HTTP-shaped. It hands out three hooks and a span with only a name. What it cannot express:

- **Inside a span**: attributes, events, status, links and kind. There is no "current span", so there is no trace or span id for log lines, MDC, an echoed `X-Request-Id`, or Micrometer exemplars. A logging `Telemetry` cannot get the trace id from OTel unless it depends on OTel, so `a + b` composes calls but not context. Effect's base abstraction is a `Tracer` that makes `Span`s with name, parent, annotations, links, kind and sampling (`effect-smol/packages/effect/src/Tracer.ts:28`). Its HTTP tracing is middleware built on that tracer (`unstable/http/HttpMiddleware.ts:176`).
- **Connection facts**: `Request` has no peer address and no protocol version. OTel's `client.address`, `network.peer.address` and `network.protocol.version` cannot be filled without the agent, and neither can a rate limiter or an access log.
- **Active requests and time to headers**: http4s `MetricsOps` has `increaseActiveRequests`, `recordHeadersTime`, `recordTotalTime` and `recordAbnormalTermination` (`MetricsOps.scala:33-69`). The hook can do these internally, but `onEnd` cannot tell discarded, aborted and failed apart (bug 3).
- **The typed error**: telemetry sees only a status. `raise(NotFound)` and a 404 from a miss look the same.
- **Micrometer the way Spring Boot 3 uses it** is `ObservationRegistry`, one instrumentation for both metrics and Micrometer Tracing. Micrometer ships `ObservationRegistry.asContextElement()` for coroutines (`micrometer-core/src/main/kotlin/.../AsContextElement.kt`). Raw `Timer`s plus a no-op `span` (`Micrometer.kt:18`) leave out Micrometer Tracing users.
- **The app's own meters**: not in the abstraction. That is acceptable, since http4s's is HTTP-only too, but then "the application names no Micrometer" (`Main.kt:115`) is only true for apps that keep no counters of their own.

A third backend (Datadog, a logger) would hit the missing span handle and context, the missing peer data, and the discard-equals-failure behaviour. It would not hit the hook shape.

Proposed change:

```kotlin
// http (common): what a hook is told, and a span that can be written to.
class Exchange(val operation: Operation?, val request: Request, val peer: Peer?, val protocol: String?)
sealed interface Ended { data object Complete : Ended; data object Discarded : Ended; class Failed(val cause: Throwable) : Ended }

interface Span { fun attribute(key: String, value: Any); fun event(name: String); val traceparent: String? }

interface Telemetry {
    suspend fun server(exchange: Exchange, next: HttpHandler): Response = next(exchange.request)
    suspend fun client(exchange: Exchange, next: HttpHandler): Response = next(exchange.request)
    suspend fun <A> span(name: String, block: suspend context(Span) () -> A): A = context(Span.None) { block() }
    companion object None : Telemetry
}

// Applied once, outside the middleware, using the router's own search: no linear scan, HEAD stays HEAD.
fun Router.operationOf(request: Request): Operation? = search(request).let { if (it >= 0) this[it].operation else null }
fun serve(routes: List<Route>, telemetry: Telemetry, vararg middleware: Middleware): HttpHandler {
    val router = Router(routes.toTypedArray()); val inner = routes(routes).with(*middleware)
    return { request -> telemetry.server(Exchange(router.operationOf(request), request, null, null), inner) }
}
```

## 4. The simple app and what it pays

`review/src/Simple.kt` **[compiled]**: 18 lines and 9 imports.

```kotlin
val hello = Endpoint(GET, "hello", ok(text()))
fun main(args: Array<String>) = serverApp(netty(), string("GREETING").default("hello"), args) { greeting ->
    routes(hello.server { greeting })
}
```

What it pays:
- **A setting it does not need.** `serverApp` has no overload without settings, and `Config` has no unit value (issue 34 asks for `nettyApp { routes(…) }`).
- **Two layers of routing.** It must call `routes()` itself, even though the launcher could take `List<Route>`.
- **Hidden context.** The block carries 3 context parameters and a receiver (`HttpClient`, `Clock`, `Telemetry`, `ApplicationScope`). The user never wrote them, but they show in signatures and completion.
- **A client it never uses.** A Netty client is opened anyway **[read]**.

Concepts before line 1: Endpoint, Method, Output (`ok`/`text`), `server`, `routes`, `serverApp`, `netty()`, `Config`. That is 8 concepts, and Ktor's `embeddedServer(Netty) { routing { get { } } }` needs 3. Proposed:

```kotlin
fun main() = serverApp(netty()) { [hello.server { "hi" }] }   // Config<Unit>, routes() and PORT done by the launcher
```

## 5. The complex app, and where it breaks

Code: `review/src/Complex.kt` (186 lines, about 60 imports) and `review/test/ComplexTest.kt` **[compiled, test ran]**. It has two features with their own settings, routes, jobs and `ready` checks; Hikari, a cache and a broker; a directory service with OAuth client credentials; an admin port; and a test that replaces the clock, the database (by setting) and the upstreams.

Where it breaks or needs a workaround:

1. **Settings.** `config(…)` takes at most 4 arguments, so a fifth feature forces a nested `Features` record (`Complex.kt:76-83`). The admin port cannot be "any free port" in a test: `Port(0)` throws **[ran]**.
2. **The admin port.** `serverApp` serves one handler and does not give the block its `Engine`. So Netty is named again (`serve { nettyServer(admin, config.admin) }`), and the admin port goes green first (bug 2).
3. **Upstreams.** See F3. Calling a *total* secured endpoint still needs a `Raise`: "No context argument for 'raise: Raise<E>'" **[compiled]**. The fix was `recover({ DirectoryApi.person(id) }) { it }` (`Complex.kt:126`).
4. **Telemetry.** `observed(telemetry) { app(config, deps, telemetry) }`: the same value is passed twice (F1).
5. **Testability.** The test cannot run `main`'s block (F2). Time needs both `clock.at += 61.minutes` and `delay(1.minutes)` (`AppTest.kt:89-90`), because the clock is not virtual time.
6. **Feature signatures.** Each feature has 3 context parameters plus a receiver: `context(_: HttpClient, _: Clock, _: Telemetry) suspend fun ApplicationScope.invitations(…)`.

Proposed change: an application is a value, the launcher and the test run the same one, and telemetry is set once, in the block:

```kotlin
typealias App<S> = suspend context(HttpClient, Clock) ApplicationScope.(S) -> List<Route>

// The app's dependencies that a test may replace are parameters, with the real ones as defaults. No container.
fun invitations(broker: suspend context(ResourceScope) (String) -> Broker = ::kafka): App<Settings> = { config ->
    observe(openTelemetry().telemetry() + prometheus().telemetry())  // ApplicationScope: client, server, spans, once
    val pool = hikari(config.database)
    admin(port = config.admin, routes = health + metrics)              // served by the same engine; ready only after all servers listen
    invitations(config, pool, directory(config.directory)) + notifications(config, broker(config.brokerUrl))
}

fun main(args: Array<String>) = serverApp(netty(), settings, args, invitations())

@Test fun purge() = runTest {
    testApp(invitations(broker = { memoryBroker() }), config,
        upstreams = ["https://id.example.com" to issuer, "https://directory.example.com" to directory],
        clock = testScheduler.clock(start)) { api -> context(api) { … } }
}

fun TestCoroutineScheduler.clock(start: Instant): Clock = object : Clock { override fun now() = start + currentTime.milliseconds }
```

Here `observe` stores the telemetry in the scope. The app's client reads it at call time, and the launcher applies it around the whole handler, so there is no context parameter `Telemetry` and nothing to shadow. `span` reads the scope or the coroutine context. `upstreams` is `HttpClient(byOrigin: Map<Origin, HttpHandler>)`.

Readiness, made bounded and concurrent:

```kotlin
val answers = checks.map { [name, check] -> name to jobs.async(Dispatchers.IO) { runCatchingNonFatal(check) } }
    .associate { [name, deferred] -> name to (withTimeoutOrNull(limit) { deferred.await() } ?: false.also { deferred.cancel() }) }
```

## 6. What is good and should stay

- **The shutdown order** is right and observed in `run.log`: not ready, then drain, then servers stop, then jobs are cancelled and joined, then resources release in FILO order.
- **The job scope has no parent**, so the signal does not kill jobs early. This matches Simon's "cancels at the same time as the server before the dependency graph".
- **Settings load before anything opens**, all problems are reported, and the exit code is 78.
- **Resources are plain `context(ResourceScope) suspend fun`s.**
- **Telemetry is told the operation from the endpoint value.** Middleware cannot know it, and it gives `GET /invitations/{id}` on both sides.
- **The OTel module is built on `Instrumenter`.** It gets semantic-convention names, metrics and agent cooperation (route update instead of a second span) for free.
- **`Telemetry.None` short-circuits**, so an app with no telemetry runs the old code paths.

## 7. Questions only Simon can answer

1. **F1:** should telemetry be scope state set by `observe(…)` in the block, or a context parameter? A context parameter keeps the types explicit (his "typed to the request" question), but costs shadowing and three wiring points.
2. **F3, the cause is his decision "HttpClient as a context param":** is one client in the context the base pool only, with each upstream service its own value? Or should a typed client carry its origin, e.g. `Upstream<Directory>`?
3. **Dependencies:** is "a parameter with the real default" (above) functional enough, or does he want a ZLayer-like value that a test overrides by key?
4. **Should a failed job count against readiness, or be restarted?** Or is a supervisor that only logs enough?
5. **Should `http-micrometer` be built on `ObservationRegistry`** (so Micrometer Tracing works) rather than raw `Timer`s?
6. **Should `serverApp` take `List<Route>` and own `routes()`**, so the simple app is one line?
