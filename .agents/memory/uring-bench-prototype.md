---
name: uring-bench-prototype
description: ~/Developer/uring-bench (2026-12-20) - our own KMP io_uring core vs Kronos, Netty and Kotlin/Wasm, with benchmark results
metadata:
  type: project
---

`~/Developer/uring-bench` (own git repo, 2026-12-20) benchmarks HTTP servers for typed-http on Linux, in Docker on
the Mac: `uring` (our KMP core on raw io_uring: one syscall + native loads/stores per platform, a
CoroutineDispatcher + Delay that is the ring's loop, HTTP/1.1 heads parsed in place), Kronos on Native and on the
JVM (Panama), Netty epoll and io_uring, Kotlin/Wasm on WASI p1 sockets. Results: `results/20261220T194059Z/summary.md`.

Findings: the JVM through FFM was the fastest runtime for io_uring (JIT beats Kotlin/Native); Native won only startup
and idle memory. Our core matched Kronos on the JVM, lagged on Native. Netty's io_uring transport is ~25% over its
epoll; owning the stack is ~1.4x over Netty keep-alive and ~5x pipelined. Wasm/WASI is no server runtime today:
one thread, wasmtime 47+ drops p1 sockets, and Kotlin/Wasm cannot build a wasi:sockets component.

Simon asked for the core to be "a KMP core module separately on top of io_uring", optimised to the typed-http
stack, because Kronos is a toy project. Codex reworked `uring/` the same evening (aa4acb8: connection coroutine,
inlined serveHttp, shutdown); my re-run showed it faster, not slower: pipelined x16 JVM ~15.7M -> 17.4M, Native 5.4M ->
9.0M. Simon then had the JNI/Java 17 backend removed: the JVM floor is Java 22 (FFM final), not 25 (827e45c).

Simon wants `stop(gracePeriod, timeout)` there because an engine needs graceful shutdown (798960c). A Fable review
followed on 2026-12-21 and he had all of its findings fixed (de4c63c, 6215bb9). Detached coroutines are cancelled once
the ring stops; a serial fallback that keeps them alive was proposed and dropped.
Measured the same day, not fixed and still to discuss with him: in `http-netty` a coroutine detached onto the event loop
that yields for ever hangs the server's stop, and one in `delay` is never resumed, so its `finally` never runs.
The Docker Mac host is noisy (load 10-15 with agents running): repeat a run whose rounds spread before trusting it. Related: [[earlier-typed-http-attempts]], [[typed-http-decisions]].

`uring-example/` (2026-12-21) is a server with SuspendApp 2.4.0 as its edge, and `scripts/check-example.sh` its 37
scenarios on Native and the JVM. What an edge has to add to SuspendApp, and what it found: a failed server must end the
app; on Native each signal after the first blocks one more thread, the GC's too, until the shutdown hangs (an upstream
bug, not reported); an `install` runs on after the signal, so check for cancellation before a server opens; what a
release fails with after a signal is swallowed. The clone in `~/Developer/arrow` was older than 2.4.0: read the
published sources.
