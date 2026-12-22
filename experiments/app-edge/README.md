# The edge of a server, and calls with the client in the context

A sketch for review, of 2026-12-21. It follows the notes on apps in [issue 9](../../issues/9-workers-env-and-ctx.md).
Start with [the program](App.kt). No module in the main build uses this code.

Three things of it were decided on 2026-12-21 and are in the library since: the call of an endpoint with the client in the
context, the credential that a client is given once, and engines that take their `ResourceScope` from the context. What is
left here is the edge, `serverApp`, and tracing, which are not decided. Tracing is parked since 2026-12-22: OpenTelemetry
Kotlin has the JVM alone of the three targets of `http`.

Run from the root with Python 3, `lsof` and the project's Kotlin toolchain.

```sh
python3 experiments/app-edge/run.py
```

[The runner](run.py) makes a temporary Kotlin project with copies of the modules, and puts the sketch into the copy of
`example`. It starts the program on Netty, calls it, sends it `SIGTERM`, and checks the spans and the order in which the
resources were released. Then it compiles [six uses](Wrong.kt), five of them wrong. The temporary project is removed when
the runner exits.

## What is in it

- [`serverApp`](App.kt): Arrow's `SuspendApp` around a `resourceScope`, which waits for the signal when its block returns.
- The call of an endpoint with the client in the context, `UserApi.get(9)`, and the credential that a client is given once,
  `client.with(bearer) { "s3cret" }`: both are in `http` now (`Readings.kt`, `Security.kt`, `Client.kt`), and the program uses them.
- [Tracing with OpenTelemetry](Tracing.kt): `tracer.server()` for `around`, `tracer.client()` for `HttpClient.with`, and
  `span("…") { }` with the `Tracer` in the context.

## What was tried on 2026-12-21

Kotlin 2.5.0, Arrow 2.3.0, SuspendApp 2.3.0, OpenTelemetry for Java 1.69.1, on the JVM only.

- The calls compile, and `either { UserApi.get(9) }` finds `ApiError` by itself, also when the call is not the last statement
  ([`Inference.kt`](Inference.kt)). A value of a function type with a context does not: see the comment in `http/src/Readings.kt`.
- A function with `Raise<String>` in its context calls an endpoint of `ApiError` inside `withError`: a receiver is a context argument.
- The compiler's words for a missing client, a missing `Raise` and two clients in one context are in [`Wrong.kt`](Wrong.kt).
- A stream without its block, `UserApi.export()`, compiled, and failed when it ran. Since then the checker refuses it.
- An engine could not be called where `ResourceScope` is a context: `nettyServer` was an extension, and the compiler said
  "Unresolved reference 'nettyServer'". Since then the engines take the scope from the context, and are called from both,
  a receiver and a context. Arrow has both forms: `arrow.fx.coroutines.resource.context`.
- After `SIGTERM` the resources are released in the reverse order of the lines of `main`: the wait for the load balancer, the
  server, the clients, telemetry. The process ends with 143.
- One trace holds the span of the request, the span of the application, and the spans of its two calls, and the API that is
  called gets `traceparent`. The route outside `around` is not traced.
- Started with `&` from a shell without job control, SuspendApp prints "Signal Handler for SIGINT was SIG_IGN" with a stack
  trace, and goes on: `SIGTERM` still stops it.

## What it does not settle

- A credential that is missing is found when the call runs, and not by the compiler. Decided as fine for now.
- `span("…") { }` finds its tracer by type, and the span of the request at run time, in the coroutine context: outside a
  request it starts a trace of its own, and no type says so.
- The span of a call is named by its method, `GET`: a middleware of a client sees the request, and not the operation.
- The span of a request ends when the handler returns. A body that is a stream is sent after that.
- OpenTelemetry for Kotlin Multiplatform (`io.opentelemetry.kotlin`) has no artifact for macOS or for Wasm on Maven Central,
  and its coroutine context is for the JVM and Android. So the sketch is on the Java API.
  On 2026-12-22 the three functions of [`Tracing.kt`](Tracing.kt) were written on its API, version 0.12.0:
  [`TracingOnKotlinSdk.kt`](TracingOnKotlinSdk.kt), which the runner does not compile. In a scratch project
  they ran on the JVM over the Java SDK (`compat`): one trace, and `traceparent` is sent. They import its API, kotlinx.coroutines
  and `http`, and nothing of the JVM: `startSpan` takes its parent, and the parent travels in a plain element of the coroutine
  context. Not compiled for another target. Its tracing is `@ExperimentalApi`: without the opt-in, a `Tracer` in a signature is a warning.
- Not compiled for Wasm or macOS. Workers are not in it: their edge is in issue 9.
