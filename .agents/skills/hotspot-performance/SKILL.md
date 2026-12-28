---
name: hotspot-performance
description: Investigate HotSpot performance for Kotlin and JVM code. Use for benchmarks, allocation profiling, Kotlin inline and suspend code, JIT compilation, handler polymorphism, deoptimization, warm-up effects or conflicting timing and allocation results.
---

# Measure and diagnose HotSpot changes

Start with one falsifiable claim. State which workload, call site and metric should change,
which observable behavior must stay fixed, and what result would reject the edit. Keep a
correct baseline and vary one thing per build before testing combinations.

## Establish a comparison

1. Record revision and local diff, compiler and JDK builds, JVM flags, CPU, OS, heap, GC,
   concurrency and competing load. Check the actual fork's `java -version`. In typed-http
   `./kotlin run` enables assertions. Set `-Dkotlinx.coroutines.debug=off` for both timing arms
   to avoid measuring thread renames. Run correctness tests in both debug modes.
2. Keep the driver, receiver mix, benchmark callback, consumption and payloads identical.
   Return or consume real results. Verify byte counts, status and cancellation outside timing.
   Prebuild inputs only when production reuses them. Keep setup and agent startup out of
   steady timing. Use JMH for isolated JVM operations or the project's existing harness.
3. Separate startup, a workload transition and steady operation. Save batches on both sides
   of a transition. Warm all relevant paths for steady tests. Double the warm-up and inspect
   late batches before concluding. Keep a sustained mixed workload as a separate case.
4. Use multiple fresh JVMs per arm. Alternate AB and BA or rotate all permutations. Pair
   by scheduled fork, within the same campaign and workload. Report medians, ranges,
   paired deltas, wins and ties. Preserve raw rows. A fork is the unit of replication.
5. Collect wall time, thread CPU and allocated B/op. Label the measured threads. A worker
   hop can move work outside a caller counter. Investigate wall/CPU divergence, GC and
   host load. Repeat on a quiet machine. Check loopback latency, throughput and tail
   behavior separately before making network claims.

Start a local probe from the typed-http root. See the [experiment guide](../../../experiments/coroutines/README.md)
for workloads and the [boundary checks](../kotlin-coroutine-boundaries/SKILL.md) for safety.

```sh
java -version
./kotlin run -m coroutines --jvm-args="-Dkotlinx.coroutines.debug=off" -- bench calls
```

## Inspect inlined Kotlin code

Kotlin `inline` expands source into callers at compile time. HotSpot later chooses which
bytecode calls to inline at each compiled site. Fewer generated objects can accompany a
larger state machine, a missed inline and slower execution. Inspect the consumer, generated
`invokeSuspend` methods and actual compilation decisions. Follow the
[bytecode and JIT walkthrough](references/kotlin-inlining.md) for flags, handler switches,
middleware controls and worked examples.

## Attribute allocations in a separate process

- Start with a normal JFR recording. Use weighted `jdk.ObjectAllocationSample` stacks to
  locate likely sites. A sample count cannot give an exact per-call object count.
- For a small deterministic case, warm first. In a separate JVM with `-XX:-UseTLAB`,
  enable `jdk.ObjectAllocationOutsideTLAB` with stack traces only around a bounded loop.
  Count events and sum allocation sizes by class and first project frame. Check for event
  loss and reconcile with allocated-byte counters for the same threads and interval.
  The worktree used 512 calls. Inspect `git show 4474d2f:experiments/coroutines/AllocationSites.java`.
- Recheck under normal TLABs and normal compilation. Disabling buffers and profiling can
  change which objects materialize. Keep profiler, compilation logs and coroutine agents
  out of timing forks. Avoid adding savings across independent diagnostic runs.
- Separate common path, exception path and true suspension. On a typed GET the baseline
  diagnostic attributed 280 of 1408 B to context and child job, 248 B to exchange bookkeeping
  and 208 B to request encoding. Precomputing default `Accept` saved 72 B in timed medians.
  Preserve explicit case-insensitive overrides. Test literal versus captured paths, custom
  `Unit` writers and caller-bound `Raise` before reusing a reader. See
  `git show 4474d2f:experiments/coroutines/typed.md`.

## Check paired results

Use [paired.py](scripts/paired.py) with Python 3 and one row per arm and scheduled pair.
It accepts `client` or `build`, `fork` or `pair` and metrics `wall_ns`, `cpu_ns` and `bytes`.
All other columns identify a workload. Supply a file or pipe a historical CSV from Git.

```sh
tool=.agents/skills/hotspot-performance/scripts/paired.py
git show 4474d2f:experiments/coroutines/guards.csv | python3 "$tool" - base checked --case repeat
git show 4474d2f:experiments/coroutines/mutex.csv | python3 "$tool" - eager compact --campaign long --case typed
```

Read each arm as median[min,max]. `paired_delta` is the median of candidate minus baseline
within pairs. A negative difference counts as a win. Missing or duplicate partners invalidate
the comparison. Filter distinct campaigns explicitly. The tool cannot detect pairs missing
from both arms or establish statistical significance. Report negative results and conflicting
metrics along with wins.
