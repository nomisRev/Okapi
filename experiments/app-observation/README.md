# One tracer and two requests

A design probe. Read [the invitations application and its test](InvitationsTest.kt) first.
The code lives outside the library and the main build.

## Where the parent comes from

```kotlin
context(clock: Clock, _: Tracer, meter: Meter)
private fun invitations(db: Store, users: Users, lifetime: Duration): Routes {
    val created = meter.counter("invitations.created")
    return [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address"]) }
            span("create invitation") { work ->
                work[lifetimeSeconds] = lifetime.inWholeSeconds
                db.create(invite.email, by = user.sub, expires = clock.now() + lifetime)
                    .also { created.increment() }
            }
        },
        Api.find.server { id -> db.find(id) ?: raise(NotFound("invitation $id")) },
    ]
}
```

At startup Kotlin resolves the [context parameter](https://kotlinlang.org/docs/context-parameters.html).
The returned handler closes over that tracer just as it closes over the counter. Writing
`context(tracer: Tracer)` and calling `tracer.span(...)` would make the capture visible.
The counter is created once. Its increment runs only after a successful insert.

At request time the HTTP observer extracts the remote parent, starts a server span and enters
its context. Each call to `span` reads the current parent in the **calling coroutine**.
This follows [otel4s parent selection](https://typelevel.org/otel4s/explanations/choosing-parent-spans-and-tracing-scopes.html).
The [JVM adapter](Server.kt) binds the full OpenTelemetry context with the
[Kotlin extension](https://github.com/open-telemetry/opentelemetry-java/blob/main/extensions/kotlin/src/main/kotlin/io/opentelemetry/extension/kotlin/ContextExtensions.kt).
JDBC sees the current span even after a switch to an IO thread.

The invitation test checks the parent IDs in this tree. The first request needs the issuer's keys
before the handler runs.

```text
POST /invitations
├── issuer key lookup                 HTTP client
└── create invitation                 application
    └── insert                        JDBC
```

[TraceTest](TraceTest.kt) sends two different trace headers through **one** route. The first
handler suspends until the second enters. Each request keeps its remote trace ID and its own
chain of server → handler → select. Both contribute to the same counter. A request missing all
routes still produces a server span. Failure and cancellation restore the previous context.

The compiler checks availability of the tracer and the value type of a key. It cannot prove
that a particular span is current, sampled, still open or even attached to a request. If a
future operation needs a matched endpoint, the handler could receive a separate call context.
Using that request as the parent of every span would flatten nested work.

## Who owns a job

Neither `application` nor `span` supplies a coroutine receiver. The application owns a private
supervisor. After the server stops, the application cancels and joins its jobs before releasing
resources. A caller can supply a coroutine context. Passing a `Job` would replace the supervisor,
so `background` throws `IllegalArgumentException` before launching any work.

```kotlin
background { cache.refresh() }
background(Dispatchers.IO + CoroutineName("purge")) { db.purgeExpired() }
```

For concurrent work needed by the response, use an explicit child scope.

```kotlin
span("handler") {
    coroutineScope {
        launch { span("request job") { /* ... */ } }
    }
}
```

Here the explicit child scope waits for the work, including with `Tracer.None`. A job started
with `background` belongs to the application even if started from a request. In this experiment
it starts with no request parent. A bare `launch` inside a handler written directly inside the
old application receiver captured the application job, even inside a span. Kotlin can still
capture a scope supplied by an enclosing caller. Avoid building handlers inside arbitrary
coroutine receivers. Keep long-lived work at startup.

There is no public `RequestScope`. [The engine contract, S3–S5](../../docs/engines.md)
already gives each exchange its own coroutine. An ordinary suspending call shares that lifetime.
Use Kotlin's `coroutineScope` at the point where work branches. In the cancellation test the
handler deliberately starts **both** kinds of work. Cancelling the in-memory call stops its
child. The application job survives until teardown, where its finalizer runs before the store
closes. This test cancels a coroutine directly. It does not simulate a TCP disconnect.

Ktor 3.6 illustrates why the distinction is easy to miss. Its
[Application](https://api.ktor.io/ktor-server-core/io.ktor.server.application/-application/index.html)
and [ApplicationCall](https://api.ktor.io/ktor-server-core/io.ktor.server.application/-application-call/index.html)
both implement `CoroutineScope`. The [routing receiver](https://api.ktor.io/ktor-server-core/io.ktor.server.routing/-routing-context/index.html)
holds a call. Knowing which receiver a bare `launch` resolves to requires reading the enclosing
code. Separately, [cancelling on disconnect](https://ktor.io/docs/server-http-request-lifecycle.html)
is an opt-in policy there.

## What a test can supply

`app(settings, sdk).test(clock = clock, upstream = issuer) { ... }` has two calls. The first
is an ordinary application function. Its author declares `Settings` and `OpenTelemetry` and
decides how to open Hikari and create the store. The second runs the result and supplies only
the host capabilities it knows. The clock is a `Clock`, and the handler backs the outbound
`HttpClient`. The client in the assertion block calls the application. No database or service
lookup happens in the test runner.

There are three levels of [HTTP tests](RouteTesting.kt). A single `Route` still goes through
the router and codecs. `Routes` adds composition and dispatch. An `Application` also runs startup,
background jobs, HTTP observation and shutdown. Tests of prebuilt routes see the dependencies
captured when those routes were built.

* [JUnit Jupiter](https://docs.junit.org/6.1.0/writing-tests/test-classes-and-methods.html)
  supports suspending methods. The JVM tests use Jupiter 6.1, Kotlin reflection and real time.
  A suspending test body such as a [Kotest test](https://kotest.io/docs/framework/concurrency6.html)
  can call the same suspending `route.test { ... }` directly. Kotest was not run here.
* [Common tests](RouteTest.kt) return the `TestResult` of `runHttpTest`, a thin wrapper over
  [runTest](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-test/kotlinx.coroutines.test/run-test.html).
  An hour of delay on the test dispatcher passes virtually. This does not advance a wall clock or
  JDBC. A test that already controls time can call `route.test` inside its own `runTest`.

## What is still open

* [Instruments.kt](Instruments.kt) is a small trial of typed keys, counters and no-op instruments.
  Only strings and longs have keys. The backend write methods remain visible. There is no metric
  dimension API yet. A trace attribute may have many distinct values, while a metric label needs
  a bounded set. The test ID is a trace attribute only.
* The server observes the assembled handler once. The `observed` block gives its code the
  instrumented client, tracer and meter. A client captured before entering it misses that
  instrumentation. A second installation fails at startup. The old exchange observer still has
  its own span helper. I'd remove that duplicate if the separate tracer survives review.
* The independent review flagged transport completion. A client can receive a response while
  its upload is still running. The current observer can end before `exchange.rest()` reports a
  late failure. Similarly a server can fail to send an already constructed response. These
  cases need an engine completion signal and dedicated tests. This probe covers handler and
  application behavior, including a real JWT verifier and Hikari on H2, in memory.
* The JVM adapter uses one OpenTelemetry SDK. A Micrometer registry could implement the same
  counter API. Decide who owns HTTP metrics and propagation before combining backends.

## Run

```sh
python3 experiments/app-observation/run.py --common
python3 experiments/app-observation/run.py
```

The first command tests just the portable API against a copy of the unpatched library on JVM,
Wasm and macOS. The second uses the sibling app-compose runner and local app-stack prototype
to build a temporary project. It also runs the Jupiter tests and checks [five compiler errors](Wrong.kt).
Use `--keep <new-directory>` to inspect the project. The JVM server adapter is compiled as a test
fixture. The Netty entry point is not exercised by these tests.
