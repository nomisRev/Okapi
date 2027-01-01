# Coroutine boundaries on the request path

2026-12-27 · typed-http at `632b32d` · Kotlin 2.5.0 · kotlinx.coroutines 1.11.0 · JVM measurements

**Keep the exchange job. Call ordinary suspending functions inside it.** Pay for another scope when it has a
specific job to do, such as waiting for children, isolating cancellation or installing a different context.
The most promising places to look are repeated boundaries per chunk, stacked middleware with identical lifetimes,
and unnecessary work on calls with no stream. A raw continuation at the server entrance would lose guarantees
that are observable even when the handler returns immediately.

**One finding blocks a shortcut for tracing.** In [standalone JVM and Netty loopback probes](../../tools/review/upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md)
a suspended `flowOn` producer left an OpenTelemetry value visible to a later task on the same thread.
Check the thread after the coroutine unwinds. Tests of the span inside the handler alone can pass.

[Measurements](#measurements) · [Code audit](#code-audit) · [Tracing](#tracing-and-streams) · [Refactoring order](#refactoring-order)

## What the follow-up experiments changed

The audit below describes `632b32d`. These later results include prototypes through `4474d2f`
on `experiment/exchange-cleanup`. Check the client in your checkout before assuming an optimization landed.

| Question | Evidence and decision |
|---|---|
| Can we remove the builder? | [Three replacements](builders.md) exposed stale thread state and premature completion. [Linking the JVM frame](frames.md) fixed the observed `contextOnly` trace leak. Children could still escape and self-cancellation could still reach the caller. Keep the lexical job created by `withContext(exchange)`. |
| Where can byte responses save work? | [Skipping finished cleanup](paths.md) and specializing whole reads preserve ownership. The direct reader saved 216 B per plain byte call in a steady loop. The short handler-switch regression persisted. Measure a new receiver class and the first suspension independently. |
| What can a typed endpoint share? | Precomputing default `Accept` saved 72 B per call in JVM medians. Preserve explicit headers. Reuse literal paths only without captures. Never share a reader bound to the caller's `Raise`. |
| Can we defer the mutex? | Lazy tracking saved 240 B when nothing registered. A byte response with an upload still registers. Protect a contended handoff against cancellation. The later atomic stack accepts each entry before terminal close or leaves disposal to the late owner. |
| Can the guard share a job or omit checks? | Borrowing the reader's job cancelled an escaped reader and lost a child wait. An unchecked wrapper lost cancellation between emissions, context checks and exception transparency. Reusing the stream record as an `AbstractFlow` kept the collector scope and saved 88 B in a diagnostic whole read. Timings were mixed. |

These are separate JVM comparisons with different baselines. Do not sum the savings or infer network
latency from them. For the individual reports run `git show 4474d2f:experiments/coroutines/guards.md`
or substitute `inline.md`, `hotspot.md`, `handlers.md`, `typed.md`, `mutex.md` or `resources.md`.

Use the project skills for [boundary and registration tests](../../.agents/skills/kotlin-coroutine-boundaries/SKILL.md),
[checked stream guards](../../.agents/skills/kotlin-flow-guards/SKILL.md) and
[HotSpot measurement and Kotlin inlining](../../.agents/skills/hotspot-performance/SKILL.md).

## What each operation buys

| Operation | Lifetime and result | Entry and resumption |
|---|---|---|
| `handler(request)` | Same job and context, returns or throws to caller. No new wait for children. | Continues here. Normal suspensions can still dispatch. No implicit cancellation check at every call. |
| `coroutineScope { … }` | New lexical child job. Waits for its children, returns a value or throws. | Starts inline. No context delta, no explicit `ensureActive` at entry in this version. |
| `withContext(delta) { … }` | New lexical child job under the combined context. Waits for its children, returns a value or throws. | Checks the combined context for cancellation. Same interceptor can stay inline. Different interceptor uses the dispatcher machinery. |
| `scope.launch { … }` | A child of the receiver's job, if present. Returns a `Job`. The caller continues without joining it. | `DEFAULT` uses cancellable scheduling. A dispatcher can run inline. Cancellation before entry can prevent the body running. |
| `scope.launch(start = UNDISPATCHED) { … }` | Same parent, child, failure and completion rules as `launch`. | Installs JVM thread context and runs on the invoking thread until **actual suspension**, even when already cancelled. Subsequent ordinary resumes use the context dispatcher. |
| `block.startCoroutineUninterceptedOrReturn(completion)` | Only a continuation protocol. No new job, parent, wait, cancellation policy or error reporter. | Direct entry, bypassing the interceptor and thread-context installation. Later behavior depends on the continuation and suspension primitives. |

A suspend function that finds the data ready may never suspend. An undispatched launch can therefore finish,
run completion handlers or re-enter the engine **before the assignment of the returned job**. It can also block
the event loop for its entire CPU prefix. It has no trampoline for nested undispatched starts. `Unconfined`
has different resumption and event-loop rules and cannot enforce Netty affinity. `ATOMIC` still uses the
interceptor for entry and guarantees a start despite cancellation. `LAZY` delays the start and the parent
can still wait for that child.

The scope receiver matters. Inside `withContext(trace)`, `serverScope.launch { … }` inherits from
`serverScope`. A lexical `launch` on the new scope inherits the trace and belongs to that scope. A bare
`launch` in a handler lambda can resolve to an enclosing application scope. Look at its receiver.
`currentCoroutineContext()` reads the executing coroutine. Kotlin `context(…)` parameters alone do not
install coroutine elements or propagate thread locals.

A failing regular `launch` normally cancels its parent and siblings for a non-`CancellationException`.
Under a supervisor an unhandled launch failure is reported through the exception machinery. `join()` waits
without returning the child's failure, though cancellation of the waiter can throw. `async` stores the
result for `await()` and still has normal child failure propagation under a regular job. A scoped failure
from `withContext` or `coroutineScope` is rethrown to its caller, which can catch it without its job
automatically failing. A failure left uncaught can of course fail that caller. Replacing a scoped call with
`launch().join()` changes these semantics.

Sources for the public contracts are [launch](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/launch.html),
[UNDISPATCHED](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-coroutine-start/-u-n-d-i-s-p-a-t-c-h-e-d/),
[withContext](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/with-context.html)
and the [stdlib intrinsic](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.coroutines.intrinsics/start-coroutine-unintercepted-or-return.html).
Online API docs can describe a different release. The implementation links below use the versions in
[http/module.yaml](../../http/module.yaml). The [local checkouts](../../tools/review/research-frameworks/README.md)
have the same paths relative to each repository. Read the `kotlinx.coroutines` link with `git show 1.11.0:<path>`.

## Where the work goes

### Context composition

For the standard [CoroutineContext.plus](https://github.com/JetBrains/kotlin/blob/v2.5.0/libraries/stdlib/src/kotlin/coroutines/CoroutineContext.kt#L26-L45)
and [CombinedContext](https://github.com/JetBrains/kotlin/blob/v2.5.0/libraries/stdlib/src/kotlin/coroutines/CoroutineContextImpl.kt#L118-L166),
the context is a persistent chain with one element per key. A single element is a context in its own right.

1. `empty + x` returns `x` and `x + empty` returns `x`. Otherwise `left + right` folds the **right** operand.
   Adding a single element calls the fold operation once.
2. For each incoming element, remove its key from the accumulator. The rightmost value wins. Missing keys can
   require a full scan, but then `minusKey` returns the original chain. A match deep in the chain can rebuild
   the suffix above it. Unchanged prefixes are shared.
3. Keep the `ContinuationInterceptor` last, making a present interceptor cheap to find. Inserting a regular
   element before it often constructs two nodes. Other lookups walk from the end. On a context without an
   interceptor even that lookup can scan the chain.
4. For n existing elements and m incoming ones, simple constant-cost keys give worst-case O(mn + m²) work.
   Adding one is O(n) worst case. The number of operations, chain nodes constructed and surviving heap
   allocations are three different quantities. Custom context implementations can change the costs.

`ctx.minusKey(Job) + sending` and `ctx + sending` select the same job for standard contexts. The first
searches again for a key it just removed. Both can rebuild the same suffix. This equivalence applies to the
**composition** where an independent owner is already intended. It gives no reason to replace the parent of
an ordinary launch. Reversing the operands, passing an entire request context to a builder, or caching one
between requests can change the job, dispatcher, element order, trace and lifetime of retained objects.

### The two builders

[launch and withContext](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Builders.common.kt#L472-L505)
share [AbstractCoroutine](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/AbstractCoroutine.kt#L36-L62).
The coroutine object itself is a `Job`, scope and continuation. `initParentJob` finds the parent, starts it
if necessary and attaches the child. Then `parentContext + this` installs the new job. No separate call to
`Job()` is required for this. Normal [JobSupport](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/JobSupport.kt#L1011-L1055)
uses a child handle node and disposes the registration on completion. Simple successful completion has a
fast path. Active children, handlers, contention and exceptional completion can involve lists, atomic
transitions, waiting and exception aggregation. Empty-body costs don't model a busy server supervisor.

* [launch](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Builders.common.kt#L200-L211)
  builds a new context from the receiver, creates a standalone coroutine, then applies the start mode.
  On the [JVM](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L24-L97)
  it scans **both** sides for `CopyableThreadContextElement` even with an empty delta. It can copy inherited
  elements, merge collisions, add a debug id, and supply `Dispatchers.Default` when no interceptor exists.
  The [undispatched start](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/intrinsics/Undispatched.kt#L13-L31)
  wraps the intrinsic in thread-context management, probes and completion handling. It saves initial scheduling.
* `withContext` derives from the caller continuation. On JVM it first scans the **added** context for copyable
  elements. Without any there, it uses ordinary addition. Otherwise it merges or copies as needed, retaining
  inherited-only elements. It checks `ensureActive()` and chooses among three paths **before** adding its job.

| Combined context | Implementation in 1.11.0 | Consequence |
|---|---|---|
| `new === old` | `ScopeCoroutine` | Even `withContext(EmptyCoroutineContext)` creates a lexical scope. No separate thread update at entry. |
| Different context, `new[ContinuationInterceptor] == old[ContinuationInterceptor]` | `UndispatchedCoroutine` | Runs inline, adds a JVM marker if needed, updates and restores thread elements, including inherited ones. Equality here is intentional. |
| Unequal interceptors | `DispatchedCoroutine` | Starts cancellably. Coordinates completion racing suspension. When suspended, returns through the caller's intercepted continuation with prompt cancellation. |

A dispatch decision, an executor enqueue and a thread change are different events. A dispatcher can say
`isDispatchNeeded == false`. Completion can [win the race](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Builders.common.kt#L559-L599)
before the caller suspends. Conversely even the same-dispatcher path may wait for children and resume later.
A successful result queued back to a cancelled caller can be discarded. Acquire and release resources inside
the protected region or arrange an explicit handoff with cancellation cleanup.

[coroutineScope](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/CoroutineScope.kt#L842-L850)
goes straight to a scoped coroutine. Its body can start under cancellation, unlike the explicit entry check
of `withContext`. Both use [scoped completion](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/intrinsics/Undispatched.kt#L61-L95)
to handle a suspended body, synchronous success or throw, and a synchronous body with unfinished children.
`CoroutineScope(context)` is a different operation. It wraps a context and adds a fresh root `Job()` if
one is missing. In particular `CoroutineScope(ctx.minusKey(Job)).async { … }` has a new parent.

`withContext(NonCancellable)` deliberately replaces the parent for cleanup. Its scoped job still exists,
but [NonCancellable](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/NonCancellable.kt)
doesn't track children normally. Keep cleanup narrow, ensure it terminates and keep the original dispatcher
when possible. An ordinary same-dispatcher return without a child wait can succeed in a cancelled caller.
Adding a dispatcher can reintroduce a cancellable return. Never use `launch(NonCancellable)` for cleanup.

### What the intrinsic leaves to us

The public name is `startCoroutineUninterceptedOrReturn`. The similarly named `startUndispatchedOrReturn`
above is internal to kotlinx.coroutines. For the stdlib function the protocol is exact.

* A normal return, including `null`, is the result. A synchronous exception is thrown to the invoker.
  In both cases the completion is **not** called by the intrinsic.
* `=== COROUTINE_SUSPENDED` transfers the result to `completion.resumeWith(Result)`. That completion can
  race the return. Never interpret the sentinel as a response or resume the completion twice.
* The completion supplies the logical context. Entry skips interception. Later ordinary suspension points
  may still use interception. A raw `resumeWith` on an unintercepted continuation does not arrange dispatch,
  prompt cancellation or restoration for you. Calling `intercepted()` alone cannot retrofit job ownership.
  Even [JVM intrinsic code](https://github.com/JetBrains/kotlin/blob/v2.5.0/libraries/stdlib/jvm/src/kotlin/coroutines/intrinsics/IntrinsicsJvm.kt#L27-L76)
  can wrap a function reference to support later interception.

The [benchmark](src/main.kt) uses the intrinsic only as a control with the **unchanged** caller continuation.
In that situation a suspend call already does what we need. For a one-shot callback use
[suspendCancellableCoroutine](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html).
Handle completion during registration, unregister or cancel on cancellation where appropriate, arbitrate
duplicate terminal callbacks and release resources if cancellation wins after resume. A shared channel or
future may have other owners. Cancelling it blindly can break another request.

## Measurements

Run from the root. `bench context` isolates composition and synchronous calls. `bench calls` includes
loopback. Repeat in fresh JVMs, without the coroutine tracing agent.

```sh
./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench context
./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls
tack test coroutines -p jvm
```

macOS arm64, JDK 25.0.5, `-ea` with coroutine debug explicitly off. Ranges below are the min and max of
**three JVM medians**, seven measured rounds of 300,000 operations after one warm-up round in each.
Time and allocation medians are independent. `ThreadMXBean.totalThreadAllocatedBytes` includes other threads.
The first group stores a result in a volatile field. The remaining groups use empty, non-suspending bodies.
Raw numbers include harness cost.

| Operation | ns/op | B/op |
|---|---:|---:|
| Store the `runBlocking` context | 8–13 | 0 |
| Base + empty | 4–9 | 0 |
| Base + one prebuilt marker | 15–16 | 48 |
| Base + four prebuilt elements | 77–84 | 192 |
| Wide + replacement job | 36–42 | 144 |
| Wide minus job, then + replacement job | 64–77 | 144 |
| Direct suspend lambda | 5–7 | 0 |
| Intrinsic with unchanged continuation | 5–7 | 0 |
| `coroutineScope {}` | 20–26 | 120 |
| `withContext(empty) {}` | 23–37 | 120–152 |
| `withContext(marker) {}` | 100–128 | 352 |
| `withContext(marker + peer) {}` | 134–204 | 448 |
| `withContext(marker) { withContext(peer) {} }` | 249–339 | 664 |

Wide is base plus marker, peer, name and one ThreadLocal element. The replacement job is prebuilt and
never started as a child in this group. The raw/direct comparison is a floor subject to JIT elimination.
There is no measurable reason here to introduce the intrinsic in place of a direct call. The nested
comparison saves **216 B** in this setup when combined, including construction of `marker + peer`.
The job replacement comparison saves a scan, with no measured allocation saving.

A separate group enters an outer `withContext` once outside the timed loop and changes the number of
inherited `ThreadLocal.asContextElement` values. The inherited elements use different keys.

| Inherited elements | `withContext(marker)` ns / B | `launch(UNDISPATCHED)` ns / B |
|---:|---:|---:|
| 0 | 134–167 / 352 | 57–79 / 112 |
| 1 | 143–165 / 304 | 112–142 / 160 |
| 2 | 188–218 / 384 | 135–145 / 240–248 |

With a nonempty outer delta the JVM undispatched marker is already present. The zero row uses a different
outer scope path. Do not infer that a thread local saves 48 B. These times measure plain ThreadLocals.
The correctness checks use the real OpenTelemetry extension.

One separate run of the existing `bench` before adding this group gave 22 ns / 96 B for the direct handler,
187 ns / 1,120 B in memory and 636 ns / 2,872 B in memory with a streamed response. Sequential Netty
loopback gave 103 µs / 7,242 B for bytes and 54 µs / 10,511 B for a streamed response. The inversion and
the spread from [earlier measurements](README.md) make the latency data unsuitable for ranking those paths.
The handler control also omits whole-body handling and response copies. Subtracting these rows does not
isolate a single builder. Nothing here establishes a throughput gain, a tail latency improvement or a
cross-platform cost. Run a concurrent workload before changing an engine.

## Code audit

The invariants come from [the engine contract](../../docs/engines.md). Think separately about the lifetime
of a listener, a connection, an exchange, an upload, and a chunk.

### Netty server

```text
Listening.exchanges (SupervisorJob)
  ├─ request job     handler → response → collect/write → finish
  └─ sibling job     independent failure and cancellation
```

* [Server.kt](../../engines/http-netty/src/Server.kt), `handlerAdded` (443–447), constructs
  `exchanges + executorDispatcher + peer + context` once per installed handler. HTTP/1.1 amortizes this
  over keep-alive requests. HTTP/2 creates a `ServerConnection` **per stream** (244–248). Preserve S7
  precedence and the rejection of a server `Job`. The scope has an existing supervisor, so its construction
  adds no job. `connection()` is a lookup.
* `dispatch` (717–721) makes one job per exchange. With no supplied interceptor it starts undispatched
  on the event loop. With a supplied interceptor it uses `DEFAULT` so the handler's first instruction follows
  that policy. `answer` directly calls the handler and collects its response in the same job. A middleware's
  scoped child can of course change the context inside the handler. The switch at 756 belongs to WebSocket
  upgrade, outside ordinary HTTP. [Executor wrappers](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/Executors.kt#L120-L186)
  around the same executor compare equal here. Creating a wrapper doesn't prove a queue hop.
* `channelInactive` cancels the exchange except for the completed HTTP/2 write case. `Listening.stop` waits
  through grace, then cancels and joins the supervisor. `answer` distinguishes cancellation of the exchange
  from an inner timeout with `ensureActive`. Preserve failure reporting, a 500 before commitment and
  connection close or stream reset after commitment. An inline launch still executes its prefix if the
  supervisor was just cancelled. Test shutdown racing entry and disconnect racing publication of
  `exchange.job`. Keep `next`'s replay loop to bound pipelined recursion.
* [Netty.kt](../../engines/http-netty/src/Netty.kt) `Future.done` skips suspension for an already complete future.
  Otherwise it resumes a cancellable continuation. An already complete write is no cancellation checkpoint.
  `onLoop` runs an ordinary callback inline on-loop or submits it off-loop without awaiting it. It installs
  no coroutine thread state. Keep mutable connection state confined and avoid reading ambient trace state in
  queued callbacks. The executor adapter normally enqueues dispatched work even on its own thread.
  An immediate dispatcher can change ordering, reentrancy, fairness and rejection behavior.

### Client and bodies

* [http/src/Client.kt](../../http/src/Client.kt) `HttpClient.exchange` (268–283) enters one
  `withContext(exchange)` around send **and** read. The recorded handler (210) and `callWaitsFor`
  recover this call by key. Nested clients must shadow and restore it. Middleware may retry, hide a
  response, replace a stream or call from a child. A request that starts with bytes can still open a
  response stream. Dropping this scope only for byte requests breaks ownership and cancellation.
* `Exchange.own` uses `coroutineScope` at **collection**, giving the call a particular job to stop and
  join without cancelling an unrelated reader. `end` already marks the call over under `tryLock` and skips
  `NonCancellable` when no streams were opened. On contention or a stream, cleanup must still run after
  cancellation. Success ends streams **before** waiting for pending uploads. Failure ends them and signals
  cancellation to pending work. `cancel()` alone does not establish that every finalizer has returned.
* [Message.kt](../../http/src/Message.kt) `discard` skips non-streams. For a stream its child begins
  collecting synchronously, then is cancelled and joined. A normally dispatched child might never enter
  the producer's `try/finally`. A direct `firstOrNull()` can wait forever for a first byte.
  [Output.kt](../../http/src/Output.kt) also protects discard on a decoding failure.
* [Netty Client.kt](../../engines/http-netty/src/Client.kt) `ClientConnection.exchange` (391–476) now has
  `response` and `over` deferreds, an independent `sending = Job()`, and a launched child even for
  empty or byte uploads. The earlier benchmark's `coroutineScope { launch … }` label is historical.
  `sending.complete()` requests normal completion. The job still waits for its child, while the call
  can go on to await the response.
  `whenSent` observes the write on the event loop before a delayed sender resumes. `answered`, `linger`
  and `release` handle early answers, upload progress and reuse. C2–C4 require full duplex. A child of
  a scope that waits before handing off or discarding the response can deadlock against a backpressured
  server. Preserve the explicit failure and cancellation links when changing a detached producer.
* [Fetch.kt](../../engines/http-fetch/src/Fetch.kt) creates a sending job even for an empty request, launches
  only for a streamed request, and cancels from several response paths. Server `exchange` always starts
  undispatched and wires abort to the returned job. `fetchHandler` deliberately parents its supervisor
  to the supplied scope. Do not apply Netty's server context rule to that adapter.
* [Java.kt](../../engines/http-java/src/Java.kt) gives the request publisher the caller context minus `Job`.
  [OkHttp.kt](../../engines/http-okhttp/src/OkHttp.kt) separates duplex `async` from regular scoped upload,
  uses a cancellation watcher to unblock reads, and enters `withContext(blocking)` per read and duplex
  write. The blocking dispatcher is configurable. [WasiClient.kt](../../engines/http-wasi/src/WasiClient.kt)
  also uses a separately owned upload and protected cancellation/join. Changing all `minusKey(Job)`
  sites the same way would change distinct protocols.
* On [JS/Wasm](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jsAndWasmShared/src/CoroutineContext.kt)
  and [Native](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/native/src/CoroutineContext.kt)
  1.11.0 uses simple context addition and the corresponding thread-context wrappers just run the block.
  Job ownership, reentrancy, dispatcher behavior and cancellation still matter. JVM debug, JIT and
  ThreadLocal numbers do not transfer.

## Tracing and streams

The logical `CoroutineContext`, the thread's current OpenTelemetry context and the request's wire headers
are three distinct things. Adding an element to a value changes only the first. HTTP propagation still needs
extraction, parent selection and injection. With an agent, check who already started the server span.

[ThreadContextElement](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/-thread-context-element/)
saves the previous state for each update and restores it when that execution segment unwinds. A resume
on another thread can overlap the previous restore. Keep old state in the returned token, avoid shared
mutable scratch state, and never throw from update or restore. Ordinary thread-local elements are inherited
by reference. `ThreadLocal.asContextElement(value)` installs a snapshot. Later `set` calls are not
automatically tracked. The same issue arises with logging MDC snapshots. A plain coroutine element can
carry metadata for suspend code without making it visible to a synchronous JDBC call or logger.

The JVM [thread-context implementation](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/internal/ThreadContext.kt#L11-L93)
counts thread elements by folding. A [DispatchedContinuation](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/internal/DispatchedContinuation.kt#L12-L25)
caches the count or single element. Undispatched entry can scan afresh. With zero, no update follows.
With one, update calls that element directly and restore scans to find it. With several, it allocates
a state holder and arrays and restores in reverse. Elements may allocate too. JVM
[undispatched completion](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/jvm/src/CoroutineContext.kt#L114-L176)
also coordinates old state across nested continuations, including a possible frame walk and per-thread
recovery. A hand-written continuation wrapper can break that chain even if its `context` looks right.

OpenTelemetry Java 1.68.0's [Kotlin extension](https://github.com/open-telemetry/opentelemetry-java/blob/v1.68.0/extensions/kotlin/src/main/kotlin/io/opentelemetry/extension/kotlin/ContextExtensions.kt)
uses a [ThreadContextElement](https://github.com/open-telemetry/opentelemetry-java/blob/v1.68.0/extensions/kotlin/src/main/java/io/opentelemetry/extension/kotlin/KotlinContextElement.java)
that makes a context current and closes the corresponding scope on restore. It is not a copyable element.
`getOpenTelemetryContext()` falls back to root when absent. `Context.current()` reads ambient storage.
Our [entry test](test/BoundariesTest.kt) supplied the right element to the raw intrinsic and still saw
**previous** in `Context.current()` before suspension and **request** after a normal resume.

Practical rules for the [observation experiment](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-observation/modules/http/src/Telemetry.kt)
and its [OpenTelemetry adapter](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-observation/modules/http-otel/src/Otel.kt), which are outside the core engine:

* Capture at a trusted request boundary while the right context is current. For an agent this can be the
  inbound callback. Without one, explicitly extract the remote parent from the request following the tracing
  policy. Preserve baggage and suppression metadata. Never capture once at server or connection creation.
  In particular, two HTTP/2 streams on the same thread can have unrelated parents.
* If the context is known at launch and should cover **all** of that job, pass just that delta to the existing
  launch. Keep the existing start policy. For a narrower region use `withContext(active.asContextElement())`.
  Do not keep `makeCurrent().use { … }` open over a suspension. For an ordinary callback install and close
  the captured scope synchronously inside the callback, or resume a cancellable continuation and read it there.
  A method that merely sets the parent of a new span does not make the span current.
* A middleware's `withContext` ends when it returns a response. A cold response body starts later (S8).
  Closing the current scope and ending the logical span are different actions. Choose the span end explicitly,
  once, including empty bodies, failures, disconnect, ignored streams and cancellation. A producer completion
  by itself does not mean the last write was flushed. Client instrumentation must cover discard and retry too.
* [flowOn](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/flow-on.html)
  scopes upstream operators. It rejects a job. With compatible dispatchers and no required buffer,
  [ChannelFlowOperator](https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/flow/internal/ChannelFlow.kt#L145-L239)
  can use a direct or undispatched path with context work at emission. Changing dispatcher usually introduces
  a producer coroutine and channel, with buffering and possible loss of in-flight elements on cancellation.
  Adjacent operators fuse and the first upstream `flowOn` wins duplicate keys. Emitting inside
  `withContext(other)` in a plain `flow { }` violates flow context preservation when the emission context changes.
* **Treat same-dispatcher `flowOn(trace)` as unverified for thread isolation on this version.** With a
  yielding producer and an explicit OpenTelemetry reader, both saw their own values but the next ordinary
  executor task saw the reader's value. With an ordinary ThreadLocal only on the producer, the next task
  saw the producer's value. Details and controls are in the [local reproduction](../../tools/review/upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md).
  The cross-thread variant varied across runs. A yielding HTTP/1.1 response with both elements reproduced
  the residual state in two runs on the Netty event loop. A plain response flow left the thread clean.
  The probes do not establish that a second request read the stale value. The channel control `buffer(0)`
  avoided it here, but changes concurrency and can start the next production step before downstream
  processing finishes.
* Prefer one established exchange context spanning handler and engine-owned write when that lifetime is
  correct. If only a producer needs a different trace, first test an explicit design at that boundary.
  Do not silently move a client's downstream collector into the producer's context, or wrap only server
  collection in a new child in violation of S3. Keep automatic instrumentation on and off as separate tests.
  Verify both logical and ambient values **after** success, failure and cancellation on a reused thread.

## Refactoring order

1. **Start with work that serves no purpose on a particular path.** In Fetch, create `sending` only for
   streams and make every completion, abort and discard path account for its absence. In `Output.decoder`,
   guard the failure-path protected discard with `body is Content.Stream`. This second change is small and
   cold. At the two explicit sender replacements in Netty and Fetch, try `currentCoroutineContext() + sending`
   inside the scope factory. Keep the owner and the comment explaining the replacement. Measure before keeping it.
2. **Remove redundant middleware scopes by design.** Use explicit parameters for pure local metadata.
   Install a single small delta at the narrowest common lifetime when several ordinary, distinct keys always
   travel together. Prefer skipping optional disabled instrumentation before building anything. For example,
   for a new optional wrapper with no independent scope contract:

   ```kotlin
   suspend fun observed(request: Request, delta: CoroutineContext, next: HttpHandler): Response =
       if (delta === EmptyCoroutineContext) next(request)
       else withContext(delta) { next(request) }
   ```

   This assumes a trusted delta with no job or dispatcher. A previously unconditional `withContext(empty)`
   promised an entry check, a fresh job, child waiting and failure isolation. An explicit `ensureActive()`
   restores only the check. Before combining `withContext(a) { withContext(b) { … } }`, rule out distinct
   lifetimes, child launches on either receiver, cancellation or failure boundaries, dispatcher changes,
   copyable merge semantics and observable intermediate thread updates. Do not equate contexts by a hand-picked
   list of known keys. User elements and interceptors are open-ended.
3. **Measure per-chunk work before changing scheduling.** Count OkHttp blocking reads, duplex writes, actual
   dispatches and bytes per chunk. A larger read size or a dedicated producer might help, but moving `emit`
   inside the blocking context, shifting caller-owned uploads or adding read-ahead changes B4. Preserve
   cancellation of blocking calls and prompt resource release. Measure tiny and large chunks separately.
4. **Prototype Netty's whole-upload path only with a race harness.** Try a write listener for a single full
   request instead of a coroutine waiting for a future. Preserve write failure versus early response ordering,
   cancellation before head, the last-write reuse point, response ownership, retry eligibility, HTTP/2 reset
   and flow control. Even a single write can suspend. Awaiting it before reading the response can serialize
   full duplex. Keep the streamed path intact. For HTTP/2 measure construction per stream before sharing
   immutable connection facts. Never pool request jobs, call elements or captured thread state.
5. **Leave the server launch and client ownership scope in place** unless a replacement proves the same
   contract. A private scoped builder, copied kotlinx internals, a custom context map or a raw fast path
   selected on the assumption that a handler won't suspend all require much stronger evidence.

### What must pass

| Exercise | Check |
|---|---|
| Ready future, genuinely pending future, resume during registration, cancel before entry, after suspension and before return dispatch | Exactly one terminal outcome. No lost or double-released resources. Count dispatcher submissions and starts separately from thread names. |
| Nested scoped child that outlives the block, failed child, timed-out handler, typed error, supervised sibling | Wait at the same boundary. Preserve reporting and already committed responses. The next request succeeds. |
| Same worker reused for A then B, interleaved streams, explicit dispatcher, trace plus logging element, producer and reader independently suspended | Check first instruction, after each resume, downstream, finally, worker reuse and client trace parent. Test copyable element copy/merge counts when optimizing builder composition. |
| HTTP/1.1 pipelining, HTTP/2 multiplexing, slow consumer, early success/refusal, delayed upload resume, disconnect, shutdown during grace | Bound stack and memory, retain write order, cancellation target, connection reuse and sibling isolation. |
| Empty/whole/streamed bodies, retries, nested calls, escaped and ignored streams, cancellation during cleanup | Collect once, close or discard once, no orphan upload and no waiting cycle. Confirm the original exception survives. |

Start with [BoundariesTest](test/BoundariesTest.kt), [ClientTest](../../http/test/ClientTest.kt),
[EngineContract](../../engines/http-engine-tests/src/EngineContract.kt), [FullDuplexTest](../../engines/http-netty/test/FullDuplexTest.kt),
[NettyServerTest](../../engines/http-netty/test/NettyServerTest.kt) and [Http2Test](../../engines/http-netty/test/Http2Test.kt).
The new tests exercise raw entry, cancelled entry, undispatched cancellation, real thread switching and
cancellation of a queued return. The table is a review plan for future changes, not a claim that every
combination has coverage. Run `./kotlin test` for the full suite.

Compare one change at a time with the same JDK, flags, warm-up, payloads, concurrency and telemetry.
Use multiple forks and a proper microbenchmark harness for small differences. For HTTP measure requests/s,
p50/p95/p99, allocated bytes per request, GC, executor queue depth, dispatches per request and per chunk,
under HTTP/1.1 keep-alive and concurrent HTTP/2. Separate bytes, streaming, suspension and cancellation.
Use allocation profiles and tracing in separate runs. Look for context nodes, job handles, continuation
frames and thread-state allocations. Keep a change only when the intended workload benefits and the
ownership, cancellation and thread restoration checks still hold.
