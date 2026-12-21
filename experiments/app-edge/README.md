# The edge of a server, and calls with the client in the context

A sketch for review, of 2026-12-21. It follows the notes on apps in [issue 9](../../issues/9-workers-env-and-ctx.md).
Start with [the program](App.kt). No module in the main build uses this code, and nothing here is decided.

Run from the root with Python 3, `patch`, `lsof` and the project's Kotlin toolchain.

```sh
python3 experiments/app-edge/run.py
```

[The runner](run.py) makes a temporary Kotlin project with copies of the modules, puts the sketch into the copy of
`example`, and applies [one change to `HttpClient`](client.diff) only there. It starts the program on Netty, calls it,
sends it `SIGTERM`, and checks the spans and the order in which the resources were released. Then it compiles
[six wrong uses](Wrong.kt). The temporary project is removed when the runner exits.

## What is in it

- [`serverApp`](App.kt): Arrow's `SuspendApp` around a `resourceScope`, which waits for the signal when its block returns.
- [The call of an endpoint with the client in the context](Calls.kt): `UserApi.get(9)`, with `HttpClient` and `Raise<E>` as context
  parameters. Eight functions for an `Endpoint`, as `client(http)` has, and two for a `Secured` one.
- [A credential that a client is given once](client.diff): `client.with(bearer) { "s3cret" }`. A secured call reads it from the client.
- [Tracing with OpenTelemetry](Tracing.kt): `tracer.server()` for `around`, `tracer.client()` for `HttpClient.with`, and
  `span("…") { }` with the `Tracer` in the context.

## What was tried on 2026-12-21

Kotlin 2.5.0, Arrow 2.3.0, SuspendApp 2.3.0, OpenTelemetry for Java 1.69.1, on the JVM only.

- The calls compile, and `either { UserApi.get(9) }` finds `ApiError` by itself, also when the call is not the last statement
  ([`Inference.kt`](Inference.kt)). A value of a function type with a context does not: see the comment in `http/src/Readings.kt`.
- A function with `Raise<String>` in its context calls an endpoint of `ApiError` inside `withError`: a receiver is a context argument.
- The compiler's words for a missing client, a missing `Raise` and two clients in one context are in [`Wrong.kt`](Wrong.kt).
- **A stream without its block compiles.** `UserApi.export()` is the call of a whole response, and fails when it runs.
  `client(http)` has no such hole: it picks `Streaming` by the type.
- **An engine cannot be called where `ResourceScope` is a context**: `nettyServer` is an extension, and the compiler says
  "Unresolved reference 'nettyServer'". A function with `context(_: ResourceScope)` is called from both, a receiver and a context.
  Arrow has both forms: `arrow.fx.coroutines.resource.context`.
- After `SIGTERM` the resources are released in the reverse order of the lines of `main`: the wait for the load balancer, the
  server, the clients, telemetry. The process ends with 143.
- One trace holds the span of the request, the span of the application, and the spans of its two calls, and the API that is
  called gets `traceparent`. The route outside `around` is not traced.
- Started with `&` from a shell without job control, SuspendApp prints "Signal Handler for SIGINT was SIG_IGN" with a stack
  trace, and goes on: `SIGTERM` still stops it.

## What it does not settle

- A credential that is missing is found when the call runs, and not by the compiler.
- The span of a call is named by its method, `GET`: a middleware of a client sees the request, and not the operation.
- The span of a request ends when the handler returns. A body that is a stream is sent after that.
- OpenTelemetry for Kotlin Multiplatform (`io.opentelemetry.kotlin`) has no artifact for macOS or for Wasm on Maven Central,
  and its coroutine context is for the JVM and Android. So the sketch is on the Java API.
- Not compiled for Wasm or macOS. Workers are not in it: their edge is in issue 9.
