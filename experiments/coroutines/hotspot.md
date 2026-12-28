# Small exchange blocks on HotSpot

**The clearest gain is lower allocation on whole responses.** The direct reader
saves 216 B per plain byte call in the steady loop. The short handler-switch case
still regresses. Keep this on the experiment branch pending a representative workload.

The [previous comparison](inline.md) found that expanding both the send and read lambdas
could make the generated `withContext` block too large for HotSpot to inline. This experiment
keeps one lexical job per call, the same thread context installation, and the same sequence of
ending the exchange and waiting for registered uploads. No compiler flag is required by the client.

## Cases

* `base` is the client at `3cba201` with the completed-collector cleanup shortcut.
* `reference` passes a named suspend function to `exchange`. It returns an already whole
  response directly and calls a separate suspending reader for streams.
* `direct` specializes `client(request)`. It calls the handler inside `withContext` and
  copies the response once for bytes. A separate function guards and collects streams.
  The two block APIs use the shared scope through a generic send function.
* `split` additionally calls the handler directly from `exchange(request, read)`. It
  keeps the existing send function overload for callers that may send several times.
  The compiler inlines a helper that copies the response with a guarded body.
* `all` is the [previous combined patch](inline.patch).
  It includes two other changes to upload waiting and stream guarding.

## One handler for immediate and yielding responses

[Series.kt](src/Series.kt) warms up both outcomes of a **single handler instance** from
the beginning. It alternates immediate and yielding responses, then measures all immediate
and all yielding calls. It repeats these three cases under an inherited OpenTelemetry
context. A separate JVM runs the typed variant, which encodes the request and decodes a
text endpoint using the same in-memory handler. The endpoint and client are built before
timing. Every case verifies its result, number of calls, caller thread and trace.

Each variant ran in each position once over five rotations. Each JVM used five warmup
rounds and seven measured rounds of 80,000 calls per case. Times and allocation are
medians of the five JVM medians. Wall time, CPU time and allocated bytes are measured
separately. CPU and allocation cover just the calling thread. This is appropriate here
because `yield` uses the `runBlocking` event loop. The original `exchange paths`
counter covers all threads. The results are specific to Kotlin 2.5.0, kotlinx.coroutines
1.11.0, JDK 25.0.5 on macOS arm64 with assertions on and coroutine debug off.

### Main comparison

Each cell gives **ns per call / allocated bytes per call**. Alternating means one yield
every two calls. OTel uses the real Kotlin context element without an exporter or agent.

| Whole response | Baseline | Named reader | Direct | Split | All |
|---|---:|---:|---:|---:|---:|
| Alternating | 207 / 1144 | 184 / 1016 | 182 / 928 | 181 / 928 | 175 / 936 |
| Immediate | 147 / 1120 | 137 / 992 | 129 / 904 | 126 / 904 | 125 / 912 |
| Yield | 213 / 1168 | 205 / 1040 | 192 / 952 | 188 / 952 | 197 / 960 |
| OTel alternating | 279 / 1308 | 274 / 1180 | 250 / 1084 | 244 / 1084 | 254 / 1100 |
| OTel immediate | 183 / 1208 | 181 / 1080 | 164 / 984 | 160 / 984 | 168 / 1000 |
| OTel yield | 349 / 1408 | 357 / 1280 | 343 / 1184 | 334 / 1184 | 335 / 1200 |

| Typed text endpoint | Baseline | Named reader | Direct | Split | All |
|---|---:|---:|---:|---:|---:|
| Alternating | 252 / 1464 | 247 / 1464 | 244 / 1448 | 230 / 1376 | 249 / 1384 |
| Immediate | 196 / 1464 | 197 / 1464 | 193 / 1424 | 183 / 1352 | 187 / 1384 |
| Yield | 258 / 1464 | 257 / 1464 | 250 / 1472 | 248 / 1400 | 248 / 1384 |
| OTel alternating | 327 / 1604 | 324 / 1604 | 345 / 1620 | 319 / 1556 | 322 / 1524 |
| OTel immediate | 236 / 1504 | 231 / 1504 | 247 / 1520 | 229 / 1456 | 225 / 1424 |
| OTel yield | 409 / 1704 | 404 / 1704 | 411 / 1720 | 397 / 1656 | 395 / 1624 |

For the yielding whole response, `split` took 185–195 ns versus 205–227 ns at baseline.
Median caller CPU times were 188 and 213 ns. Allocation fell by 216 B on every plain
case and 224 B on every traced case. Typed allocations varied more. For example, plain
yielding calls used 1400–1624 B for `split` versus 1464–1792 B at baseline. Do not
interpret a small difference between typed medians as a guaranteed saving.

The order of the workload matters. In the previous harness, which changes handler
classes after 800,000 synchronous calls, the first plain yielding measurement was
248–249 ns with `split` and 211–212 ns with `base`. Even with a smaller block the
earlier slowdown can recur. Changing the benchmark also changes the caller and warmup,
so it does not isolate a single cause.

### Compiler decisions

Separate compilation logs for these same workloads recorded HotSpot inlining the
239-byte whole-response block in `split`. It rejected the 490-byte typed block and
the 419-byte whole-response block in `all` as too large. The 265-byte baseline block
also missed inlining at sites where the compiled method was already large. Shrinking
a block alone cannot guarantee a faster call.

## Moving the suspension points

A second rotation repeated `base` and `split` alongside three changes. All three move
the suspended guard for streams out of the byte path. What matters for code size is
where the compiler has to keep state across possible suspensions.

* `tail` moves the guard and optional stream collection to a separate function. The
  typed block still has to call `read` after `hand` returns, possibly after suspension.
* `local` binds the response to a local before calling `hand` to change what the
  compiler has to save while the handler suspends.
* `reader` is the [worktree client](../../http/src/Client.kt). The block finishes with
  `exchange.read(response, read)`. For bytes that helper ends with `block(response.copy())`.
  Only its stream overload needs to resume after guarding the body before invoking the reader.
  The whole-response overload has the same implementation as `split`.

| JVM bytecode of `invokeSuspend` | Whole | Typed | C2 decision on typed block |
|---|---:|---:|---|
| Baseline | 265 | 265 | Inlined once, ten refusals due to compiled size |
| Tail | 221 | 341 | Hot method too big |
| Reader | 239 | 224 | Inlined once, eleven refusals due to compiled size |
| Local | 221 | 335 | Hot method too big |
| Split | 239 | 490 | Hot method too big |

These are compiler decisions in separate diagnostic runs. Counts refer to attempts,
not how many requests executed inlined code. C2 inlined the whole-response block in
each new variant. The baseline missed due to compiled size.

| Second rotation, ns / B | Baseline | Tail | Reader | Local | Split |
|---|---:|---:|---:|---:|---:|
| Whole alternating | 208 / 1144 | 180 / 928 | 178 / 928 | 178 / 928 | 178 / 928 |
| Whole immediate | 147 / 1120 | 129 / 904 | 128 / 904 | 129 / 904 | 127 / 904 |
| Whole yield | 213 / 1168 | 192 / 952 | 194 / 952 | 193 / 952 | 191 / 952 |
| Whole OTel alternating | 275 / 1308 | 245 / 1084 | 246 / 1084 | 249 / 1084 | 246 / 1084 |
| Whole OTel immediate | 182 / 1208 | 163 / 984 | 160 / 984 | 160 / 984 | 161 / 984 |
| Whole OTel yield | 349 / 1408 | 339 / 1184 | 335 / 1184 | 337 / 1184 | 337 / 1184 |
| Typed alternating | 252 / 1464 | 232 / 1360 | 254 / 1384 | 243 / 1360 | 241 / 1376 |
| Typed immediate | 196 / 1464 | 172 / 1336 | 188 / 1384 | 175 / 1336 | 182 / 1352 |
| Typed yield | 253 / 1464 | 248 / 1384 | 254 / 1384 | 250 / 1384 | 245 / 1400 |
| Typed OTel alternating | 328 / 1604 | 325 / 1524 | 325 / 1524 | 325 / 1524 | 316 / 1556 |
| Typed OTel immediate | 233 / 1504 | 222 / 1424 | 222 / 1424 | 224 / 1424 | 228 / 1456 |
| Typed OTel yield | 411 / 1704 | 398 / 1624 | 397 / 1624 | 399 / 1624 | 394 / 1656 |

Whole yielding calls took 211–217 ns at baseline and 189–200 ns with `reader`.
Their median CPU times were 213 and 193 ns. Both allocation counts were stable in
every fork. For typed yielding calls the time ranges overlap (251–270 and 248–263 ns)
and so do allocations (1464–1792 and 1384–1712 B). `tail` had better medians for plain
typed alternating and immediate calls even though its typed block missed inlining.

## Does it help outside this loop?

Two fresh runs of the original handler-switch benchmark still show a plain yielding
regression with `reader`. Time rose from 207–210 to 236–259 ns even though allocation
fell from 1200 to 984 B. Under OTel the ranges overlap at 388–408 and 388–393 ns.
The two versions use the same `withContext`, dispatcher and suspending handler. The [earlier logs](inline.md) show
recompilation after changing handlers. These measurements cannot apportion the time
between recompilation, the resulting machine code and other runtime activity.

The loopback `bench calls` check ran baseline, reader, reader, baseline. These are
two observations per build with allocation across threads.

| Netty | Baseline µs | Reader µs | Baseline B | Reader B |
|---|---:|---:|---:|---:|
| Bytes | 34.56–35.56 | 34.30–34.66 | 7246–7341 | 6914–6915 |
| Stream | 48.26–49.08 | 47.92–48.03 | 10639–10766 | 10404–10482 |

The Netty measurements support lower allocation in these runs. Two runs cannot
establish an end-to-end speedup.

## Decision

Keep `reader` as an experiment. It removes the generic send and read lambdas from
`client(request)`, skips a redundant copy and avoids passing bytes through suspending
stream handling. A shallow copy preserves the distinct response given to callers.
Kotlin duplicates the private scope helper at three sites. The smaller generated
blocks do not imply smaller total code. Keep the existing exchange job and thread
context machinery. No evidence here calls for tuning JVM flags or using intrinsics.

[ClientTest](../../http/test/ClientTest.kt) checks that the whole-response path joins
handler children and that self-cancellation cancels a registered upload while the caller
stays active. [ExchangePathsTest](test/ExchangePathsTest.kt) checks a yielding handler
and yielding byte reader sharing the exchange job, inherited OpenTelemetry state and
restoration. These cover the specific paths changed here. Before adopting the change,
measure a workload with the application's actual mix of handler classes, suspension
rates and response types, including latency during changes in traffic.

## Reproduce

Run from the worktree root. `prepare` prints the scratch path on its first line.
Set `work` to that path. The driver uses `git archive 3cba201` and compiles each
variant separately. The timing runs omit compilation logging.

```sh
python3 -B experiments/coroutines/hotspot.py prepare
work=/absolute/path/printed/by/prepare
python3 -B experiments/coroutines/hotspot.py bench "$work"
python3 -B experiments/coroutines/hotspot.py summary "$work"
python3 -B experiments/coroutines/hotspot.py jit "$work"
python3 -B experiments/coroutines/hotspot.py readers "$work"
for name in base reader reader base; do
  (cd "$work/$name" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls)
done
```

`readers` builds the extra variants and runs the second comparison, summary and
compiler diagnostics. Logs are under `handlers` and `readers` in the scratch directory.
The summary reports wall ns, CPU ns and B per call with the range of fork medians.
Intervals 2, 0 and 1 denote alternating, immediate and always yielding.
