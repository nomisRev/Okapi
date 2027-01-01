# A suspended flowOn producer can leave thread context on a reusable JVM thread

Local reproducer for review. No issue filed. The observed behavior involves the interaction between
kotlinx.coroutines and thread context elements. Attribution is open.

## Run

From this directory inside typed-http, run the [standalone program](probe/src/main.kt).
The parent wrapper reports a warning about this subproject having no wrapper of its own.

```sh
../../../../../kotlin run -m probe --jvm-args="-Dkotlinx.coroutines.debug=off"
```

Kotlin Toolchain 0.15.0, Kotlin 2.5.0, kotlinx-coroutines-core-jvm 1.11.0,
opentelemetry-extension-kotlin 1.68.0, JDK 25 on macOS arm64. No Java agent, SDK, HTTP library or exporter.
Each case starts with a fresh thread. Output reports observations so the same program can compare versions.

## Expected

After all work has returned, an unrelated task submitted directly to that executor should see the original
values, both null. A reader with an explicit element should see its own value. Absence of a reader element
doesn't explicitly install a neutral value, so distinguish observations inside the callback from the residual
state **after** the coroutine has completed.

## Observed

Run a single-thread executor as a dispatcher. On that same executor, launch undispatched, collect a cold flow
that calls `yield()` before its sole emission, join from outside, then submit an ordinary task to the executor.
These results repeated in three JVMs. Each cell gives OpenTelemetry / regular ThreadLocal, with – for null.

| Producer elements | Matching reader elements | In collect | After collect | Next executor task |
|---|---|---|---|---|
| OpenTelemetry | yes | reader / – | reader / – | **reader** / – |
| OpenTelemetry | no | producer / – | – / – | – / – |
| ThreadLocal | yes | – / reader | – / reader | – / – |
| ThreadLocal | no | – / producer | – / – | – / **producer** |
| Both | yes | reader / reader | reader / reader | **reader** / – |
| Both | no | producer / producer | – / – | – / **producer** |
| Both with `buffer(0)` | yes | reader / reader | reader / reader | – / – |
| Both with `buffer(0)` | no | – / – | – / – | – / – |

The smaller `runBlocking` cases isolate the suspension. With an explicit OpenTelemetry reader,
`flow { yield(); emit(Unit) }.flowOn(producer)` left **reader** after return. A switch to
`Dispatchers.Default` in place of `yield()` sometimes left reader and sometimes null. Use the yield case to reproduce.
The synchronous producer, a yield only in the reader, direct nested `withContext` and the rendezvous channel
control all left null. The channel changes execution and backpressure. These controls don't establish a general fix.

## Check on typed-http

[NettyProbe.kt](NettyProbe.kt) is a separate HTTP/1.1 loopback check. From the repository root,
run it in a fresh copy. The experiment module supplies the main class and the existing Netty dependencies.

```sh
scratch=$(mktemp -d)
git archive 632b32d | tar -x -C "$scratch"
module="$scratch/experiments/coroutines"
cp tools/review/upstream-issues/kotlinx-coroutines/1-flowon-context/NettyProbe.kt "$module/src/main.kt"
sed '/^test-dependencies:/d' benchmarks/coroutines/module.yaml > "$module/module.yaml"
(cd "$scratch" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off")
```

Each case starts a fresh server. The exchange job's completion handler submits an ordinary task on the
same event loop. In two runs, every task verified the same thread identity. The values in the response
body were correct in all eight cases. After a yielding producer with both elements installed by `flowOn`,
the plain task saw **OTel=reader TL=null** when the server context supplied both reader elements.
Without them it saw **OTel=null TL=producer**. A yielding stream without `flowOn`, a synchronous
`flowOn` producer and the `buffer(0)` control each left both null with and without a reader.
This tests the thread after completion. It does not show another HTTP request receiving those values.

## Where to investigate

[ChannelFlowOperator.collect and withContextUndispatched](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/flow/internal/ChannelFlow.kt#L145-L239)
can use the same dispatcher without a channel. Check the context on both sides of a suspension, including the
forwarding continuation, the downstream emit and the final restore after returning to the executor.
[OpenTelemetry storage](https://github.com/open-telemetry/opentelemetry-java/blob/v1.68.0/context/src/main/java/io/opentelemetry/context/ThreadLocalContextStorage.java)
ignores a close when the scope no longer represents the current context. A regular ThreadLocal has different
restore behavior. The observations alone do not identify which update or restore was responsible.
