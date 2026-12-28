---
name: kotlin-coroutine-boundaries
description: Review and optimize Kotlin request paths using scope.launch, UNDISPATCHED, withContext, coroutineScope, CoroutineContext.plus or startCoroutineUninterceptedOrReturn. Use for Exchange ownership, cancellation, dispatch, OpenTelemetry restoration and resource registration races.
---

# Coroutine boundaries on the HTTP path

Before changing a call, identify the receiver scope, executing context, job that owns cleanup,
who receives failure and the point where work must have finished. Draw this for both immediate
return and genuine suspension. Check the version in [http/module.yaml](../../../http/module.yaml).
The [source audit](../../../experiments/coroutines/boundaries.md) covers Kotlin 2.5.0 and kotlinx.coroutines 1.11.0.

## Select the boundary by its observable behavior

| Required behavior | Operation | Regression to test |
|---|---|---|
| Run sequentially under the existing owner | Direct suspend call | No automatic cancellation check on each call or new wait for children |
| Wait for children and propagate a result or failure to this caller | `coroutineScope` | A lexical child job still costs work. Its block can start in a cancelled context. |
| Install a marker, trace or dispatcher for a scoped operation | `withContext(delta)` | Checks the combined context on entry. Same dispatcher can run inline and still create a job and update thread state. |
| Start concurrent work owned by another scope | `scope.launch` | Inherits from the receiver. Regular child failure can cancel parent and siblings. A supervisor changes failure propagation. `join` does not deliver the child exception. |
| Start that child on this thread | `launch(start = UNDISPATCHED)` | Installs thread state and runs even on cancelled entry until actual suspension. It can finish or re-enter before the job is assigned. Later ordinary resumes use the dispatcher. |

A dispatcher change in `withContext` gives a cancellable return to the original dispatcher.
Cancel while that return is queued. A computed result can be lost. Arrange ownership of a
closeable before that gap and test disposal. Replacing the job in a context can sever the
parent link. Keep `NonCancellable` confined to mandatory cleanup and handoff.

`startCoroutineUninterceptedOrReturn` is a low-level protocol. The block returns a value or
throws immediately, or returns `COROUTINE_SUSPENDED` and later resumes the completion once.
Do not complete both ways. Entry bypasses interception. The intrinsic supplies no job,
child waiting, cancellation check, exception reporting, dispatch or thread-element installation.
Normal suspension primitives inside the block may still intercept subsequent resumes.

## Reduce context work without changing the owner

- Standard `left + right` folds the right context, replacing each equal key and keeping the
  interceptor last. Adding one key can scan/rebuild the left chain. Repeated distinct keys can
  cost quadratic work. Count actual elements, ordered additions and `minusKey` calls first.
- Pass only the needed delta. Re-adding a whole context can overwrite a nearer job or trace.
  Check copy/merge behavior for `CopyableThreadContextElement`. Share immutable configuration
  only. Never cache a request job, captured thread state or an entire request context.
- Prefer skipping redundant wrapping or finished work. Inspect [the client](../../../http/src/Client.kt)
  for separate exchange, upload and collection lifetimes. Keep `withContext(exchange)` across
  send and read. Its scoped job waits for children and isolates self-cancellation. Adding a
  `Job()` field to the marker is unnecessary. See [resource registration](references/registration.md)
  before changing locks or moving cleanup. For collection see [Flow guards](../kotlin-flow-guards/SKILL.md).

## Try to falsify equivalence

Use the [builder controls](../../../experiments/coroutines/builders.md) and
[frame experiments](../../../experiments/coroutines/frames.md) as regression cases.

1. Gate entry, first suspension, resumption and return. Test success, throws before and after
   suspension, prior cancellation, a child still alive at return, self-cancellation, a failing child
   and a supervisor. Count dispatches with a dispatcher probe. Thread names alone miss queued hops.
2. Use distinct OpenTelemetry contexts A and B plus a thread-local sentinel. Check the first
   instruction, each side of a yield and dispatcher hop, downstream, finally, outer restoration
   and the **next unrelated task on the same worker**. Include a suspending `flowOn` producer.
   Run correctness checks with coroutine debugging both on and off.
3. Reproduce the negative controls. `contextOnly` leaked trace state. Linking `callerFrame` via
   JVM `CoroutineStackFrame` fixed the observed restoration failure, yet a child could escape
   and self-cancellation could still reach the caller. `ownedLaunch` saw stale state and let
   its parent finish before cleanup. `PreparedLaunch` relied on internal APIs, a fixed context
   and an empty delta. None licenses a general replacement.
4. Run the relevant client and engine tests plus the project suite. Compare immediate, yielding,
   tracing, streaming and cancellation paths independently with [HotSpot](../hotspot-performance/SKILL.md).
   Report the first failing schedule, assumptions, and which versions and platforms passed.
