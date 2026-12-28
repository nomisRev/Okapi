# Guarding response streams

Keep a separate `coroutineScope` for collection. Even a reader that escapes the
exchange must remain usable after the call closes its stream. Keep a checked
flow boundary for arbitrary engine and middleware sources. The worktree prototype
puts that boundary on the existing stream record by extending `AbstractFlow`.
It reduces allocation. The time results do not justify a general speed claim.

## What we changed

The control is `c858b71`, with [atomic registration](resources.md) and a guard
built with `flow { coroutineScope { ... collect { emit(it) } } }`. The scope's
job is published as `Started` before the engine sees collection. Close can cancel
and join that exact job and discard streams with no collector. Registration,
the exchange job and closure are unchanged in the chosen version.

| Build | Difference |
|---|---|
| base | Original guard |
| forward | Keep the builder and pass `this@flow` directly to the source |
| relay | Make `Opened` an `AbstractFlow<ByteString>`, keep `collect { collector.emit(it) }` |
| fused | Same record, pass the checked collector directly. Selected in `f3c51c4` |
| raw | Replace the checked guard with a direct `Flow.collect` implementation. Negative control |
| borrowed | Replace the scope with the reader's job. Negative control |
| checked | Try direct forwarding only for an `AbstractFlow` source. Wrap other sources with `flow` |

The selected implementation is [in Client.kt](../../http/src/Client.kt). Its
`ExperimentalCoroutinesApi` opt-in is private to `Opened`. In the project's
kotlinx.coroutines 1.11.0, `AbstractFlow.collect` is final. It installs a
`SafeCollector` around the downstream, calls `collectSafely` and releases the
intercepted continuation in a finally block. The source gets that checked
collector. `Opened` still creates the public `Content.Stream` with the original
length. The existing identity check in `handed` avoids wrapping it again.

The stream remains single-collection by contract. A failed `Started` registration
rejects an expired stream before the source runs. When close cancels a registered
scope, the guard checks whether the reader itself is still active before translating
the failure to `StreamOver`. An already cancelled reader keeps its cancellation.
The same reasoning applies to suspended producers and consumers.

## Where the allocations go

These are separate diagnostic JVMs. JFR recorded every outside-TLAB allocation
on the calling thread during 512 warmed, single-chunk whole reads with TLABs off.
[Site totals](guards-sites.csv) reconcile with the thread counters. The application
probe was `resources stream`, distinct from the direct streaming callback below.
The diagnostic JVMs have different optimization histories from the timing forks.

| Whole read | B/call | Compared with base |
|---|---:|---:|
| base | 1624 | — |
| forward | 1664 | +40 |
| relay | 1552 | −72 |
| fused | 1536 | −88 |
| raw | 1424 | −200 |
| borrowed | 1352 | −272 |
| checked | 1528 | −96 |

- Direct forwarding alone removed a 16 B relay, but this fork allocated a second
  56 B scope lambda. Treat that extra allocation as a compiler outcome in this run.
- In `fused`, the 16 B builder object and two 48 B builder lambdas disappear.
  The new method continuation costs 40 B, the stream record grows by 8 B, the
  scope lambda shrinks by 8 B and forwarding saves another 16 B. Net saving 88 B.
- Relative to `fused`, bypassing the guard checks saved 112 B. The outer
  `SafeCollector` and `AbstractFlow.collect` continuation cost 48 B each,
  plus 16 B in context checking. The inner source still had its own checks
  in this particular `flow`-based benchmark.
- Borrowing the job saved 184 B relative to `fused`. The capture attributes 32 B
  each to `ScopeCoroutine` and its parent link, 72 B to combined contexts and
  48 B to the scope lambda.

Tiny coroutree captures for six `memory-stream` calls showed six
`UndispatchedCoroutine` instances from `withContext` and six `ScopeCoroutine`
instances from `coroutineScope` in both base and fused. The agent ran separately
from all timing and allocation measurements.

## Controls that actually fail

[GuardTest](test/GuardTest.kt) runs against the public client. The original seven
tests were green on the baseline. Two further checks cover `first()` and a real
`flowOn(Dispatchers.Default)` hop. The selected guard passed all nine. The
scratch builds deliberately try two shortcuts independently of each other.

| Control | Result | Observed failure |
|---|---|---|
| borrowed | 2 failed, 7 passed | Closing cancelled an escaped reader. The read returned before a child of collection finished. |
| raw | 3 failed, 6 passed | Two chunks reached a cancelling collector instead of one. A context violation and an emission after downstream failure both succeeded. |

The two violation probes use deliberately non-conforming sources. The cancellation
case needs only `flowOf(chunk, chunk)`. The guard cannot assume that every source
checks cancellation at every emission. Other tests cover the original cancellation
cause, suspended cleanup, short-circuiting, trace propagation and restoration,
a producer running on another dispatcher, and the absence of an extra queued task
when the consumer yields. The existing suite also exercises concurrent close
and late collection. These are targeted observations under the single-collection
contract, not a proof over all schedulers or engine callbacks.

## Timing and allocation

HotSpot 25.0.5 with assertions enabled and coroutine debugging off. The
[direct streaming probe](src/Guards.kt) runs six rotated fresh forks of each
variant. Each mode takes the median of seven rounds after fifteen warm-ups,
20,000 calls per round (5,000 for the 32-chunk mode). The order is one chunk,
producer yield, consumer yield, 32 chunks, producer yield with OTel, then unread.
Each call uses `client.exchange` and counts received bytes without materializing
a whole body. The engine returns a fresh `flow` source. The guard and resources
probes use calling-thread bytes. The older paths benchmark uses all-thread bytes.
[Per-fork measurements](guards.csv) include thread CPU time when available.

### Direct streaming callback

Each cell gives median wall ns / allocated B per call across forks. The last two
columns are unsafe controls.

| Mode | base | forward | relay | fused | raw | borrowed |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| One chunk | 634.1 / 1736 | 690.9 / 1680 | 645.4 / 1580 | 652.3 / 1576 | 490.4 / 1432 | 651.9 / 1360 |
| Producer yield | 754.7 / 1680 | 758.9 / 1664 | 779.0 / 1608 | 775.9 / 1592 | 722.8 / 1480 | 895.7 / 1408 |
| Consumer yield | 803.7 / 1720 | 801.3 / 1704 | 777.1 / 1696 | 809.1 / 1656 | 684.2 / 1544 | 816.9 / 1448 |
| 32 chunks | 1510.2 / 2940 | 1505.1 / 2924 | 1498.5 / 2888 | 1559.1 / 2872 | 1027.0 / 2736 | 1404.4 / 2704 |
| OTel and yield | 1129.0 / 1988 | 1230.1 / 1972 | 1115.8 / 1936 | 1185.0 / 1920 | 1035.5 / 1784 | 1049.2 / 1688 |
| Unread | 1213.7 / 2424 | 1257.2 / 2424 | 1341.3 / 2304 | 1471.3 / 2336 | 1114.4 / 2304 | 1302.0 / 2304 |

The fused guard reduced median allocations by 64–160 B across these cases, but
there was no consistent wall-time win. For example, the unread case lost all
six pairings and its median thread CPU also rose from 1213 to 1454 ns. The
forward-only edit saved 16 B in four cases and nothing in the unread case.
The JFR result illustrates why a source-level count of lambdas is insufficient.

### Whole reads and discards

Six further paired JVMs per harness compare only base and fused. The machine was
under severe load. Some samples spent more than six times their thread CPU time
in wall time. These measurements support allocation comparisons. Do not rank
implementations by these wall times or extrapolate to network latency.

| Probe | Base ns | Fused ns | Base B | Fused B |
| --- | ---: | ---: | ---: | ---: |
| paths plain-read | 1168.5 | 918.5 | 1752 | 1664 |
| paths plain-read-yield | 1433 | 1446 | 1800 | 1712 |
| paths plain-discard | 2531.5 | 3808 | 2212 | 2124 |
| paths otel-read | 1623.5 | 1069 | 1832 | 1736 |
| paths otel-read-yield | 3747.5 | 3680.5 | 2032 | 1936 |
| paths otel-discard | 4650 | 2267.5 | 2380 | 2324 |
| resources stream | 857.117 | 1039.89 | 1624 | 1616 |
| resources yield | 2161.55 | 1841.87 | 1672 | 1640 |
| resources both | 756.195 | 893.047 | 1648 | 1616 |
| resources retry | 6785.29 | 2446.02 | 3568 | 3480 |
| resources discard | 1532.19 | 1502.94 | 2208 | 2112 |

The older plain discard path split its timing pairs evenly. In the resources
probe, fused discard won four pairs. These use different callbacks and warm-up
histories. They do not cancel out the direct probe's unread regression.
The allocation difference is also JIT-sensitive. In `resources stream`, the
median reduction was only 8 B against 88 B in the warmed JFR capture.

## Can one checked source be enough?

Netty, OkHttp and Fetch build response streams with `flow`. Java uses it for
uploads. Its response ends in `catch` and takes the fallback. See the
[engine and middleware follow-up](sources.md) for runtime classes, both
branches, cleanup tests and a thread restoration counterexample. The extra
`checked` probe directly forwards a source that is an `AbstractFlow`, relying
on its final `collect` for the checked boundary. All other sources get a `flow`
wrapper. It still creates the collector scope.

All nine guard tests passed on this variant. The isolated whole read was only
8 B smaller than fused. It had one fewer checked boundary, but a 48 B scope
lambda and a 56 B exchange lambda materialized here and were absent in raw.

First, four pairs comparing the two prototypes, in ns / B. These overlapped
the full test suite and are especially sensitive to machine load.

| Mode | fused | checked |
| --- | ---: | ---: |
| One chunk | 653.0 / 1576 | 544.5 / 1432 |
| Producer yield | 765.2 / 1592 | 727.8 / 1480 |
| Consumer yield | 818.4 / 1632 | 644.0 / 1568 |
| 32 chunks | 1502.5 / 2824 | 999.4 / 2760 |
| OTel and yield | 1231.6 / 1872 | 1866.0 / 1808 |
| Unread | 1569.2 / 2304 | 1063.4 / 2304 |

After the suite, we ran all six orderings of base, fused and checked. Each
variant took each position twice. The host still had substantial competing work.
The following medians use the same direct streaming callback, in ns / B.

| Mode | base | fused | checked |
| --- | ---: | ---: | ---: |
| One chunk | 733.4 / 1736 | 594.7 / 1544 | 620.7 / 1496 |
| Producer yield | 741.3 / 1680 | 737.6 / 1592 | 670.6 / 1480 |
| Consumer yield | 797.1 / 1720 | 781.2 / 1656 | 675.4 / 1520 |
| 32 chunks | 1515.3 / 2912 | 1470.2 / 2872 | 941.1 / 2712 |
| OTel and yield | 1121.0 / 1960 | 1131.0 / 1920 | 998.4 / 1760 |
| Unread | 1247.2 / 2380 | 1261.6 / 2304 | 1132.3 / 2336 |

The unread difference between base and fused narrowed to 14.4 ns in this
repeat, with three wins each. The 32-chunk result for checked was the strongest
timing signal. It beat base in all six orderings and reduced median thread CPU
from 1481 to 934 ns. That probe uses the source type eligible for direct
forwarding. No timing result here establishes the same gain for fallback sources
or network requests.

This alternative implements `Flow` directly. The resolved kotlinx.coroutines
1.11.0 `Flow.kt` explicitly describes third-party inheritance as unstable.
The fast branch depends on the concrete source type, and the fallback adds a
wrapper. Keep it as an experiment. The selected `AbstractFlow` implementation
gives every source the same checks and keeps the opt-in on a private class.

The worktree passed all 45 coroutine tests in each debug mode, all 28 JVM
client tests and the full multiplatform suite. In this initial run the conditional guard ran only
the nine new JVM tests. The generated benchmark variants matched the measured
client sources.

## Reproduce

From the experiment worktree root, `prepare` prints the scratch directory. Set
`WORK` to that directory. The pinned control and selected client are built from
the local git history. The other edits are generated only in the scratch archive.

```sh
python3 -B experiments/coroutines/guards.py prepare
python3 -B experiments/coroutines/guards.py profile "$WORK"
python3 -B experiments/coroutines/guards.py bench "$WORK"
python3 -B experiments/coroutines/guards.py controls "$WORK"
python3 -B experiments/coroutines/guards.py source "$WORK"
python3 -B experiments/coroutines/guards.py repeat "$WORK"
python3 -B experiments/coroutines/guards.py csv "$WORK" > "$WORK/results.csv"
python3 -B experiments/coroutines/guards.py sites "$WORK" > "$WORK/sites.csv"
# Optional, expects the local coroutree agent
python3 -B experiments/coroutines/guards.py trace "$WORK"
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm
tack test http ClientTest -p jvm
./kotlin test >build/test.log 2>&1; echo $?
```
