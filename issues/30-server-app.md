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
