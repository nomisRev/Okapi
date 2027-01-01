# 30. A managed application and its server workers

## Reopened design · 2027-01-01

The first version of [PR 96](https://github.com/nomisRev/Okapi/pull/96) gave
`serverApp` and `serveUntilCancelled` a public `ServerLifecycle`. An application
had to arrange its own supervisor and binding order. Simon asked for a managed
coroutine scope per execution and put health policy back with [32](32-health.md).
This supersedes the earlier choice to mark ready explicitly or on return and
the app-edge decision against a built-in supervisor. Keep both embedded and
process execution. Keep low-level clients and listeners independently usable.

The [host track](https://github.com/nomisRev/Okapi/issues/69) and the
[application prototype](../experiments/app-observation/modules/http-app/src/Server.kt)
describe a reusable service. See its [nested scopes](../experiments/app-observation/modules/http-app/src/Lifecycle.kt)
and compare the [direct launcher](../experiments/app-edge/README.md).

```kotlin
typealias Setup = suspend context(
    ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter,
) () -> Routes

val users = serve {
    val db = database()
    server.launch { refreshCache(db) }
    [Users.get.server { id -> db.find(id) }]
}

fun main() = users.run(netty(port = Port(8080)))

suspend fun checkUser() = users.test { assertEquals("Ada", Users.get(1).name) }
```

## Boundary and choices for review

- Split Arrow's ResourceScope and a named ServerScope implementing CoroutineScope.
  A database factory needs only the first. A sampler needs only the second.
  A combined `ServerScope : ResourceScope, CoroutineScope` would give both powers
  to a sampler. Expose `server` as a contextual value. Use `coroutineScope { launch { … } }`
  for request work. Never pass a request job to the worker supervisor.
- Use the existing List<Route> as Routes. A fixed route set, `serve { … }` and
  `application { …; serve { … } }` are cold. Each use acquires its own dependencies.
  Resource installation belongs in setup. Defer DSL receiver fencing until the
  request DSL can enforce it. A closure can still capture a setup dependency.
- Keep the portable Engine(client, bind) in http-engine so Netty and Node can
  supply factories without depending on SuspendApp. Pass the engine's binding
  to the use block. The in-memory test host takes a clock and outbound handler
  and supplies the inbound client to the test. Keep it in http-app for now.
- Provide minimal disabled-by-default Tracer and Meter contexts, replaceable at
  construction. [31](31-request-logging.md) and [33](33-metrics.md) own observation,
  instrument evolution and SDK integration. No automatic instrumentation here.
  [34](34-server-distributions.md) owns distribution defaults. Workers on
  [Cloudflare](9-workers-env-and-ctx.md) have a separate host.
- No public lifecycle, readiness bit, readiness callback or automatic health routes.
  Setup returning only supplies routes. A successful bind starts the use block.
  [32](32-health.md) owns the meaning of startup and draining for explicitly
  mounted probes including multiple listeners. It can sample in `server`.

## Lifetime and acceptance

Acquire the engine client, install application resources and start supervised
workers, then bind in an inner resource scope. Keep workers alive through
caller cancellation and listener grace. On block return, failure or cancellation
wait the optional drain delay, close bindings in reverse order, cancel **and join**
workers, release application resources in reverse order, then release the client.
Skip drain on failed or cancelled startup. Release each acquired resource once
even on partial bind or failing cleanup. Never enter the block after cancelled setup.
An uncaught worker failure is reported without cancelling peers. Tests surface
such failures after cleanup. Preserve the primary failure.

Only `run` invokes Arrow SuspendApp and waits for cancellation. Reject invalid
durations before acquisition. Drain must be finite and nonnegative. Process
timeout must be positive and covers drain, listener grace and cleanup together.
A forced process exit can interrupt finalizers.

## Ordered work

1. Replace the unmerged API, engine bindings, process fixtures and affected
   design notes together. Keep this atomic so every consumer compiles. Cover
   concurrent uses, clock and client injection, child failure, normal return,
   startup failure, cancellation, drain timing and cleanup ordering with common
   tests. Exercise Netty with an in-flight call using the outbound client after
   SIGTERM, grace expiry, bind failure and a stuck finalizer in child JVMs.
2. Run focused JVM tests, factory verification across the tree including macOS,
   linked web tests and the live Node signal fixture for JS and WasmJS alongside
   Bun and Deno engine checks. Review the complete branch against main. Update
   the linked designs and the existing PR, leaving merge to Simon.
