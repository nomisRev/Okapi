# Keep the exchange scope and skip finished work

The [frame experiment](frames.md) measured the cost of replacing `withContext(exchange)`. Here we
keep that call intact and change the work around it. The two patches are independent. Both use the
same [client](../../http/src/Client.kt), including its entry cancellation check, job, dispatcher,
context composition and thread element installation. Neither patch uses JVM internals.

See the [worktree verification](#worktree-verification-on-2026-12-28) for a repeat with only the cleanup change.

## Skip cleanup only when every collector has finished

[finished.patch](finished.patch) changes the existing `tryLock` branch in `Exchange.end`.
After marking the exchange over, the client can return if there are no streams or if every saved
collection job has completed.

```kotlin
val finished = opened.isEmpty() || opened.all { it.collecting?.isCompleted == true }
```

* The mutex protects the decision and the writes in `own`. Setting `over` under the lock prevents
  any later collector from starting. A late registration still discards its stream.
* A missing job means an unread stream. A cancelling job may still be unwinding. In either case,
  or on lock contention, the original `withContext(NonCancellable)` path still takes a snapshot,
  cancels and joins outstanding collectors and discards unread bodies.
* The check uses completion of the collection's `coroutineScope`, including children and cleanup.
  A completed job cannot return to running. No user code needs to run for such a job in `ending`.
  Skipping that internal boundary does mean fewer thread element update and restore callbacks.
* A response from a retry can leave earlier streams open. Check **every** registered stream. The
  scan adds work under the lock for long retry chains, especially if only the last stream is unread.
* Pending uploads are independent. The client still awaits them on success and cancels them on
  failure. A completed stream still expires at the end of its block.

## Reduce work on whole responses

[inline.patch](inline.patch) tests a group of changes. It inlines the private exchange helper into
the public entry points so the request and whole-response lambdas can be compiled into the block.
It moves suspension for stream ownership and upload waiting into separate slow paths. It also skips
the second `Response.copy` and `whole(Long.MAX_VALUE)` for empty and byte bodies. Those bodies are
already whole. The first copy handed to readers remains. The public signatures are unchanged.

This group can duplicate generated code. It reduces allocations but the plain yielding byte case
slowed down in these runs. The group measurement cannot attribute a win or regression to any single
edit. Keep it separate from the cleanup change.

## Measurements

Kotlin 2.5.0, kotlinx.coroutines 1.11.0, OpenTelemetry Kotlin extension 1.68.0, JDK 25.0.5,
macOS arm64, assertions on and coroutine debug off. Entries are **ns/op / allocated B/op**.
Ranges span the medians of separate JVM runs. Each uses one warmup round and seven measured
rounds. Allocations use the process-wide counter. These are small comparisons with fixed case
order within a JVM. Differences in code generation and JVM warmup can affect both columns.

[The in-memory harness](src/Comparison.kt) publishes results to a volatile field. Bytes are
`Content("ok")`. Yielding bytes pause in the handler. Streams emit a single chunk, optionally
yielding before it. The block case returns the byte response directly. Discard returns the
status without touching the stream. OTel installs a real context element on the caller, without
an agent or exporter.

### Inlining alone and in combination with the cleanup change

Two JVMs per variant. `fast` applies only `inline.patch`. `done` applies both patches.
The second half reverses the order of the first three runs.

| In-memory operation | Stock | Inline | Both |
|---|---:|---:|---:|
| Bytes | 191–200 / 1120 | 182–187 / 912 | 184–188 / 912 |
| Bytes yielding | 222–249 / 1200 | 265–273 / 992 | 275–293 / 992 |
| Block | 148–167 / 1032–1096 | 140–143 / 1016 | 152–161 / 1016 |
| Read | 594–612 / 2912–2984 | 586–599 / 2760 | 414–416 / 2128 |
| Read yielding | 675–720 / 3032 | 669–688 / 2776 | 504–526 / 2144 |
| Discard | 823–910 / 2768 | 827–837 / 2608–2624 | 806–832 / 2544 |
| OTel bytes | 205–213 / 1304 | 181–195 / 1000 | 190–204 / 1000 |
| OTel bytes yielding | 409–445 / 1536 | 380–389 / 1232 | 391–399 / 1232 |
| OTel block | 197–206 / 1168 | 193–237 / 1040 | 204–211 / 1040 |
| OTel read | 709–750 / 3080 | 668–706 / 2824 | 500–511 / 2120 |
| OTel read yielding | 942–1031 / 3280 | 909–947 / 3024 | 754–755 / 2320 |
| OTel discard | 972–1059 / 2904 | 997–1039 / 2744–2760 | 1011–1019 / 2744 |

The plain byte allocations of 912 and 992 B/op match the earlier shared-job experiment.
The timings differ. Compare against the controls in the same experiment.

### Cleanup alone

Another two JVMs per variant in reverse order on the second pass. This isolates `finished.patch`
against a fresh control. All four completed-read cases used less time and allocated less in both
runs. For OTel, avoiding the redundant cleanup saved **704 B per read** with or without a yield.
Bytes, blocks and discard are controls. Their timing varied even without a change to the work.

| In-memory operation | Stock | Cleanup only |
|---|---:|---:|
| Bytes | 186–225 / 1120 | 180–276 / 1120 |
| Bytes yielding | 215–240 / 1200 | 221–285 / 1200 |
| Block | 143–149 / 1032–1096 | 137–165 / 1096 |
| Read | 535–570 / 2792–2912 | 369–430 / 2280 |
| Read yielding | 664–670 / 2976–3032 | 497–586 / 2400 |
| Discard | 820–822 / 2728–2768 | 733–989 / 2768 |
| OTel bytes | 200–210 / 1304 | 193–302 / 1304 |
| OTel bytes yielding | 403–411 / 1536 | 381–558 / 1536 |
| OTel block | 198–202 / 1168 | 185–225 / 1168 |
| OTel read | 723–724 / 3080 | 504–528 / 2376 |
| OTel read yielding | 966–976 / 3280 | 763–780 / 2576 |
| OTel discard | 1010–1012 / 2904–2960 | 920–937 / 2904 |

### Netty loopback

[The loopback harness](src/main.kt) calls a real server sequentially with 20,000 calls per
round and no tracing element. The two rows describe the **server** response. The
[Netty client](../../http-netty/src/Client.kt) can coalesce a small body into a whole response
when all the bytes arrive together. A server stream therefore does not guarantee a guarded stream
on every client call. Process allocations include the server and event loops.

| Server response | Stock | Cleanup only |
|---|---:|---:|
| Bytes | 36365–46077 / 7174–7266 | 36512–36724 / 7180–7267 |
| Stream | 49446–51069 / 10763–10833 | 37301–49743 / 10186–10450 |

The stream row allocated less in both comparisons. Timing ranges overlap and the byte control
varied widely. Two runs per variant do not establish an end-to-end latency win.

## Checks and limits

All four JVM builds passed the 22 existing client tests and 28 experiment tests with coroutine
debugging disabled. The two builds with `finished.patch` also passed the experiment suite with
debugging enabled. [ExchangePathsTest](test/ExchangePathsTest.kt) verifies that a read queues
exactly one task when the stream yields and none when it completes inline. It checks the trace
during collection, immediately after leaving the trace scope and outside the queue. It also checks
a forgotten earlier retry, stream expiry and waiting for an upload after a complete read.

[ExchangeTest](test/ExchangeTest.kt) still covers child lifetime, self-cancellation and trace
restoration. [ClientTest](../../http/test/ClientTest.kt) covers unread, late and escaped streams,
cancellation and upload failure. These tests cover specific schedules. The patches ran in JVM
scratch builds only. The repository test run exercises the unmodified production code.

## Reproduce

From the repository root, [prepare-paths.sh](prepare-paths.sh) creates four isolated trees from
`b2d41d8` under `build/`, copies the experiment and applies the two changes independently and
together. The working client stays untouched. The Netty runs need loopback sockets.

```sh
set -e
work=$(sh experiments/coroutines/prepare-paths.sh)
for variant in stock fast cleanup done; do
    (cd "$work/$variant"
     JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test coroutines -p jvm
     JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=off tack test http ClientTest -p jvm)
done
for variant in cleanup done; do
    (cd "$work/$variant" && JAVA_TOOL_OPTIONS=-Dkotlinx.coroutines.debug=on tack test coroutines -p jvm)
done
for variant in fast stock done done stock fast cleanup stock stock cleanup; do
    echo "$variant"
    (cd "$work/$variant" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- exchange paths)
done
for variant in stock cleanup cleanup stock; do
    echo "$variant"
    (cd "$work/$variant" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls)
done
```

## Worktree verification on 2026-12-28

The `experiment/exchange-cleanup` worktree applies only [finished.patch](finished.patch)
to the client at `19db6a5`. The control was an archive of that commit. Both used the same
[measurement harness](src/main.kt) and [in-memory cases](src/Comparison.kt) as above.
The added [client test](../../http/test/ClientTest.kt) holds a cancelled collector in a
suspending `finally` block. The call must wait for release. Testing `!isActive` would
incorrectly treat that collector as finished.

Four fresh JVMs per version for `exchange paths`, two per version for `bench calls`.
Each cell gives the range of JVM medians in **ns/op / B/op**. Each JVM warmed up for one
round and measured seven. The OpenTelemetry element was active only for the OTel rows.

| Case | Control | Cleanup only |
|---|---:|---:|
| Bytes | 180–191 / 1120 | 179–189 / 1120 |
| Bytes yielding | 208–232 / 1200 | 212–277 / 1200 |
| Block | 133–144 / 1032–1096 | 135–137 / 1032–1096 |
| Read | 514–628 / 2792–2928 | 368–377 / 2280 |
| Read yielding | 634–683 / 2976–3032 | 479–485 / 2400 |
| Discard | 778–843 / 2728–2784 | 717–795 / 2768 |
| OTel bytes | 197–205 / 1304 | 187–194 / 1304 |
| OTel bytes yielding | 402–422 / 1536 | 380–384 / 1536 |
| OTel block | 185–201 / 1168 | 181–187 / 1168 |
| OTel read | 689–717 / 3080 | 489–497 / 2376 |
| OTel read yielding | 930–978 / 3280 | 741–759 / 2576 |
| OTel discard | 983–1014 / 2920–2960 | 901–998 / 2904 |
| Netty bytes | 39257–42533 / 7124–7268 | 34677–36855 / 7235–7292 |
| Netty stream | 48317–61079 / 10319–11272 | 47665–49416 / 10495–10660 |

Comparing the medians across the four JVMs, fully read streams took 20–35% less time in
memory. Both traced reads saved 704 B/op in every run. The ordinary byte call allocated
the same in both builds. The Netty stream ranges overlap for both time and allocation.
Even the Netty byte control moved substantially, so these runs cannot establish an
end-to-end improvement.

To repeat this comparison, start at the root of the worktree containing the cleanup change.
The first loop runs the in-memory cases. The second runs the loopback benchmark.

```sh
set -e
mkdir -p build
base=$(mktemp -d build/control.XXXXXX)
git archive 19db6a5 | tar -x -C "$base"
for tree in "$base" . . "$base" . "$base" "$base" .; do
    echo "$tree"
    (cd "$tree" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- exchange paths)
done
for tree in "$base" . . "$base"; do
    echo "$tree"
    (cd "$tree" && ./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls)
done
```
