# Which response streams can skip a checked collector?

**Keep the fused guard as the default.** Conditional forwarding helps when a checked
source emits many chunks. Java responses use the fallback. The fallback added work
on short reads. No client showed a consistent win across middleware shapes on loopback.
Both conditional variants still implement `Flow` directly, an unstable inheritance
surface in kotlinx.coroutines 1.11.0.

## What reaches the guard

The control is [the existing stream record](../../http/src/Client.kt) at `4474d2f`.
All three builds keep the exchange job, the collection scope, registration before
entering the source, exception mapping and disposal. Only collection changes.

- **fused** uses `Opened : AbstractFlow`. Its final `collect` protects every downstream.
- **checked** is the [earlier experiment](guards.md). `Opened : Flow` delegates to
  `source.collect(collector)` inside the registered scope. When the source is an
  `AbstractFlow`, its final `collect` already installs a checked collector. Otherwise
  expose `flow { this@Opened.collect(this) }` so even an unchecked source gets a guard.
- **slim** keeps that branch and replaces only the fallback builder with an anonymous
  `AbstractFlow` whose `collectSafely` calls `this@Opened.collect(collector)`. It still
  installs and releases a checked collector. The adapter can delegate in tail position.

A separate instrumented build logged the incoming class at each `Opened` construction.
The measured JVMs contain no logging at that point. See [the generator](sources.py)
and [the workload](sources/Sources.kt).

| Source | Actual outer type in the probe | Conditional path |
|---|---|---|
| [Netty](../../http-netty/src/Netty.kt) and [OkHttp](../../http-okhttp/src/OkHttp.kt) | `SafeFlow` from `flow` | Direct |
| [Java](../../http-java/src/Java.kt) | `catch` after publisher conversion, `onStart` and `map` | Fallback |
| Counting middleware | `onEach` | Fallback |
| Forwarding middleware | `SafeFlow` from `flow { emitAll(source) }` | Direct |
| Relay, byte limit and counter together | Outermost `onEach` | Fallback |

The JDK engine's `flow` builder is on the **upload** path. [Fetch](../../http-fetch/src/Fetch.kt)
builds a response with `flow` in source. No Fetch traffic was timed. For an engine stream
the recording handler creates the first guard. A middleware returning the identical body
gets no second guard. Replacing it creates one more at handoff, even with three layers.
A counted Netty response therefore exercises direct then fallback. A counted Java
response takes the fallback twice. The predicate applies to the actual outer flow.

## Matched memory workloads

A fresh source emits 32 KiB as one chunk or 32 chunks of 1 KiB. Reuse immutable payloads.
Check the total on every call and the middleware counter every round. The operator source
adds `map { it }.catch { throw it }` to the same builder, isolating the fallback branch
without a network. Compare implementations within rows. The middleware rows wrap a
32-chunk builder. The trace row also yields at the first downstream chunk.

Six paired fresh JVMs per arm. Times are median wall ns/call. Changes are medians of
**within-pair** differences, checked minus fused. Negative favors checked.
The last column counts pairs with less wall time.

| Workload | Fused | Checked | Δ ns | Δ caller B | Wins |
|---|---:|---:|---:|---:|---:|
| One chunk | 388.7 | 328.8 | −61.9 | −88 | 6/6 |
| One chunk with operators | 421.7 | 455.3 | +27.3 | +100 | 1/6 |
| 32 chunks | 886.2 | 574.0 | −327.2 | −88 | 6/6 |
| 32 chunks with operators | 1155.2 | 1147.7 | −34.1 | +100 | 3/6 |
| Counter | 1370.9 | 1108.8 | −248.7 | −16 | 6/6 |
| Relay | 1677.9 | 1065.4 | −609.5 | −200 | 6/6 |
| Three layers | 1905.8 | 1722.0 | −258.0 | −16 | 6/6 |
| Counter with OpenTelemetry and yield | 1947.1 | 1596.1 | −334.4 | −16 | 6/6 |
| Alternate one-chunk builder and operator | 428.6 | 420.1 | −4.6 | −8 | 3/6 |

For 32 chunks the fused range was 784–978 ns and checked was 428–659 ns.
Caller CPU medians were 886 and 575 ns. Two direct guards on the relay path saved
the most time. On a counted stream only the inner guard qualifies. Its savings
can cover the additional cost of the outer fallback. Alternating source classes
on short reads did little in this campaign.

## Smaller fallback

A separate repeat used all six orderings of fused, checked and slim. All rows use
the same memory harness. Cells show paired changes against fused in ns / caller B,
then wall-time wins. These results include compilation differences between forks.

| Workload | Checked | Slim |
|---|---:|---:|
| One chunk | −63.6 / −112 (6) | −66.7 / −112 (6) |
| One chunk with operators | +25.1 / +100 (0) | +19.3 / +48 (1) |
| 32 chunks | −289.9 / −108 (6) | −309.3 / −112 (6) |
| 32 chunks with operators | +11.6 / +100 (3) | −1.2 / +48 (3) |
| Counter | −281.8 / +8 (5) | −312.8 / −56 (6) |
| Relay | −627.1 / −200 (6) | −654.2 / −200 (6) |
| Three layers | −272.7 / +8 (6) | −281.1 / −56 (6) |
| Counter with OpenTelemetry and yield | −267.4 / −16 (4) | −383.5 / −72 (6) |
| Alternating | −19.0 / +14 (5) | −41.8 / −48 (6) |

The adapter reduced the allocation penalty on both pure fallback workloads. The
short fallback still lost five pairs. The direct branch is identical in checked
and slim, so differences there illustrate timing and compilation variability.
The estimates describe whole calls. Do not assign each byte of a difference to
a particular object without profiling that build.

## Real engines

The same Netty loopback server streams an unknown-length response in 32 emissions
of 1 KiB. Each client uses its own defaults and reads one request at a time.
Assert a streamed body and exactly 32 KiB. Count delivered chunks because network
fragmentation and coalescing change how often checks run. Times are µs/call.
The allocation change includes **all** threads in the JVM, including the server.

| Engine and middleware | Chunks fused / checked | Fused | Checked | Paired Δ µs | Paired Δ B | Wins |
|---|---:|---:|---:|---:|---:|---:|
| Netty | 32.7 / 32.7 | 157.3 | 152.3 | −2.6 | −285 | 3/6 |
| Netty counter | 32.7 / 32.7 | 156.3 | 144.6 | +2.4 | −30 | 2/6 |
| Netty stack | 32.7 / 32.7 | 144.2 | 140.4 | −4.2 | +169 | 4/6 |
| Java | 5.2 / 5.3 | 185.1 | 181.4 | +1.7 | +285 | 3/6 |
| Java counter | 5.3 / 5.3 | 180.4 | 179.1 | −5.0 | +159 | 4/6 |
| Java stack | 5.1 / 5.1 | 190.6 | 192.5 | −9.5 | +325 | 4/6 |
| OkHttp | 35.0 / 35.0 | 478.4 | 463.7 | −14.7 | +216 | 5/6 |
| OkHttp counter | 35.0 / 35.0 | 494.7 | 492.9 | +4.6 | +772 | 2/6 |
| OkHttp stack | 35.0 / 35.0 | 487.7 | 498.1 | +10.6 | +325 | 3/6 |

The host had competing work. For example, Java stack ranged from 161 to 1046 µs
for fused and 160 to 205 µs for checked. Plain OkHttp won five pairs but adding
a counter reversed the paired median. These runs cannot establish a network latency
improvement or a per-guard allocation difference. Slim was timed only in memory.

## Safety checks

The argument for dropping a collector is narrow. With this dependency version,
`AbstractFlow.collect` is final. A source must emit through the collector it
receives. The scoped job is registered **before** calling that source. Direct
forwarding still runs its final `collect` and the checked collector is released
on unwind. With any other source, including `flowOf`, supply our own checked
collector. Never assume that the presence of a builder somewhere upstream is
enough. Keep one registered collector per single-use response body.

The original fused guard installs its check outside the collection scope.
On the direct branch the source installs it inside that scope. They do not
literally capture the same job. Re-test on coroutine upgrades. None of these
experiments establishes equivalence for arbitrary user code or all interleavings.

All three versions passed 50 JVM coroutine tests with debugging off and again
with debugging on. Each run included the existing [invalid source controls](test/GuardTest.kt)
and [registration races](test/ExchangeRaceTest.kt). The new tests live alongside
the scratch benchmark. The generator copies them into its test module.

- [SourceTest](sources/SourceTest.kt) covers direct, operator, counted, relay and
  double-fallback sources. It checks expiry, first, unread, failure after a yield,
  cancellation with its cause, one suspended release and closing an escaped
  collection without cancelling its reader. It checks context violations and
  attempts to emit after downstream failure. A dispatcher hop and yield test
  checks OpenTelemetry and a regular thread local inside, on unwind and from
  subsequent ordinary tasks on both dedicated executor threads.
- [EngineGuardTest](sources/EngineGuardTest.kt) runs 36 combinations of engine,
  middleware and stop condition per build and debug setting. Each partial read,
  unread response, downstream failure or cancellation is followed by a late
  read that must fail and a fresh call that must deliver all 32 KiB byte for
  byte. This establishes that the client remains usable. It does not assert
  that the same socket was reused.

The conditional `checked` archive also passed the module suites for `http`,
`http-netty`, `http-java`, `http-okhttp` and `http-fetch`. This included 963 JVM
tests across the first four modules, plus the applicable multiplatform checks.
The full worktree suite passed on fused. Slim ran the 50 JVM coroutine tests
in both debug modes, including the three real clients. Its broader module
suites were not run.

### Remaining thread restoration failure

A separate [observation](sources/Restoration.kt) exercises the
[known same-dispatcher issue](../../upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md).
Start undispatched on a single-thread executor. Install reader elements or leave
them absent. The producer uses `flowOn` with different OpenTelemetry and thread-local
elements, yields and emits. After the reader finishes, submit an unrelated task
directly to that executor. Inspect both values there. All three builds in both
debug modes gave the same results.

| Source | Next task with reader elements | Next task without reader elements |
|---|---|---|
| Plain builder or operator without context shift | Both clear | Both clear |
| Standalone shifted flow without HTTP | Reader OpenTelemetry | Producer thread local |
| Shifted flow through the client | Reader OpenTelemetry | Producer thread local |
| Shifted flow inside a forwarding `flow` | Reader OpenTelemetry | Producer thread local |
| Shifted flow with `buffer(0)` | Both clear | Both clear |

With no reader elements the shifted client cases also retained the producer
thread local immediately after exchange. The standalone control cleared it
at that point. With reader elements the reader saw correct values during and
after the call even though the next task inherited its OpenTelemetry value.
This is a counterexample to blanket restoration safety, including on fused.
The `buffer(0)` control changes channel and scheduling behavior. Do not silently
add it to the HTTP path.

## Reproduce

Apple M4 Max, macOS arm64, HotSpot 25.0.5, Kotlin 2.5.0, kotlinx.coroutines
1.11.0, OpenTelemetry Kotlin extension 1.68.0. Timed forks used `-ea` and
`-Dkotlinx.coroutines.debug=off` with no profiler. Each memory case warmed for
20 rounds of 4,000 calls, loopback for 9 rounds of 96. Each fork contributes
the median of seven more rounds per case. Alternate the two builds and reverse
workload order in three of six pairs. The repeat uses every build ordering once.
Keep the first and repeat campaigns separate. [Raw measurements](sources.csv)
include caller CPU only for memory runs. The final column is the median mean
delivered chunks per request. Remove that column before using a tool that treats
all extra columns as pairing keys.

From the experiment worktree root, set `WORK` to the directory printed by
`prepare`. The pinned archive, extra engine dependencies and every client edit
stay in that directory. Run timings before tests and diagnostics.

```sh
tool=experiments/coroutines/sources.py
python3 -B "$tool" prepare
cat "$WORK/audit/audit.log"
python3 -B "$tool" memory "$WORK"
python3 -B "$tool" net "$WORK"
python3 -B "$tool" slim "$WORK"
python3 -B "$tool" repeat "$WORK"
python3 -B "$tool" csv "$WORK" > "$WORK/results.csv"
python3 -B "$tool" verify "$WORK"
python3 -B "$tool" trace "$WORK"
(
  cd "$WORK/tree" &&
  cp ../checked/Client.kt http/src/Client.kt &&
  ./kotlin test -m http -m http-netty -m http-java -m http-okhttp -m http-fetch
)
```
