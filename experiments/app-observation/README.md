# An application that returns routes

Read [the invitations server](Main.kt) and [its test](InvitationsTest.kt) together.
The server uses the same application function in a process and in memory.

```kotlin
fun main(args: Array<String>) {
    val capture = ContextCapture { Context.current().asContextElement() }
    runApplication(netty(capture = capture), settings, args, ::app)
}
```

`settings` describes how to read a `Settings`. The launcher combines it with the port and
reports all input errors before calling `app`. The prototype reuses the existing config reader.
The application sees plain values, so a test can call `app(settings, sdk)` directly.
A program without settings can use `application { [hello.server { "Hello" }] }.run(netty())`.

[Setup](Server.kt) has type
`suspend context(ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes`.
Acquire the pool once and pass the store explicitly to any features that need it.
Each feature returns [Routes](Routes.kt). Two can be combined with `+`.

`application(otel.instruments("invitations"))` instruments the host client before setup runs
and wraps the returned routes once. A separately created client is outside this arrangement.
The CLI uses [GlobalOpenTelemetry.getOrNoop()](https://opentelemetry.io/docs/languages/java/api/)
and lets the agent instrument JDBC. The in-memory test passes its own recording SDK and
a JDBC wrapper and closes the SDK after teardown. Only use one source of JDBC instrumentation.
Plain `application { ... }` supplies no-op instruments without any SDK.

## Inline spans and reusable descriptions

```kotlin
private val createInvitation = Span(
    "create invitation",
    AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds),
)
private val created = Counter("invitations.created")

context(clock: Clock, _: Tracer, _: Meter)
private fun invitations(db: Store, users: Users, lifetime: Duration): Routes {
    return [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address"]) }
            createInvitation(lifetime) {
                db.create(invite.email, by = user.sub, expires = clock.now() + lifetime)
                    .also { created.increment() }
            }
        },
        Api.find.server { id ->
            span("find invitation") { db.find(id) } ?: raise(NotFound("invitation $id"))
        },
    ]
}
```

At startup Kotlin resolves the [context parameter](https://kotlinlang.org/docs/context-parameters.html).
The returned handler closes over the tracer and the meter. The meter binds the reusable
counter description on first use after a successful insert. Each call to `createInvitation`
starts a fresh span. The description never holds a running operation or a parent.

For a one-off operation the inline form also takes typed attributes.

```kotlin
val seconds = AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds)

context(_: Tracer)
suspend fun create(lifetime: Duration) =
    span("create invitation", seconds(lifetime)) { /* insert */ }
```

[SpanTest](SpanTest.kt) uses an OpenTelemetry SDK sampler to compare the inputs at creation
with the exported attributes. Both forms above give the sampler the lifetime. In
`span("create invitation") { work -> work[seconds] = lifetime }` the write reaches the
exporter too late to influence [sampling](https://opentelemetry.io/docs/specs/otel/trace/api/#span-creation).
That form is useful when the value only becomes known during the operation.

A description becomes more useful when several attributes come from one input.

```kotlin
data class Batch(val lifetime: Duration, val size: Int)

val send = Span<Batch>(
    "send reminders",
    seconds.from(Batch::lifetime),
    AttributeKey.long("batch.size").from { it.size.toLong() },
)
```

`send(batch) { ... }` writes both fields before starting the span. Callers must supply a
`Batch` and a tracer, and the block receives no attribute writer. `send.keys.map { it.name }`
can drive a documentation test. Only explicitly collected descriptions form an inventory.
The compiler cannot guarantee unique names or prevent an author from selecting sensitive
data. Keep projections pure. The no-op tracer skips them entirely.

## Where the parent comes from

[otel4s](https://typelevel.org/otel4s/instrumentation/tracing.html) exposes `span` and
`rootSpan`, with links on its builder. [Go](https://pkg.go.dev/go.opentelemetry.io/otel/trace#WithNewRoot)
has separate start options for roots and links. The prototype keeps these choices independent.

```kotlin
context(_: Tracer)
suspend fun process(a: SpanLink, b: SpanLink) {
    span("inspect", links = [a]) { /* keep the caller as parent */ }
    rootSpan("batch", links = [a, b]) { /* start a separate trace */ }
}
```

Capture an in-process link with `currentSpanLink()` while the source is current. The JVM
adapter stores its immutable span context. A link can outlive a closed span. It does not
carry baggage or retain the job. The adapter skips empty and foreign backend links.
`rootSpan` starts with a clean OpenTelemetry context, including empty baggage, and restores
the previous context on exit. That is a prototype choice. A reusable description accepts
`parent = SpanParent.Root` and the same `links` argument.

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

## With the Java agent

A header containing a remote parent can produce **two sibling server spans** if the agent
instruments Netty and its coroutine instrumentation is disabled. The thread has a server span,
but `getOpenTelemetryContext()` returns the root for a coroutine without a context element.

[The experimental engine change](capture.patch) snapshots the current context as each
request head arrives, before it can be queued. The exchange coroutine starts with that
snapshot. The HTTP observer uses the instrumenter's `shouldStart` decision. When Netty
already owns the span, the observer supplies the matched route and leaves completion to Netty.
The engine knows nothing about OpenTelemetry.

[The live check](agent.py) verifies the remote parent ID, the instrument owner and each parent
ID in the chain Netty → find invitation → JDBC SELECT. The SELECT runs on Dispatchers.IO.
The same assertions pass with agent 2.34.0's coroutine instrumentation enabled and disabled.
This exercise covers HTTP/1.1 GET. HTTP/2, pipelining and streaming need separate coverage.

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
with `server.launch` belongs to the application even if started from a request. In the in-memory SDK test
it starts with no request parent. In a separate agent experiment the same launch inherited
the request trace and kept its independent job lifetime. Passing
`Context.root().asContextElement()` directly to `launch` started a new trace in that test.
Putting it only on the server scope did not. For a deliberate root span the adapter can use
`setNoParent()` and install the new span with `Context.root().with(span).asContextElement()`. A bare `launch` inside a handler written directly inside the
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

## Readiness as a value

```kotlin
val database = Readiness("database", every = 5.seconds) { pool.query { it.isValid(1) } }
val directory = Readiness("directory") { cache.isFresh() }
invitations(db, users, settings.lifetime) + health(database, directory)
```

[Checks](Health.kt) describe a feature's ability to serve. Constructing one does no work.
Mounting `health` binds them to the application, using app-stack's serving and draining flags.
A missing mount exposes no routes. The prototype rejects duplicate names, the reserved key
`serving` and a second mount at setup time. It exposes names and booleans on the application's
port. Consider status-only responses for a public listener.

A cheap check runs on request. The optional interval borrows [Cohort's](https://github.com/sksamuel/cohort)
idea of scheduled checks. One server job samples immediately, then waits the interval after
each result. The first result must succeed. Failure, timeout, a stopped worker or a previous
success older than the interval plus timeout all mean unready. The freshness deadline uses
monotonic time. The probe timeout cannot interrupt arbitrary blocking code, so configure
driver timeouts as well. A database outage leaves liveness up.

[HealthTest](HealthTest.kt) covers initial state, sharing, transitions, timeout, failed checks,
duplicate keys and shutdown. It advances the scheduler for repeated samples. It does not
simulate a blocked driver or advance the monotonic freshness clock.

## What a test can supply

`app(settings, sdk, JdbcTelemetry.create(sdk)).test(clock = clock, upstream = issuer) { ... }` has two calls. The first
is an ordinary application function. Its author declares its dependencies and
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

val attempts = Counter<Outcome>("invitations.attempts", dimension = "outcome")
val created = Counter("invitations.created")

context(_: Meter)
fun record(outcome: Outcome) {
    attempts.increment(outcome)
    if (outcome == Outcome.Created) created.increment()
}
```

[Micrometer](https://docs.micrometer.io/micrometer/reference/observation/components.html)
uses low-cardinality values for metric tags. This experiment permits a single enum dimension.
An email cannot be passed to `increment`. The enum name is the exported value, so renaming it
changes the series. Names of counters and dimensions are still strings. A trace can carry
a wider range of values using [typed keys](Instruments.kt). Only strings and longs have keys.

[MetricsTest](MetricsTest.kt) sends the same three increments through both implementations.
In the mixed case Micrometer gets the application counter and OpenTelemetry gets the span.
One backend still owns HTTP tracing, propagation and automatic HTTP metrics.

The runner builds [Instruments.kt](Instruments.kt) as a [separate KMP library](observability.yaml)
with only the standard library. The same [example](CounterExample.kt) executes on JVM, macOS
Arm64, Wasm/JS and Wasm/WASI. It uses a recording meter. Only the JVM has a real SDK adapter.
The demonstration keeps counter descriptions stable and caches the OpenTelemetry handles
per meter by description identity. Building a new description on every request would grow
that cache indefinitely. A production adapter needs registration or bounded caching.

The [OpenTelemetry Kotlin targets](https://github.com/open-telemetry/opentelemetry-kotlin#supported-targets)
include JS and Linux, with macOS and both Wasm targets still absent. The
[contributor guide](https://github.com/open-telemetry/opentelemetry-kotlin/blob/main/CONTRIBUTING.md#adding-a-new-target)
asks for a target-specific discussion, shared tests, CI and an example.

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
python3 experiments/app-observation/run.py --agent /path/to/opentelemetry-javaagent-2.34.0.jar
```

All runs require Node with WASI support (tested with Node 22). The first tests the portable
API against a copy of the unpatched library on JVM, Wasm/JS and macOS, plus the WASI counter
example. The second uses the sibling app-compose runner and local app-stack prototype to build
a temporary project. It runs the Jupiter tests, rejects invalid settings, starts Netty, probes
readiness, requests a missing invitation, sends SIGTERM and checks the shutdown order. It also
checks [fourteen compiler diagnostics](Wrong.kt). The third adds two agent runs with local JSON
export. Use `--keep <new-directory>` to inspect the project.
