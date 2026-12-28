# Exchange registration and close

The engine can hand over a live resource before registration has a chance to suspend.
For each resource, write down the exact operation that transfers ownership. A queued
`Mutex.withLock` can be cancelled before entry. If neither side cleans up, that schedule leaks.

## Review a candidate protocol

| Stage | Required outcome |
|---|---|
| Registration wins | Close sees the upload or opened stream. Publish a guarded body only after acceptance. |
| Close wins | Reject late collection before touching the source. Cancel a late upload or discard a late body even if the caller is cancelled. |
| Start collection | Publish the collection scope's job before entering the source. Assume one collector only if the API guarantees it. |
| Close | One closer marks the state permanently closed, takes all accepted work and releases synchronization before suspended cleanup. |
| Drain | Cancel and join active collections. Discard unread streams exactly once. Preserve discard and upload await order, including which failure wins. |
| Return | Leave `NonCancellable` before normal upload awaits. On call, cleanup or await failure, cancel outstanding uploads. Cancellation alone does not join an upload. |

### Lazy tracker

Publish a fully initialized tracker by CAS from empty. Losing constructors retry against the
winner or closed state. Recheck closed **under the winning mutex** on every write. After
atomically closing, pass through that mutex even if the critical section is empty. A writer
could already have seen open. A failed `tryLock` cannot establish that the writer finished.
Use a non-suspending critical section and protect a contended handoff against cancellation.
Only calls with no registrations avoid the tracker. A byte response may still have an upload.

### Atomic entries

The experiment used a fresh entry per upload, opened body and collector start. Set its previous
link privately and retry CAS against the current head. Never mutate a published previous link.
No entry is popped or reused while open. A successful CAS accepts the resource. One atomic
exchange with `Closed` snapshots every accepted entry and rejects future attempts.

Walk newest first so a start precedes its opened body. The closer alone fills the collector
field and prepends to forward lists to restore registration order. Keep the escaping guard
separate from stack links to avoid retaining other resources. Account for linear lookup,
retries under contention and slow or failing cleanup. Neither design bounds tail latency.

## Exercise both sides of each race

Use gates around publication, the lock recheck, close and a suspended finalizer. Cancel each
participant before and after handoff. Race two first registrations, registration against return
and cancellation, and collector start against close. Count actual disposal and completion.
Test expired contexts, retries, an escaped reader, multiple failing uploads and a failing discard.
Use timeouts to detect self-join. Include a deliberately broken version that skips a barrier or
abandons a handoff to show the test can fail.

Inspect the historical worktree evidence from the repository root.

```sh
git show 4474d2f:experiments/coroutines/mutex.md
git show 4474d2f:experiments/coroutines/resources.md
git show 4474d2f:experiments/coroutines/test/ExchangeRaceTest.kt
git show 4474d2f:experiments/coroutines/entry_model.py
```

The lazy tracker saved 240 B per unregistered byte call in one JVM comparison. For a registered
stream the atomic version took 1624 versus 2024 B in a separate diagnostic capture. Do not add
savings across harnesses. The bounded entry model explored 471 states and 35 ordered outcomes.
The JVM tests included 10,000 registration races and 5,000 collector races. The model assumes
atomic operations and abstracts callbacks. Re-test publication, liveness and cleanup on each target.
