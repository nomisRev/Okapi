# Can we replace the builders on the HTTP path?

Kotlin 2.5.0, kotlinx.coroutines 1.11.0, OpenTelemetry Java extension 1.68.0. JVM only.
The [implementation](src/Builders.kt) lives in this experiment. [Background and source audit](boundaries.md).

The [frame follow-up](frames.md) fixes the observed trace leak in a variant of `contextOnly`
and tests whether the real client can share its caller's job.

| Candidate | Compared with | Decision |
|---|---|---|
| `contextOnly` | Client `withContext(exchange)` | **Reject.** A child can outlive the call, cancellation can reach the caller, and an outer trace can stay current after its scope exits. |
| `ownedLaunch` | Server `launch(start = UNDISPATCHED)` | **Reject.** A parent can finish waiting before cleanup runs. Entry sees another request's thread state. |
| Reused `PreparedLaunch` | Same server launch, fixed context, empty delta | **Conditional equivalence for the tested contract on 1.11.0.** Keeps the coroutine, child link and thread machinery. Requires internal APIs. |

Counterexamples disprove equivalence. Passing a finite suite cannot prove it for every interleaving, library
version or user-supplied context. Below are the counterexamples, the narrower argument for the third candidate
and what the measurements can support. No change to a shipped engine is needed to reproduce this.

## What breaks

### 1. A continuation adding only a call marker

`contextOnly` checks `ensureActive`, adds a fresh ordinary element to the caller's context and starts the
block with a forwarding continuation. It cannot change a dispatcher, thread element or job directly.
The marker models the private `Exchange` key. This is a more restricted operation than arbitrary `withContext`.

[ContextOnlyTest](test/ContextOnlyTest.kt) runs both paths. Synchronous values, throws, a resumed failure,
nested marker shadowing, inherited trace access and cancellation of a suspended read work in those examples.
Three differences suffice to rule it out.

* A reader launches a child through `CoroutineScope(currentCoroutineContext())`. The child waits on a gate.
  The call using `withContext` cannot return before the gate opens. The marker wrapper returns immediately.
  The outer job still owns the child. In [Client.kt](../../http/src/Client.kt), that is too late to prevent
  `exchange.end()` from discarding a stream the child is using.
* The block cancels `currentCoroutineContext().job` and returns synchronously. With `withContext` the caller
  catches cancellation and stays active. With the wrapper the body returns successfully into a cancelled caller.
  An exit check could reject the value, but cannot undo cancellation of the wrong job.
* An outer `withContext(trace)` encloses the marker call. The inner read yields. Immediately **after**
  the outer scope exits, the coroutine context has no trace but `Context.current()` still sees the trace in
  the wrapper case. After `runBlocking` unwinds the thread is clean. Checking only at that point misses it.

The last case needs no `flowOn`, no added thread element in the wrapper and no change of dispatcher.
The forwarding continuation does not implement `CoroutineStackFrame`. The JVM
[undispatched restoration walk](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L114-L161)
stops at such a frame. Even repairing the walk would leave the two job counterexamples.

### 2. A continuation with its own job

`ownedLaunch` creates `Job(parent.job)` under the server supervisor and installs the job in the logical
context. Synchronous completion and failure go to the same completion as a later resume. It reports a
non-cancellation failure of the body to the exception machinery. The body can launch children on its scope.

[LaunchTest](test/LaunchTest.kt) uses a dispatcher with a manually advanced queue. No sleeps are needed.
After starting a body that awaits cancellation, cancel the exchange or its supervisor, then advance one task.

| Observation | Standard and prepared | Owned |
|---|---|---|
| Exchange complete before advancing the queue | No | **Yes** |
| Cancelled supervisor complete before advancing the queue | No | **Yes** |
| Ordering | Body finally, then job completion | **Job completion, then body finally** |
| Queued successful resume cancelled before it runs | Result discarded | Result discarded |

The suspended body itself is not a child of the manual job. [JobImpl](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/JobSupport.kt#L1425-L1432)
can complete on cancellation. Calling `complete()` from the continuation later cannot keep that job alive.
In the engine this could let shutdown release dependencies during cleanup. Prompt cancellation of an
individual suspended operation alone is insufficient.

The test starts under ambient `previous` with a logical `request` in both OpenTelemetry and a ThreadLocal.
The raw prefix sees `previous`, then sees `request` after an intercepted yield. This is observable by a
synchronous logger before the first suspension. [ThreadStateTest](test/ThreadStateTest.kt) also demonstrates
that the raw launch shares a copyable element with its parent. A wrapper around entry alone would still
leave the completion race.

## Why the prepared launch is different

The proposed saving is one repeated context construction decision. It does **not** remove a job or replace
kotlinx.coroutines' undispatched start. Here is the argument for the fixed, standard context used by the
server when it already chose `UNDISPATCHED`.

1. For a stable scope with an interceptor, no copyable elements, coroutine debugging off and no launch delta,
   [newCoroutineContext](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L24-L97)
   scans for copyable elements, adds the empty context, and returns the original object. Preparation checks
   these preconditions and reference identity. Reuse additionally checks the scope still supplies that object.
   This reasoning assumes immutable structure and pure context operations.
2. With copyable elements the probe short-circuits **before** copying. Each launch calls the library's
   context factory. Missing interceptors also use that path. Debug mode adds an ID, so the identity check
   fails and each start gets a fresh ID. The preparation probe can consume an extra debug ID.
3. [launch](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Builders.common.kt#L200-L211)
   creates a [StandaloneCoroutine](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Builders.common.kt#L519-L527).
   The prototype creates a fresh subclass of the same `AbstractCoroutine<Unit>` with the same parent,
   activation flags, failure hook and `start(UNDISPATCHED, child, block)`. Parent registration, job
   replacement, cancellation, child waiting, thread installation, interception after suspension and final
   completion therefore use the same library code. The class name and debug observations can differ.
4. [netty.patch](netty.patch) leaves `DEFAULT` alone when the user provided an interceptor. Only the
   existing inline branch uses the prepared launcher. HTTP/1.1 can amortize preparation over keep-alive.
   HTTP/2 creates a handler per stream, so look at the single-use result too.

This is a source-level argument about specific semantics. It assumes no agent rewriting only the public
builder, no dependence on exact implementation classes or debug IDs, and a fixed library version.
`AbstractCoroutine` and `handleCoroutineException` are internal APIs. A caller that needs a fresh trace
per request must establish it per request. Never cache the previous request's trace in a connection scope.
The test stamp in the fixed parent models inherited state, not per-request header extraction.

## Measurements

[Comparison.kt](src/Comparison.kt) uses fresh call markers, reads them back and publishes the result.
Server bodies publish the current job. Server starts use the same supervisor, loop dispatcher and peer,
and start from a callback with no ambient request trace. The client already has its inherited trace.
The OTel rows use a real OpenTelemetry context element with a key, without an SDK, exporter or Java agent.
The queue checks that a yielding server job completes after one resume with no leftover work.

Four fresh JVMs, alternating forward and reverse case order, debug off, macOS arm64, JDK 25.0.5.
Each cell gives the range of four medians as **ns/op / allocated B/op**. Each JVM used one warm-up and
seven measured rounds, 150,000 synchronous or 40,000 yielding operations per round. Allocation includes
all JVM threads. Compare within each row. Server and client use different loops. These are builder costs
including the small body and harness, without sockets.

| Client | `withContext` | `contextOnly` |
|---|---:|---:|
| Plain, synchronous | 115–131 / 336 | 13–33 / 64 |
| Plain, yield | 157–200 / 464 | 72–83 / 256 |
| OTel, synchronous | 142–157 / 440 | 28–32 / 208 |
| OTel, yield | 384–419 / 640 | 120–128 / 288 |

| Server | `launch(UNDISPATCHED)` | `ownedLaunch` | Prepared, reused | Prepared, one use |
|---|---:|---:|---:|---:|
| Plain, synchronous | 72–88 / 168 | 53–62 / 128 | 53–79 / 128 | 82–95 / 128–152 |
| Plain, yield | 125–163 / 216 | 107–114 / 240 | 113–129 / 216 | 133–158 / 216 |
| OTel, synchronous | 112–140 / 224 | 49–51 / 216 | 86–99 / 224 | 125–151 / 224 |
| OTel, yield | 235–265 / 304 | 139–156 / 296 | 214–241 / 304 | 257–280 / 304 |

The low raw OTel times include skipping the required installation. Neither raw column is a valid speedup
for equivalent behavior. Prepared reuse showed the clearest time difference for synchronous inherited OTel,
with identical allocation there. Only plain synchronous reuse showed a 40 B allocation difference. Both
versions still create the same kind of job. Treat the difference as specific to these JVM runs. The
single-use results give little incentive to prepare a launcher per HTTP/2 stream.

### Netty loopback

I used two isolated copies of `0c45509` with the same experiment source added to `http-netty`.
Only the prepared copy received the dispatch patch. Both passed **362 Netty tests** with coroutine
debugging disabled. The existing `bench calls` ran in baseline, prepared, prepared, baseline order.
Each row gives the ranges of two JVM medians, 20,000 calls per measured round. The plain HTTP/1.1
loopback benchmark includes the Netty client, handler and server, with no telemetry installed.

| Response | Current ns / B | Prepared ns / B |
|---|---:|---:|
| Bytes | 36,716–37,425 / 7,172–7,229 | 37,004–37,225 / 7,117–7,188 |
| One streamed chunk | 50,336–50,753 / 10,831–10,865 | 50,342–50,790 / 10,852–11,003 |

**Keep the stock builders.** The measurements do not establish an end-to-end benefit that justifies
an internal API dependency. These are sequential loopback calls. There is no throughput, tail latency,
HTTP/2 performance or instrumented end-to-end claim here. The two disproven candidates stayed out of
the HTTP engine. Their microbenchmarks measure the work one could save by giving up guarantees.

## Reproduce

From the repository root, run the tests and comparison. Several tests deliberately assert the precise
**wrong** behavior of a prototype. A green run means the counterexample reproduced. Revisit those
assertions on any Kotlin, coroutines or OpenTelemetry update.

```sh
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm
for order in forward reverse forward reverse; do
    ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- compare "$order"
done
```

For the Netty checks, use the historical checkout in two fresh directories. This needs the local Toolchain,
loopback sockets and Docker for h2spec. The patch is only for that checkout.

```sh
set -e
mkdir -p build
work=$(mktemp -d build/coroutine-comparison.XXXXXX)
for variant in baseline prepared; do
    dir="$work/$variant"
    mkdir "$dir"
    git archive 0c45509 | tar -x -C "$dir"
    cp benchmarks/coroutines/src/Builders.kt "$dir/http-netty/src/Builders.kt"
done
git apply --unidiff-zero --directory="$work/prepared" benchmarks/coroutines/netty.patch
for variant in baseline prepared; do
    (cd "$work/$variant" && JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test http-netty -p jvm)
done
for variant in baseline prepared prepared baseline; do
    (cd "$work/$variant" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls)
done
```

## What the tests cover

* [ContextOnlyTest](test/ContextOnlyTest.kt) exercises the client comparison, including the three
  counterexamples above.
* [LaunchTest](test/LaunchTest.kt) controls the order of entry, suspension, queued resume, disconnect,
  shutdown, cancellation before entry and failure before or after suspension. It verifies one failure
  report under a supervisor and waiting for a successful body's child. It also runs two overlapping
  exchanges on one standard or prepared launcher with distinct nested contexts and cleanup that yields
  inside `NonCancellable`. Completion waits through cleanup and the thread returns to its previous state.
* [ThreadStateTest](test/ThreadStateTest.kt) verifies copy counts, dispatcher fallback and context
  reuse under the two debug settings. Two requests start on the caller, resume and interleave on a real
  single-thread executor, then an ordinary executor task checks both ambient values. The raw entry
  problem is easy to miss if a test starts checking only on that worker.
* [BoundariesTest](test/BoundariesTest.kt) supplies the original controls for interception and cancellation.
  The separate [flowOn finding](../../tools/review/upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md) applies
  equally to the standard and prepared launch designs in principle. These builders make no change to Flow.
  The Netty checks here used the existing engine suite, without a tracing agent.
