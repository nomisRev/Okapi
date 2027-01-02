# 30. A server application and the resources it owns

Compare the [direct launcher](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-edge/README.md)
with the [application and test host](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-observation/README.md).
Use revision `383aac9` to stage the prototype against its original library.
The [shared store example](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-compose/README.md)
shows how two features can share one acquisition. Keep a plain entry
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
