# 30. A server application and the resources it owns

Build on [the running experiment](../experiments/app-edge/README.md). Keep a plain entry
point for programs that build more than one server or supply their own hosting options.

```kotlin
fun main() = serverApp {
    val issuer = nettyClient("https://issuer.example")
    nettyServer(app(issuer), port = Port(8080))
}
```

Wrap Arrow SuspendApp with a ResourceScope. Returning from the block keeps serving.
On shutdown mark [readiness](32-health.md) false, optionally wait for the load balancer,
then close in reverse acquisition order. The server stops before clients used by in-flight
requests. Distinguish the drain delay, engine grace and outer shutdown budget.

A supervisor scope is a resource installed where the application needs it. Never allocate one
at a fixed position in the launcher. Keep the engine's own configuration types available.

Test a real signal, a request in flight, a failed acquisition after a client starts, and
a supervisor child that fails. Assert the order of finalizers and exactly one release each.
[Workers](9-workers-env-and-ctx.md) have a separate host lifecycle.

## Discovery · 2027-01-01 · 7dcea59

### What is already decided

Simon chose the thin Arrow wrapper, continued service after setup returns, and an
optional supervisor acquired where its dependencies are known. An explicit
`awaitCancellation()` remains legal. See [Apps](../.agents/memory/typed-http-decisions.md)
and [rejected designs](../.agents/memory/rejected-typed-http-designs.md). The names
`http-app` and `serverApp` are [proposals](../.agents/memory/typed-http-unconfirmed-choices.md).

Today the [sketch](../experiments/app-edge/App.kt) puts the load balancer wait in a
finalizer registered by hand. The [later experiment](../experiments/app-observation/modules/http-app/src/Lifecycle.kt)
shows a working readiness transition and an embedded host. Its fixed worker position
conflicts with the ordering decision. Keep configuration and distributions in
[34](34-server-distributions.md), health routes and dependency probes in [32](32-health.md).
The [Night Tide handoff](../experiments/night-tide/PLAN.md) references a missing
`issues/69-http-app.md` at this revision. No additional decisions inferred from it.

### Who owns shutdown

- [Netty](../http-netty/src/Server.kt) and [Node and Deno](../http-fetch/src/Servers.kt)
  install listeners in the caller's Arrow scope. Each already owns a supervisor and
  [grace](../docs/engines.md#32-the-coroutine-tree) (S2–S5). Grace defaults to five
  seconds per listener, then remaining exchanges are cancelled and joined. Multiple
  listeners stop sequentially in reverse order. A bound port alone cannot establish
  that all startup work succeeded.
- Arrow 2.3.0, checked via Tack in `arrow/fx/coroutines/Resource.kt` and
  `arrow/continuations/SuspendApp.kt`. Use `ManagedSupervisorScope(handler)` with a
  `CoroutineExceptionHandler` where a worker is needed. Passing a parent job can
  cancel workers too early. On cancellation Arrow cancels and joins them at release.
  On normal completion it waits for children, so keep the cancellation wait **inside**
  the resource scope. Keep signal handling and process exit in SuspendApp.
- Local source comparisons, read directly under `research-frameworks/`:
  Arrow's `arrow/arrow-libs/suspendapp/suspendapp-ktor/src/commonMain/kotlin/arrow/continuations/ktor/KtorServer.kt`
  delays before engine stop. Ktor raises readiness after binding and announces stop
  before closing listeners in `ktor/ktor-server/ktor-server-netty/jvm/src/io/ktor/server/netty/NettyApplicationEngine.kt`.
  ASP.NET Core distinguishes started, stopping and stopped in
  `aspnetcore/src/Hosting/Hosting/src/Internal/ApplicationLifetime.cs`.
  http4s keeps shutdown on a server resource in
  `http4s/ember-server/shared/src/main/scala/org/http4s/ember/server/EmberServerBuilder.scala`.

### Disposable JVM probes

Kotlin 2.5.0, Arrow 2.3.0, coroutines 1.11.0, copies of this revision's HTTP and
Netty sources. Two loopback listeners shared one setup. A supervisor child failed
and its sibling remained active. After setup returned the public listener reported
ready. With a request inside its handler, SIGTERM flipped readiness to false, visible
over a second connection during a 500 ms drain. The first request waited for
`channelInactive` on the **listening** channel, then called the upstream through the
real client and returned "done". Markers after server stop, worker completion and
client close appeared once in that order. JVM exit 143. Binding the second listener
to the first port instead failed at run time, skipped readiness and drain, stopped
the worker and closed the client once, and exited nonzero. These were discovery
probes. Other platforms, cancellation during acquisition and forced timeout remain untested.

## Decisions · Simon · 2027-01-01

1. **A and B.** Publish readiness when setup returns and also allow an explicit
   `markReady()` before a long wait. The launcher cannot infer whether a suspension
   is a slow acquisition or a deliberate wait. A return-only API would leave a
   program ending in `awaitCancellation()` without a way to announce readiness.
2. **A.** Expose both `serverApp` and `serveUntilCancelled`. An existing host or test
   can use the same lifecycle and cancel it without installing process hooks.
   Today it writes `resourceScope { nettyServer(api); awaitCancellation() }` and
   supplies all drain behavior itself.

Use one block shape for both choices. Here `admin` is an application handler
factory taking a read-only `StateFlow<Boolean>`. It can observe startup while
a second port binds.

```kotlin
fun main() = serverApp(drain = 2.seconds, timeout = 30.seconds) { lifecycle ->
    nettyServer(admin(lifecycle.ready), port = Port(9000))
    nettyServer(api, port = Port(8080), grace = 5.seconds)
    // Returning here marks the application ready and keeps both servers running.
}

// An existing host can run the same setup. The explicit mark also permits
// user code to keep running after acquisition.
val service = launch {
    serveUntilCancelled { lifecycle ->
        nettyServer(admin(lifecycle.ready))
        nettyServer(api)
        lifecycle.markReady()
        awaitCancellation()
    }
}
// When the host stops
service.cancelAndJoin()
```

### Boundary with issue 32

Issue 30 owns one signal for each run. It means the instance has completed
startup and has yet to start draining. [Issue 32](32-health.md) owns optional
typed routes, liveness and named dependency checks. Its readiness answer requires
both this signal and healthy dependencies. Check the signal again after slow
checks so a success cannot mask a drain. Dependency failures and recovery never
change this signal or liveness. No route is installed here.

### Contract and assumptions to review

- Proposed spelling is `http.app.ServerLifecycle` with a read-only `ready` and
  `markReady()`, passed to `suspend ResourceScope.(ServerLifecycle) -> Unit`.
  Ignoring the argument keeps the opening example valid. Kotlin checks the
  resource context and prevents assigning to `ready.value`. It cannot prove
  that an explicit mark follows the last acquisition. The caller owns that
  promise. No overloads differing only in lambda shape.
- Start false. Both paths use one idempotent transition. A mark then a return
  still gives one serving interval. A bare wait before either event remains
  unready. Ignore stale marks after shutdown. Serialize transitions per run.
  Check the owning job before publication, including after non-cancellable
  acquisition. A cancelled acquisition that finishes still releases its resource.
- On unwinding setup or the launcher wait, clear readiness before any resource
  finalizer. Drain exactly once if readiness was published, including on failure
  after an explicit mark. Skip drain otherwise. Protect cleanup against
  cancellation. Let Arrow release in reverse order and preserve the original
  failure. A non-cooperative block can delay shutdown.
- Proposed defaults are `drain = Duration.ZERO` and `timeout = Duration.INFINITE`.
  Drain is one finite nonnegative delay while all listeners still accept traffic.
  Grace belongs to each engine. Pass the positive outer timeout only to
  SuspendApp. It covers the signal wait for all cleanup, including drain and
  successive engine stops. Forced exit can cut off finalizers. Reject invalid
  durations at run time before acquiring resources.
- Proposed module `http-app` depends on Arrow FX, coroutines and SuspendApp,
  independent of engine modules. No automatic worker, shared engine configuration,
  process hooks for embedded hosts, tracing, configuration loader or Worker adapter.

## Ordered slices and acceptance

1. **Embedded lifecycle.** Register the module and expose `serveUntilCancelled`
   and the lifecycle argument. Gate setup, the serving interval and cleanup in
   common tests. Use virtual time for drain. Cover automatic, explicit, duplicate,
   late and racing marks, a bare wait, cancellation inside acquisition, failure
   before and after a mark, invalid drain, repeated and concurrent runs and a
   throwing finalizer. Count releases and check order. Use an explicitly installed
   Arrow supervisor with a reporting exception handler. One failed child must
   leave its sibling alive until the supervisor's turn between listener and client.
   Exercise JVM, JS, WasmJS and macOS ARM64. Include JS in the linked web tests.
2. **Process launcher and real Netty.** Wrap slice 1 with `serverApp`. Validate
   timeout before process entry. Use a child JVM and loopback ports. Wait for
   startup and handler entry before SIGTERM. Assert false during drain, then
   release the handler on listener close and call upstream successfully before
   client close. Check one release per resource and exit 143 on Unix. Repeat
   with a failed second bind, a handler beyond grace and an outer timeout shorter
   than cleanup. Check bounded process exit separately from orderly release.
   Use bounded harness waits and clean up children on failure.
3. **Node and documentation.** Exercise the same launcher on Node with JS and
   WasmJS in the live test harness. Check signal exit, readiness and reverse
   cleanup with a real listener. Verify native compilation and embedded tests
   without claiming a native HTTP engine. Document both entry points, the
   explicit mark, job ownership, timing and the boundary with issue 32.
   Run the linked web and live suites in addition to the factory verification
   for each staged slice. Do not silently skip missing runtime prerequisites.
