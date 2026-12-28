# Experiment: the coroutines of a call

See [Conditional stream guards](sources.md) for which engines and middleware take
the fast path, fallback costs and the limits of thread restoration.

See [Guarding response streams](guards.md) for what the checked flow and collection
scope cost, how removing either fails, and the per-site allocation results.

See [Exchange registration without a mutex](resources.md) for per-resource allocation
profiles, the atomic prototype, cleanup races and contention measurements.

See [When does an exchange need a mutex?](mutex.md) for the cancellation race,
lazy tracker, model and paired benchmarks with short and long warm-up.

See [Allocations in a typed GET](typed.md) for per-object Flight Recorder captures,
six individual edits and their effects on literal, query and captured paths.

See [What changes when a handler switches?](handlers.md) for controlled switches of engine,
suspension and benchmark callback, plus mixed traffic through client middleware.

See [Small exchange blocks on HotSpot](hotspot.md) for whole and typed byte responses,
the cost of switching handlers and a Netty check of the direct reader.

See [Which edit changed the cost of suspending on bytes?](inline.md) for individual edits,
warmup, JVM inlining decisions and allocation measurements.

See [Keep the exchange scope and skip finished work](paths.md) for two independent client patches,
one that skips redundant stream cleanup and one that reduces allocations on byte responses.

See [Does a client exchange need its own job?](frames.md) for the `CoroutineStackFrame` fix,
two counterexamples to sharing the caller's job and measurements of four in-memory client builds.

See [Can we replace the builders?](builders.md) for the three prototypes, their cancellation and OpenTelemetry
counterexamples, four JVM benchmark runs and an isolated Netty comparison. Run `compare` to repeat the measurements.

Read [Coroutine boundaries on the request path](boundaries.md) before changing an engine. It covers the current code,
context costs, cancellation, dispatch and a reproducible OpenTelemetry restoration problem. The December 19 counts below
describe an earlier client.

Three questions: how many coroutines does one call make, what does each cost, and what does a start cost.
`src/main.kt` has one mode for each. Scenarios: `handler` (the handler called directly, the floor), `memory`
(`HttpClient(handler)`), `memory-stream` (the same with a streamed body), `netty` and `netty-stream` (a Netty client to a
Netty server over loopback).

## How to run it

```sh
# Cost per call and per primitive. -ea is on under `kotlin run`, and it turns on the debug mode of kotlinx.coroutines:
# turn that off, or the numbers measure Thread.setName.
./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench [calls|primitives|server|context]

# Start: JVM start to the first response.
./kotlin run -m coroutines --jvm-args="-da" -- startup

# What coroutines a call makes, with coroutree (github: coroutree, built with ./gradlew build).
# Run 1 call and 11 calls: (nodes of 11 - nodes of 1) / 10 is the count per call, without the setup.
AGENT=…/coroutree/coroutree-agent/build/libs/coroutree-agent-0.1.0-SNAPSHOT.jar
./kotlin run -m coroutines --jvm-args="-javaagent:$AGENT=trace.file=netty-11.ctrace,include=http;experiment,live=false,pace=false" -- trace netty 11
bin/coroutree-gui --trace netty-11.ctrace   # in the coroutree checkout, to look at the tree
```

## Results (2026-12-19, Apple Silicon, JDK 25, kotlinx.coroutines 1.11.0)

### Coroutines per call (coroutree)

| | per call | made at |
|---|---|---|
| `memory` | 2 | `withContext(exchange)` Client.kt:150, `withContext(NonCancellable)` in `Exchange.end` Client.kt:91 |
| `memory-stream` | 3 | + `coroutineScope` in `Exchange.own` Client.kt:62 |
| `netty` | 6 | + `coroutineScope` Client.kt:173, `launch` Client.kt:174 and a `CompletableDeferred` in `ClientConnection.exchange` (Netty client), + `launch` Server.kt:343 (the exchange) |
| `netty-stream` | 7 | all of the above |

The server makes the one coroutine that its design asks for: an exchange is one coroutine. The client makes five for
a call on Netty, and two for a call in memory that opened no stream.

### Cost (median of 7 rounds, debug mode off)

| per call | ns | bytes |
|---|---|---|
| `handler` | 22 | 88 |
| `memory` | 227 | 1360 |
| `memory-stream` | 533 | 2720 |
| `netty` | 34 300 | 7160 |
| `netty-stream` | 37 450 | 10 446 |

| primitive | ns | bytes |
|---|---|---|
| `withContext(fresh element) {}` | 117 | 360 |
| `withContext(NonCancellable) {}` | 93 | 264 |
| `coroutineScope {}` | 39 | 152 |
| `coroutineScope { launch(UNDISPATCHED) {} }` | 85 | 272 |
| `currentCoroutineContext()[Connection]` | 9 | 0 |
| per connection: scope with `Connection` / without | 19 / 10 | 120 / 48 |
| per exchange: `launch(UNDISPATCHED)` with `Connection` / without | 45 / 35 | 160 / 112 |

With `-ea` (debug mode on, as in `kotlin run` and in tests) every `withContext` and `launch` renames the thread:
`memory` is 1388 ns instead of 227, and each of those primitives is about 750 ns.

### Start

97 ms from `main` to a listening server, 5 ms for the client, 30 ms to the first response, 0.9 ms for the second.
2618 classes are loaded by then: 607 of Netty, 140 of kotlinx.coroutines, 66 of this library.
The coroutines that a start makes: 6 (`runBlocking`, 2 `install`, the `SupervisorJob` of the exchanges, and on stop
`withTimeoutOrNull` and `cancelAll`).

## What it says

- In memory, a client's overhead is its two `withContext`s: together about 210 ns, which is all of the 205 ns between
  `handler` and `memory`, within noise. `Exchange.end` enters `NonCancellable` on every call, also when the call opened nothing.
- On Netty the coroutines of the client are about 300 ns and 1 KB of a 34 µs and 7 KB call: under 1 % of the time
  over loopback, and less over a real network. They are allocation, not latency.
- `Connection` in the context costs about 10 ns and 48 bytes per exchange, and 72 bytes per connection. It is not
  expensive. What speaks against it is its type: `connection()` is nullable, a handler's signature does not say it
  needs one, it is lost in a coroutine outside the exchange, and anyone can put a `Connection` in a context.
- Coroutines play no part in the start. Netty does.

## After: `Exchange.end` without a coroutine when the call opened no stream (2026-12-19)

`end()` takes the lock with `tryLock`, which does not suspend, and returns when nothing was opened.
`memory`: 2 → 1 coroutine per call, 227 → 158 ns, 1360 → 1048 bytes. `netty`: 6 → 5, within the noise in time.
