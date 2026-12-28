# A checked collection with its own lifetime

This example assumes a single-use resource. The owner registers the resource before handing out
the flow. Its `start` callback must atomically accept exactly one collection job while open, or
return false. The callback never suspends. The wrapper alone provides no registration protocol.

```kotlin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.AbstractFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.job

@OptIn(ExperimentalCoroutinesApi::class)
private class GuardedSource<T>(
    private val source: Flow<T>,
    private val start: (Job) -> Boolean,
) : AbstractFlow<T>() {
    override suspend fun collectSafely(collector: FlowCollector<T>) {
        coroutineScope {
            check(start(coroutineContext.job)) { "Stream is no longer available" }
            source.collect(collector)
        }
    }
}
```

If the resource record is already an inner class, call the owner directly to avoid adding
a callback allocation. The scope encloses the *whole collection*. Creating it per element
changes the lifetime and multiplies the cost. Serialize emissions in the collecting context.
Use `flowOn` for upstream context shifts and `channelFlow` for concurrent producers.

## Closing the owner

- Make close terminal before examining work. Race the registration decision against that same
  close. Accepting a job obligates close to cancel and join it if still running. If close wins,
  collection must fail before touching the source. Return an unread resource exactly once.
  A completed collector needs no second discard.
- Wait for children and any suspended finalizers outside locks. Use a bounded
  `withContext(NonCancellable)` region for required cleanup. Resume ordinary waits in the caller's
  cancellable context. Keep the stream record separate from any list retaining unrelated resources.
- The example propagates cancellation. If the contract maps owner-driven termination to a
  domain error, catch outside `coroutineScope` and check `currentCoroutineContext().ensureActive()`
  first. Preserve reader cancellation. An open/closed flag alone cannot identify the cause of
  simultaneous cancellation. Use an explicit reason when the distinction matters. Preserve
  short-circuit signals from `first` and `take`.

## Tests that distinguish implementations

| Force this sequence | Check this observation |
| --- | --- |
| Reader escapes the owner, source suspends, owner closes | Source finally runs once. Close waits through a suspended release. Reader can still yield and continue. |
| Source starts a child in its collection scope, emits and returns | Collection waits for the child. |
| Reader cancels during the first item of `flowOf(a, b)` | One item arrives. Reader cancellation and its cause survive. |
| Source tries another emission after downstream throws | The failed emission cannot be hidden by a successful retry. Use a deliberately invalid source for this control. |
| Source emits under a different `CoroutineName` | The invalid emission fails. A legitimate `flowOn` hop delivers on the reader's context. |
| `first()` stops the flow, or nobody reads it | Exactly one release. No cancellation of the surrounding reader. |
| Start races close or cancellation | Either the collector owns release or close discards. Count actual releases and reject late reads. |
| Producer yields, consumer yields, then a real dispatcher hop | Check OpenTelemetry and thread locals before and after each suspension, after unwind and on the next unrelated task on the same thread. |

Use gates and an instrumented dispatcher to force ordering. Also run genuine multithreaded races.
Check debug on and off separately. Passing these tests narrows risk without proving all schedules.

## What the experiment established

Read the worktree report with `git show 4474d2f:experiments/coroutines/guards.md` and inspect
`git show 4474d2f:experiments/coroutines/test/GuardTest.kt`. A whole read on HotSpot 25.0.5
allocated 1624 B in one diagnostic capture. Direct forwarding alone allocated 1664 B. Reusing the
record as an `AbstractFlow` with direct forwarding allocated 1536 B. The last variant kept one
exchange job and one collector scope. A borrowed job failed the first two tests above. An unchecked
wrapper failed cancellation between items, context preservation and exception transparency.

A conditional variant relied on final `AbstractFlow.collect` for a checked source and wrapped
other sources in `flow`. It passed nine JVM guard tests and beat the original guard in all
six balanced comparisons of 32 chunks (median 1515.3 to 941.1 ns per call). Its direct `Flow` implementation, dependence on concrete source types
and unmeasured fallback cost kept it experimental. Check real engine and middleware sources before
generalizing. The selected fused guard passed the full suite in that worktree.
Its direct callback saved 64–160 B per call across six modes, with mixed wall times. The unread case
regressed in the first campaign and split the repeat three wins each. Keep those campaigns separate.
