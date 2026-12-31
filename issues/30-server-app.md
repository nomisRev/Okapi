# 30. A server application and the resources it owns

Follow the [host track](69-http-app.md#host-track). The earlier
[app-edge launcher](../experiments/app-edge/README.md) explored direct hosting.
Keep the low-level engine functions for callers that manage their own process.
For a managed application, describe routes independently of binding a listener.

```kotlin
val pricing = serve { [Prices.quote.server { 2500 }] }

suspend fun visitPricing(loopback: ServerEngine, visit: suspend (Port) -> Unit) =
    pricing.use(loopback.onAnyPort()) { server -> visit(server.port) }
```

See the [host example](../experiments/night-tide/night/src/Main.kt) for multiple
listeners and the [lifetime implementation](../experiments/night-tide/app/src/Lifecycle.kt)
for nesting the resource scopes. Keep process signal handling in the JVM launcher.
A call to `use` owns its binding for the duration of its block.

On shutdown mark [readiness](32-health.md) false, optionally wait for the load balancer,
then close in reverse acquisition order. The server stops before clients used by in-flight
requests. Distinguish the drain delay, engine grace and outer shutdown budget.

Each execution owns a supervised `ServerScope` for application workers. After the
binding closes, cancel and join those workers before releasing the resources they
use. Release the outbound transport last. A failed setup or bind must follow the
same order for whatever started. Handlers use Kotlin's structured concurrency
for request children. Keep the engine's own configuration types available.

Test a real signal, a request in flight, a failed acquisition after a client starts, and
a supervisor child that fails. Assert the order of finalizers and exactly one release each.
[Workers](9-workers-env-and-ctx.md) have a separate host lifecycle.
