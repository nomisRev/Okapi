# Does a client exchange need its own job?

**The marker can share a job. The current call contract needs a distinct lifetime.** Linking
`CoroutineStackFrame` fixed the [earlier restoration failure](builders.md) on the JVM.
It did nothing to attach children to the call or isolate a reader's cancellation. Two tests against
the real `HttpClient` distinguish those concerns, even though all four builds passed the existing
22 JVM `ClientTest` cases.

Keep `withContext(exchange)` for now. There is no separate `Job()` inside
[Exchange](../../http/src/Client.kt). The job in question is the lexical child that `withContext`
creates around `send` and `read`. It is also distinct from the job used to stop a collection in
`Exchange.own` and the engine's upload lifetime. This experiment changes only that lexical boundary.

## What linking the frame fixes

The [frame-aware prototype](src/Frames.kt) differs from [contextOnly](src/Builders.kt) by implementing
[CoroutineStackFrame](https://github.com/JetBrains/kotlin/blob/v2.5.0/libraries/stdlib/jvm/src/kotlin/coroutines/jvm/internal/CoroutineStackFrame.kt)
on the forwarding continuation. The implementation adds two members.

```kotlin
override val callerFrame get() = caller as? CoroutineStackFrame
override fun getStackTraceElement(): StackTraceElement? = null
```

The first line links to the *actual* caller. Returning null for the source location is fine. Returning
null for the caller when a frame is available would break the chain again. The logical context still
comes from `caller.context + marker`. The wrapper still checks cancellation at entry and starts directly.

In kotlinx.coroutines 1.11.0, [the JVM resumption path](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L114-L161)
can walk to the enclosing undispatched completion and save the old thread state there. That completion
[restores it](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L269-L289)
before resuming the outer caller. An opaque forwarding continuation can cut the walk short.

[ContextOnlyTest](test/ContextOnlyTest.kt) enters `withContext(trace)`, runs a suspending read inside
the candidate and samples both the logical trace and `Context.current()` immediately outside the trace
scope. The opaque wrapper left the trace current there. The linked version restored it. Checking only
after `runBlocking` returned would have missed the failure. The linked versions also passed a worker
switch followed by a yield, on success and exception, with an inherited OpenTelemetry element and
a second ThreadLocal. A plain executor task checked the worker after use.

A stack link supplies **no thread installation on entry**. It cannot safely introduce a new trace,
dispatcher or job by itself. This is a JVM implementation detail, depends on the surrounding frames and
does not address the separate [flowOn finding](../../tools/review/upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md).

## What the real client needs

Each scratch client uses the same [ExchangeTest](test/ExchangeTest.kt), real private `Exchange`, in-memory
handler, response ownership and cleanup. The implementation that fails is never installed in the working tree.

| Client boundary | Outer trace restored | Child reads stream | Reader cancels current job |
|---|---|---|---|
| `withContext(exchange)` | Yes | Reads `ok` before return | Caller catches cancellation and stays active |
| `framed(exchange)` | Yes | Call returns early, child gets `StreamOver` | Call returns normally into a cancelled caller |
| `scopedFrame(exchange)` | Yes | Reads `ok` before return | Isolated |
| `guardedFrame(exchange)` | Yes | Reads `ok` before return | Isolated |

**Child waiting.** The reader starts a child with `CoroutineScope(currentCoroutineContext()).launch`.
The child waits at a gate. The reader returns. Under the stock builder, the call waits for that child.
When the test releases it, the child reads the response and completes. Under `framed`, the parent
of the child is the caller's job. `exchange.end()` runs while the child is waiting, discards the
unread body and marks the stream over. The same test releases the child and it can no longer read.
The outer coroutine eventually waits for it, after the damage is done.

This distinguishes a child attached to the call from an escaped reader on an independent scope.
[The existing client tests](../../http/test/ClientTest.kt) deliberately exercise such an external
reader and expect the call to stop it. That is still required by [C6](../../docs/engines.md).
C2 also requires structured completion. Do not join everything on the caller's job. That includes
siblings the call does not own, and an unrelated sibling can itself be waiting for the call to finish.
A snapshot of `Job.children` also races new attachments.

**Cancellation isolation.** A reader can cancel `currentCoroutineContext().job` and return synchronously.
No suspension is necessary. A shared job is exactly the caller's job. A successful-return `ensureActive()`
could reject the value, but cannot undo the cancellation. A child failure under an ordinary shared parent
can likewise cancel unrelated work. If the caller has no job, the bare forwarding wrapper provides none.

The exchange's mutex, guarded streams and `callWaitsFor` are useful even with a shared job, but they
only know explicitly registered work. They cannot see every child created by a handler, middleware or reader.
In particular, `exchange.rest()` waits for registered uploads **after** `end()` on success. Moving the
upload into the lexical child scope could deadlock full duplex, as described in
[issue 17](../../tools/review/design/17-netty-client-stops-sending.md). Leave that protocol alone.

Sharing would require a narrower API where all work finishes inside a direct suspend call, nobody relies
on cancellation isolation, and no callback can attach work to the current job that must precede cleanup.
The public client accepts arbitrary suspend functions. Deciding after a fast synchronous return, or by
checking for a byte body, is too late. Even the cancellation counterexample uses an empty response.

## Can we keep the job more cheaply?

`scopedFrame` installs the ordinary marker outside `coroutineScope(block)`. The new
[ScopeCoroutine](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/internal/Scopes.kt#L11-L36)
gets the marker in its parent context and supplies the structured job. No initial dispatcher switch is
requested. The scope test holds the last child on a different worker until the body returns, then verifies
the caller resumes on its own thread. The tests also exercise already-cancelled entry and cancellation
during a suspended read.

There is still an observable difference. An inherited `ThreadContextElement` can inspect the job in
`updateThreadContext`. Our `InstalledJob` element records it in a ThreadLocal. At entry, the plain scoped
wrapper ran under the new logical job with **the old job in the ThreadLocal**. After yielding they matched.
The standard builder reinstalls inherited thread elements at entry. The scoped wrapper skips that work.
OpenTelemetry passed the scenarios above, but it does not represent every legal thread element.

`guardedFrame` therefore falls back to `withContext` whenever the caller contains any
`ThreadContextElement`, including tracing and the JVM debug ID. It scans the context even on the plain
path. It preserves the outcomes we tested and still creates a job in both branches. It has no demonstrated
allocation advantage and adds a JVM-specific maintenance burden. The tests cover the specified cases.
They cannot establish equivalence for all interceptors, races, agents or platforms.

## Measurements

Kotlin 2.5.0, kotlinx.coroutines 1.11.0, OpenTelemetry Java extension 1.68.0, JDK 25.0.5 on macOS arm64.
Assertions on, coroutine debug off. Entries are **ns/op / allocated B/op**. Each range spans the JVM
medians. Each median uses seven rounds after one warm-up round. The allocator counter covers the process.

### Marker only

Four JVMs with alternating case order, 150,000 synchronous or 40,000 yielding operations per round.
[Comparison.kt](src/Comparison.kt) creates a fresh marker and reads it back.

| Operation | Plain sync | Plain yield | OTel sync | OTel yield |
|---|---:|---:|---:|---:|
| `withContext` | 95–113 / 336–376 | 162–218 / 464–504 | 142–152 / 440–480 | 378–436 / 640–680 |
| Opaque `contextOnly` | 24–33 / 64 | 78–82 / 256 | 30–32 / 208 | 120–132 / 288 |
| Linked `framed` | 22–31 / 64 | 76–81 / 256 | 30–32 / 208 | 117–141 / 288 |
| `scopedFrame` | 52–76 / 344–424 | 120–133 / 472 | 74–75 / 448 | 178–189 / 528 |
| `guardedFrame` | 61–90 / 344–424 | 120–134 / 472 | 160–174 / 480 | 415–434 / 680 |

The frame link had no measurable allocation cost in these cases. The large savings for `framed` come
with a change in lifetime. The scoped variant skips observable thread work. JVM optimization and case
order affect allocation, particularly for plain synchronous scopes.

### In-memory HttpClient

Two fresh JVMs per implementation in opposite build orders. Each operation calls `client(request)`
and publishes the complete response. The wire either answers immediately or yields once before returning
`Content("ok")`. Each round uses 100,000 or 50,000 calls respectively. No network, agent or exporter.

| Boundary | Plain sync | Plain yield | OTel sync | OTel yield |
|---|---:|---:|---:|---:|
| `withContext` | 183–195 / 1,120 | 230–235 / 1,200 | 193–226 / 1,208 | 382–422 / 1,440 |
| `framed` | 141–144 / 912 | 183–201 / 992 | 75–80 / 976 | 177–217 / 1,088 |
| `scopedFrame` | 156–157 / 1,152 | 214–218 / 1,232 | 149–171 / 1,176 | 229–240 / 1,288 |
| `guardedFrame` | 149–188 / 1,152 | 189–214 / 1,232 | 209–221 / 1,208 | 394–425 / 1,440 |

Compare implementations within a column. The traced cases followed the plain cases in each process.
The unusually low traced `framed` time is a reason to avoid attributing cross-column differences to
tracing alone. Two JVMs and this lightweight harness cannot establish a throughput improvement.
On the plain in-memory path the guarded variant costs **32 B more** per call, even where time improved.
On the traced path it delegates to stock and allocated the same amount.

## Reproduce

From the repository root, run the experiment tests in both debug modes and the marker comparison
with debug off. Debug mode adds its own thread context element, which changes the guarded path.

```sh
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm
for order in forward reverse forward reverse; do
    ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- compare "$order"
done
```

[prepare-exchanges.sh](prepare-exchanges.sh) makes four JVM test trees under `build/` from
`418100d` and overlays the current experiment sources. In three trees it widens the marker parameter
to `CoroutineContext.Element`, generates common declarations and JVM implementations, and replaces
only the `withContext(exchange)` call in the client. The fourth tree is the control.

Run the following in a shell that continues after test failures. **Two failures are expected only
for `framed` in `ExchangeTest`**. The assertions are identical across all four builds.

```sh
work=$(sh benchmarks/coroutines/prepare-exchanges.sh)
for variant in withContext framed scopedFrame guardedFrame; do
    echo "$variant"
    (cd "$work/$variant" && JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test http ClientTest -p jvm)
    (cd "$work/$variant" && JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines ExchangeTest -p jvm)
done
for variant in withContext framed scopedFrame guardedFrame guardedFrame scopedFrame framed withContext; do
    echo "$variant"
    (cd "$work/$variant" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- exchange)
done
```
