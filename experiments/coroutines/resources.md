# Exchange registration without a mutex

The [lazy mutex](mutex.md) avoided paying for tracking on byte-only calls. Here we
keep that saving and remove the mutex on calls that actually register resources.
The largest repeatable time improvement was on uploads. Treat this as a worktree
prototype. We have no evidence of improved network latency.

## How the handoff works

[Client.kt](../../http/src/Client.kt) uses one atomic reference per exchange. Its
value is empty, the head of a stack of entries, or permanently closed. Each upload,
opened stream and start of collection publishes one entry. Registration is synchronous.
The existing `withContext(exchange)`, job, dispatcher and flow scope stay in place.

- **Publish or reject.** The publisher sets the new entry's previous link before
  compare-and-set. If it loses, it retries with the current head and the same private
  entry. No published link changes. Only fresh identities are pushed and nothing
  is popped while open, so an old head cannot reappear. A successful CAS orders
  acceptance. Observing `Closed` rejects the handoff. Neither path queues on a
  cancellable lock. There is no per-thread progress guarantee under unbounded contention.
- **Close once.** `runExchange` exchanges the head for `Closed` exactly once, on
  success or failure. This gives it every accepted entry and excludes all later ones.
  A racing late owner cancels its upload or discards its stream in `NonCancellable`.
  Close cannot wait for future attempts from retained contexts.
- **One collection per body.** A guarded stream is handed out after registration.
  Its collector publishes its job before entering the source flow. A rejected
  collector throws `StreamOver`. In the closed stack, an accepted collector appears
  before its stream, so the closer already knows which job to cancel and join.
  Without a collector the closer discards the body. The separate stream object
  keeps the guard from holding the stack through an entry link.
- **Order matters.** Only close writes the forward links and the collector field.
  Prepending entries while walking backwards preserves upload await order and
  stream discard order. Cleanup runs in `NonCancellable` when necessary. Awaiting
  uploads happens back in the caller's context. Call failure, cleanup failure or
  a failed await cancels outstanding uploads. Cancellation requests do not join senders.

This assumes the documented single collection of a stream, correct publication by
the atomic API, one closer, cooperative cancellation and terminating engine cleanup.
An escaping fatal error during stream cleanup can prevent subsequent stream cleanup.
A lookup of a middleware body now scans all prior entries in the worst case.
Closing takes linear time and constant auxiliary space. Large fan-outs can cause CAS
retries, and no benchmark here bounds tail latency.

## Verification

The full multiplatform suite passed. Both debug settings passed 36 JVM coroutine
tests each, and 28 JVM client tests passed. A clean rebuild reproduced all five
variants' Exchange, HttpClient and ResourcesKt class files byte for byte.

[ExchangeRaceTest](test/ExchangeRaceTest.kt) replaces the two lock-specific tests
with tests of the public handoff. It cancels just before handoff, suspends cleanup
then cancels the caller, checks discard order and which upload failure wins, and races
a collector against close 5,000 times. It retains the 10,000 races between registration
and return or cancellation, concurrent first registrations and expired-context tests.
The original forced mutex schedule is available at `d507e24`. Existing tests also
check collector joins, middleware, retries, dispatch counts and OTel restoration.

[The bounded model](entry_model.py) explores 471 states and 35 ordered outcomes
for two uploads, one stream, one collector and close. It checks that the snapshot
contains exactly the accepted entries, that stream disposal agrees with collection
and that upload order survives. It finds counterexamples for a late store, overwriting
a competing registration, abandoning a handoff and draining uploads backwards.
It models atomic steps and terminal ownership decisions. It does not model the
scheduler, memory ordering inside the Kotlin implementation or arbitrary callbacks.

## Where the savings come from

[Flight Recorder site differences](resources-sites.csv) compare the worktree
baseline (`lazy`) to the final prototype (`drain`). Off the timing path we disabled
TLABs and captured 512 calls per mode. The per-site totals reconcile with the
thread counters. Bytes per call differ from the timed forks because compilation,
escape analysis and workload history differ.

| Isolated JFR probe | Lazy B | Drain B | Saved B |
|---|---:|---:|---:|
| Completed upload | 960 | 600 | 360 |
| Pending upload | 1440 | 1072 | 368 |
| Read stream | 2024 | 1624 | 400 |
| Upload and stream | 2032 | 1648 | 384 |
| Two attempts | 4048 | 3536 | 512 |

For a completed upload, the mutex and helpers cost 224 B, the tracker 24 B, the list
and array 48 B, and its iterator 32 B. The new upload entry costs 24 B. The remaining
56 B in this capture came from an engine continuation absent in the prototype. A pending upload still allocates the real await machinery. The stream
probe replaces the tracker, list and 32 B opened record with three 24 B objects.
The rest of that difference came from generated suspend lambdas and continuations.

## Timed forks

HotSpot 25.0.5, assertions enabled, coroutine debugging off. Each JVM runs the same
mode sequence. Each resources result is the median of seven rounds after 20 warm-up
rounds, 25,000 calls per round (12,000 for discard and retry). The caller retains
each response in a volatile field. Completed uploads reuse a completed deferred.
The pending case creates a new deferred and schedules completion on the runBlocking
event loop so the call must suspend. The retries leave the first stream unread.
See [raw results](resources.csv) for each fork. Wall time is in ns and allocation
in bytes per call. CPU time is included where the probe measures it.

### Eight forks per variant, rotated order

Each cell is median wall time / median allocation. `eager` is the original client
at `dfb2b04`, including the cancellation flaw. `lazy` here means the compact lazy
tracker from `d507e24`. `linked` changes just its upload storage to a linked FIFO.
`atomic` replaces the mutex with the entry stack but retains a field on the exchange
for upload cleanup.

| Case | Eager | Lazy | Linked | Atomic |
|---|---:|---:|---:|---:|
| Bytes | 177.0 / 816 | 150.5 / 576 | 150.1 / 584 | 149.9 / 576 |
| Completed upload | 190.6 / 896 | 217.7 / 1072 | 171.0 / 1008 | 124.9 / 696 |
| Pending upload | 386.5 / 1528 | 413.8 / 1536 | 386.7 / 1472 | 374.6 / 1216 |
| Read stream | 332.3 / 2024 | 355.0 / 2112 | 343.9 / 2120 | 334.3 / 1652 |
| Yielding stream | 439.9 / 1944 | 456.3 / 2032 | 452.0 / 2040 | 439.8 / 1672 |
| Upload and stream | 361.7 / 1976 | 375.8 / 2064 | 375.0 / 2016 | 363.8 / 1648 |
| Two attempts | 1063.0 / 3928 | 1031.0 / 3952 | 1019.5 / 3960 | 1026.8 / 3528 |
| Unread stream | 655.9 / 2576 | 655.2 / 2544 | 664.1 / 2552 | 636.0 / 2120 |

Linked saves 64 B on uploads at a cost of 8 B even on byte-only calls. Atomic
retains the byte-only savings and improves on both mutex clients for registered calls.

### Six more forks per variant

The worktree version (`drain`, `f9dc7ac`) keeps both lists local to the closer.
A retained context consequently has no path through an upload field to the old
stack after close. This is a lifetime decision. The first atomic version was
competitive on time and sometimes smaller. The comparison includes folding the
separate upload completion call into close.

| Case | Lazy ns / B | Atomic ns / B | Drain ns / B | Drain faster than lazy |
|---|---:|---:|---:|---:|
| Bytes | 163.9 / 576 | 161.9 / 576 | 166.9 / 576 | 5 of 6 |
| Completed upload | 239.6 / 1072 | 151.5 / 696 | 153.2 / 692 | 6 of 6 |
| Pending upload | 476.3 / 1536 | 424.3 / 1216 | 423.3 / 1224 | 6 of 6 |
| Read stream | 406.2 / 2112 | 369.7 / 1652 | 373.3 / 1652 | 5 of 6 |
| Yielding stream | 556.5 / 2032 | 480.9 / 1672 | 483.4 / 1672 | 3 of 6 |
| Upload and stream | 471.2 / 2064 | 408.5 / 1648 | 383.5 / 1648 | 6 of 6 |
| Two attempts | 1211.7 / 3988 | 1108.9 / 3584 | 1184.2 / 3576 | 3 of 6 |
| Unread stream | 765.5 / 2560 | 746.3 / 2120 | 754.4 / 2168 | 3 of 6 |

The final column compares corresponding forks, independent of the two medians.
The timings drifted across the series. For example, the lazy upload moved from
217 to 288 ns. Allocation reductions were more consistent. The mixed resources
probe uses a different engine and request from `exchange paths` and earlier reports.
Compare within each harness and campaign.

### Shared call

Eight workers wait on a gate and then resume on `Dispatchers.Default`. Each registers
zero, one or sixteen completed uploads. Six paired forks include dispatch and joining
the workers. These are whole-call medians, with all-thread allocation.

| Total uploads | Lazy µs | Drain µs | Lazy B | Drain B |
|---|---:|---:|---:|---:|
| 0 | 48.5 | 39.4 | 5312 | 5313 |
| 8 | 38.4 | 34.2 | 6281 | 5623 |
| 128 | 71.2 | 46.9 | 21814 | 8547 |

Even the zero-upload control ranged from 30 to 77 µs. The 128-upload case saved
about 13 KB per call and was faster in five pairs. Scheduling and actual overlap
vary, so these numbers cannot isolate the time for a single CAS.

### Cross-checks

The typed literal GET retained 952 B immediate, 992 B yielding and 1232 B yielding
with OTel in both clients. Netty had only two pairs. Its stream median moved from
48.2 to 49.2 µs and byte calls from 34.5 to 37.2 µs. These noisy results cannot
establish an end-to-end speedup.

To check drift, we repeated six pairs of the path benchmark separately, with the
same jars. The immediate byte block moved from 146 → 155 ns in the first series to
165 → 157.5 ns in the repeat. Its allocation did not change. The yielding OTel stream
read saved 320 B in each series and was faster in 11 of 12 pairs. Plain stream reads
saved 320 B in the first series and 376 B in the repeat. The evidence supports lower
allocation on registered calls and faster upload handling. A universal improvement in
response time would be a much stronger claim.

## Run from the worktree root

```sh
python3 -B experiments/coroutines/entry_model.py
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm
tack test http ClientTest -p jvm
./kotlin test >build/test.log 2>&1; echo $?

python3 -B experiments/coroutines/resources.py prepare
# Assign the printed directory to WORK
python3 -B experiments/coroutines/resources.py profile "$WORK"
python3 -B experiments/coroutines/resources.py bench "$WORK"
python3 -B experiments/coroutines/resources.py recheck "$WORK"
python3 -B experiments/coroutines/resources.py csv "$WORK" > "$WORK/results.csv"
python3 -B experiments/coroutines/resources.py sites "$WORK" > "$WORK/sites.csv"
```

`prepare` builds in an archive and snapshots each client's jars. The intermediate
patches apply to pinned clients in that archive. The paired driver keeps the primary
checkout unchanged. `resources` and `fanout` are also standalone modes of the
coroutines experiment.
