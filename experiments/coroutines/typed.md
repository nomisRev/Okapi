# Allocations in a typed GET

**The four edits in the worktree saved 112–160 B per call** on the three
in-memory workloads. The most consistent single saving was precomputing the
default `Accept` header. [Individual edits](#one-change-per-build) ·
[Combinations](#which-changes-to-keep-together) · [Raw results](typed.csv)

The baseline is the [direct reader](hotspot.md) at `1ed45d2`. Every build keeps
the same `HttpClient`, `Exchange`, job, dispatcher and context installation.
The question here is what we can avoid above the exchange.

## Where the bytes went

Two normal Flight Recorder sample runs of [the original series](src/Series.kt)
identified request builders, path rendering, adding `Accept` and suspending
readers alongside the exchange itself. Sample weights can be misleading for
small objects allocated in a repeating sequence. We used them to locate code,
then recorded individual allocations in a separate diagnostic JVM.

For this check only we disabled thread-local allocation buffers (`-XX:-UseTLAB`)
and enabled `jdk.ObjectAllocationOutsideTLAB` for 512 immediate literal calls
after 650,000 warmup calls. The [site breakdown](typed-sites.csv) uses the first
project frame. The table below gives the diagnostic baseline. Each category
includes the objects that actually materialized in that compilation.

| Allocation site | B/call | What it includes |
|---|---:|---|
| Context and child job | 280 | Combined contexts 192, undispatched coroutine 40, child handle 32, thread local 16 |
| Exchange bookkeeping | 248 | Exchange, opened list, mutex, segment, backing storage and helper lambdas |
| HTTP call machinery | 312 | Recording handler, exchange state machines and the response copy |
| In-memory engine | 96 | Response, content, ByteString and bytes for `"ok"` |
| Request encoding | 208 | Request 40, literal path 48, appending `Accept` 120 |
| Typed client and decoding | 264 | Client and reader 120, output continuation 48, case continuation 48, decoded text and bytes 48 |
| **Total** | **1408** | Matches the thread counter during this recording |

The typed client creates a request on every call and returns decoded text.
The raw benchmark uses a prebuilt request and returns a response. Subtracting
their totals would mix those differences with compiler decisions.

### A 328 B difference between JVMs

In regular runs the baseline literal call that yielded once took either 1384
or 1712 B. In the first diagnostic capture all of `Outgoing` disappeared. We
then told HotSpot to avoid inlining only `http.PartKt::written` in a new
diagnostic JVM. The following objects appeared together on the request path.

| Additional allocation | B/call |
|---|---:|
| `Outgoing` | 40 |
| Capture map | 64 |
| Query builder, list and array | 24 + 24 + 48 |
| Header builder, list and array | 24 + 24 + 80 |
| **Total** | **328** |

Those objects account for a 328 B difference in request encoding. The **net** change in the diagnostic
was 312 B (1408 to 1720). The second compiler run also materialized a 48 B
case lambda and eliminated a 64 B exchange lambda. The mix can change with
the surrounding code. This experiment establishes a source of 328 B without
proving that every timing fork made identical inlining decisions.

## One change per build

Each entry is a median of five fresh JVMs, **caller CPU ns / allocated bytes**
per call, with one yield. `Query` sets a different page and `capture` a different
integer path segment each call. The original loop uses a different engine
and alternates immediate and yielding requests before measuring them separately.

| Single edit | Literal | Query | Capture | Original literal |
|---|---:|---:|---:|---:|
| Baseline | 257 / 1384 | 256 / 1528 | 260 / 1640 | 252 / 1384 |
| Precompute default `Accept` | 240 / 1312 | 253 / 1456 | 255 / 1568 | 239 / 1312 |
| Reuse literal path | 243 / 1336 | 250 / 1480 | 259 / 1640 | 253 / 1336 |
| Bind reader once per client | 250 / 1680 | 255 / 1488 | 257 / 1600 | 249 / 1352 |
| Bind decoder once per case | 246 / 1384 | 260 / 1528 | 265 / 1640 | 260 / 1384 |
| Extract unexpected-status handling | 263 / 1336 | 265 / 1480 | 273 / 1592 | 257 / 1336 |
| Skip the built-in empty writer | 251 / 1384 | 260 / 1528 | 258 / 1640 | 251 / 1384 |

* **Default headers** saved 72 B across these medians. HotSpot can already
  eliminate part of the list work seen in the diagnostic. An explicit `Accept`
  from the input continues to win, including different header casing.
* **Literal paths** saved 48 B when there are no captures. A read-only
  `buildList` result can be shared. Captures are still rendered on each call.
* **Reader reuse** saved 40 B on query and capture calls. On the literal
  workload it produced 1352 or 1680 B, with more forks in the higher mode.
  Only total clients can reuse this particular callback. A client with a
  typed error must still bind the caller's `Raise`.
* **Case decoder reuse** saved 48 B on the median immediate literal call,
  with no median benefit on yielding calls.
* **Unexpected status** moves discard and throw into a separate suspending
  method. This saved 48 B but the yielding CPU medians increased on all
  three shapes. The exceptional path still needs to release unread streams.
* **Skipping empty input** left the lower allocation count unchanged and
  removed the high mode in these five literal forks. The marker is the
  actual built-in no-op part. Neither `Unit` nor an empty documentation
  list tells us that a user-supplied writer does nothing.

## Which changes to keep together

The second campaign repeated the baseline alongside three combinations.
`general` applies the first five edits, including both changes to `Output`.
`combined` adds the built-in empty writer shortcut. `lean` takes the default
headers, literal path, client reader and empty writer edits and leaves
`Output` alone. The combinations store the default header instead of its
previous string and use it directly in the no-input shortcut.

| CPU ns / B | Baseline | General | Combined | Lean |
|---|---:|---:|---:|---:|
| Literal immediate | 264 / 1344 | 217 / 1226 | 208 / 1096 | 233 / 1192 |
| Literal yield | 302 / 1384 | 285 / 1512 | 264 / 1184 | 282 / 1232 |
| Query yield | 308 / 1528 | 291 / 1320 | 302 / 1320 | 280 / 1368 |
| Capture yield | 316 / 1640 | 308 / 1480 | 336 / 1480 | 312 / 1528 |
| Original literal yield | 279 / 1384 | 283 / 1184 | 271 / 1184 | 258 / 1232 |
| Literal OTel yield | 468 / 1624 | 440 / 1752 | 458 / 1424 | 470 / 1472 |
| Query OTel yield | 492 / 1768 | 466 / 1560 | 468 / 1560 | 472 / 1608 |
| Capture OTel yield | 474 / 1880 | 495 / 1720 | 473 / 1720 | 468 / 1768 |

**Keep `lean` for review.** It allocated 152 B less per literal call, 160 B
less per query call and 112 B less per captured path in the new loop.
These counts held in every fork, including immediate and traced calls.
The original series also saved 152 B at the median. In the first two
yielding rows the lean build used less CPU in all five pairs. For captured
paths it was only two of five. Literal OTel CPU was effectively flat.
The wall ranges overlap, including 280–346 vs 255–296 ns on the yielding
literal. This is stronger evidence for lower allocation than for a specific
latency improvement.

The six edits together saved another 48 B at the median on yielding calls
and did well on the literal path. However, the captured path used more
CPU than baseline in four of five pairs and one yielding query fork took
1576 B. With `general` alone the literal loop consistently allocated
328 B more than `combined` after suspension. The changes interact with
compiler decisions. Adding up the best individual savings would overstate
the benefit.

### What remains in the lean build

The diagnostic plain call used 1192 B. It still created 280 B of context
and job objects, 248 B of bookkeeping, 248 B of HTTP continuations and
response copy, 96 B for the engine, 40 B for the request, and 280 B for
the typed client and decoding. The 40 B reader lambda allocation went
away but the enclosing client continuation grew by 8 B. The per-call
invocation of the cached reader still creates its own continuation. With
writer inlining inhibited the lean recording used 1208 B. Neither recording
allocated a request builder, path list or header list on this path. All four
diagnostic site totals matched the independent allocation counters.

The [worktree client](../../http/src/Readings.kt) retains separate invocation
state. [Endpoint.kt](../../http/src/Endpoint.kt) creates a fresh request and
[Path.kt](../../http/src/Path.kt) shares only a read-only list of literals.
[TypedClientTest](../../http/test/TypedClientTest.kt) covers a custom `Unit`
writer with no docs, explicit header precedence, fresh requests and overlapping
calls suspended while reading different response bodies.

The optional coroutree run used two immediate, two yielding and two traced
yielding literal calls in each build. Both traces recorded six `withContext`
nodes at `Client.kt:287`, all `UndispatchedCoroutine`, and three `runBlocking`
roots. This checks the scope count on these paths. The trace cannot establish
the allocation savings or prove all cancellation behavior. Use the existing
[exchange tests](test/ExchangePathsTest.kt) for cancellation and trace restoration.

## Method and reproduction

[Allocations.kt](src/Allocations.kt) uses a reused client and endpoint, an
in-memory engine and a two-byte UTF-8 response. The engine retains the last
request to ensure it materializes. Each round verifies call count, result,
request path, query, `Accept`, calling thread and inherited OpenTelemetry
context. A JVM runs immediate, yielding and yielding with OpenTelemetry in
that order. For each, the median of seven rounds of 50,000 calls follows
seven warmup rounds. [Series.kt](src/Series.kt) retains its original five
warmup and seven measured rounds of 80,000 calls per mode. Its interval
suffixes 2, 0 and 1 mean alternating, immediate and always yielding.

[Measurements](typed.csv) contain the wall time, calling-thread CPU and
calling-thread bytes per operation. All yields use the `runBlocking` event
loop. Builds ran serially in rotated order with five forks per build and
workload. Timing forks have no JFR, agent or compiler overrides. We used
JDK 25.0.5 on macOS arm64, Kotlin 2.5.0, kotlinx.coroutines 1.11.0, assertions
enabled, coroutine debugging off. The machine was shared. The two campaigns
saw different load, so compare builds within a campaign. The ranges are
observations, not confidence intervals. We measured repeated calls and
excluded endpoint construction and retained memory per endpoint.

From the experiment worktree root, set `work` to the first line printed by
`prepare`. [The driver](typed.py) uses a scratch archive, snapshots the compiled
project artifacts for each edit and runs them in separate JVMs.

```sh
driver=experiments/coroutines/typed.py
python3 -B "$driver" prepare
work=/absolute/path/printed/by/prepare
python3 -B "$driver" bench "$work"
python3 -B "$driver" check "$work"
python3 -B "$driver" summary "$work"
python3 -B "$driver" csv "$work" >"$work/typed.csv"
python3 -B "$driver" profile "$work"
python3 -B "$driver" sites "$work" >"$work/typed-sites.csv"
java experiments/coroutines/AllocationSites.java "$work/typed.jfr" "$work/steady.jfr"
# Optional, with the local coroutree agent built
python3 -B "$driver" trace "$work"
```

The last Java command prints sampled allocation weights in bytes by class
and first project frame. `sites` instead reads the short per-object recordings
and prints bytes per call. `forced` refers to inhibiting inlining of the one
writer method. Neither profiler configuration is a proposed JVM setting.
