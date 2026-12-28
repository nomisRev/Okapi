# Which edit changed the cost of suspending on bytes?

**Keep the cleanup commit as the client baseline.** The short benchmark reproduced
the slowdown. Longer, isolated measurements did not establish a persistent cost.
The helper changes HotSpot’s inlining decisions, and switching handler classes triggers
recompilation. Neither observation by itself explains the entire gap. If allocation is the
priority, the smallest candidate is `whole`, which saved 80 B per byte response without
expanding the exchange helper. Its latency benefit is unproven.

The [original comparison](paths.md) combined four changes. This run starts at `3cba201`,
with the finished-collector shortcut in both arms. Every variant still calls
`withContext(exchange)`. The in-memory handler yields once and returns `Content("ok")`.
The caller publishes the response to a volatile field. No network or tracing agent runs.

| Build | Difference from the cleanup commit |
|---|---|
| `base` | None |
| `rest` | Move upload waiting behind the null check |
| `guard` | Move stream guarding behind the content type check |
| `whole` | Skip `whole` and the second response copy for bytes and empty bodies |
| `small` | Combine `rest`, `guard` and `whole` |
| `inline` | Inline the exchange helper with both lambdas, preserving the original response copy |
| `send` | Like `inline`, with `noinline read` |
| `read` | Like `inline`, with `noinline send` |
| `all` | The complete [original patch](inline.patch), checked byte for byte |

`send` and `read` share the helper expansion. They control which lambda the Kotlin compiler
can fuse into the exchange block. Neither is equivalent to changing only a keyword on
the original non-inline method.

## What the timer measured

Kotlin 2.5.0, kotlinx.coroutines 1.11.0, JDK 25.0.5 on macOS arm64, assertions on,
coroutine debugging off. The machine was shared with other builds. Times varied even
when running identical code. Treat the ranges as observations, not confidence intervals.

The original `exchange paths` benchmark does 800,000 synchronous calls first. It then
warms the yielding handler for 50,000 calls and measures seven rounds of 50,000.
[Series.kt](src/Series.kt) repeats the yielding measurement eight times in a fresh VM.
`mixed` includes the synchronous prelude. `isolated` omits it. Compare those two modes
with each other. Their caller is a different generated class from the original benchmark.

Times are ns per plain yielding byte call. Each cell gives the median and range across
four fresh JVMs. Late time uses the median of batches 6–8 within each JVM first.
The byte counts are medians from the original benchmark, including the corresponding
OpenTelemetry run. The two versions of the handler have the same suspension point.

| Variant | Original ns | Late mixed ns | Late isolated ns | B/call | OTel B/call |
|---|---:|---:|---:|---:|---:|
| `base` | 274 (220–298) | 260 (216–322) | 296 (216–428) | 1200 | 1536 |
| `rest` | 293 (215–296) | 288 (230–316) | 271 (218–404) | 1200 | 1536 |
| `guard` | 513.5 (305–691) | 267 (211–367) | 300 (219–473) | 1200 | 1488 |
| `whole` | 386.5 (270–448) | 308 (280–336) | 303 (287–313) | 1120 | 1456 |
| `small` | 359 (305–481) | 341 (230–347) | 333 (223–563) | 1120 | 1408 |
| `inline` | 380.5 (269–435) | 343 (201–388) | 303 (196–328) | 1024 | 1336 |
| `send` | 363.5 (258–409) | 251 (222–330) | 229 (214–265) | 1120 | 1408 |
| `read` | 343 (314–369) | 309 (211–425) | 243 (210–322) | 1104 | 1416 |
| `all` | 369 (276–388) | 289 (229–364) | 260 (214–298) | 992 | 1232 |

The original slowdown reproduced for `all`. The median difference narrowed in the
late mixed run and reversed in isolation. The late ranges overlap. The original `guard`
outlier also disappeared in late batches. A single short measurement cannot rank
the individual edits reliably. Every plain allocation count was identical across all
four forks for that variant. The traced count varied by up to 48 B for the partial and
full helper expansions (`send`, `read` and `inline`).

## What changed when the handler suspended

**Kotlin inlining changed the JVM's options.** `javap` on our client classes shows
`HttpClient.invoke` growing from 52 bytes to 563 in `all`. At baseline it delegates
to an exchange method with its own state machine. With `runExchange` inlined it has
to resume the exchange itself. Independently, the generated block passed to
`withContext` also changes. Here are the C2 decisions from the mixed diagnostic runs.

| Build | Block `invokeSuspend` bytecode | Observed JVM decisions |
|---|---:|---|
| `base` | 265 | Inlined at some sites |
| `small` | 265 | Inlined |
| `send` | 316 | Inlined at some sites |
| `read` | 346 | Rejected as too big |
| `inline` | 403 | Rejected as too big |
| `all` | 419 | Rejected as too big |

Moving the read lambda into the block was enough for C2 to report `hot method too big`
here. The size is specific to this compiler and source. An accepted inline at one call
site does not imply the same decision everywhere.

**The first yield changes the profile.** The synchronous and yielding handlers are
different lambda classes. The second also returns `COROUTINE_SUSPENDED` and later
runs the continuation chain. In the mixed `all` diagnostic, the first yielding batch
ran from 507 to 688 ms of VM uptime. HotSpot logged a class check trap at 508 ms
and C2 compiled client methods again through 575 ms. A trap here means the optimized
code encountered a case outside its assumptions. The equivalent `base` batch also
saw traps and recompilation. Across those two isolated runs, no runtime uncommon
trap included an `HttpClient` frame. There is no evidence of an extra dispatcher
hop in the patch. Both versions use the same `yield` and exchange scope.

**Causality has limits.** I also asked HotSpot to inline or exclude that exact block's
`invokeSuspend`. Separate compilation logs confirmed the forced inline, but it did
not reliably recover the time. Machine load was particularly variable in these runs.
For `all` the late mixed medians across four forks were 675 ns by default, 712 ns
forced and 532 ns excluded. Even the default ranged from 318 to 1166 ns.
This confirms a change in optimization decisions, without establishing how much of
the original difference came from any one decision.

I repeated the first two byte cases in four fresh JVMs per version with normal
compilation and with `-Xbatch`. Median yielding times were 331.5 and 323 ns for
`base`, 400.5 and 381.5 ns for `all`. Making compilation synchronous did not close
the gap. The other seven variants ran in a separate window. Their `-Xbatch` medians
were 237–309 ns, with individual runs from 207 to 2911 ns. Those runs cannot be
compared directly to the earlier window. `-Xbatch` also puts compilation on the
timed path if a new compilation is triggered. These are diagnostics, not tuning advice.

## Why source allocations do not add up

`javap` shows the original `rest` and `handed` constructing their respective
continuations before checking whether an upload or stream exists. The extracted
helpers move construction off the byte path. As a diagnostic I disabled HotSpot's
allocation elimination in two separate JVMs per build. Both agreed on the late
mixed allocations.

| Variant | Default plain B/call | `-XX:-EliminateAllocations` B/call |
|---|---:|---:|
| `base` | 1200 | 1416 |
| `rest` | 1200 | 1360 |
| `guard` | 1200 | 1368 |
| `whole` | 1120 | 1336 |
| `small` | 1120 | 1232 |
| `inline` | 1024 | 1240 |
| `all` | 992 | 1056 |

The 56 and 48 byte differences for the two extracted helpers disappear under normal
optimization here. The flag affects the whole VM, so these deltas are not object
size measurements. The `whole` edit consistently saves 80 bytes on its own. It
removes both the call to `whole` and a response copy. Once Kotlin also inlines the
helper, adding all three other changes saves only 32 more bytes than `inline` alone.

## Checks

All nine builds passed the 28 JVM coroutine experiment tests with debugging disabled.
The full project suite passed on the worktree client at `3cba201`. The experimental
client edits ran only in JVM scratch builds. These measurements do not establish an
end-to-end HTTP speedup.

## Reproduce

Run from the root of the worktree. [inline.py](inline.py) builds disposable copies of the
pinned commit in `build/` and captures the Toolchain JVM and classpath for each one.
Use the directory printed by `prepare` as `work`. The script runs fresh JVMs with
assertions on and coroutine debugging off.

```sh
python3 experiments/coroutines/inline.py prepare
# Set work to the directory printed on the first line.
python3 experiments/coroutines/inline.py bench "$work"
python3 experiments/coroutines/inline.py jit "$work" base inline all send read small
python3 experiments/coroutines/inline.py override "$work"
python3 experiments/coroutines/inline.py allocations "$work" base rest guard whole small inline all
python3 experiments/coroutines/inline.py scheduling "$work" base all
python3 experiments/coroutines/inline.py scheduling "$work" inline small send read guard rest whole
python3 experiments/coroutines/inline.py summary "$work"
```

Logs in `runs/` are ordinary timings. `jit/` and `override/` contain diagnostics. Inspect
the `inline_fail` and `inline_success` entries for the block's `invokeSuspend`, resolving
the method ID inside each compilation task. Compare `uncommon_trap` timestamps under
`tty` with the batch times in the paired text log. The timestamps in the XML are in
seconds, the batch boundaries in milliseconds. Use `javap -c -p` on the generated client
classes in each tree's `build/artifacts/CompiledJvmArtifact/httpjvm/kotlin-output`.
