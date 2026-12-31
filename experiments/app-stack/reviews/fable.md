# Review of the application edge prototype

Tags: **[ran]** a test or a server gave the result, **[compiled]** the compiler accepted or refused it, **[read]** code
only. Prototype paths are relative to `app-proto`. `R/` is my copy,
`/private/tmp/claude-501/s/712130702428/scratchpad/review-fable`; nothing outside it was changed, nothing committed.
Probes print `PROBE …`: `R/invitations/test/ProbeTest.kt` on the prototype (`R/probe1.log`), `Probe2Test.kt` and
`Probe3Test.kt` on my proposals (`R/probe2.log`, `R/probe3.log`).

## 1. The three findings that matter most

**1. `Telemetry` is cut on the wrong side: each backend owns the life of an exchange, and both get it wrong the same way.**
Six defects follow [ran]: a streamed body is produced outside the span; a `HEAD` of a streamed route never ends its span or
timer; a handler that throws is 500 on the wire and `status=0` in the timer; a streaming client loses its operation; a
reader that leaves a stream early is an `ERROR`; 200 routes cost 896 ns a request against 75 ns. I wrote the other cut,
where `http` owns begin, context and end, and a backend only records (`R/http/src/Observed.kt`). The same probes then pass,
at 125 ns [ran].

**2. The scope breaks the two conditions Simon set for it.** A server whose stop throws leaves the jobs running while the
resources are released, and the job is alive after `applicationScope` returns [ran]. Readiness is `true` before any server
listens [ran]. `R/edge/src/App2.kt` fixes both, and the drain on a failed start, and the unbounded checks [ran].

**3. The ladder has no first rung, and at the top the scope hides itself.** The smallest app must invent a setting. In the
complex app `serve { nettyServer(routes(health + …), admin) }` does not compile: `ApplicationScope : ResourceScope` inherits
Arrow's `@ResourceDSL`, so inside any block with a `ResourceScope` the compiler refuses `health`, `ready` and `install`
[compiled]. The client has no name, telemetry is said twice, and a test writes `main` again.

## 2. Bugs, ranked

| # | Where | What | |
|---|---|---|---|
| 1 | `edge/src/App.kt:139-141` | No `try/finally` between the stops and `cancelAndJoin`. A stop that throws: "pool released while the job is ACTIVE", job leaked. The rejected "scope that outlives a resource". | ran |
| 2 | `http/src/Telemetry.kt:54-57`, `http-netty/src/Server.kt:770-787` | Netty never collects the stream of a `HEAD`, 204 or 304, so `onEnd` never runs: no timer, and a span that is never exported. | ran |
| 3 | `http-otel/src/Otel.kt:113,118`, `Server.kt:788` | The span is current in the handler and gone in the stream's flow (id `0000…`): logs and child spans of a streamed body lose their trace. Under the Java agent it is there, so the two modes differ. | ran |
| 4 | `http-micrometer/src/Micrometer.kt:35`, `Otel.kt:114-116` | Handler throws: wire 500, timer `status=0`, span without `http.response.status_code`. A `status=~"5.."` alert misses every unhandled exception. | ran |
| 5 | `http/src/Client.kt:277` | `Streaming.call` does not pass the operation: span `GET`, `uri=none`. | ran |
| 6 | `Otel.kt:118`, `Micrometer.kt:39-41` | `first()` on a client stream is `ERROR AbortFlowException`; a block that does not read is `ERROR StreamOver`. | ran |
| 7 | `App.kt:100,125` | `"serving": true` before a server exists; my admin port said ready while the main port was closed. Issue 32: "Readiness starts false". | ran |
| 8 | `App.kt:112,126` | `limit` does not bound a check that blocks, and checks run in sequence: two checks with a limit of 100 ms took 3.03 s. | ran |
| 9 | `App.kt:136-138` | A start that fails waits the whole drain: 2.01 s for `drain = 2.seconds`. | ran |
| 10 | `Telemetry.kt:63-70` | A linear `any` over the routes for every request, then the router again. A `HEAD` is told as `GET`, a 405 as `uri=NOT_FOUND`. | ran |
| 11 | `App.kt:98-100` | `draining` is not volatile; `checks` and `servers` are `ArrayList`s that the block fills while a Netty thread may iterate. | read |
| 12 | `App.kt:141,188` | The join of the jobs is unbounded and `SuspendApp` gets no `timeout`: no outer budget (issue 30). | read |
| 13 | `Micrometer.kt:44-47`, `App.kt:139` | A `Timer.Builder` and `register` per request. Servers always stop with `ExitCase.Completed`. | read |
| 14 | `App.kt:151-166` | `Engine.server(handler, port)` cannot carry TLS, HTTP/2, `bootstrap` or `context`: no hook for issue 31's "one report" of an unhandled exception. | read |

Correct as built: shadowing in `observed` (the JWKS call is a child `CLIENT` span [ran]); under agent 2.34.0 one `SERVER`
span with our route, one `CLIENT` span, no duplicate [ran, `R/run-agentprobe.log`]; `Both` with one tracer and one registry [read].

## 3. The abstraction

Every backend is event-shaped: OpenTelemetry's `Instrumenter`, Micrometer's `Timer.Sample` and `Observation`, http4s's
`MetricsOps` [read in source]. An around-shaped `Telemetry` makes each backend write the try/catch, the classification of a
cancellation, the wrapping of the stream and "exactly once" again. A third backend copies those lines and bugs 2 to 6.

```kotlin
interface Observer {
    suspend fun server(operation: Operation?, request: Request): Observation? = null   // null: not told
    suspend fun client(operation: Operation?, request: Request): Observation? = null
    companion object None : Observer
}
interface Observation {
    val context: CoroutineContext get() = EmptyCoroutineContext  // the handler AND the producer of its stream
    fun request(request: Request): Request = request             // a client's trace headers
    fun end(response: Response?, failure: Throwable?)            // once, called by http
}
```

`http` does the rest once: `flowOn(context)` for the stream, a 500 for a throw (docs/engines.md, S11), no failure for a
reader that left, the route from the router's own search; Netty discards a stream it does not send. The OpenTelemetry
backend is then:

```kotlin
private class Started(val instrumenter: Instrumenter<Told, Response>, val started: Context, val told: Told) : Observation {
    override val context = started.asContextElement()
    override fun request(request: Request) = told.request
    override fun end(response: Response?, failure: Throwable?) = instrumenter.end(started, told, response, failure)
}
```

[ran, `R/probe2.log`]: the stream is in the span; `HEAD /count/{upTo}` ends with 200; a throw is `status=500`; a streaming
client is `GET /count/{upTo}`; an early exit is `UNSET`. Not tested: a peer that leaves mid-stream.

What neither cut expresses yet:

- **Semantic conventions**: `client.address`, `network.peer.*`, `network.protocol.version` are missing without the agent
  [ran, the author's log]. `Told` needs core's `Connection`.
- **The application's tags**: Ktor has `timers { call, throwable -> }`, http4k a `labeler`, zio-http `extraLabels`, Spring a
  replaceable convention [read]. Here nothing.
- **Active exchanges** (issue 33; Ktor's `requests.active`, http4s's `increaseActiveRequests` [read]): a counter in `server`/`end`.
- **The clock**: http4k's `RequestTimer` takes one [read]. Here the timer has Micrometer's, so the `Clock` in context cannot
  drive issue 33's "fake clock and a recording sink".
- **Request IDs and MDC**: `Observation.context` is their place.
- **`span(name)`**: no attributes, no status, ignored by Micrometer, nested by `Both`. It is not the same thing as the
  observer of exchanges (question 1).

**Effect's way** [read: `Tracer.ts`, `httpMiddleware.ts`]: core has a small `Tracer` and `Span` (`attribute`, `event`,
`end(exit)`); the HTTP package writes the HTTP attributes once against it, the status of a failure included; the
OpenTelemetry package implements `Tracer` and knows no HTTP. The prototype is the opposite: no span in core, HTTP knowledge
in each backend. My cut is between: `http` owns the life, and OpenTelemetry's `Instrumenter` keeps the naming, as "pass to
the engines" asks.

## 4. The simple app and what it pays

Prototype [ran, port 50131], `R/simple/src/Main.kt`, 18 lines, 9 imports:

```kotlin
fun main(args: Array<String>) = serverApp(netty(), string("UNUSED").optional(), args) {
    routes(hello.server { "Hello" })
}
```

It pays one setting that nobody reads (`serverApp` has no form without a `Config`, and `Config` has no public constructor),
three names before line 1 that are not HTTP (`serverApp`, `netty()`, `Config`), and `args` by hand. `/health/ready` is 404
until mounted. Proposed, as issue 34 asks [ran, port 50171], `R/simple2/src/Main.kt`, 14 lines, 8 imports:

```kotlin
fun main(args: Array<String>) = serverApp(netty(), args) { routes(hello.server { "Hello" }) }
```

## 5. The complex app and where it breaks

Two features, each with settings, routes, a job and a readiness check; pool, cache, broker; a billing client with OAuth
client credentials; an admin port; a test with its own clock, services and database. `R/complex/src/{Api,Resources,Features,Main}.kt`
(378 lines) and `R/complex/test/AppTest.kt`: compiled, tested, run on ports 50141 and 50142 [ran]. Ranked:

1. **`serve { }` hides the application** [compiled]: "'val health: List<Route>' cannot be called in this context with an
   implicit receiver". A receiver lambda fails the same way. A `serve` that takes values works [ran], and is Simon's first
   sketch: `serve("admin", routes(health + meters.route()), admin)`.
2. **One `HttpClient` slot for every destination.** `Billing.charge(…)` compiles against the client that has neither the
   origin nor the credential of billing [compiled]. A feature should take the call as a value [compiled]:
   ```kotlin
   context(_: HttpClient, _: Clock)
   fun charges(billing: BillingSettings): suspend Raise<Declined>.(NewCharge) -> Charge =
       Billing.charge.client(client.at(billing.url), clientCredentials(billing.issuer, billing.client, billing.secret, "charges:write"))
   ```
3. **Telemetry is said twice** (`invitations/src/Main.kt:155-156`); leaving out the second is silent, as is a client built
   before `observed`. The client is only `contextOf<HttpClient>()` [compiled]. Proposed [compiled]:
   ```kotlin
   context(http: HttpClient) val client: HttpClient get() = http

   context(http: HttpClient)
   suspend fun observed(telemetry: Telemetry, block: suspend context(HttpClient, Telemetry) () -> List<Route>): HttpHandler =
       context(http.with(telemetry), telemetry) { routes(block(), telemetry) }
   ```
4. **The second server is by hand**: no startup line, ready too early (bug 7), not observed [ran].
5. **A test writes `main` again** (`invitations/test/AppTest.kt:80,117`, and mine). With `testApp(http, clock, app) { api -> }`
   and one shared function for the wiring, it runs what `main` runs [ran, 3 of 3]: `R/complex/src/Main2.kt`, `R/complex/test/WiredAppTest.kt`.
6. **A feature's signature**: 3 context parameters, 1 receiver, 6 parameters. Kotlin has no alias for a set of contexts.
7. **OAuth client credentials are 29 lines by hand** (`R/complex/src/Resources.kt:84-102`, `Api.kt:65-74`) until issue 35.
8. **Two clocks in a test.** Under `runTest` a job with `delay` runs again whenever the test waits for JDBC: my outbox lost
   messages in 2 runs of 2 until its read was atomic [ran]. It needs a paragraph in the documentation.
9. `config(…)` stops at 4 arguments, so the settings nest three levels [compiled]: `kmp-config`, not the edge.

`main` after the changes, 10 lines for 17 [compiled]:

```kotlin
fun main(args: Array<String>) = serverApp(netty(), settings, args, drain = 5.seconds) { config ->
    val [admin, dependencies, features] = config
    val otel = openTelemetry()
    val meters = prometheus()
    val pool = JdbcTelemetry.create(otel).wrap(hikari(dependencies.database) { metricRegistry = meters })
    serve("admin", routes(health + meters.route()), admin)
    observed(otel.telemetry() + meters.telemetry()) {
        shop(features, dependencies.billing, pool, cache(dependencies.cache), broker(dependencies.broker))
    }
}
```

The end of the scope, each step whatever the one before did [ran: the job is over before the pool is released, 503 while
the application is built, 110 ms for the two blocking checks, 1 ms for a failed start]:

```kotlin
} finally {
    withContext(NonCancellable) {
        val served = phase.exchange(Phase.Draining) == Phase.Serving     // nobody came: nobody to wait for
        try {
            if (served && drain > Duration.ZERO) delay(drain)
            var failed: Throwable? = null
            for (stop in servers.load().asReversed()) try { stop(exit) } catch (e: Throwable) { if (failed == null) failed = e else failed.addSuppressed(e) }
            failed?.let { throw it }
        } finally {
            jobs.coroutineContext.job.cancelAndJoin()                    // no job is left when the first resource goes
        }
    }
}
```

The budget of the process is `SuspendApp(timeout = drain + budget)` [compiled, not exercised].

## Decisions of Simon's that cause a problem

- **`ApplicationScope : ResourceScope`** brings `@ResourceDSL`. With a `serve` that takes values the cost is small, but a
  feature that opens its own `resourceScope { }` cannot call `launch` or `ready` in it without a label.
- **"Every server has an HttpClient"**, as a context, is right for the keys of an issuer and wrong as the way to a second
  service (5.2).
- **`serverApp(netty(…))`** with "engines take the platform's own types": `netty(…)` repeats `nettyServer`'s 15 parameters,
  or takes a function [not compiled]: `netty(server = { handler, port -> nettyServer(handler, port, tls = …) })`.

## 6. What is good and should stay

- The order of the end and its three log lines, when nothing throws [ran].
- Settings read before anything opens, every problem at once, exit 78.
- The operation reaches the client through the `Exchange` element: the route's template names the span, with no new type parameter.
- `Telemetry.None` gives back the same handler and client: off costs nothing [read].
- Spring's meter names and tags: existing dashboards work.
- A feature as a function on the scope that returns `List<Route>`, with `ready(name) { }` next to its resource.

## 7. Questions only Simon can answer

1. **Where does the application's own span live?** (a) In `Telemetry`, as now. (b) A second small context,
   `context(_: Tracer) span("publish", attributes) { }`, which Micrometer does not implement. (c) Not in core. I would take (b).
2. **When is an application ready?** I took: its block has returned and the main server listens. Or the application says so itself.
3. **A job that does not end.** I kept the unbounded join, so nothing outlives a resource, and the budget kills the
   process. Is a kill after 30 s acceptable?
4. **Does the block return a handler or routes?** `observed { }: HttpHandler` over routes says telemetry once; a middleware
   over the whole handler then wraps its result.
5. **The readiness answer names every check** on whichever port mounts it. Names on the admin port only?

Not read in source, so not cited: Spring Boot's actuator and management port, Ktor's `testApplication` and DI, ZLayer.
