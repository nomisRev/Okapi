---
name: amper-run-ea-coroutines-debug
description: `./kotlin run` (Amper) starts the JVM with -ea, which turns on kotlinx.coroutines debug mode and inflates coroutine benchmarks ~6x
metadata:
  type: project
---
`./kotlin run` passes `-ea`, so kotlinx.coroutines runs in debug mode: every `withContext`/`launch` renames the thread (~700 ns each). Found on 2026-12-19 in the coroutine experiment (`experiments/coroutines`, module name `coroutines`): the in-memory client measured 1388 ns with debug mode on and 227 ns with it off.

**Why:** perf numbers taken under `kotlin run` or tests are dominated by `Thread.setName`, not by the library.
**How to apply:** for any timing, pass `--jvm-args="-Dkotlinx.coroutines.debug=off"` (or `-da`). coroutree's agent attaches through `--jvm-args="-javaagent:…=trace.file=…,include=http;experiment"`; see [[coroutree-with-amper]].
