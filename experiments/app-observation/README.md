# An application that returns routes

Read [the invitations server](Main.kt) and [its test](InvitationsTest.kt) together.
The server uses the same application function in a process and in memory.

```kotlin
fun main(args: Array<String>) = runApplication(netty(), settings, args, ::app)
```

`settings` describes how to read a `Settings`. The launcher combines it with the port and
reports all input errors before calling `app`. The prototype reuses the existing config reader.
The application sees plain values, so a test can call `app(settings, sdk)` directly.
A program without settings can use `application { [hello.server { "Hello" }] }.run(netty())`.

[Setup](Server.kt) has type
`suspend context(ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes`.
Acquire the pool once and pass the store explicitly to any features that need it.
Each feature returns [Routes](Routes.kt). Two can be combined with `+`.

`application(otel.instruments("invitations"))` installs one HTTP observer around the router and
the host's outbound client before setup runs. The same SDK supplies the tracer, meter and JDBC
wrapper. A separately created client is outside this arrangement. The caller owns the SDK.
The CLI example uses a no-op SDK. The test owns a recording SDK and closes it after teardown.
Plain `application { ... }` supplies no-op instruments without any SDK.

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
The [JVM adapter](OpenTelemetry.kt) binds the full OpenTelemetry context with the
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

The [context property](https://kotlinlang.org/docs/context-parameters.html) `server` gives
the setup lambda a name for its `ServerScope`. It implements `CoroutineScope`. Neither setup
nor a span introduces an implicit coroutine receiver. The application stops the server,
cancels and joins its supervisor, then releases resources.

```kotlin
server.launch { cache.refresh() }
server.launch(Dispatchers.IO + CoroutineName("purge")) { db.purgeExpired() }
val changes = updates.shareIn(server, SharingStarted.Eagerly, replay = 1)
```

Two error-level deprecated members shadow the `cancel` extensions for direct calls on
`ServerScope`. This is a compiler diagnostic with escape hatches. Widening to `CoroutineScope`
or accessing `server.coroutineContext.job` bypasses it. Passing a replacement `Job` to
[`launch`](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/launch.html)
can detach work from shutdown. Cancel the job returned by `launch` to stop one task.

For concurrent work needed by the response, use an explicit child scope.

```kotlin
span("handler") {
    coroutineScope {
        launch { span("request job") { /* ... */ } }
    }
}
```

Here the explicit child scope waits for the work, including with `Tracer.None`. A job started
with `server.launch` belongs to the application even if started from a request. In this experiment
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

A [supervisor](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-supervisor-job.html)
leaves siblings running when a worker fails. The process logs uncaught failures. A failed
[`shareIn` producer](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/share-in.html)
can leave subscribers with stale data. Put recovery on the upstream flow if appropriate.
Only the feature knows whether its data is still fresh enough to serve.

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

A supervised `launch { error("worker") }` followed by `join()` logged an exception and left
Jupiter green. [Application.test](ApplicationTesting.kt) collects uncaught failures in the
test host and throws after cleanup. If the test already failed, the worker failures are
suppressed on the primary failure. A custom exception handler can take over, and an `async`
failure still needs `await()`.

* [JUnit Jupiter](https://docs.junit.org/6.1.0/writing-tests/test-classes-and-methods.html)
  supports suspending methods. The JVM tests use Jupiter 6.1, Kotlin reflection and real time.
  A suspending test body such as a [Kotest test](https://kotest.io/docs/framework/concurrency6.html)
  can call the same suspending `route.test { ... }` directly. Kotest was not run here.
* [Common tests](RouteTest.kt) return the `TestResult` of `runHttpTest`, a thin wrapper over
  [runTest](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-test/kotlinx.coroutines.test/run-test.html).
  An hour of delay on the test dispatcher passes virtually. This does not advance a wall clock or
  JDBC. A test that already controls time can call `route.test` inside its own `runTest`.

## What a metric can record

```kotlin
enum class Outcome { Created, Rejected }

val attempts = meter.counter<Outcome>("invitations.attempts", "outcome")
attempts.increment(Outcome.Created)
```

[Micrometer](https://docs.micrometer.io/micrometer/reference/observation/components.html)
uses low-cardinality values for metric tags. This experiment permits a single enum dimension.
An email cannot be passed to `increment`. The enum name is the exported value, so renaming it
changes the series. Names of counters and dimensions are still strings. A trace can carry
a wider range of values using [typed keys](Instruments.kt). Only strings and longs have keys.

[MetricsTest](MetricsTest.kt) sends the same three increments through both implementations.
In the mixed case Micrometer gets the application counter and OpenTelemetry gets the span.
One backend still owns HTTP tracing, propagation and automatic HTTP metrics.

## When does an exchange finish?

[UploadTest](UploadTest.kt) reproduces a limitation of the app-stack middleware with a fake
transport. It reports 200 without a failure before the caller reads the response. The upload
then fails and `HttpClient.exchange` throws. Moving completion to the end of the user block
would include arbitrary user work and still miss failures from `exchange.rest()`.

[OpenTelemetry HTTP conventions](https://opentelemetry.io/docs/specs/semconv/http/http-spans/)
prefer a client span per send attempt and allow it to end after the response headers.
For complete transport timing, have the engine finish each attempt once the upload and
response have ended or been abandoned. Keep decoding and business outcomes in an enclosing
application span. This requires further work on retries, streams and failed server writes.
The current test records the gap so that a change in behavior will be visible.

## Run

```sh
python3 experiments/app-observation/run.py --common
python3 experiments/app-observation/run.py
```

The first command tests just the portable API against a copy of the unpatched library on JVM,
Wasm and macOS. The second uses the sibling app-compose runner and local app-stack prototype
to build a temporary project. It runs the Jupiter tests, rejects invalid settings, starts
Netty, requests a missing invitation, sends SIGTERM and checks the shutdown order. It also
checks [ten compiler diagnostics](Wrong.kt). Use `--keep <new-directory>` to inspect the project.
