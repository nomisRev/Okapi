# An application as a value

A third JVM experiment. Start at the bottom of [Main.kt](Main.kt).

```kotlin
val api = storage then (invitationApi + reminders)

val app = application(adminPort, api) { admin, api ->
    val meters = prometheus()
    serve(routes(health + metrics.server { meters.scrape() }), admin)
    observed(meters.telemetry()) { routes(api(meters)) }
}

fun main(args: Array<String>) = app.run(netty(), args)
```

Read the first line as an allocation decision. Open **one** store and give it to **both** features.
The parentheses matter. Writing `(storage then invitationApi) + (storage then reminders)` would
open two pools and register two checks. A component starts once per call. Nothing caches by type.

The [first experiment](../app-edge/README.md) made resource lifetime visible in Kotlin.
The [second](../app-stack/README.md) gave the server a client, a clock, jobs, health and telemetry.
Here the application owns its complete configuration and startup code. A test runs that same value.

## Start with a handler

```kotlin
val hello = Endpoint(GET, "hello", ok(text()))
val greeting = application { routes(hello.server { "Hello" }) }

fun main() = greeting.run(netty())
```

The test is `greeting.test { assertEquals("Hello", hello()) }`. A handler can still wrap its router in middleware.

## Add a feature

```kotlin
val reminders = feature(warning) { warning, store: Store ->
    [
        expiring.server { id ->
            val invitation = store.find(id) ?: raise(NotFound("invitation $id"))
            val remaining = invitation.expires - now()
            remaining.isPositive() && remaining <= warning
        },
    ]
}
```

The first argument comes from configuration. The last comes from the caller. Kotlin infers
`Feature<Store>`. The feature can use the clock, HTTP client, telemetry and application scope
without listing those contexts in its signature. An ordinary domain function can still require
just the capabilities it uses.

| Value | Inferred type | Configured by |
| --- | --- | --- |
| `storage` | `Component<MeterRegistry, Store>` | JDBC settings |
| `invitationApi` | `Feature<Store>` | Issuer, audience, lifetime and purge interval |
| `reminders` | `Feature<Store>` | Warning interval |
| `api` | `Feature<MeterRegistry>` | All three groups |

[Application.kt](Application.kt) gives this a small implementation. A `Component<D, A>` holds a
`Config` of a suspending function from `D` to `A`. Combining configurations builds functions.
Calling one acquires resources. This lets `app.settings.help()` describe every key including
`PORT` before startup. A bad port and missing feature settings are reported together at run time.

`then` passes the result forward. `+` gives two features the same input and concatenates
their routes. Both run in declaration order. When inputs differ, use ordinary calls instead.
For example, the following shape lets each feature request its own type.

```kotlin
val site = application(greeting, date) { greeting, date ->
    routes(greeting("Ada") + date(contextOf<Clock>()))
}
```

## Run the same application twice

```kotlin
app.test(settings, upstream, clock) {
    val admin = at(Port(9150))
    val api = contextOf<HttpClient>()
    context(api.with(bearer) { token }) {
        val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
        assertEquals(false, either { expiring(made.id) }.getOrNull())
    }
    assertContains(context(admin) { metrics() }, "hikaricp_connections")
}
```

[AppTest.kt](AppTest.kt) uses Hikari on H2 and an in-memory issuer. It advances the clock, checks
the second feature sees the invitation, and checks that the admin port stays outside HTTP metrics.
It also tests configuration failure and the order in which a job and its resource end.

[Wrong.kt](Wrong.kt) contains three deliberate compile errors. For example, Kotlin reports
`Component<MeterRegistry, List<Route>>` where `Component<Store, List<Route>>` was expected.
Using a type alias for `Component` expanded all three contexts on both sides of that diagnostic.

```sh
python3 experiments/app-compose/run.py
```

Requires the sibling `experiments/app-stack` prototype, its tools and its patch. The runner
borrows its project builder, makes two launch declarations internal in the temporary copy,
and reuses its endpoints, store, engine and telemetry. It runs the JVM tests, exercises both
ports on Netty, sends SIGTERM and compiles the three mistakes. Pass `--keep <new-directory>`
to inspect the project. This experiment is outside the main build.

## Where the design still costs something

* `api(meters)` exposes Hikari's choice of metrics library at the application boundary.
  The two features themselves know only `Store`. I'd keep the registry explicit until there
  is a second integration to compare.
* The factories get all the standard contexts. Kotlin checks domain dependencies, but cannot
  tell whether a feature actually uses the client or whether someone enabled telemetry.
* The prototype implements the arities used here. More dependencies can be grouped in a Kotlin
  class. Conflicting ports, duplicated setting names and calling a factory twice are outside
  the type checks. In-memory tests exercise handlers, not socket binding or TLS.
* It keeps the earlier Arrow lifetime implementation. The design depends on a scoped acquisition
  and an ordered shutdown. Neither function composition nor the configuration model requires
  a particular implementation of those operations.
