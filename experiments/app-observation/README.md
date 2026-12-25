# One application on the server and in tests

Read [the invitations server](modules/invitations/src/Main.kt) and [its test](modules/invitations/test/InvitationsTest.kt) together.
The server uses the same application function in a process and in memory.

```kotlin
val api = serve { [hello.server { "Hello" }] }
```

`serve` and `application` both describe an `Application`. Run it as a JVM process
with `.run(netty())`, host it inside a suspending block with `.use(engine) { … }`,
or exercise it in memory with `.test { … }` and `.record { … }`.

## Two services at the box office

The [ticketing example](modules/box-office/src/BoxOffice.kt) tries the name `service`
for a value that describes the HTTP service. The import lets us compare the two names
without adding a second API.

```kotlin
import observation.serve as service

val priceList = application {
    [Prices.quote.server { 2500 }]
}

fun boxOffice(stock: Inventory, instruments: Instruments = Instruments.None) = service(instruments) {
    sales(stock) + reports(stock) + health()
}

fun performance(seats: Int, instruments: Instruments = Instruments.None) = application {
    val stock = Inventory(seats, 5.minutes)
    boxOffice(stock, instruments)
}
```

Use `service` alone for HTTP setup. Its block sees the server, clock, instrumented client,
tracer, meter and resource scope. Starting `boxOffice(stock)` twice shares the supplied stock.
Use `application` to acquire dependencies once per execution. Its block sees just the resource
scope. Starting `performance(2)` twice gives two independent inventories. A
[registry](#one-application-value-for-the-server-and-its-tests) acquired there can supply the meter.

The price list uses `application` alone. The expected type of the literal is
[`Application`](modules/http-app/src/Server.kt), whose `of` accepts routes. An existing
`Routes` value still needs `service { routes }`. This keeps one signature for `application`.

The [inventory](modules/box-office/src/Inventory.kt) releases its lock while fetching a quote.
Two simultaneous orders can both get a price. The commit checks the key and available seats
again under the same lock. A retry gets the winning price even if its own quote differs.
The [tests](modules/box-office/test/BoxOfficeTest.kt) force both races, cancel an upstream
call, follow a pricing refusal through a trace, and advance a clock to the exact expiry time.
Inventory is local to one process and keeps expired keys for the life of the performance.

## A storefront with two upstreams

Run `python3 experiments/app-observation/run.py --preview` and open the printed loopback
URL. Three Netty listeners serve the price list, box office and [ticket page](modules/box-office/src/Pages.kt).
Pick a quantity and submit the form. The local preview shares one demo account and allows
one booking for that account. Repeating the same purchase returns its original booking.
Stop with Ctrl+C. A restart resets the in-memory state.

![Night Tide ticket page](storefront.png)

The [storefront](modules/box-office/src/Storefront.kt) binds endpoints during setup.

```kotlin
class Pricing(client: HttpClient) {
    val quote = Prices.quote.client(client)
}

class Reservations(client: HttpClient) {
    val available = Office.available.client(client)
    val reserve = Office.reserve.client(client)
    val confirm = Office.confirm.client(client)
}

context(http: HttpClient)
fun storefront(prices: Origin, office: Origin) = Storefront(
    Pricing(http.at(prices)),
    Reservations(http.at(office)),
)
```

`Storefront` needs a `Pricing` and a `Reservations`. The two dependencies cannot be
swapped there. Choosing the right origin for each is still a configuration decision.
The existing `Endpoint.client` preserves each operation's parameters, result and
`Raise` type. The listing reads availability and price concurrently. The form calls
reserve and confirm in sequence.

[`HttpClient.at`](modules/http-app/src/Outbound.kt) uses the existing middleware mechanism.
It reuses the host's transport, pool and telemetry. There is a per-call origin check and
a request copy for a relative request. A conflicting origin fails at run time, before
dispatch. Start with an uncredentialed client and add credentials and middleware to
each derived client. A separate pool still needs a separately acquired client. The
derived clients inherit the base client's settings, including any credentials already set.

[StorefrontTest](modules/box-office/test/StorefrontTest.kt) supplies an ordinary handler
per origin with [`upstreams`](modules/http-app-test/src/Upstreams.kt). The two GET handlers
wait for each other to start. The test checks the parent exchange of all four outbound
calls. Duplicate and missing test destinations fail explicitly.

### Login with OpenID Connect

Run `python3 experiments/app-observation/oidc.py` to exercise the [signed-in storefront](modules/box-office-oidc/src/SignedIn.kt).
Until the OAuth modules land, the [runner](oidc.py) reads local Git revision `462f2a4`
and adapts the changed sources in a temporary project. The ordinary preview stays
independent of this branch. The [JVM test](modules/box-office-oidc/test/LoginTest.kt)
uses an in-memory issuer with a generated signing key. It follows the browser redirect,
passes through the callback, tries the callback again, buys tickets and signs out.
It checks checkout without a valid session both before login and after logout.

The session stores the buyer's subject for this single issuer. An external provider and
a deployed HTTPS callback are untested. The example uses one process for sessions and
order keys. The storefront and inventory must restart together. Only the browser-facing
routes require a session. The upstreams are internal demo services on loopback.

## Module boundaries

| Module | Platforms exercised | Responsibility |
|---|---|---|
| [observability](modules/observability/module.yaml) | JVM, Wasm/JS, macOS, WASI | Span and metric descriptions, attributes and classification. Kotlin standard library only. |
| [http-engine](modules/http-engine/module.yaml) | JVM, Wasm/JS, macOS | Shared engine contract. Exports HTTP and Arrow FX. |
| [http-app](modules/http-app/module.yaml) | JVM, Wasm/JS, macOS | Applications, routes, readiness, lifecycle, observability and error policies. The JVM variant adds configuration and process shutdown. |
| [http-app-test](modules/http-app-test/module.yaml) | JVM, Wasm/JS, macOS | In-memory host, typed recorder, diagnostics and coroutine test helpers. Add as a test dependency. |
| [http-netty](modules/http-netty/src/AppEngine.kt) | JVM | Netty listener, context capture and default outbound client. |
| [http-fetch](modules/http-fetch/src/AppEngine.kt) | Wasm/JS | Fetch callback, Node listener and default Fetch client. |
| [http-otel](modules/http-otel/module.yaml) and [http-micrometer](modules/http-micrometer/module.yaml) | JVM | Independent adapters. Each imports the portable application library and its own backend. |
| [invitations](modules/invitations/module.yaml) | JVM | Chooses the JVM launcher, Netty, JWT verification, JDBC, SDKs and exporters. |
| [box-office](modules/box-office/module.yaml) | JVM, Wasm/JS, macOS | Portable consumer. Only the [JVM](modules/box-office-jvm/module.yaml) and [Node](modules/box-office-node/module.yaml) programs select engines. |

## What an engine supplies

An [`Engine<Binding>`](modules/http-engine/src/Engine.kt) acquires an outbound client and
binds a handler to the value passed to `use`. Only a `ServerEngine` has a port selection step.
`netty().at(port)` and `node().onAnyPort()` give an `Engine<Server>`, `fetch()` gives an
`Engine<FetchHandler>`, and the test host uses an `Engine<HttpClient>`.

```kotlin
val listener = netty(host = "127.0.0.1")
priceList.use(listener.onAnyPort()) { prices ->
    val engine = listener.withClient { nettyClient("http://127.0.0.1:${prices.port.number}") }
    performance(2).use(engine.onAnyPort()) { office ->
        // Both servers are live here. office.port is the assigned port.
    }
}
```

The [JVM program](modules/box-office-jvm/src/Main.kt) adds `http-netty` to the portable box office.
The [Wasm/JS program](modules/box-office-node/src/Main.kt) runs the same
[purchase and streamed manifest](modules/box-office/src/Scenario.kt) over a Node listener
and a Fetch callback. It also checks that closing the callback cancels and joins a live
stream before releasing its resource. The callback is exercised with Node's Fetch API.
Deployment to a worker runtime remains untested. Keep the binding inside the `use` block.

[Application.host](modules/http-app/src/Lifecycle.kt) is the opt-in entry point shared by
the [JVM launcher](modules/http-app/src@jvm/App.kt) and the [test host](modules/http-app-test/src/ApplicationTesting.kt).
The core marks the application unready, allows any configured drain interval, closes
the binding, cancels and joins application jobs, releases application resources, then
closes the outbound client. [PortableApplicationTest](modules/http-app-test/test/PortableApplicationTest.kt)
exercises repeated starts and checks the cleanup order after a failed bind.

The shared contract keeps Arrow FX out of the base HTTP module and keeps application
dependencies out of the engines. Selecting a port, acquiring the client and binding the
handler happen at startup. An incoming request goes directly to the bound handler.
The JVM variant of `http-app` now carries configuration and SuspendApp even for embedded users.
The [engine check](Boundary.kt) and [launcher check](LauncherBoundary.kt) attempt forbidden
imports on each module's JVM classpath. Neither module can see Netty. The experiment
applies these changes to temporary copies of the repository modules.

## Starting a JVM process

```kotlin
fun main(args: Array<String>) {
    val otel = if (GlobalOpenTelemetry.isSet()) GlobalOpenTelemetry.get() else null
    val capture = otel?.let { ContextCapture { Context.current().asContextElement() } }
    runApplication(netty(capture = capture), settings, args) { app(it, otel) }
}
```

`settings` describes how to read a `Settings`. The launcher combines it with the port and
reports all input errors before calling `app`. The prototype reuses the existing config reader.
The application sees plain values, so a test can call `app(settings, sdk)` directly.
A program without settings can use `api.run(netty())`.

[Setup](modules/http-app/src/Server.kt) has type
`suspend context(@HttpDsl ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes`.
Acquire the pool once and pass the store explicitly to any features that need it.
Each feature returns [Routes](modules/http-app/src/Routes.kt). Two can be combined with `+`.

`serve(otel.instruments("invitations"))` instruments the host client before setup runs
and wraps the returned routes once. A separately created client is outside this arrangement.
Plain `serve { ... }` and `app(settings)` supply no-op instruments. The JVM launcher
checks for a [global provider](https://opentelemetry.io/docs/languages/java/api/#globalopentelemetry)
once at startup. When present it installs the adapter and coroutine context capture.
The Java agent can supply that provider and instrument JDBC. An application can also pass
its own SDK directly to `app(settings, sdk)`. The SDK test supplies a JDBC wrapper and closes
the SDK after teardown. Only use one source of JDBC instrumentation. Neither path needs
a separate switch to observe declared errors.

## One application value for the server and its tests

[ManagedMain](modules/invitations/src/ManagedMain.kt) describes the acquisition of a registry once. Building
this value opens nothing. Each execution gets its own registry and pool.

```kotlin
context(_: ResourceScope)
suspend fun prometheus() = install({
    PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
}) { registry, _ -> registry.close() }

fun monitored(config: Settings) = application {
    val registry = prometheus()
    val api = invitations(config)
    serve(metrics = registry.metrics()) {
        api() + [scrape.server { registry.scrape() }]
    }
}

fun main(args: Array<String>) = runApplication(netty(), settings, args, ::monitored)
```

The registry has a `close()` method but does not implement `AutoCloseable` in the
tested version. Arrow's `install` registers its finalizer. The same instance supplies
the meter and the optional scrape route. This demo serves it on the application listener.
The default launcher borrows the global SDK and exposes no scrape route.

The host validates settings before building the description and acquires its client
before the registry opens. Telemetry
can observe setup, request handling and application cleanup. On SIGTERM the server
stops, the host cancels and joins its jobs, then Hikari closes before the registry.
[ManagedTest](modules/invitations/test/ManagedTest.kt) runs the same description with `.test`, `.record`,
then a failed migration. Each time the SDK sees both migration and store cleanup
before it closes. The recorder also sees cleanup. Acquisition of the SDK itself
precedes observation. The outer block receives only a resource scope. The inner
block also sees the instrumented client, clock, server scope, tracer and meter.
A Kotlin 2.5 compiler probe found that overloading `application` for both blocks
made both calls ambiguous, even with `@OverloadResolutionByLambdaReturnType`.

### Keeping application resources out of handlers

The [marker](modules/http/src/HttpDsl.kt) is on two type uses. Setup marks its
`ResourceScope` context. The [HTTP patch](scope.patch) marks the existing
`Raise<E>` receiver of server handlers and authentication callbacks. Kotlin 2.5
hides the outer implicit resource scope inside those blocks, including through
the public `Setup` type alias across modules. Neither Arrow type needs modification.

```kotlin
serve {
    val pool = autoCloseable { openPool() }
    [endpoint.server {
        // install(...) on the application scope would be a compiler error here.
        resourceScope {
            val connection = autoCloseable { pool.connection }
            read(connection)
        }
    }]
}
```

[Wrong.kt](Wrong.kt) checks rejection of implicit `install`, `contextOf<ResourceScope>()`
and a helper requiring that context. [RegressionTest](modules/invitations/test/RegressionTest.kt) checks ten
request releases before application shutdown. The marker controls implicit resolution.
An explicitly captured scope, a previously constructed lambda or an unmarked callback
can still retain resources. Prefer feature functions accepting just the dependencies
used by their routes. Acquire streaming resources inside the stream producer when
their lifetime must extend beyond the handler's return.

A separate compiler probe also checked an extracted function that both acquires
resources and builds routes. Redeclaring plain `context(_: ResourceScope)` there
loses the marker. `context(_: @HttpDsl ResourceScope)` and the following local
alias both retained the check. The experiment leaves this alias out of its public API.

```kotlin
typealias AppResources = @HttpDsl ResourceScope

context(_: AppResources)
suspend fun feature(): Routes {
    val pool = autoCloseable { openPool() }
    return [endpoint.server { read(pool) }]
}
```

### Middleware around the application or a feature

```kotlin
val app = monitored(config).with(
    cors(origins = [browser]),
    crossOriginProtection(trusted = [browser]),
)
val trace = app.record { /* use the typed client or send a raw preflight */ }
```

The HTTP observer surrounds the whole chain. The first argument to `.with(a, b)` is
outermost. Chaining `.with(a).with(b)` puts `b` outside `a`, matching `HttpHandler.with`.
This includes health and scrape routes. Use `feature.around { operation -> … }` to
wrap only matched routes of a feature before composing them with `+`.

[MiddlewareTest](modules/invitations/test/MiddlewareTest.kt) checks that preflight and router misses appear
in `trace.unrouted()`. CORS can answer a preflight even for an unknown path.
A matched route identifies itself [before its middleware](middleware.patch) so a
local 403 still appears under `trace.server(endpoint)`. A nested decorator reports
the operation just once. Six requests through the chain produce six server spans
and six timer samples.

## Choosing tracing and metrics separately

[MixedTest](modules/invitations/test/MixedTest.kt) constructs both objects at the outermost call site. The
SDK implements `io.opentelemetry.api.OpenTelemetry`. The registry is Micrometer's
`io.micrometer.prometheusmetrics.PrometheusMeterRegistry`. This example sends
spans to an in-memory exporter and reads the metrics with `registry.scrape()`.

```kotlin
val spans = InMemorySpanExporter.create()
val sdk = OpenTelemetrySdk.builder()
    .setTracerProvider(SdkTracerProvider.builder()
        .addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
    .build()
val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

val app = serve(
    tracing = sdk.tracing("invitations"),
    metrics = registry.metrics(),
) {
    [lookupRoute()]
}
```

The test closes both objects after the application has stopped. A JVM launcher
can borrow the Java agent's global provider as in [Main.kt](modules/invitations/src/Main.kt). The agent
owns that provider. A registry can also be borrowed from an existing host.
Creating a registry does not expose a scrape endpoint. The launcher above
uses only OpenTelemetry unless explicitly changed to install a registry.

Each [installation](modules/http-app/src/Installation.kt) pairs the capability used by features with its
HTTP observer. The application installs the observers around the routes and host client.
Feature code still uses `context(_: Tracer, _: Meter)`. Omit either installation to
disable that signal. For both signals from the same OpenTelemetry SDK, the existing
`serve(sdk.instruments("invitations"))` shares a single HTTP instrumenter.

The [tracing-only path](modules/http-otel/src/Otel.kt) skips registration of the OpenTelemetry HTTP
metrics. Changing the application meter alone previously left those metrics enabled.
[Micrometer](modules/http-micrometer/src/Counters.kt) supplies the application counters and the two HTTP timers.
In the mixed test a real Prometheus registry reports each exchange once, and the SDK
metric reader stays empty. This covers the framework's own instruments. A Java agent
configured to emit metrics independently still needs its own configuration.

### Why keep a separate HTTP observer?

An application span brackets a suspending block. An HTTP exchange has more steps.
The server extracts the remote parent before routing and learns the route template
later. A client injects the trace header before sending. A streamed response can
outlive the handler. An agent may already own the server span. Requiring every
application tracer to handle those cases would put HTTP concerns in the portable API.
Likewise, a counter cannot measure elapsed time. The HTTP observer keeps these
responsibilities in the adapters and gives them the same exchange boundaries.

Those boundaries matter for [duration metrics](https://opentelemetry.io/docs/specs/semconv/http/http-metrics/).
The mixed adapters start and stop their own clocks. Their timestamps can differ
slightly. See the [upload limitation](#when-does-an-exchange-finish) below.

## One way to trace an operation

Declare a span once and call it like a function. The same description can be used by
concurrent requests. It holds no running operation, SDK handle or parent. Even the simplest
span follows this convention.

```kotlin
val purge = Span("purge invitations")

context(_: Tracer)
suspend fun purgeExpired(db: Store, clock: Clock) =
    purge { db.purge(before = clock.now()) }
```

[The application](modules/invitations/src/Main.kt) uses the same fields for the results of two different calls.

```kotlin
private val invitation = Attributes<Invitation>(
    AttributeKey.long("invitation.id").from { it.id.toLong() },
    AttributeKey.long("invitation.expires").from { it.expires.epochSeconds },
)
private val lifetimeSeconds = AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds)
private val createInvitation = Span(
    "create invitation", attributes = lifetimeSeconds, result = invitation,
)
private val findInvitation = Span("find invitation", result = invitation)
private val created = Counter("invitations.created")

context(clock: Clock, _: Tracer, _: Meter)
private fun invitations(db: Store, users: Users, lifetime: Duration): Routes {
    return [
        Api.invite.server(users) { user, invite ->
            createInvitation(lifetime) {
                ensure('@' in invite.email) { Invalid(["not an address"]) }
                db.create(invite.email, by = user.sub, expires = clock.now() + lifetime)
                    .also { created.increment() }
            }
        },
        Api.find.server { id ->
            findInvitation { db.find(id) ?: raise(NotFound("invitation $id")) }
        },
    ]
}
```

Kotlin infers `Span<Duration, Invitation>` for creation and `Span<Unit, Invitation>`
for lookup. Each invocation preserves the block's precise return type. The sampler
sees input fields at [span creation](https://opentelemetry.io/docs/specs/otel/trace/api/#span-creation).
Only successful calls supply result fields. For a lookup that returns a nullable
result, use `Span("lookup", result = invitation.optional())`.

## What a plain span learns from the endpoint

```kotlin
val findInvitation = Span("find invitation")

Api.find.server { id ->
    findInvitation { db.find(id) ?: raise(NotFound("invitation $id")) }
}
```

With the experiment's [OpenTelemetry adapter](modules/http-otel/src/OpenTelemetry.kt), the server already
knows how to classify a rejection. The endpoint supplies its `Raise<ApiError>`.
When that receiver sees a rejection, it looks up the declared case and tells the
active application span before control leaves the block. The endpoint still receives
the original error. The HTTP server span records the actual response separately.

```text
GET /invitations/{id}                 UNSET
  http.response.status_code = 404
  └── find invitation                 UNSET
      api.error.status = "404"
      api.error.reason = "not_found"
```

The [temporary patch](status.patch) makes the existing generated case selector
available without encoding a response. The status mapping alone cannot tell
`Invalid` from any other type that an API might map to 422. The generator also
retains a label for each sealed case. A case can pin its own label. Otherwise the
generator uses a class-level serial name or derives a name such as `invalid_input`
from `InvalidInput`. Only the derived name follows Kotlin refactorings. A single
unnamed status outside a generated sum supplies only the code. These are
application fields. The observer never receives the error payload.

The JVM adapter binds the innermost plain span in the OpenTelemetry context.
The synchronous observer reads it during `raise`, including after dispatcher switches.
An explicit error policy takes precedence. A worker outside a server handler has no
endpoint mapping. A local `recover` supplies its own receiver, so a handled miss stays
invisible to the default. Authentication that fails before the span starts cannot
label that span either. No counter is created automatically.

### When to specify `error`

[DefaultErrorsTest](modules/invitations/test/DefaultErrorsTest.kt) compares a plain lookup with a lookup
whose caller recovers the miss and returns 200. If the miss matters independently
of the endpoint, opt into observing the typed error as it leaves that inner block.

```kotlin
val explicit = Span("lookup", error = apiError.classifyForServer())
val reason = AttributeKey.string("invitation.reason").from<ApiError> {
    when (it) {
        is NotFound -> "missing"
        is Invalid -> "invalid"
        Unauthorized -> "denied"
    }
}
val custom = Span("lookup", error = reason)
val deliver = Span("deliver", error = apiError.classifyForServer().failWhen { it == Status.NotFound })
```

* `apiError.classifyForServer()` selects the declared status and server policy even
  outside a handler. `apiError.reasons()` selects a reason instead. A plain endpoint
  span can receive both automatically when the rejection reaches the endpoint.
* An `Attributes<E>` such as `reason` selects just the requested fields. It leaves
  status unset. For stable labels, map each case to a literal with an exhaustive `when`.
* An `ErrorClassifier<E, K>` also decides which categories count as failures and can
  supply a bounded metric dimension.

The [Arrow adapter](modules/http-app/src/RaiseSpan.kt) uses a fresh `Raise<E>` only for these explicit
forms. It reports an escaping error and raises the same value to the surrounding
receiver. Errors recovered inside the block stay there.

For example, consider an endpoint with a text response. The `recover` outside `read`
provides the receiver to which `read` raises the miss.

```kotlin
val lookup = Endpoint(GET, "lookup", ok(text()), apiError)
val read = Span("read", error = apiError.classifyForServer())

lookup.server {
    recover<ApiError, String>({
        read { raise(NotFound("local")) }
    }) { "fallback" }
}
```

The adapter records `api.error.status = "404"` on `read` before it ends. Its OpenTelemetry
status stays `UNSET` under the server policy. The only response is `200` with body
`fallback`. Moving the recovery inside `read` would make the block return normally.

The declarations support all eight combinations of input, error and result.
A positional `Attributes<A>` selects input. Write `result =` or `error =` to
choose those paths. `Attributes<E>` and classifiers implement a shared
`ErrorFields<E>` interface to keep the Kotlin overloads distinct.

## One classifier for a span and a counter

The application owns the sealed `ApiError`. The library knows `Output<E>` and the
cases declared on that value. Two APIs could map the same error to different statuses.
The [HTTP adapter](modules/http-app/src/HttpErrors.kt) can therefore derive a server policy from either
`apiError` or `Api.find.errors`. The status classifier needs no reflection, class names or error messages.

```kotlin
val lookup = Api.find.errors.classifyForServer()
val required = lookup.failWhen { it == Status.NotFound }

val deliver = Span("deliver invitation", error = required)
val rejected = Counter("delivery.rejections", dimension = required)
```

Kotlin infers `ErrorClassifier<ApiError, Status>` for both policies and
`Counter<ApiError>` for the counter. Only declared statuses supply labels. A small
[patch](status.patch) to the temporary copy of `Output` exposes `statusOf(value)`.
It runs the existing generated case selector without encoding headers or a body.
The adapter uses the declared status as a string called `api.error.status`. The actual
HTTP response may differ, for example if an outer operation recovers the error.

The [application test](modules/invitations/test/InvitationsTest.kt) receives the original typed 404. The
lookup span records both the declared status and case label. The proposed server default
marks 5xx cases as failures. A 4xx leaves status unset. This follows the
[server convention](https://opentelemetry.io/docs/specs/semconv/http/http-spans/)
for the initial policy. An internal operation can add failures independently.
Here `required` also treats 404 as a failure while `lookup` stays unchanged.

### Reusing a declared reason

Use `apiError.reasons()` to reuse all generated labels. [MixedTest](modules/invitations/test/MixedTest.kt)
pins one name locally and shares the classifier between a span and a counter.

```kotlin
val reasons = apiError.reasons("invitation.reason", NotFound::class to "missing")
val read = Span("read", error = reasons)
val misses = Counter("invitation.misses", dimension = reasons)
```

`reasons()` defaults to the key `api.error.reason`. Its categories remain typed
as `Status`, so `failWhen { it == Status.NotFound }` works. Only the exported
label changes. The set of possible values is fixed when the classifier is built.
The compiler rejects unrelated types such as `String::class`. The classifier
rejects duplicate entries and types without a generated case, including the sealed
base itself. It resolves overrides once. Recording uses the generated selector
without serializing an error or inspecting its fields.

For comparison, the [earlier design](invitations.patch) put `reason` on `case`.
The runner now leaves the invitations API unchanged. The experimental generator
still supports an explicit case reason, then a class-level `@SerialName`, then
the Kotlin name converted to snake case. An unnamed standalone case falls back
to the decimal status. Inferred labels can change on a rename.

A separate KSP probe read a source-retained `@ReasonCode` independently of
`@SerialName`, including on a bodyless error. That gives the type a single shared
name. Local overrides let lookup call the same case `missing` and delivery call
it `undeliverable`. They affect only the operations using that classifier.

The [before and after types](modules/invitations/src/ReasonExample.kt) already declare the same
class-level `@SerialName("invitation.missing")`. [ReasonTest](modules/invitations/test/ReasonTest.kt)
checks that the name survives a rename, a property annotation is ignored, and
an explicit case reason wins. No new annotation is required. Names are copied
as declared, so use public, stable values and check for collisions in dashboards.

Kotlin serialization's [serial name](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-core/kotlinx.serialization/-serial-name/)
and a JSON discriminator are different. The generator reads the declaration.
It makes no assumption that a particular codec writes that field. In the
[default JSON mode](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json/kotlinx.serialization.json/-class-discriminator-mode/-p-o-l-y-m-o-r-p-h-i-c/),
serializing the sealed base type includes the tag, whereas serializing the concrete
404 body only writes `{"what":"private"}`. The status already selects the
concrete decoder. The 401 has no body. A custom serializer or a transformed
body may use a different name. See the [encoder source](../../research-frameworks/kotlinx.serialization/formats/json/commonMain/src/kotlinx/serialization/json/internal/Polymorphic.kt)
and [annotation declaration](../../research-frameworks/kotlinx.serialization/core/commonMain/src/kotlinx/serialization/Annotations.kt).

### Mapping to independent domain categories

For a different grouping, declare a finite set and an exhaustive mapping. The optional
`Reason::code` keeps the exported name stable when a Kotlin enum entry changes name.

```kotlin
enum class Reason(val code: String) {
    Missing("missing_invitation"), InvalidAddress("bad_address"), Denied("denied")
}

val reasons = ErrorClassifier.from<ApiError, _>("invitation.reason", Reason::code) {
    when (it) {
        is NotFound -> Reason.Missing
        is Invalid -> Reason.InvalidAddress
        Unauthorized -> Reason.Denied
    }
}

val delivery = reasons.failWhen { it == Reason.Missing }
val deliver = Span("deliver", error = delivery)
val rejected = Counter("delivery.rejections", dimension = delivery)
```

Kotlin's [underscore](https://kotlinlang.org/docs/generics.html#underscore-operator-for-type-arguments)
lets the compiler infer the enum type while the caller specifies the error type.
[`@OverloadResolutionByLambdaReturnType`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin/-overload-resolution-by-lambda-return-type/)
helps choose between overloads. Kotlin 2.5 still rejects a single explicit argument
for a function with two type parameters, as checked in [Wrong.kt](Wrong.kt).

[ErrorClassifier](modules/observability/src/ErrorClassifier.kt) constructs a table of categories at declaration time.
The label function and failure predicate see only a category. Each observation selects one
entry. The enum overload rejects an unconstrained string result at compile time. The
explicit list overload checks membership at runtime. A value outside that list causes a
projection failure. The table bounds the possible labels per declaration, though the
author still chooses the size of the table and whether the labels are safe to export.
Extra fields supplied by `withAttributes` are evaluated only for spans.

[ClassificationTest](modules/invitations/test/ClassificationTest.kt) checks both OpenTelemetry signals. A
failure adds the same `error.type` to each and sets the span status to `ERROR`.
An expected rejection keeps the reason on both and omits `error.type`, following
[Recording errors](https://opentelemetry.io/docs/specs/semconv/general/recording-errors/).
The two calls share a policy. Counting is explicit and each call runs the selector,
so it should be pure. This counter measures rejections only. A total request metric
would also need successful calls. The Micrometer example always uses one reason tag,
keeping the [set of tag keys stable](https://docs.micrometer.io/micrometer/reference/implementations/prometheus.html).

Rust's [tracing](https://docs.rs/tracing-attributes/latest/tracing_attributes/attr.instrument.html)
also lets an operation select the success and error paths of a typed result. Here the
application explicitly selects the fields each path can expose. Unexpected exceptions
set `ERROR` and propagate. Cancellation propagates without setting a failure status.

## Selecting and composing fields

A key is an `Attributes<A>` of one field. `from` teaches a key or group how to read a
different input. In the [portable example](modules/http-app-test/test/AttributeExample.kt) a reminder can carry an
invitation. Only the two fields selected above are eligible to cross that boundary.

```kotlin
data class Reminder(val invitation: Invitation?, val attempt: Int)

val reminder = Attributes<Reminder>(
    invitation.optional().from(Reminder::invitation),
    AttributeKey.long("reminder.attempt").from { it.attempt.toLong() },
)

val sendReminder = Span("send reminder", reminder)
```

A missing invitation still leaves the attempt number. Reading the nested invitation once
feeds every field in the group. The no-op tracer skips both input and result projections.
Keep the functions passed to `from` cheap and free of side effects.

The keys are available without constructing a domain object or running the application.
For example, a test can inspect `sendReminder.attributes.keys.map { it.name to it.type }`.
This lets a team review the selected fields, or check a collection of declarations.
There is no global registry. Kotlin checks input types, nesting, result types, nullability
and the tracer requirement. It cannot decide which fields are sensitive or whether two
string keys overlap.

The [SDK tests](modules/invitations/test/SpanTest.kt) cover two possible collisions. Two groups can write the same
field, and an output can update a field set at the start. The adapter writes in declaration
order and follows [OpenTelemetry overwrite semantics](https://opentelemetry.io/docs/specs/otel/trace/api/#set-attributes).
A sampler can see the earlier value while the exporter gets the later one. A test can
opt into `check(createInvitation.duplicateKeys().isEmpty())` or inspect a group with
`fields.duplicateKeys()`. Both compare names without evaluating projections. A key shared
only by success and error fields is safe because those paths never run together.

## What if telemetry throws after a write?

[CallbackTest](modules/invitations/test/CallbackTest.kt) throws the same kind of exception after a counter
increment in each library. These are direct library calls with a failing callback.
The Java agent and asynchronous exporters have separate execution paths.

| Library | Failing callback | What the caller observed after one increment |
| --- | --- | --- |
| [Micrometer](https://docs.micrometer.io/micrometer/reference/observation/introduction.html) 1.18.1 | `ObservationHandler.onStop` | Original callback exception |
| [OpenTelemetry Java Instrumenter](https://github.com/open-telemetry/opentelemetry-java-instrumentation/blob/main/docs/contributing/using-instrumenter-api.md) 2.34.0 | `AttributesExtractor.onEnd` | Original callback exception |
| Brave 6.1.0 | `SpanHandler.end` | Original result |

The [SDK test](modules/invitations/test/SpanTest.kt) goes further. An H2 insert commits, then reading its result
for telemetry throws. The caller still receives the invitation and a query finds exactly
one row. Propagating the callback failure could lead the caller to retry a completed write.

Following [OpenTelemetry's error handling guidance](https://opentelemetry.io/docs/specs/otel/error-handling/),
the [JVM adapter](modules/http-otel/src/OpenTelemetry.kt) contains ordinary exceptions from attribute projections
and classification. It logs the exception class without the message or the domain object.
Earlier fields remain and the rest of that projection is skipped. Classifying a typed error
and extracting its fields are guarded separately. A broken callback cannot replace the
original typed rejection with an ordinary exception. The guard excludes cancellation,
JVM errors, application code and the SDK's span lifecycle. There is no automatic retry.

[RegressionTest](modules/invitations/test/RegressionTest.kt) injects failures during registration of an
unlabelled Micrometer counter after an H2 insert and during registration of the HTTP
timer. Both callers still receive the successful response. Counter registration and
recording are also guarded in the OpenTelemetry adapter.

## Where the parent comes from

[otel4s](https://typelevel.org/otel4s/instrumentation/tracing.html) exposes `span` and
`rootSpan`, with links on its builder. [Go](https://pkg.go.dev/go.opentelemetry.io/otel/trace#WithNewRoot)
has separate start options for roots and links. The prototype keeps these choices independent.

```kotlin
val inspect = Span("inspect")
val batch = Span("batch")

context(_: Tracer)
suspend fun process(a: SpanLink, b: SpanLink) {
    inspect(links = [a]) { /* keep the caller as parent */ }
    batch(links = [a, b], parent = SpanParent.Root) { /* start a separate trace */ }
}
```

Capture an in-process link with `currentSpanLink()` while the source is current. The JVM
adapter stores its immutable span context. A link can outlive a closed span. It does not
carry baggage or retain the job. The adapter skips empty and foreign backend links.
`SpanParent.Root` starts with a clean OpenTelemetry context, including empty baggage,
and restores the previous context on exit. That is a prototype choice.

At request time the HTTP observer extracts the remote parent, starts a server span and enters
its context. Each ordinary span reads the current parent in the **calling coroutine**.
This follows [otel4s parent selection](https://typelevel.org/otel4s/explanations/choosing-parent-spans-and-tracing-scopes.html).
The [JVM adapter](modules/http-otel/src/OpenTelemetry.kt) binds the full OpenTelemetry context with the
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

[TraceTest](modules/invitations/test/TraceTest.kt) sends two different trace headers through **one** route. The first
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
val handler = Span("handler")
val requestJob = Span("request job")

context(_: Tracer)
suspend fun handle() = handler {
    coroutineScope {
        launch { requestJob { /* ... */ } }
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

[Checks](modules/http-app/src/Health.kt) describe a feature's ability to serve. Constructing one does no work.
Mounting `health` binds them to the application. The [host](modules/http-app/src/Lifecycle.kt)
sets the serving flag after binding and clears it before draining.
A missing mount exposes no routes. The prototype rejects duplicate names, the reserved key
`serving` and a second mount at setup time. It exposes names and booleans on the application's
port. Consider status-only responses for a public listener.

A cheap check runs on request. The optional interval borrows [Cohort's](https://github.com/sksamuel/cohort)
idea of scheduled checks. One server job samples immediately, then waits the interval after
each result. The first result must succeed. Failure, timeout, a stopped worker or a previous
success older than the interval plus timeout all mean unready. The freshness deadline uses
monotonic time. The probe timeout cannot interrupt arbitrary blocking code, so configure
driver timeouts as well. A database outage leaves liveness up.

[HealthTest](modules/invitations/test/HealthTest.kt) covers initial state, sharing, transitions, timeout, failed checks,
duplicate keys and shutdown. A timeout inside a probe fails one sample. A cancelled
request cancels its pending check. The tests advance the scheduler for retries and
block a thread for the overdue result case. They do not advance the monotonic clock.

## What a test can supply

`app(settings, sdk, JdbcTelemetry.create(sdk)).test(clock = clock, upstream = issuer) { ... }` has two calls. The first
is an ordinary application function. Its author declares its dependencies and
decides how to open Hikari and create the store. The second runs the result and supplies only
the host capabilities it knows. The clock is a `Clock`, and the handler backs the outbound
`HttpClient`. The client in the assertion block calls the application. No database or service
lookup happens in the test runner.

There are three levels of [HTTP tests](modules/http-app-test/src/RouteTesting.kt). A single `Route` still goes through
the router and codecs. `Routes` adds composition and dispatch. An `Application` also runs startup,
background jobs, HTTP observation and shutdown. Tests of prebuilt routes see the dependencies
captured when those routes were built.

### A trace on failure

[The test recorder](modules/http-app-test/src/TestTrace.kt) is local to each `.test` call. No SDK, collector or
global installation is required. An explicitly supplied backend continues to work.
For example, [this test](modules/invitations/test/ApplicationTraceTest.kt) calls an upstream route inside
`read`, recovers a missing invitation and then deliberately fails a check.

```text
HTTP test trace
  #1 SERVER GET /lookup → 200
  #2 SPAN read → typed error [parent #1]
  #3 CLIENT GET /invitations/{id} → 404 [parent #2]
```

Here the upstream really returned 404. Even for a fake upstream, a client call has
its own exchange. Its rejection cannot label the calling server's response.
The recorder does not run custom attribute projections or classifiers to explain
an explicit span. It records that a typed error escaped. The server exchange can
also report a generated case label when a rejection reaches its endpoint.

The recorder attaches the last 32 operations in start order as a suppressed assertion
on the failure. A runner can collapse suppressed exceptions. Success and cancellation
produce no report. Use stable, non-sensitive span names and route templates. The recorder
omits path arguments, query values, headers, bodies, attributes and exception messages.
The original assertion and any configured exporters have their own content.

For a deployed server, use the same check with `client.test { ... }` on an existing
`HttpClient`. This sees only the client side. The [portable tests](modules/http-app-test/test/TestTraceTest.kt)
exercise that boundary in memory. A JVM test also calls a Netty server over loopback.
Seeing spans inside a different process would require a separate correlation mechanism.

### A trace as a test value

Use `record` for assertions after the check. It uses the same host as `test`, which
still returns `Unit` for existing test runners.

```kotlin
val trace = app.record(upstream = remote) {
    assertEquals("fallback", either { lookup() }.getOrNull())
}
val request = trace.server(lookup).single()
val work = trace.spans(read).single()
val call = trace.client(Api.find).single()

assertEquals(Status.Ok, request.status)
assertEquals(request.id, work.parent)
assertTrue(work.raised(NotFound::class))
assertEquals(work.id, call.parent)
assertEquals(Status.NotFound, call.status)
```

The [snapshot](modules/http-app-test/src/RecordedTrace.kt) matches the actual endpoint and span descriptions.
Two declarations named `read` remain distinct. An explicit `FallibleSpan` reports its
error type as a class token. The check compares exact classes, and the compiler
checks the argument against the error domain. A plain span has no typed error
receiver. A locally recovered error that never leaves the block remains invisible.

The same business miss has three useful representations in [MixedTest](modules/invitations/test/MixedTest.kt).
Tests refer to `NotFound::class`, the application span and counter use the explicit
label `missing`, and the HTTP client receives 404. The label survives a rename of the
Kotlin type. Only the server's final response is 200.

`record` retains all steps and their descriptions for the duration of the snapshot.
Use it for finite scenarios. Automatic diagnostics still show only the last 32 steps.
The IDs are local to the test. The snapshot describes work the test host observed,
independently of sampling, export or the backend's choice of names. The mixed test
checks the actual exported spans and scraped metrics separately.

### Failures during shutdown

A supervised `launch { error("worker") }` followed by `join()` logged an exception and left
Jupiter green. [Application.test](modules/http-app-test/src/ApplicationTesting.kt) collects uncaught failures in the
test host and throws after cleanup. If the test already failed, the worker failures are
suppressed on the primary failure. A custom exception handler can take over, and an `async`
failure still needs `await()`.

* [JUnit Jupiter](https://docs.junit.org/6.1.0/writing-tests/test-classes-and-methods.html)
  supports suspending methods. The JVM tests use Jupiter 6.1, Kotlin reflection and real time.
  A suspending test body such as a [Kotest test](https://kotest.io/docs/framework/concurrency6.html)
  can call the same suspending `route.test { ... }` directly. Kotest was not run here.
* [Common tests](modules/http-app-test/test/RouteTest.kt) return the `TestResult` of `runHttpTest`, a thin wrapper over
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
uses low-cardinality values for metric tags. This experiment accepts an enum dimension or a classifier.
The ordinary enum counter above rejects a string. Its enum name is the exported value, so renaming it
changes the series. Names of counters and dimensions are still strings. A trace can carry
a wider range of values using [typed keys](modules/observability/src/Instruments.kt). Only strings and longs have keys.

[MetricsTest](modules/invitations/test/MetricsTest.kt) sends the same three increments through both implementations.
In the mixed case Micrometer gets the application counter and OpenTelemetry gets the span.
[MixedTest](modules/invitations/test/MixedTest.kt) also checks HTTP tracing, propagation and automatic HTTP metrics.

The runner builds [Instruments.kt](modules/observability/src/Instruments.kt) and [ErrorClassifier.kt](modules/observability/src/ErrorClassifier.kt)
as a [separate KMP library](modules/observability/module.yaml)
with only the standard library. The [counter](modules/http-app-test/test/CounterExample.kt) and [attribute](modules/http-app-test/test/AttributeExample.kt)
examples execute on JVM, macOS Arm64, Wasm/JS and Wasm/WASI with recording backends. Only the JVM has a real SDK adapter.
The demonstration keeps counter descriptions stable and caches the OpenTelemetry handles
per meter by description identity. Building a new description on every request would grow
that cache indefinitely. A production adapter needs registration or bounded caching.

The [OpenTelemetry Kotlin targets](https://github.com/open-telemetry/opentelemetry-kotlin#supported-targets)
include JS and Linux, with macOS and both Wasm targets still absent. The
[contributor guide](https://github.com/open-telemetry/opentelemetry-kotlin/blob/main/CONTRIBUTING.md#adding-a-new-target)
asks for a target-specific discussion, shared tests, CI and an example.

## When does an exchange finish?

[UploadTest](modules/invitations/test/UploadTest.kt) reproduces a limitation of the app-stack middleware with a fake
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
and attribute examples. That baseline lacks the HTTP observation hooks and skips the recorder.
The second builds a temporary project from this directory and the repository's library
modules. The [runner](host.py) copies the module directories intact. The [consumer](modules/invitations/module.yaml)
compiles against their public APIs. The runner tests the lifecycle, ticket races and failure diagnostics
on JVM, Wasm/JS and macOS. It runs the ticket scenario on Netty, Node and Fetch,
runs the Jupiter tests, rejects invalid settings, starts Netty, probes
readiness, requests a missing invitation, sends SIGTERM and checks the shutdown order. It also
starts the managed launcher, reads its scrape endpoint, verifies that the registry closes
once and checks [31 rejected expressions](Wrong.kt). The third adds two agent runs with local JSON
export. Use `--keep <new-directory>` to inspect the project.
