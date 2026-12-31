# The stack of an application: edge, settings, resources, telemetry

A prototype for review, of 2026-12-24. It follows [the sketch of the edge](../app-edge/README.md) of 2026-12-21, and it is
about issues [30](../../issues/30-server-app.md) to [34](../../issues/34-server-distributions.md): what a server
application looks like from one endpoint to several features, and how health, metrics and tracing fit into it.

No module in the main build uses this code, and nothing in `http/src` changed. The prototype needs a change to
`http` and to `http-netty`, which is kept here as [a patch](library.patch). Nothing of it is decided, except what
[What Simon said](#1-what-simon-said) lists. This file holds all of it: what was built, what ran, what two independent
reviews found, and what is open.

1. [What Simon said](#1-what-simon-said)
2. [Run it](#2-run-it)
3. [The first sketch: paths as objects, and the block of the input](#3-the-first-sketch-paths-as-objects-and-the-block-of-the-input)
4. [Three applications](#4-three-applications)
5. [The edge](#5-the-edge)
6. [Telemetry](#6-telemetry)
7. [What other libraries do](#7-what-other-libraries-do)
8. [The three rounds](#8-the-three-rounds)
9. [The two reviews](#9-the-two-reviews)
10. [What ran, and what did not](#10-what-ran-and-what-did-not)
11. [From simple to complex: what writing them showed](#11-from-simple-to-complex-what-writing-them-showed)
12. [Open decisions](#12-open-decisions)
13. [Whose is what](#13-whose-is-what)
14. [What it does not settle](#14-what-it-does-not-settle)

## 1. What Simon said

His words, in the order of the day. Everything else in this file is a proposal.

**The sketch that started it.**

```kotlin
fun main() = application { /* suspend ApplicationScope.() -> Unit */
    val x = install({ }) { }
    serve(nettyServer(..), routes(x))
}

interface ApplicationScope  : ResourceScope, CoroutineScope

Or maybe:

fun main() = serverApp(netty(…)) {

}
```

> My idea is that it seems every server has a HttpClient on the same dependency, which means we can bring out of the box
> for the server and automatically use it for JWT, OAuth, etc. Maybe similarly it can have a Clock which you can override,
> and we can inject into "server components",
>
> The CoroutineScope can be a special scope, Supervisor but also it only cancels at the same time as the server before
> the dependency graph such that we guarantee graceful shutdown for the coroutines & the server.
>
> It needs to tie in well with configuration, which I'm still unsure about how we can make it work, and dependencies are
> also 1st class citizens similar to how other "battery included" frameworks but with a functional approach.
>
> I'm still thinking how tracing, metrics, "health", actuator fit in here.

The scope that is built in turns his word of 2026-12-21 around: "baking it into serverApp gives it a specific spot in the
resources allowing it to outlive dependencies". His new condition, that it is cancelled with the server and before the
resources, answers that objection, and [section 5](#the-end-of-an-application) builds it.

**After the first answer.** "No, we're not done prototyping. What does an app look like now? Something meaningful with
like hikari"

**After the application on Hikari.** "I kind of like this but we should think about deep integration with most popular
technologies and frameworks (can be JvM only). What about metrics and tracing? Can we have a base abstraction in core with
implementations that can be enabled ad-hoc. I.e. NoOp tracing abstraction with optional OpenTel integration, similar with
Micrometer? Can you compare with http4s (ecosystem), zio-http ecosystem, EffectTS http equivalents?"

**After the telemetry prototype**, to four choices that I had listed as mine:

| My choice | His answer | What it means here |
|---|---|---|
| How much core owns. "The alternative is Effect's way." | "What is "effect's" way?" | Undecided. A library's name explained nothing: [section 7](#what-effect-does) says it in code. |
| Telemetry is switched on in the block of `serverApp`, and not by an argument of the launcher. | "I prefer in the block" | **Decided.** |
| "Plain Micrometer timers, not its Observation API." | "Unclear? They are not interchangeable" | He is right, and the question was put wrongly: [timers and observations](#micrometer-a-timer-or-an-observation). Undecided. |
| The names `Telemetry`, `observed`, `onEnd`. | "Naming sounds fine" | No objection. It is no review of each name, and `onEnd` is gone since. |

And: "Can you get an independent review from another fable and opus subagents?", which is [section 9](#9-the-two-reviews),
and "I think we need to think a bit more on UX/DX of the entire stack that is flexible enough for simple apps to more
complex ones.", which is [section 11](#11-from-simple-to-complex-what-writing-them-showed).

## 2. Run it

From the root, with Python 3, `patch`, `lsof` and the project's Kotlin toolchain. It took 72 seconds here, with the libraries downloaded and the caches of the toolchain warm.

```sh
python3 experiments/app-stack/run.py                 # the tests, the cost, and two programs on Netty
python3 experiments/app-stack/run.py --keep <dir>    # the same, and the project stays in <dir> to be read and run
python3 experiments/app-stack/run.py --agent <jar>   # and the invitations under OpenTelemetry's Java agent 2.34.0
```

[The runner](run.py) makes a Kotlin project of copies of `http`, `http-netty`, `http-jwt`, `http-ksp`, `kmp-jwt` and two
modules of `kmp-config`, applies [the patch](library.patch) to the copies, and adds [the prototype](project). Then it
builds `http` for the JVM, Wasm and macOS, runs the tests of `http` on the JVM and of the two applications, measures what
a telemetry costs, starts `hello` and `complex` on Netty, calls them and sends them `SIGTERM`.

The patch was made on commit `c6af7a6`. When `http/src` has changed since, it may not apply, and the runner says so.

| In this folder | What it is |
|---|---|
| [`project/http/src/Telemetry.kt`](project/http/src/Telemetry.kt) | What would be in `http`: 161 lines of common code. |
| [`library.patch`](library.patch) | What changes in `http` (the client tells which endpoint a call is of, a route tells that it took a request) and in `http-netty` (3 lines). |
| [`project/edge/src/App.kt`](project/edge/src/App.kt) | The edge: `ApplicationScope`, `serverApp`, `testApp`, `observed`. 319 lines, JVM. |
| [`project/http-otel/src/Otel.kt`](project/http-otel/src/Otel.kt) | `OpenTelemetry.telemetry()`, on OpenTelemetry's `Instrumenter`. |
| [`project/http-micrometer/src`](project/http-micrometer/src) | `MeterRegistry.telemetry()` and `ObservationRegistry.telemetry()`. |
| [`project/hello`](project/hello/src/Main.kt), [`project/invitations`](project/invitations/src/Main.kt), [`project/complex`](project/complex/src/Main.kt) | The three applications, and the tests of the last two. |
| [`project/cost`](project/cost/src/Main.kt) | A loop that measures what being told costs. |
| [`reviews/opus.md`](reviews/opus.md), [`reviews/fable.md`](reviews/fable.md) | The two reviews, as their authors wrote them. They are of round one, and their paths are of a scratch folder that is gone. |

Versions: Kotlin 2.5.0, Arrow 2.3.0, SuspendApp 2.3.0, OpenTelemetry 1.68.0 with its instrumentation API 2.34.0,
Micrometer 1.18.1, Micrometer Tracing 1.8.1, HikariCP 7.0.2, H2 2.3.232.

## 3. The first sketch: paths as objects, and the block of the input

His message began with the shape of an endpoint. It is another subject than the application, and it is written down here
because the probes are gone.

```kotlin
object Api : Path({ "api" }) { // Can a Path<...> generic parameter be inferred like this in Kotlin?
    object V1 : Path(Api, { "v1" }) { // /api/v1
        object User : Path(V1, { "user" / int("id") }) {
            val put by put { id: Int ->
                UpdateUser(id, header.string("X-Request-Id"), query.boolean("details"), body.json())
            }
        }
    }
}
```

**No: Kotlin does not infer the type argument of a supertype.** Compiled on 2.5.0:

```kotlin
class Segments<T>
fun word(text: String): Segments<Unit> = Segments()
open class Path<T>(val segments: () -> Segments<T>)

object Api : Path({ word("api") })     // ERROR: One type argument expected for 'class Path<T> : Any'.
```

- So it is `object User : Path<Int>(V1, { "user" / int("id") })`. Without the captures in the type of `Path`, `put { id: Int -> }`
  is checked against the path when the object is made, at run time.
- A nested object is made when it is first named. So `Api` cannot list its endpoints for `routes(Api)` or for OpenAPI: in
  the probe `Api` had 0 children until `Api.V1.User` was named.

**The block of the input.** What decides it is whether `header.string("X-Request-Id")` is a `String` or a part.

- A `String`: the block runs for each request. Nothing says that `requestId` goes back into `X-Request-Id`, so there is no
  client and no OpenAPI from it.
- A part: the block runs once, when the endpoint is made, and the serializer is found once. That is today's design, and his
  line is today's without `Parts.`.

His literal `UpdateUser(id, header.string(…), query.boolean(…), body.json())` compiles when the processor writes a function
with the name of the class that takes parts. Named arguments in any order compile too. The cost is what the compiler says
of two arguments that are swapped:

| Call | Message |
|---|---|
| `UpdateUser(id, boolean("details"), string("X-Request-Id"), json())` | `Cannot infer type for type parameter 'T'`, at `json()` |
| `Parts.UpdateUser(…)`, the same arguments | `Argument type mismatch: actual type is 'Part<Boolean>', but 'Part<String>' was expected`, at the argument |

Lowercase `header`, `query` and `body` are possible as members of the receiver of the block. The capitals of today were my
choice, and not his.

## 4. Three applications

All three compile against the real `http`, `http-netty`, `http-jwt` and `kmp-config`, and they run. Only what is under
them, in [`edge`](project/edge/src/App.kt), is prototype.

### One endpoint

[`hello/src/Main.kt`](project/hello/src/Main.kt): two lines and eight imports.

```kotlin
val hello = Endpoint(GET, "hello", ok(text()))

fun main() = serverApp(netty()) { routes(hello.server { "Hello" }) }
```

It reads `PORT`, with 8080 when there is none, answers `GET /hello`, and ends in order on `SIGTERM`. `/health/ready` is 404:
an application mounts `health` itself.

### Settings, a pool, tokens, a job, telemetry

[`invitations/src/Main.kt`](project/invitations/src/Main.kt). The settings are a value, described once:

```kotlin
data class Database(val url: String, val user: String, val password: Secret, val connections: Int)
data class Tokens(val issuer: String, val audience: String)
data class Settings(val database: Database, val tokens: Tokens, val lifetime: Duration, val purge: Duration)

val settings = config(
    config(
        string("URL").described("JDBC URL").required(),
        string("USER").required(),
        secret("PASSWORD").required(),
        int("CONNECTIONS").validate("at least 1") { it > 0 }.default(10),
        ::Database,
    ).prefixed("DATABASE"),
    config(string("ISSUER").required(), string("AUDIENCE").required(), ::Tokens).prefixed("TOKENS"),
    duration("INVITATION_LIFETIME").default(7.days),
    duration("PURGE_EVERY").default(1.hours),
    ::Settings,
)
```

A resource is a function with `ResourceScope` in its context:

```kotlin
context(_: ResourceScope)
suspend fun hikari(database: Database, configure: HikariConfig.() -> Unit = {}): HikariDataSource = autoCloseable {
    HikariDataSource(HikariConfig().apply {
        jdbcUrl = database.url
        username = database.user
        password = database.password.reveal()
        maximumPoolSize = database.connections
        configure()
    })
}
```

The application names no OpenTelemetry, no Micrometer and no Hikari. It is given a pool, and it tells the telemetry in its
context of its own work:

```kotlin
context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.invitations(config: Settings, pool: DataSource): List<Route> {
    val store = Store(pool).apply { migrate() }
    ready("database") { pool.query { it.isValid(1) } }

    // A job of the application. It is cancelled when the server has stopped, and the pool is closed when it has ended.
    launch {
        while (true) {
            delay(config.purge)
            span("purge invitations") { store.purge(before = now()) }
        }
    }

    // The keys of the issuer are read with the client of the application, and a token expires by its clock.
    val tokens = Jwt.verifier<Access>(config.tokens.issuer, config.tokens.audience, type = "at+jwt")
    val users = Authentication(bearer) { token -> withError({ _: JwtProblem -> Unauthorized }) { tokens.verify(token) } }

    return [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address: ${invite.email}"]) }
            store.create(invite.email, by = user.sub, expires = now() + config.lifetime)
        },
        Api.find.server { id -> store.find(id) ?: raise(NotFound("invitation $id")) },
    ]
}
```

`main` is where the technologies are named, and nowhere else. Without the lines that name them the application is the
same, and tells nobody. Two switches that are only for the prototype are left out here.

```kotlin
fun main(args: Array<String>) = serverApp(netty(), settings, args) { config ->
    val otel = openTelemetry()                     // made first, so closed last: what the shutdown did is still sent
    val meters = prometheus()
    // Hikari reports to Micrometer by itself, and OpenTelemetry has its own DataSource for the statements of JDBC.
    val pool = JdbcTelemetry.create(otel).wrap(hikari(config.database) { metricRegistry = meters })

    observed(otel.telemetry() + meters.telemetry()) {
        routes(invitations(config, pool) + health + meters.route())
    }
}
```

`Store` is plain JDBC over one function, because JDBC blocks:

```kotlin
suspend fun <A> DataSource.query(block: (Connection) -> A): A = withContext(Dispatchers.IO) { connection.use(block) }
```

What it did:

- **Without settings** the five missing keys are said together, and the process ends with 78 before the pool or a port is opened.
- **Running, on H2:** `GET /health/ready` answers `{"serving":true,"database":true}`, `GET /invitations/1` answers 404 with
  `{"what":"invitation 1"}`, and a `POST` without a token answers 401 with `WWW-Authenticate: Bearer`.
- **After `SIGTERM`:** the server stops, the jobs end, Hikari shuts down, the SDK of OpenTelemetry is closed. The process ends with 143.

Its test has no engine. The issuer is a handler in memory, and the test moves the clock. It was written before `testApp`,
on `applicationScope`:

```kotlin
applicationScope {
    // The application of `main`, given an issuer in memory as its client, a clock that the test moves, and nobody to tell.
    val api = context(HttpClient(issuer), clock, Telemetry.None) { HttpClient(routes(invitations(config, hikari(config.database)))) }

    context(api.with(bearer) { token }) {
        val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!

        // A bit more than an hour later the job has purged it. This `delay` is the virtual time of the test, as the job's is.
        clock.at += 61.minutes
        delay(1.minutes)
        eventually { assertEquals(NotFound("invitation ${made.id}"), either { Api.find(made.id) }.leftOrNull()) }

        // The token was for two hours, and it ends by the same clock.
        clock.at += 1.hours
        assertEquals(Unauthorized, either { Api.invite(Invite("barbara@example.com")) }.leftOrNull())
    }
}
```

### Two features, a second service, a second port

[`complex/src/Main.kt`](project/complex/src/Main.kt), ported from the application that the Opus reviewer wrote to find where
the edge breaks. Four groups of settings, Hikari, a cache and a broker, the directory of another team that is called with
OAuth client credentials, two features with their own routes, jobs and checks, and the probes on a port of their own.

A feature is a function from what it needs to its routes. It names the contexts that it uses, and no more:

```kotlin
context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.invitations(s: InvitationSettings, pool: DataSource, person: suspend (String) -> Person, broker: Broker): List<Route> {
    ready("database") { withContext(Dispatchers.IO) { pool.connection.use { it.isValid(1) } } }
    launch { while (true) { delay(s.purge); span("purge") { now() } } }
    return [InvitationsApi.find.server { id: Int -> val p = person("u$id"); broker.publish("invited", p.id); Invited(id, "x@example.com", p.name) }]
}

context(_: Telemetry)
suspend fun ApplicationScope.notifications(s: NotificationSettings, broker: Broker, cache: Cache): List<Route> {
    ready("broker") { true }
    launch { broker.subscribe("invited").collect { m -> span("notify") { cache.put("last", m, s.cacheTtl) } } }
    return [NotificationsApi.last.server { cache.get("last") ?: "none" }]
}
```

A second service is a second function. The library binds an endpoint to a client already, so a feature is given the call,
and the client in the context stays the one that reaches everything:

```kotlin
context(http: HttpClient, clock: Clock)
fun directory(s: DirectorySettings): suspend (String) -> Person {
    val issue = DirectoryApi.token.client(http.at(s.tokenUrl))
    val lock = Mutex()
    var cached: Pair<String, Instant>? = null
    suspend fun token(): String = lock.withLock {
        cached?.takeIf { it.second > clock.now() }?.first
            ?: issue(TokenRequest("client_credentials", s.clientId, s.secret.reveal())).let { answer ->
                answer.access_token.also { cached = it to clock.now() + (answer.expires_in - 30).seconds }
            }
    }
    val person = DirectoryApi.person.client(http.at(s.url)) { token() }
    // A secured endpoint without errors is still a function in `Raise<Nothing>`: the overload that a plain endpoint has is missing.
    return { id -> recover({ person(id) }) { it } }
}
```

The application without its technology is what `main` serves and what a test calls:

```kotlin
context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.features(config: Settings, pool: DataSource, cache: Cache, broker: Broker): List<Route> =
    invitations(config.features.invitations, pool, directory(config.directory), broker) +
        notifications(config.features.notifications, broker, cache)

fun main(args: Array<String>) = serverApp(netty(), settings, args) { config ->
    val meters = prometheus()
    // On a port of its own, and outside of `observed`: nobody wants a trace of a probe.
    serve(routes(health + metrics.server { meters.scrape() }), config.admin)
    observed(meters.telemetry()) {
        routes(features(config, hikari(config.database), memoryCache(), broker(config.features.notifications.broker)))
    }
}
```

Its test replaces what is outside of the process, and nothing else: one handler answers for the issuer and for the
directory, the clock is fixed, the pool is Hikari on H2.

```kotlin
testApp(
    upstream,
    clock = Fixed(Instant.parse("2026-12-24T12:00:00Z")),
    app = { routes(features(config, hikari(config.database), memoryCache(), broker("mem://")) + health) },
) {
    assertEquals("Ada", InvitationsApi.find(7).by)
}
```

Run on Netty: the admin port answers `/health/ready` with `{"serving":true,"database":true,"broker":true}` and serves
`/metrics`, the port of the API answers 404 for `/health/ready`, and the requests of the admin port are in no meter.

## 5. The edge

[`edge/src/App.kt`](project/edge/src/App.kt). In a library, `netty()` would be in `http-netty` and `Engine` in `http`.

### The scope

```kotlin
interface ApplicationScope : ResourceScope, CoroutineScope {
    /** Starts a server. What [server] installs is the first to be released when the application ends. */
    suspend fun <A> serve(server: suspend context(ResourceScope) () -> A): A

    /** A check that the application can serve. It has [limit] to answer, also when it blocks a thread, and the checks are asked at the same time. */
    fun ready(name: String, limit: Duration = 2.seconds, check: suspend () -> Boolean)

    /** `GET /health/live` and `GET /health/ready`, for the application to mount where it wants them. */
    val health: List<Route>
}

/** One more server of the engine of the application, on a port of its own. */
context(engine: Engine, clock: Clock)
suspend fun ApplicationScope.serve(handler: HttpHandler, port: Port): Server

suspend fun <A> applicationScope(drain: Duration = Duration.ZERO, said: (String) -> Unit = {}, block: suspend ApplicationScope.() -> A): A
```

- `install`, `autoCloseable` and every function with `ResourceScope` in its context work in it, and `launch` starts a job of the application.
- `ready(name) { }` is next to the resource that it asks. `/health/ready` answers 200 with one entry for each check and one for
  `serving`, and 503 with the same body when one of them is false.
- `serving` is false until the launcher says that the main server listens, and false again when the application ends.
- The interface needs `@OptIn(AutoCloseImplementation::class)`, and `serve` holds the release of a server with Arrow's
  delicate `Resource.allocate()`.

### The end of an application

It ends in the order of who needs whom: the servers stop, then the jobs are cancelled and waited for, then the resources
are released, the last one first. So a request can wait for a job, and a job can use any resource, to their end.
Here without the lines that say what happens:

```kotlin
): A = resourceScope {
    // No parent: what ends the caller does not end the jobs. They end below, in their place.
    val jobs = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob() + CoroutineName("application"))
    val app = Application(this, jobs, said)
    var exit: ExitCase = ExitCase.Completed
    try {
        app.block()
    } catch (e: Throwable) {
        exit = ExitCase.ExitCase(e)
        throw e
    } finally {
        withContext(NonCancellable) {
            // An application that never listened has nobody to wait for: a start that fails ends at once.
            val served = app.listening
            app.draining = true
            try {
                if (served && drain > Duration.ZERO) delay(drain)
                // Every server is stopped, whatever the stop of another did.
                var failed: Throwable? = null
                for (stop in app.servers.asReversed()) {
                    try { stop(exit) } catch (e: Throwable) { failed?.addSuppressed(e) ?: run { failed = e } }
                }
                failed?.let { throw it }
            } finally {
                // Whatever a stop did, no job is left when the first resource is released.
                jobs.coroutineContext.job.cancelAndJoin()
            }
        }
    }
}   // and then `resourceScope` releases the rest
```

- **The order is mine in one point.** He wrote that the scope "only cancels at the same time as the server". I stop the
  servers first and cancel the jobs after, because a request in flight may wait for a job.
- **A job that fails stops nothing else.** It leaves one line on stderr, and readiness stays as it was: an open question.
- **Three durations.** `drain` is how long the application still serves after it has said that it is not ready, `grace` is
  the engine's, for requests in flight, and `budget` is all that the application has to end: `SuspendApp(timeout = budget)`.
  The budget compiles, and nothing here exercises it.

### A server as a program

```kotlin
interface Engine {
    context(_: ResourceScope) suspend fun server(handler: HttpHandler, port: Port, clock: Clock): Server
    context(_: ResourceScope) suspend fun client(): HttpClient
}

fun netty(grace: Duration = 5.seconds): Engine

fun <S> serverApp(
    engine: Engine,
    settings: Config<S>,
    args: Array<String> = [],
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    budget: Duration = 30.seconds,
    block: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(S) -> HttpHandler,
)

/** For an application that has no settings of its own. `PORT` is still read. */
fun serverApp(engine: Engine, args: Array<String> = [], …, block: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.() -> HttpHandler)
```

What the launcher does, in this order:

1. It reads the settings, the application's and its own `PORT` together, from the arguments over the environment. With a
   problem it says all of them and ends with 78. Nothing is open yet.
2. It makes the client of the engine, and runs the block with the engine, the client, the clock and `Telemetry.None` in its context.
3. It serves what the block answered, says that the application listens, and waits for the signal.

A `Config<A>` is a value that can be read before anything is loaded, which is why it is an argument of the launcher and no
line in the block.

### What a part of an application asks for: contexts

The client and the clock are contexts of the block, and not members of the scope. A component asks for what it uses:

```kotlin
context(clock: Clock) fun now(): Instant
fun HttpClient.at(origin: String): HttpClient          // every request that it is given goes there
context(http: HttpClient, clock: Clock)
inline fun <reified C> Jwt.verifier(issuer: String, audience: String, type: String? = null): JwtVerifier<C>
```

So `http-jwt` does not depend on an application, and a test gives another client and another clock without the component
knowing. Two limits:

- Only a launcher that knows the engine can make the client, which is an argument for `serverApp(netty(…)) { }`.
- `at` takes an origin, so `Jwt.verifier` throws for an issuer whose URL has a path, as Keycloak's has.

### An application in a test

```kotlin
suspend fun <A> testApp(
    upstream: HttpHandler = { Response(Status.NotFound) },
    clock: Clock = Clock.System,
    app: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.() -> HttpHandler,
    test: suspend context(HttpClient) ApplicationScope.() -> A,
): A
```

No engine and no port. `app` is made as `serverApp` makes it, with a client that reaches `upstream` and nothing else, and
`test` has a client for what `app` answered in its context, so it calls endpoints: `InvitationsApi.find(7)`.

### Who is told

```kotlin
context(http: HttpClient)
suspend fun observed(telemetry: Telemetry, block: suspend context(HttpClient, Telemetry) () -> HttpHandler): HttpHandler =
    context(http.with(telemetry), telemetry) { block() }.with(telemetry)
```

One line says it for the three things: the handler that the block answers, the client in the context of the block, and
`span("…") { }` in it. What is outside of the block is told to nobody, which is how the probes on the admin port stay out.
The cost is that a component that is made outside of the block is not observed, and no type says so.

## 6. Telemetry

### What `http` owns

Not a tracer and not a meter. `http` owns the one thing that only it knows: an exchange together with its endpoint, and when
that exchange begins and ends. [`http/src/Telemetry.kt`](project/http/src/Telemetry.kt), for the JVM, Wasm and macOS:

```kotlin
interface Telemetry {
    /** A request that a server is given, before anybody knows its route. `null`: nothing is to be told of it. */
    suspend fun server(request: Request): Exchange? = null

    /** A call of a client. [operation] is the endpoint that is called, and `null` for a request that was made by hand. */
    suspend fun client(operation: Operation?, request: Request): Exchange? = null

    /** [block] as a piece of work of the application with a name. */
    suspend fun <A> span(name: String, block: suspend () -> A): A = block()

    interface Exchange {
        /** In which the handler runs, and the producer of the stream of the response: a span that is the current one, for one. */
        val context: CoroutineContext get() = EmptyCoroutineContext

        /** The request as it goes on. A client's telemetry writes the headers of its trace here. */
        fun request(request: Request): Request = request

        /** A route took the request, and its handler runs next. Never for a call of a client, nor for a request that no route takes. */
        fun routed(operation: Operation) {}

        /** Once, when the exchange is over: when the body of [response] is, and not when its headers are known. */
        fun end(response: Response?, failure: Throwable?)
    }

    companion object None : Telemetry
}

operator fun Telemetry.plus(inner: Telemetry): Telemetry        // both are told
context(telemetry: Telemetry) suspend fun <A> span(name: String, block: suspend () -> A): A
fun HttpHandler.with(telemetry: Telemetry): HttpHandler         // around the middleware: routes(…).with(cors).with(telemetry)
fun HttpClient.with(telemetry: Telemetry): HttpClient
```

With `None`, `with` gives back the handler and the client that it was given: off costs nothing.

### The life of an exchange, written once

A telemetry says what it wants to know, and `http` says when. A backend has no `try`, wraps no stream, and cannot tell an
exchange twice.

```kotlin
internal suspend fun Telemetry.Exchange.around(request: Request, server: Boolean, whenOver: (suspend (() -> Unit) -> Unit)?, next: HttpHandler): Response {
    val heard = this
    val told = AtomicBoolean(false)
    fun end(response: Response?, failure: Throwable?) {
        if (told.compareAndSet(false, true)) heard.end(response, failure)
    }
    // Whose cancellation is the failure of the exchange: this coroutine's. A reader that left, or a stream that was discarded, is cancelled as well, and failed nothing.
    val exchange = currentCoroutineContext()[Job]
    val context = context
    // A call of a client is an exchange of its own: nobody is told a route for it.
    val within = if (server) context + Routed(heard::routed) else context
    val response = try {
        if (within === EmptyCoroutineContext) next(request(request)) else withContext(within) { next(request(request)) }
    } catch (e: Throwable) {
        val cancelled = e is CancellationException && exchange?.isActive == false
        // An engine answers 500 for a handler that throws (docs/engines.md): the telemetry is told what the caller is.
        end(if (server && !cancelled) FAILED else null, e)
        throw e
    }
    val body = response.body as? Content.Stream ?: return response.also { end(it, null) }
    whenOver?.invoke { end(response, null) }
    // `flowOn` with no dispatcher in it changes the context of the producer, and puts no buffer between it and its reader.
    val chunks = body.chunks.flowOn(context).onCompletion { failure ->
        end(response, failure.takeUnless { it is CancellationException && exchange?.isActive != false })
    }
    return response.copy(body = Content.Stream(body.length, chunks))
}
```

What that gives every backend, each with a test in [`LifeTest.kt`](project/invitations/test/LifeTest.kt):

| | Before | Now |
|---|---|---|
| The producer of a streamed body | ran outside of the span: its logs and its child spans lost their trace | runs in the context of the exchange |
| A `HEAD` of a streamed route, a 204, a 304 | the span and the timer never ended | Netty discards a stream that it does not send, so it ends |
| A handler that throws | 500 on the wire, `status=0` in the timer, no status on the span | `status=500`, `ERROR` |
| A reader that takes the first element, or reads nothing | `ERROR` with a cancellation | no failure |
| A streaming call of a client | span `GET`, `uri=none` | `GET /count/{upTo}`: the call carries its endpoint |

### Who tells the route

The telemetry is around the whole handler, so it is asked before anybody knows the route. A route that takes a request says
so, through an element in the coroutine of the request:

```kotlin
// in Endpoint.route, and the same in a secured one
match(request)?.let { message -> routed(operation); … }

internal class Routed(@Volatile var tell: ((Operation) -> Unit)?) : AbstractCoroutineContextElement(Routed)
internal suspend inline fun routed(operation: Operation) {
    val told = currentCoroutineContext()[Routed] ?: return
    val tell = told.tell ?: return
    told.tell = null            // once: the first route that takes the request is its route
    tell(operation)
}
```

- A request that a middleware answers is told as well, with no route. Ktor does the same with `RoutingCallStarted`, and
  Spring with the pattern that the handler mapping sets later (both read in their sources).
- A call of a client hides the element, `withContext(exchange + Routed.Nobody)`. Without that, a call that a router in the
  same process answers overwrote the route of the request that made it: a bug of mine, which a printed meter showed, and
  which a test asserts now.
- The router is searched once. The reviews' way, a search by the telemetry before the handler, searches it twice and sees
  no request that a middleware answers.

On the client the endpoint is in the coroutine of the call, where `HttpClient.exchange` puts it. A middleware of a client
sees the request, and not the operation, so [the patch](library.patch) hands the endpoint to `exchange` in every typed call.

### OpenTelemetry

[`Otel.kt`](project/http-otel/src/Otel.kt), `fun OpenTelemetry.telemetry(): Telemetry`. It is written as OpenTelemetry
writes the instrumentation of a library, on its `Instrumenter`. All that it says of an exchange:

```kotlin
private class Started(val instrumenter: Instrumenter<Told, Response>, val started: Context, val told: Told) : Telemetry.Exchange {
    override val context = started.asContextElement()
    override fun request(request: Request): Request = told.request      // `start` wrote the headers of the trace
    override fun routed(operation: Operation) {
        told.operation = operation
        HttpServerRoute.update(started, HttpServerRouteSource.CONTROLLER, operation.path.template)   // `GET` becomes `GET /users/{id}`
    }
    override fun end(response: Response?, failure: Throwable?) = instrumenter.end(started, told, response, failure)
}
```

- The names and the attributes are those of the semantic conventions: `http.request.method`, `http.route`,
  `http.response.status_code`, and the metrics `http.server.request.duration` and `http.client.request.duration`.
- The span is in the coroutine of the handler as OpenTelemetry's own context element. So what OpenTelemetry traces in a Java
  library finds it on the thread: a statement of JDBC on `Dispatchers.IO` is a child of its request.
- **Under OpenTelemetry's Java agent** there is one `SERVER` span for a request, the agent's own of Netty, named
  `GET /invitations/{id}` with our route on it. `Instrumenter.shouldStart` says that a span is open, and we give it the
  route and make no second one. http4k calls `spanBuilder` directly, and by its source that gives a second span.
- `span(name)` is a span of the tracer `typed-http`, with a name and nothing else.

One trace of the test, where the coroutine of the server was given an empty context, so the server found its caller through
`traceparent` alone:

```
INTERNAL "a test"
  CLIENT "POST /invitations"
    SERVER "POST /invitations"
      CLIENT "GET /.well-known/jwks.json"     // the keys of the issuer, read with the client of the application
      CLIENT "INSERT observed.invitation"     // OpenTelemetry's JDBC, on Dispatchers.IO
  CLIENT "GET /invitations/{id}"
    SERVER "GET /invitations/{id}"
      CLIENT "SELECT observed.invitation"
INTERNAL "purge invitations"
  CLIENT "DELETE observed.invitation"
CLIENT "GET"
  SERVER "GET"                                // no route
```

### Micrometer: a timer or an observation

A timer is one output. An observation is the event, and the handlers of its registry decide what becomes of it: a timer,
a span, both. So the two are not interchangeable, and the question is who makes the span on the JVM.

[`Micrometer.kt`](project/http-micrometer/src/Micrometer.kt), `fun MeterRegistry.telemetry()`: the timers
`http.server.requests` and `http.client.requests` with the tags that Spring gives them, so a dashboard that was made for one
reads the other. It makes no span.

| Tag | Value |
|---|---|
| `method` | `GET` |
| `uri` | The template of the route, `/invitations/{id}`. For a request that no route took, by its status and never by its path: `NOT_FOUND`, `REDIRECTION`, or `UNKNOWN`, as Spring's `DefaultServerRequestObservationConvention` (read in its source). For a call that was made by hand, `none`. |
| `status` | `404`, or `UNKNOWN` when there is no response |
| `outcome` | `SUCCESS`, `CLIENT_ERROR`, `SERVER_ERROR`, … |
| `exception` | The simple name of the class, or `none` |

```
http_server_requests_seconds_count{exception="none",method="GET",outcome="CLIENT_ERROR",status="404",uri="/invitations/{id}"} 2
http_server_requests_seconds_count{exception="none",method="GET",outcome="CLIENT_ERROR",status="404",uri="NOT_FOUND"} 1
hikaricp_connections_max{pool="HikariPool-1"} 10.0
```

[`Observed.kt`](project/http-micrometer/src/Observed.kt), `fun ObservationRegistry.telemetry()`: one observation for an
exchange, with `RequestReplyReceiverContext` and `RequestReplySenderContext`, so the handlers of Micrometer Tracing read
and write the headers of the trace. The same test ran through its bridge to OpenTelemetry:

| | `otel.telemetry() + meters.telemetry()` | `observations.telemetry()` |
|---|---|---|
| Trace tree | client, server, JDBC | the same |
| Attributes of a span | `http.request.method`, `http.route`: the conventions | `method`, `uri`, `status`, `outcome`, `exception`: Spring's |
| Meters | `http.server.requests`, `http.client.requests` | the same, `.active` for each, a timer for each `span(name)`, and a tag `error` |
| Under the Java agent | one `SERVER` span, the agent's, with our route | two: the agent's `GET` without a route, and Micrometer's |
| Wiring in `main` | two lines | 13 lines of handlers, which Spring Boot writes for its users |

Both fit the same interface, as a third backend would. My recommendation is to ship both in `http-micrometer`, to document
the first, and never to combine two that both make spans.

### Deep integration, for Hikari

It came down to five things: settings, lifetime, readiness, metrics, traces. The last two were one line each, because
Hikari and JDBC report to `MeterRegistry` and to `OpenTelemetry` already. That is why those two objects stay visible in
`main`, and why there is no tracer and no meter of ours: no library of the JVM would report to ours. Ours to own are the
first three, and to be a correct citizen of the two. Hikari and JDBC are what was checked. Kafka, Redis and logging were
not looked at.

Two traps, both measured:

- OpenTelemetry comes in pairs. The instrumentation API 2.34.0 needs 1.68.0. With 1.69.1 it fails when it runs, with an
  `AbstractMethodError` or a `NoSuchMethodError`.
- Under the agent, JDBC is the agent's to trace. The application's own `JdbcTelemetry.wrap` next to it is a `NoSuchMethodError`.

### What it costs

A loop of a million requests for the last of 200 routes, on the JVM, with the debug mode of coroutines off. It is no JMH.

| | For a request |
|---|---|
| `routes(all)` | 67 ns |
| `.with(telemetry)`, told and doing nothing | 180 ns |
| the same, with a context of its own, as a tracer has | 225 ns |

In a test the second line is about 800 ns: the Toolchain runs tests with `-ea`, which turns the debug mode of coroutines on.

## 7. What other libraries do

Read in their sources on 2026-12-24, some of it by subagents. The last column is this prototype as it is now.

| | http4s | ZIO HTTP | Effect (v4) | here |
|---|---|---|---|---|
| Metrics in core | `MetricsOps`, 5 callbacks, no no-op | `Metric` in ZIO core, always records | `Metric` in core, exporters poll | none of ours |
| Tracing in core | none: otel4s is its own project | none: zio-telemetry wraps OpenTelemetry | `Tracer`, one method | `span(name)` only |
| Server | middleware by hand | `@@ Middleware.metrics()`, tracing by hand | traced by default, no HTTP metrics | `handler.with(telemetry)` |
| Client | middleware by hand | nothing | traced by default | `client.with(telemetry)` |
| Route name | a second classifier that you write | the route pattern | an attribute only: the span is named by the method | the endpoint, on both sides |
| No route | counted as 404 | not recorded | a span without a route | span `GET`, `uri` by the status |
| A stream ends | at the end of the body, and leaks if never run | before the body | after the write | at the end of the body |
| The current span in a type | no (`IOLocal`) | no (`FiberRef`) | no (fiber context) | no (coroutine context) |
| JDBC sees the span | a JVM flag and a storage class | a wrap by hand, or the agent | its own SQL client | yes, measured |
| Health | no library | a plain route | a plain route | `ready(name) { }` and `health` |

- **Only those who own the runtime have this in core.** ZIO and Effect do. http4s is the one that is shaped as we are, and
  it has no tracing in core.
- **`MetricsOps` is the cautionary case for metrics in core.** The newest OpenTelemetry middleware of http4s goes around it,
  because its callbacks cannot say the standard metrics. Its Dropwizard backend is archived, and Micrometer is a third
  party's, and stale.
- **Nobody has the current span in a type.** Ours is not either. What a type says is who is told: a function that makes a
  span has `context(_: Telemetry)`.
- **The route is where an endpoint as a value wins.** The spans of the client and of the server both carry
  `GET /invitations/{id}`, with no code for it.
- **Java's libraries are nearer to us.** OpenTelemetry ships the coroutine context element. The effect systems need a flag
  or a wrap by hand.

Ktor's `MicrometerMetrics` and Spring's convention were read for [who tells the route](#who-tells-the-route).

### What Effect does

Core owns the tracer and the meter, and the HTTP module writes its own instrumentation against them
(`Tracer.ts`, `Metric.ts`, `HttpMiddleware.ts`, `HttpRouter.ts` in `effect-smol`).

- **Core:** a `Tracer` with one method that makes a `Span`, a `Span` with `attribute`, `event`, `addLinks` and `end`, and
  `Metric.counter`, `gauge`, `histogram` and `timer`. An application writes `Effect.withSpan("Users.getById", { attributes })`
  and `Metric.counter("user_lookups_total")` with no backend.
- **HTTP:** it reads `traceparent` itself, makes the span, and its router sets `http.route`.
- **A backend** is one layer that is provided last. Effect ships its own OTLP exporter and its own format for Prometheus,
  without the SDK of OpenTelemetry, next to `@effect/opentelemetry`.

For us it would be this, which is not built:

```kotlin
// in http, common code
interface Tracer { fun span(name: String, kind: Kind, parent: Parent?, attributes: Attributes): Span }
interface Span { fun attribute(key: String, value: Any); fun event(name: String); fun end(failure: Throwable?) }
fun counter(name: String): Counter

// an application, on every platform
val created = counter("invitations.created")
span("purge", "before" to before) { store.purge(before) }
```

- **It gives** spans and counters of an application in common code, on Wasm and macOS too.
- **It costs** the reading of trace contexts, the names of the conventions and the buckets of the histograms, written and kept by us.
- **It does not change** that Hikari and JDBC report to `MeterRegistry` and `OpenTelemetry`, so `main` names those anyway.
  And under the Java agent a tracer of our own makes a second `SERVER` span, as the observations did.

The prototype is the opposite: core knows an exchange and its endpoint, and OpenTelemetry's `Instrumenter` keeps the names.

## 8. The three rounds

**Round one**, after "What about metrics and tracing?". `Telemetry.server(operation, request, next)` went around each
route, `routes(routes, telemetry)` found the operation of a request that no route took by a scan of all routes, and each
backend held the `try`, the stream and the end. `observed(telemetry) { routes(…, telemetry) }` named the telemetry twice.
`serverApp` had one form, with settings, and a second server was `serve { nettyServer(…) }`.

**Round two**, with the Opus review in hand and one finding of my own: a request that a middleware answers was never told.

- The hook went around the whole handler, and the route tells itself. The scan is gone.
- `observed` gives back the handler that is told: one line, once.
- `serverApp(netty()) { }` without settings, `serve(handler, port)` for a second port of the same engine, `testApp`.
- Readiness is false until the main server listens. A check is asked in a job and waited for with its limit, the checks at
  the same time, and what failed is said.
- `budget`, state that threads share safely, the clock given to Netty.
- `ObservationRegistry.telemetry()`, to answer "They are not interchangeable" with a run.

**Round three**, after the Fable review.

- The cut of the Fable reviewer: `http` owns the life of an exchange. It is merged with the hook of round two, because
  the reviewer's own version went around `routes(…)` and searched the router twice.
- The end of the scope holds when a stop throws, a start that fails does not wait for the drain, and a server is stopped
  with the exit case of the application.
- A streaming call carries its endpoint, and Netty discards a stream that it does not send. Both are the reviewer's lines.

## 9. The two reviews

Two subagents, an Opus and a Fable, each given a copy of round one and no conclusion of mine. Each wrote a simple and a
complex application of its own, probed the prototype, and proposed changes: [Opus](reviews/opus.md), [Fable](reviews/fable.md).
A review is the output of a model. What I checked myself is said as checked.

| Finding | By | How they knew | Now |
|---|---|---|---|
| Telemetry is said in three places, and each fails silently | Opus, Fable | ran | Round two: `observed` is the one place. Outside of the block is still silent: [decision A](#a-telemetry-in-the-block-as-a-block-or-as-a-statement). |
| The hook goes around routes, and not around the handler | Opus, and I | read, ran | Round two. A test asserts a 403 of a middleware. |
| A scan of all routes for a request. A `HEAD` is told as `GET` | Opus, Fable | read, ran | Round two: no scan. The span of a `HEAD` is `HEAD /count/{upTo}`. |
| Each backend owns the life of an exchange | Fable | ran | Round three. |
| The body of a stream is produced outside of the span | Fable | ran | Round three, with a test. |
| A `HEAD`, 204 or 304 of a stream never ends its span | Fable | ran | Round three, with a test on Netty. |
| A handler that throws is `status=0` | Fable | ran | Round three, with a test on Netty. |
| A body that was not read to its end is a failure | Opus, Fable | read, ran | Round three, with a test. |
| A streaming call carries no operation | Opus, Fable | read, ran | Round three, with a test. |
| A stop that throws leaves a job running while the resources go | Fable | ran | Round three, with a test. |
| A start that fails waits for the whole drain | Fable | ran: 2.01 s | Round three, with a test: 20 ms. |
| Servers stop with `Completed` also when the application failed | Opus, Fable | read | Round three. |
| Ready before the main server listens | Opus, Fable | read, ran | Round two, with a test. |
| The limit of a check does not bound one that blocks, and checks are asked in turn | Opus, Fable | ran: 3.04 s for a limit of 2 s | Round two, with a test: 120 ms for two checks of 1.5 s with a limit of 100 ms. |
| No budget for the end, and state that is not safe between threads | Opus, Fable | read | Round two. The budget is not exercised. |
| No launcher without settings | Opus, Fable | compiled | Round two. |
| A second port names Netty again | Opus | compiled | Round two: `serve(handler, port)`. |
| `serve { nettyServer(routes(health), port) }` does not compile | Opus, Fable, and I | compiled | `ApplicationScope : ResourceScope` inherits Arrow's `@ResourceDSL`, so the compiler refuses `health` in a block with a `ResourceScope`. `serve(handler, port)` takes values and works. The block form keeps the limit. |
| `netty()` did not give the clock to the server | Opus | read | Round two. |
| A test writes the wiring of `main` again | Opus, Fable | compiled, ran | Not built: [decision D](#d-what-a-test-runs). |
| One `HttpClient` in the context breaks with a second service | Opus, Fable | compiled, ran | They disagree on the cure. The call as a value compiled: [section 4](#two-features-a-second-service-a-second-port). |
| `Jwt.verifier` throws for an issuer with a path | Opus | ran | Not changed. It is `at(origin)` of the prototype. |
| No OAuth client credentials: 17 to 29 lines by hand | Opus, Fable, and I | wrote it | Not changed: [issue 35](../../issues/35-oauth.md). |
| A secured endpoint without errors needs a `Raise` to be called | Opus, and I | compiled | Not changed. A gap of the library. |
| `config(…)` takes at most four, and `Port(0)` throws | Opus, Fable | compiled, ran | Not changed: `kmp-config`, and `Port`. |
| A job that fails leaves a line on stderr, and readiness stays green | Opus | read | Not changed: [decision F](#f-readiness). |
| `Engine.server(handler, port)` cannot carry TLS or HTTP/2 | Fable | read | Not changed: [decision H](#h-what-netty-takes). |
| A `Timer.Builder` and a `register` for each request | Fable | read | Not changed. |
| Under `runTest` a job with `delay` runs again whenever the test waits for JDBC | Fable, and I | ran | Not changed. The reviewer's outbox lost messages that way: its run, not mine. |
| The simple application opens a Netty client that it never uses | Opus | read | Not changed. |
| A span of the application has a name and nothing else | Opus, Fable | read | Not built: [decision B](#b-the-applications-own-span). |
| No address of the peer and no protocol version for a telemetry | Opus, Fable | ran | Not built. Without the agent `client.address`, `network.peer.*` and `network.protocol.version` are missing. |
| No tags of the application's own, no count of active requests, the timer has Micrometer's clock | Fable | read | Not built. |

Where the two disagree:

| | Opus | Fable | Here |
|---|---|---|---|
| Switching telemetry on | a statement, `observe(t)`, that the scope keeps | `observed(t) { }`, which answers the handler | `observed(t) { }` |
| A second service | a class for each service | the call as a value | the call as a value |
| What core's hook is | a value for the exchange, a sealed `Ended`, a handle of the span | begin and end, owned by `http` | Fable's, with the route told by the router |
| How the telemetry learns the route | the router's search, in the wrap | the same | the route says so: one search, around the whole handler |

What both say should stay: the order of the end, the scope of the jobs without a parent, settings before anything opens
with every problem at once and exit 78, resources as functions, the operation from the endpoint on both sides, the
`Instrumenter`, and `None` that costs nothing.

## 10. What ran, and what did not

What [the runner](run.py) printed on 2026-12-24, from this tree, with `--agent`:

```
building `http` for every platform, with the patch and Telemetry.kt
http: 259 tests pass
  SCOPE a start that failed with drain = 2 s returned after 20.115917ms
  SCOPE a stop that throws: java.lang.IllegalStateException: the stop of the server failed, the pool was released after the job, the job is over
  SCOPE two checks that block for 1.5 s with a limit of 100 ms, in an application that does not listen yet: 503 {"serving":false,"slow":false,"slow too":false,"fine":true} after 119.585333ms
  LIFE stream: handler 61cfffc1278ef9cd, producer 61cfffc1278ef9cd, its thread 61cfffc1278ef9cd; [SERVER 'GET /count/{upTo}' UNSET 200]
  LIFE HEAD of a stream: [SERVER 'HEAD /count/{upTo}' UNSET 200] [exception=none method=HEAD status=200 uri=/count/{upTo}]
  LIFE a handler that throws: [SERVER 'GET /boom' ERROR 500] [exception=IllegalStateException method=GET status=500 uri=/boom]
  LIFE client of a stream: [exception=none method=GET status=200 uri=/count/{upTo}]
  LIFE cost, 200 routes, 1M requests of the last one, a crude loop: plain 80 ns each, told 814 ns each
invitations: 11 tests pass
  READY 200 {"serving":true,"database":true,"broker":true}
  READY under virtual time 200 {"serving":true,"database":true,"broker":true}
complex: 1 tests pass
  COST 200 routes, the last one: plain 65 ns, told 181 ns, told with a context of its own 222 ns
  COST 200 routes, the last one: plain 68 ns, told 177 ns, told with a context of its own 224 ns
  COST 200 routes, the last one: plain 67 ns, told 180 ns, told with a context of its own 228 ns
hello: answered, and ended in order
complex: probes and metrics on the admin port, which is not measured, and ended in order
under the agent: one SERVER span, the agent's, with our route, and the statement of JDBC in its trace
```

| Check | Result |
|---|---|
| `http` with the patch compiles for the JVM, Wasm and macOS | yes |
| The suite of `http` on the JVM, against the patched copy | 259 of 259 |
| [`AppTest`](project/invitations/test/AppTest.kt): the clock ends an invitation and a token; a call, its request and its statement are one trace; the same as observations; a request that a middleware answers | 4 of 4 |
| [`LifeTest`](project/invitations/test/LifeTest.kt): the life of an exchange | 4 of 4 |
| [`ScopeTest`](project/invitations/test/ScopeTest.kt): a stop that throws, a start that fails, readiness | 3 of 3 |
| [`ComplexTest`](project/complex/test/ComplexTest.kt) | 1 of 1 |
| `hello` and `complex` on Netty, called, stopped with `SIGTERM` | as [section 4](#4-three-applications) says |
| `invitations` under the Java agent 2.34.0 | one `SERVER` span, the agent's, with our route, and the statement of JDBC in its trace |

Not run, and not built:

- The suites of `http` on Wasm and on macOS, and the suites of the engines, against the patch.
- A peer that leaves in the middle of a stream.
- The budget of the end, and a job that does not end.
- The observations under a load, and any backend on a platform other than the JVM: `http-otel` and `http-micrometer` are JVM only.
- `observe(telemetry)` as a statement, an application as a value, TLS through `netty(…)`.
- A benchmark. The numbers of the cost are a loop.

## 11. From simple to complex: what writing them showed

Three complex applications exist: mine of 90 lines of code, the Opus reviewer's of 186 lines, the Fable reviewer's of 378.
The same shape held in all three:

- Settings are a value, read before anything opens.
- A resource is a function with `ResourceScope` in its context.
- A part of an application is a function from what it needs to `List<Route>`, with its checks and its jobs next to its resources.
- `main` names the technology and the ports, and nothing else does.

Each step up adds one word, and none of them changes what was written before:

| Step | Adds |
|---|---|
| One endpoint | `serverApp(netty()) { routes(…) }` |
| Settings | `serverApp(netty(), settings, args) { config -> … }` |
| A resource with a check | a function with `ResourceScope`, and `ready("database") { }` |
| A job | `launch { }` |
| Telemetry | `observed(telemetry) { … }`, and `span("…") { }` |
| A second service | `endpoint.client(http.at(url)) { token() }`, given to the feature as a function |
| A second port | `serve(handler, port)` |
| A test | `testApp(upstream, clock, app = { … }) { … }` |

All three got heavier in the same places, in this order of how much it weighs:

1. **The signature of a feature.** Up to three contexts, a receiver and its parameters, and Kotlin has no alias for a set
   of contexts. A feature names only the contexts that it uses: `notifications` names one. The simple application pays
   nothing for them, since a lambda does not write its contexts, but they show in completion.
2. **A test writes the wiring again.** `main` and the test share `features(…)` and each names the technology. The lines that
   only `main` has are the telemetry and the admin port, which are the ones that fail silently: [decision D](#d-what-a-test-runs).
3. **A second service with credentials.** The call as a value is one line. The token for it is 17 to 29 lines by hand, and
   a secured endpoint without errors still needs `recover` around its call.
4. **Settings nest.** `config(…)` stops at four, so a fifth group is a record of its own.
5. **The options of the main server.** `netty()` cannot carry TLS. A second server can, through `serve { nettyServer(…) }`,
   and that block cannot name `health`.
6. **Time in a test.** The clock of the application is a value that the test moves, and `delay` is virtual time, so a test
   moves both. Under `runTest` virtual time runs ahead while JDBC blocks, so the limit of a check can be over before the
   pool answers: readiness was 503 once here, on a cold pool, and the test of the complex application asks in real time as well.

Found in the library on the way, and none of it is the edge's:

- `config(…)` has the arities 2, 3 and 4, and no `Config` of nothing.
- `Given.client` and the call of a secured endpoint have no overload for an endpoint without errors.
- `Origin(text)` throws for a URL with a path, and `Port(0)` throws, while `nettyServer(port = null)` listens on a free port.
- A typed call does not tell a middleware of the client which endpoint it is of: [the patch](library.patch).
- Netty never starts a stream that it does not send, so whoever waits for its end waits for ever: [the patch](library.patch).

## 12. Open decisions

Each with the code of its options. Where I have a recommendation, it is said as mine.

### A. Telemetry in the block: as a block or as a statement

"I prefer in the block" holds for both.

```kotlin
// Now, and what the Fable reviewer keeps: what is outside is told to nobody.
serve(routes(health + metrics), config.admin)
observed(telemetry) { routes(features(…)) }

// The Opus reviewer's, not built: the scope keeps it, and the launcher tells it of all that the application serves and calls.
observe(telemetry)
routes(features(…))
```

I would keep the first. The probes stay out without one more word, and the statement needs a way to say what is not
observed. Its cost is that a component that is made outside of the block is silently not observed.

### B. The application's own span

```kotlin
// Now: in Telemetry, a name only. A registry of timers ignores it, and an observation makes a timer of it.
span("purge") { store.purge(before) }

// The Fable reviewer's pick, not built: a second small context, with attributes, which only a tracer implements.
context(_: Tracer) span("purge", "before" to before) { store.purge(before) }

// What Effect does, not built: a tracer, a span and meters in core, and the instrumentation of HTTP written in `http`.
// Or nothing in core: an application calls OpenTelemetry or Micrometer itself.
```

I would take the second. Request IDs and logs ([issue 31](../../issues/31-request-logging.md)) need a current span with an
id, and that handle is the same thing. I recommend against the third, for what [section 7](#what-effect-does) says it costs.

### C. Micrometer

`MeterRegistry.telemetry()` for metrics next to `otel.telemetry()`, and `ObservationRegistry.telemetry()` for an
application that lives on Micrometer Tracing. I would ship both and document the first. The alternative is one of them.

### D. What a test runs

```kotlin
// Now: `main` and the test each name the technology, and share `features(…)`.
fun main(args: Array<String>) = serverApp(netty(), settings, args) { config ->
    …
    observed(meters.telemetry()) { routes(features(config, hikari(config.database), memoryCache(), broker(url))) }
}
testApp(upstream, clock, app = { routes(features(config, hikari(config.database), memoryCache(), broker("mem://"))) }) { … }

// Both reviewers', not built here: one value, which `main` and the test both run.
val shop: App<Settings> = { config -> … }
fun main(args: Array<String>) = serverApp(netty(), settings, args, shop)
testApp(shop, config, upstream, clock) { … }
```

I would take the second. What a test skips today is the wiring of telemetry and of the admin port. It needs an answer to
what a test replaces: the Opus reviewer makes it a parameter with the real one as its default,
`fun shop(broker: suspend context(ResourceScope) (String) -> Broker = ::kafka): App<Settings>`, and no container.

### E. What the block answers

`HttpHandler` now, so a middleware is inside of what is observed: `observed(t) { routes(…).with(cors) }`. The Opus reviewer
asks for `List<Route>`, so the simple application is `serverApp(netty()) { [hello.server { "hi" }] }` and the launcher calls
`routes`. Then a middleware over everything needs a place of its own.

### F. Readiness

- **When is an application ready?** Mine: when its block has returned and the main server listens. The alternative is that
  the application says so itself.
- **A job that fails.** Now it leaves one line, and readiness stays as it was. The alternatives: it counts against
  readiness, or it is started again.
- **A job that does not end.** The join has no limit, so nothing outlives a resource, and the budget ends the process.
- **Who reads the names of the checks.** Now whoever asks the port that mounts `health`.

### G. A second service

The call as a value, as in [section 4](#two-features-a-second-service-a-second-port), compiled, and the Fable reviewer came
to the same. The Opus reviewer wrote a class for each service, and asks whether a typed client should carry its origin,
`Upstream<Directory>`. I would keep the value: it is what the library has, and a feature that is given a function is
tested with a function.

### H. What `netty(…)` takes

Engines are configured with the types of their platform (2026-12-21). `netty(grace)` carries none of them, so the main
server of `serverApp` has no TLS. Not compiled:

```kotlin
serverApp(netty(server = { handler, port -> nettyServer(handler, port, tls = …) }), settings, args) { … }
```

### I. Contexts, or members of the scope

The client, the clock and the telemetry are contexts of the block now. As members of `ApplicationScope` a feature would
have one receiver and no context. I would keep the contexts: they are what lets `observed { }` and `testApp` give another
client without the feature knowing, and what keeps `http-jwt` free of the application.

## 13. Whose is what

| | |
|---|---|
| **His sketch** | `interface ApplicationScope : ResourceScope, CoroutineScope`. `serverApp(netty(…)) { }`. A client out of the box, for JWT and OAuth. A clock that can be overridden. A supervisor scope that is cancelled with the server and before the resources. Configuration and dependencies as first-class. |
| **Decided by him** | Telemetry is switched on in the block. An integration may be JVM only. |
| **No objection from him** | The names `Telemetry` and `observed`. |
| **The Fable reviewer's** | `http` owns the life of an exchange: `Exchange` with `context`, `request`, `end`. The end of the scope in a `finally`. The operation for a streaming call, and the stream that Netty discards. |
| **The Opus reviewer's** | The complex application. Readiness that is bounded and asked at the same time. `observe(…)`, `App<S>`, `testScheduler.clock(start)`, which are not built. |
| **Mine** | Everything else, names included: `applicationScope`, `serve { }` and `serve(handler, port)`, `ready` and `health`, `Engine` and `netty()`, `testApp`, `drain` and `budget`, `now()`, `at(origin)`, `Jwt.verifier` with contexts, the hook around the whole handler with `routed`, the client that hides the server's element, Spring's rule for `uri`, both entries of `http-micrometer`, the servers stopped before the jobs are cancelled. |

## 14. What it does not settle

- **The decisions of [section 12](#12-open-decisions).**
- **Workers.** Their host has another life: [issue 9](../../issues/9-workers-env-and-ctx.md). The edge here is JVM, and so
  are both backends. `Telemetry` is common code, and on Wasm and macOS nothing implements it.
- **Tracing in Kotlin Multiplatform.** Parked on 2026-12-22, because OpenTelemetry Kotlin has the JVM alone of our targets.
  This prototype is on the Java API, as "can be JvM only" allows.
- **Dependencies as first-class.** A dependency is a function with `ResourceScope` in its context, and a local `val` in the
  block. An idea of mine that is not built pairs a description with the function that installs it:
  `val database = component(databaseConfig) { config -> install({ Database(config) }) { db, _ -> db.close() } }`.
- **Logs and request IDs** ([issue 31](../../issues/31-request-logging.md)), **transactions**, and the numbers of an
  application's own counters.
- **The threads of a client.** Each `nettyClient` makes its own event loops, so the server and the client of an engine
  share the jar, and not the threads.
