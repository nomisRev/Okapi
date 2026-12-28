# What changes when a handler switches?

**Keep the exchange scope.** The short regression is reproducible with a fixed
benchmark callback and fades in later batches. It does not predict the cost
of continuously mixing handlers. The direct reader allocated less at every
middleware width and used less late CPU in 17 of 18 plain middleware pairs.
Use the original test to track transitions and the mixed cases to judge steady
traffic. Neither justifies adding a handler wrapper or forcing JVM inlining.

## Where the VM changed its mind

The [earlier comparison](hotspot.md) measured two clients. `base` is the cleanup
commit `3cba201`. `reader` is the [direct reader](../../http/src/Client.kt) from
`c78119c`. Both still use `withContext(exchange)`. We rebuilt each from the same
base archive and checked the reader source against the worktree.

In [the original loop](src/Comparison.kt), the first 800,000 calls complete
immediately. The next 400,000 use another engine lambda that yields once. That also
changes the operation passed to [`measure`](src/main.kt). A class check in this
benchmark can refer to several different things.

* `HttpClient` wraps every engine in a recording handler. At bytecode index 120
  in `HttpClient$1.invokeSuspend`, it calls the engine via `Function2.invoke`.
  Both clients logged a runtime `class_check` trap here on the switch. The VM
  had optimized for the first engine class.
* The outer call to `wire.handler` is at 63 in `HttpClient$exchange$2` or 88
  in `HttpClient$invoke$$inlined$runExchange$1`. Its receiver stays the same
  recording class when only the bare engine changes. The next branch checks
  for `COROUTINE_SUSPENDED`. Both clients logged `unstable_if` there (70 or 95)
  when the previously immediate call suspended.
* There were also `class_check` traps at index 1 in the client state machine
  (`exchange$http` or `invoke`), where Kotlin checks the supplied continuation
  with `instanceof`, and at 451 in `measure`, where it invokes the timed operation
  via `Function1.invoke`. The latter is in the measurement loop after warmup.
  Counting every class check as a switch of the engine would be misleading.

These locations come from `javap -c -p` on the two builds. Each diagnostic JVM
used `-XX:+LogCompilation`. We counted runtime traps by their innermost JVM frame,
separately from speculative exits in compiler records. Diagnostic timing stays
out of the results. A trap shows where a compiled assumption failed. It does
not measure how many nanoseconds that cost.

## Separate class changes from first suspension

[Handlers.kt](src/Handlers.kt) calls through a single loop, with the same operation
before and after 800,000 calls. Four distinct engine adapter classes do identical
work and delegate to one shared engine with a switchable yield. The controls
keep the same client or move to another client wrapping the very same adapter.
The other changes also move to another client. `warm` starts out yielding on
every request and keeps doing so across the class change.

| Change | Engine class trap | Suspension branch trap |
|---|---|---|
| Same client or just another client | No | No |
| New class, still immediate | Yes | No |
| Same engine, start yielding | No | Yes |
| New class and start yielding | Yes | Yes |
| New class, already yielding | Yes | No |

Both builds produced this pattern in the diagnostic runs. With just the class
change, the first engine trap was 1 ms after the boundary. HotSpot installed
new C2 code for the recording handler 16 ms after the boundary at baseline
and 13 ms after it with the reader. With both changes the reader logged an
engine trap at the boundary, the branch trap 7 ms later, and fresh C2 code for
the outer block and recording handler at +34 and +37 ms. VM uptime is rounded
to milliseconds. These are examples from individual forks on a busy machine.
Compilation can overlap execution.

Each cell below is caller CPU ns per request, baseline → reader. The first
50,000 calls correspond to the warmup that the original benchmark discards.
Early is the median of the next seven rounds of 50,000, matching its timing
window. Late is the median of rounds 18–24 after the change.

| Change | First 50k | Early | Late |
|---|---:|---:|---:|
| No change | 186 → 142 | 188 → 138 | 154 → 138 |
| Client only | 175 → 151 | 182 → 153 | 166 → 143 |
| Class only | 284 → 249 | 203 → 197 | 169 → 152 |
| Start yielding | 669 → 570 | 299 → 295 | 263 → 245 |
| Class and start yielding | 716 → 651 | 309 → 300 | 263 → 255 |
| Class while already yielding | 392 → 331 | 273 → 292 | 268 → 250 |

The class change alone raised CPU cost mainly in the discarded round. Starting
to yield showed the larger transient, even with no engine change. Part of that
gap is the ongoing cost of yielding. Compare the first round with late rounds
of the same case. With both changes the reader used 651 ns at first and 255 ns
late. The baseline went from 716 to 263 ns. Neither figure attributes the entire
difference to C2. The first yield also exercises previously unused coroutine paths.

There is one caution even after the initial round. When calls were already
yielding, the reader used more CPU in the early window in five of six pairs
(median paired difference +13.5 ns). It used less late in all six. With both
changes the early ranges overlap at 288–355 and 224–324 ns. Late allocation
on yielding paths was stable at 1208 → 992 B.

## Does the benchmark callback explain the regression?

[Caller.kt](src/Caller.kt) keeps the two original kinds of engine. One factory
creates both operations passed to `measure`. They either have the same generated
class (`fixed`) or two classes with identical bodies (`changed`). Each JVM
runs the same 800,000 immediate calls followed by five yielding batches of
400,000 calls. Late is the median of batches three through five. Every batch
discards the first 50,000 calls. The original loop only has one plain batch.

| Yielding calls | First batch wall ns, base → reader | Late wall ns, base → reader | Reader slower first | Reader faster late |
|---|---:|---:|---:|---:|
| Original | 276 → 284.5 | — | 4/6 | — |
| Fixed callback class | 266.1 → 300.5 | 260.4 → 247.5 | 5/6 | 5/6 |
| Changed callback class | 290.2 → 302.5 | 266.6 → 246.1 | 4/6 | 6/6 |

With the fixed class, the traps at `measure` 451 and client index 1 disappeared
in both diagnostic forks. The class trap at the engine and branch trap on
suspension remained. With a changed class all four appeared. The fixed callback
still showed an early regression. The callback change is therefore unnecessary
for that result. The controlled single-loop experiment also shows that the
early regression depends on the surrounding code.

These are noisy measurements. Other builds ran on the machine. Across the six
original forks, wall time ranged from 216 to 1182 ns at baseline and 250 to
357 ns with the reader. The median of paired differences was +19.5 ns. This can
differ from subtracting the two medians. Even the fixed callback first-batch
ranges overlap (243–359 and 259–315 ns). No forks were removed. All three rows
allocated 1200 → 984 B in their first plain yielding batch.

## Continuous traffic through several clients

For the steady comparison, four prebuilt clients share one call site from
the start. They cycle in a deterministic order that gives each both immediate
and suspending calls. Every second engine attempt yields on the `runBlocking`
event loop. Width counts **distinct adapter classes**, independently of the
number of clients. The harness asserts that the four lambda classes differ.

* `wire` varies the engine class under the common recording handler.
* `chain` fixes the engine and varies the outermost adapter around a real
  `HttpClient.with` chain. Following [MiddlewareTest](../../http/test/MiddlewareTest.kt),
  it counts calls and successful responses, copies the request to set a User-Agent
  and retries an empty GET once on 503. Every 64th request gets one 503. The
  adapter equalizes the work across widths. The first adapter class is also used
  at the engine, so its own delegate call sees both the counter and engine.
* `otel` adds the real OpenTelemetry Kotlin context element around the chain.
  There is no exporter or Java agent.

Construction and composition are outside timing. At round boundaries we check
attempts, yields, the last result, thread and inherited context, plus logical
counts, successes and the last request header for middleware. The tests in
[ExchangePathsTest](test/ExchangePathsTest.kt) cover context inside the exchange.

C2 inlined the hot adapter call at width one, and logged inlining for both
targets at width two. With four equally frequent targets it recorded
`virtual call` at the engine site for `wire4` and at the outer site for `chain4`.
The fixed engine still inlined in `chain4`. These observations held for both
clients. Some individual baseline compilation attempts also declined to inline
the first outer adapter because its compiled method was already large. An
inlining record for an adapter does not imply the entire chain was inlined.

Late medians, baseline → reader. The last column counts paired forks in which
the reader consumed less caller CPU. Widths ran in separate VMs.

| Site and width | Wall ns | CPU ns | B per request | Lower CPU |
|---|---:|---:|---:|---:|
| Engine 1 | 252 → 242 | 240 → 236 | 1184 → 968 | 5/6 |
| Engine 2 | 249 → 259 | 248 → 243 | 1184 → 968 | 4/6 |
| Engine 4 | 268 → 266 | 267 → 262 | 1184 → 968 | 5/6 |
| Chain 1 | 306 → 280 | 299 → 272 | 1475 → 1271 | 5/6 |
| Chain 2 | 317 → 290 | 314 → 289 | 1475 → 1283 | 6/6 |
| Chain 4 | 320 → 301 | 316 → 299 | 1475 → 1259 | 6/6 |
| OTel chain 1 | 500 → 453 | 421 → 381 | 1576 → 1384 | 5/6 |
| OTel chain 4 | 467 → 409 | 418 → 397 | 1576 → 1360 | 5/6 |

For the reader, moving from one to four classes coincided with about 26 ns
more median CPU for engines and 27 ns for the middleware chain. The ranges
overlap. For example, reader chain CPU was 228–311 ns at width one and
237–315 ns at width four. The data cannot price a virtual call in isolation.
The reader saved 192–216 B per middleware request across these medians and
allocated less in every pair. The OTel cases used the same job and context
installation on both clients.

This is a cost model for an in-memory client with small byte responses. It
keeps work per request fixed when varying the number of handler classes.
A real application may skew traffic toward one client, run unrelated chains,
change dispatchers or wait on sockets. No tail-latency claim follows from
these averages.

## Reproduce

Run from the experiment worktree. The first command prints a scratch path on
its first line. Set `work` to that directory.

```sh
python3 -B experiments/coroutines/handlers.py prepare
work=/absolute/path/printed/by/prepare
python3 -B experiments/coroutines/handlers.py bench "$work"
python3 -B experiments/coroutines/handlers.py jit "$work"
python3 -B experiments/coroutines/handlers.py callers "$work"
python3 -B experiments/coroutines/handlers.py summary "$work"
python3 -B experiments/coroutines/handlers.py csv "$work" >"$work/handlers.csv"
python3 -B experiments/coroutines/handlers.py explain "$work"
```

[Per-fork measurements](handlers.csv) have one row per case and JVM, with
paired builds sharing the same case and pair number. The original plain and
OTel results share a JVM. Blank cells were unmeasured. Allocation is from
the late window for the single-loop harness and the first measured batch
for the original and callback cases.

`bench` includes the existing `exchange` byte cases. `callers` runs the extra
callback comparison and its own diagnostic forks. `summary` prints the median
and range of the six JVM medians per case. `explain` reads compressed compilation
logs and reports runtime traps, inlining decisions at the two handler sites and
installation of compiled client methods. The bytecode indices in the parser
are specific to these builds. For a different compiler, use `javap -c -p` on
the generated client classes and update them before interpreting results.

Kotlin 2.5.0, kotlinx.coroutines 1.11.0, JDK 25.0.5 on macOS arm64, assertions
enabled, coroutine debugging off. Fresh JVMs ran serially. Client order reversed
between successive pairs of forks of a case. Positions of cases rotated across
passes. Each table uses six independent forks per build and case. A separate
fork per case and build logged compiler decisions. The original loop and the
callback controls use all-thread allocation and wall time. The single-loop
controls and continuous traffic also measure CPU time and use calling-thread
allocation since the event loop stays on one thread. Compare builds within
a row. The benchmarks use different callers and counters.
