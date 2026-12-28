# When does an exchange need a mutex?

This experiment describes the lazy tracker at `d507e24`. The [follow-up](resources.md)
tests removing its mutex even on calls that register resources.

A call that only returns bytes and never registers an upload can finish without a mutex.
On this JVM that saved **240 bytes per call** on both immediate and suspending paths.
Keep the cancellation fix even if the tracker stays eager. Treat lazy tracking as a
workload-dependent trade until we know the mix of calls. An upload or a stream still
needs the mutex, and some in-memory paths got slower.

## What changes

The control is `dfb2b04`. Both prototypes keep `withContext(exchange)`, its job boundary,
the dispatcher and the thread context elements. The first prototype (`lazy`) creates
a tracker with a mutex and stream list on demand. It copies stream state under the lock
before slow cleanup. The second (`compact`, `a30fbb3`) defers the list until the
first stream, starts it at capacity one, moves the contended suspend path out of line
and reads the stable list after closing. These edits are measured together. Comparing
either prototype to the control includes the cancellation repair.

### Ownership argument

Assume one `end` per `runExchange`, atomic load, compare-and-set and exchange, and the
mutex's exclusion and publication guarantees. There are only three states.

1. An empty exchange can publish one fully constructed tracker by CAS. Losing threads
   reload the winner or see `Closed`. Racing constructors can allocate unused mutexes.
   Nobody uses a losing mutex. Closing atomically replaces either state with `Closed`,
   which never changes back. Seeing empty at that exchange proves no writer could have
   published a tracker, even if a thread is paused in its constructor.
2. Holding a reference to the winner gives no right to write. Each registration and
   collector rechecks `Closed` **under the same mutex**. A check that saw open commits
   its write before unlocking. Close can set `Closed` between that check and the write,
   so close must acquire that mutex once before using the lists. Failed `tryLock` gives
   no such guarantee. In that case close waits in `NonCancellable`. Once past the lock,
   no writer can remain or pass a later check. This also covers the uploads read by
   `rest` or `giveUp`. The empty critical section in `ending` is intentional.
3. An engine has already transferred a resource when registration starts. A cancelled
   waiter must still resolve ownership. Uncontended registration uses `tryLock` with
   a non-suspending critical section. On contention it waits under `NonCancellable`,
   without changing the dispatcher. The same applies to the middleware guard lookup.
   Late uploads are cancelled and late streams are discarded under `NonCancellable`.
   A retained context can do this after the call returns. Close does not await future
   attempts by escaped callers.
4. A collector either records its job under the lock or cannot start the underlying
   stream. A cancelled collector waiting for the lock has no resource to register.
   An unread stream remains the responsibility of close. Cleanup cancels and joins
   started collectors as needed and discards unread bodies outside the mutex.
   Success awaits accepted uploads. Failure cancels them, and a failed await cancels
   the remainder. Upload cancellation requests cancellation without joining the sender.

This argument covers ownership and visibility. It assumes one collection per stream,
cooperative cancellation, terminating cleanup and eventual lock progress. It does
not prove arbitrary engine callbacks run their finalizers, or guarantee completion if
one hangs or throws. No callbacks, joins or discards run under the mutex.

### Checks and counterexamples

- `ExchangeRaceTest` at `d507e24` holds the real mutex by JVM reflection
  in two tests to force contention without sleeps. On the eager control, cancelling
  two queued registrations before unlock left the queued upload active and the stream
  release count at zero. The earlier upload was cancelled. The same test on compact
  cancelled both and observed one release. The other four tests passed on both.
- The second forced schedule cancels a call while close waits behind the lock. Other
  tests retain an empty exchange past return, fan out eight uploads and eight streams
  for 100 rounds rotating the failing upload, and race first upload and stream against
  success or cancellation 10,000 times. They check failure propagation or rejection,
  one release per stream and rejection of expired bodies. The stress tests exercise
  JVM schedules, with no claim about how often a particular race wins.
- [Bounded model](exchange_model.py) explores 259 states for one upload, one stream,
  one collector and one close. All six legal outcomes are reachable. At termination
  the close snapshot matches the accepted writes, and collection implies acceptance.
  Splitting close into a read and a store, omitting the lock recheck, skipping the
  close barrier or allowing cancellation to abandon a waiting owner each produces a
  counterexample. The model abstracts late disposal as rejection and successful
  cleanup as a snapshot. It assumes sequentially consistent operations and does
  not model the Kotlin scheduler, memory model, callback code or liveness.

## Measurements

HotSpot 25.0.5 with assertions on and coroutine debugging off. Each campaign alternates
the two clients in fresh JVMs, six pairs per group except two pairs for Netty. Each
group runs its modes in fixed order. Tables show medians of fork results, in wall
nanoseconds and allocated bytes per call. [Raw observations](mutex.csv) include
calling-thread CPU where available. `steady` and `typed` count calling-thread bytes.
The other harnesses count process-wide allocations, which include background work.
The upload probe reuses a completed deferred to isolate uncontended registration.
It does not measure waiting for an actual upload or lock contention.

### Compact versus its own eager control

| Short run | Eager ns | Compact ns | Eager B | Compact B |
|---|---:|---:|---:|---:|
| Same handler, immediate bytes | 126.7 | 114.4 | 904 | 664 |
| Same handler, yield | 191.8 | 186.7 | 952 | 712 |
| Same handler, alternate | 178.9 | 197.3 | 928 | 688 |
| Same handler, yield with OTel | 338.6 | 331.1 | 1184 | 944 |
| Typed literal GET | 169.1 | 203.6 | 1192 | 952 |
| Typed, yield | 221.7 | 215.6 | 1232 | 992 |
| Typed, yield with OTel | 378.8 | 369.6 | 1472 | 1232 |
| Bytes in registration probe | 120.8 | 121.6 | 928 | 688 |
| Bytes with upload | 141.1 | 152.2 | 1008 | 1112 |
| Read stream | 362.5 | 390.0 | 2096 | 2128 |
| Read yielding stream | 470.5 | 493.5 | 2144 | 2176 |
| Discard unread stream | 800.0 | 781.0 | 2568 | 2480 |
| Upload and stream | 343.0 | 369.5 | 2088 | 2144 |
| Two attempts with both | 1040.3 | 1032.1 | 3992 | 4000 |
| Netty bytes | 35362.5 | 34887.5 | 6941 | 6728 |
| Netty stream | 48549.5 | 48245.5 | 10430 | 10494.5 |

The Netty wall-time differences are too small to call with two pairs. The registration
probe illustrates why knowing whether the engine registers uploads matters even when
the response fits in memory. A call with a completed upload already pays for tracking.

### Warm-up sensitivity

The original typed probe measures the last seven of 14 rounds of 50,000 calls.
The single-handler probe uses the last seven of 12 rounds of 80,000 calls and runs
alternating first. Repeating each with the same client jars and the last seven of
70 rounds gives the following results.

| Longer run | Eager ns | Compact ns | Eager B | Compact B |
|---|---:|---:|---:|---:|
| Typed literal GET | 167.4 | 150.8 | 1192 | 952 |
| Typed, yield | 219.5 | 211.9 | 1232 | 992 |
| Typed, yield with OTel | 385.6 | 366.5 | 1472 | 1232 |
| Same handler, immediate bytes | 127.1 | 113.9 | 904 | 664 |
| Same handler, yield | 188.5 | 178.8 | 952 | 712 |
| Same handler, alternate | 178.9 | 165.0 | 928 | 688 |
| Same handler, immediate with OTel | 161.2 | 151.7 | 984 | 744 |
| Same handler, yield with OTel | 337.3 | 329.7 | 1184 | 944 |
| Same handler, alternate with OTel | 245.6 | 248.6 | 1084 | 844 |

The short typed regression occurred in all six pairs. With longer warm-up compact
took 149.6–153.8 ns against 166.0–168.9 ns, and median CPU went from 167.6 to 150.1 ns.
The plain alternating regression also reversed, with ranges of 164.1–173.0 ns for
compact and 173.9–180.5 ns for eager. Alternating with OTel had overlapping ranges.
This tests sensitivity to time spent warming the same call site. It does not identify
a particular compiler decision or predict production latency.

### Why keep the second prototype?

In the first campaign, eager → lazy bytes were 1192 → 952 on typed GET, 1008 → 1136
on upload, 2096 → 2160 on stream read, 2600 → 2680 on unread discard and 3992 → 4140
on two attempts. Compact retained the 240 B saving, narrowed the upload and read
penalties and avoided copying the whole stream list on discard. Compare each to
its paired eager observations. For example, plain eager stream read itself moved
from 385.5 to 362.5 ns between campaigns. The first prototype took 475.0 ns there.

### Where the bytes went

A separate warmed JFR capture of 512 immediate typed calls with TLABs disabled
accounted for 1192 → 952 B/call, matching the ordinary counters. The only differing
sites were the exchange and its construction.

| Per call | Eager B | Compact B |
|---|---:|---:|
| Mutex implementation | 56 | 0 |
| Two mutex and semaphore helpers | 32 | 0 |
| Semaphore segment | 40 | 0 |
| Atomic reference array and backing array | 96 | 0 |
| Empty stream list | 24 | 0 |
| Exchange itself | 32 | 24 |
| State atomic reference | 0 | 16 |
| Everything else | 912 | 912 |

Tiny coroutree captures for both clients showed six `withContext` calls creating
`UndispatchedCoroutine` for six typed requests. The typed probe also checks OTel
context after calls and restoration outside `runBlocking`. These checks cover the
byte path. The contention tests exercise ownership separately. Neither proves
arbitrary thread-local providers work under all schedules.

## Reproduce from the worktree root

```sh
python3 -B experiments/coroutines/exchange_model.py
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm
tack test http ClientTest -p jvm
./kotlin test >build/test.log 2>&1; echo $?

python3 -B experiments/coroutines/mutex.py prepare
# Set WORK to the printed directory, then run
python3 -B experiments/coroutines/mutex.py bench "$WORK"
python3 -B experiments/coroutines/mutex.py summary "$WORK"
python3 -B experiments/coroutines/mutex.py csv "$WORK" > "$WORK/results.csv"
# Optional diagnostics require the coroutree agent at the path in typed.py
python3 -B experiments/coroutines/mutex.py profile "$WORK"
java experiments/coroutines/AllocationSites.java "$WORK/eager/profile.jfr" "$WORK/compact/profile.jfr"
```

`prepare` archives the control, adds the same harness to all builds, applies
[the first prototype patch](mutex-first.patch) to the pinned compact client for
`lazy`, and snapshots each build. Rebuilding reproduced the measured Exchange and
HttpClient class files byte for byte. To repeat the negative control, copy the test
from `git show d507e24:experiments/coroutines/test/ExchangeRaceTest.kt` into a separate
archive of `dfb2b04` under `experiments/coroutines/test/` and
run `tack test coroutines ExchangeRaceTest -p jvm` there.
