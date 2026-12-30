# Deep audit of the remaining 38 delay sites

Baseline: `baee9ed`, after the first three repairs and removal of the production reservation hook.
This inventory counts **source sites, not tests or proven flakes**. A helper can serve several tests.
Work is isolated on `prototype/event-controlled-tests`; no library instrumentation is added.

## Result

25 of the 38 delay/sleep sites are removed. Thirteen remain: eleven exercise real timers or
provide a bounded backpressure observation, and two pace predicate-based retries. Removing a
sleep is not itself proof of a flake or a repair.
The rows below distinguish those cases. Earlier controlled failures are documented in `AUDIT.md`.

The shared test module (`http-engine-tests/src`) is test support, despite its `src` directory.
Its overridable `Progress` transport is retained so peers can synchronize across processes.
The new Netty arrangements use `scenario` events, existing pipeline/bootstrap callbacks, and a
small test-owned dispatch queue. No callback blocks a Netty event-loop thread.

## All 38 sites

Locations below refer to `baee9ed`, so they remain stable after edits.

| # | File and original line | Purpose and finding | Change / remaining limit |
|---:|---|---|---|
| 1 | NettyServerTest:93 | 40 ms per request biases pipelined handler execution. The server executes them serially. | `yield()` offers a scheduling point; wire-order assertions prove order. No elapsed-time synchronization needed. |
| 2 | NettyServerTest:247 | 300 ms hopes the listener closes before the response is produced. | Handler awaits the listener's `channelInactive` event. |
| 3 | NettyServerTest:278 | 200 ms hopes the first upload bytes reached the server before shutdown. | Inbound pipeline observes the first `HttpContent` before shutdown starts. |
| 4 | NettyServerTest:280 | 300 ms hopes the remaining upload bytes follow shutdown. | Producer awaits listener closure before emitting the remainder. |
| 5 | NettyServerTest:357 | 300 ms hopes cancelling the starter begins shutdown before the response. | Handler awaits listener closure, with existing grace assertions preserved. |
| 6 | Http2Test:306 | 200 ms hopes exchange cleanup caught up with the response. | Join captured exchange jobs, then enqueue and await a task on each owning event loop. Job completion alone is insufficient: `onLoop` queues cleanup without awaiting it. |
| 7 | Http2Test:522 | Handler waits 1 s, longer than the 400 ms idle limit. | Retained: deliberate proof that application work is not socket idleness. Longer scheduling delays do not invalidate this particular lower-bound arrangement. |
| 8 | Http2Test:531 | Reader moves every 200 ms, below a 400 ms idle limit. | Retained, CI-sensitive: a scheduler pause can cross the idle limit. Events cannot guarantee a maximum scheduling gap. |
| 9 | Http2Test:572 | 300 ms hopes the unread connection's kernel buffer fills before a second stream is sent. | Remove the guessed saturation wait and the assumption that a short second response cannot complete. Observe closure of the unread connection and termination of its unfinished producer instead. A first `channelWritabilityChanged` notification was prototyped and rejected as insufficient evidence of saturation. |
| 10 | Http2Test:574 | 2 s hopes the connection has timed out. | Await parent channel `channelInactive` and producer termination before draining buffered frames. Assert the endless response did not end normally. |
| 11 | Http2Test:586 | 200 ms hopes the handler entered before RESET. | Handler signals entry before RESET is sent. |
| 12 | Http2Test:588 | 200 ms hopes RESET cancelled the handler before the next request. | Await the handler's cancellation `finally`, then send the next stream and inspect frames. |
| 13 | EarlyAnswerTest:73 | 60 ms gaps make a progressing upload last longer than its 300 ms linger timeout. | Retained, CI-sensitive: useful real-timer integration coverage, but a long producer pause can legitimately trigger linger. |
| 14 | EarlyAnswerTest:129 | Raw peer sleeps 200 ms to split the response. | Peer awaits actual entry to the client's response callback before writing the remainder. The blocking wait is confined to the fixture's dedicated socket thread and bounded. |
| 15 | EarlyAnswerTest:135 | Upload adds 200 ms after a pre-existing full-response acknowledgement. | Removed: `heard.await()` already orders the remaining upload after the complete response. |
| 16 | EarlyAnswerTest:192 | Peer sleeps 30 ms between reads of a large write. | Retained, CI-sensitive: exercises write progress versus linger; pacing is the stimulus, not a completion signal. |
| 17 | EarlyAnswerTest:203 | Peer waits 200 ms between answering and closing. | Close immediately after the answer. Client must preserve the answer even with an immediate close; there is no required wait. |
| 18 | FullDuplexTest:45 | 300 ms hopes the TLS response starts while uploading. | Upload awaits the response-head event before sending its remainder. |
| 19 | FullDuplexTest:55 | Endless upload emits every 5 ms while waiting to be cancelled. | Emit one chunk and `awaitCancellation()`. Observe start and cancellation; traffic pacing is irrelevant. |
| 20 | ClientClosedTest:29 | Shared `Late` dispatcher sleeps 50 ms on every dispatch, hoping network progress wins. | Replace with `HeldDispatcher`. TLS activation is deferred until the request suspends; caller continuations are released only after `channelInactive`. Reuse and early-response tests release after response receipt. This does **not** claim control immediately before an internal HTTP/2 reservation. |
| 21 | DescriptorsTest:65 | Retry failed connection attempts every 20 ms while exhausting descriptors. | Retained backoff: observed EMFILE log is the condition, with a monotonic deadline. A successful sleep is never treated as readiness. |
| 22 | DescriptorsTest:67 | Extra 500 ms after EMFILE was already observed. | Removed: release sockets immediately after the condition is observed. |
| 23 | DescriptorsTest:69 | Fifteen attempts with 500 ms pauses to detect recovery. | Retain backoff; replace attempt count with a monotonic deadline. A successful HTTP answer is the condition. |
| 24 | NettyConfigurationTest:184 | `talk` sends header/body fragments with controlled gaps. | Retained: timer stimulus used by several tests. A pause exceeding idleTimeout can change the intended headers-vs-idle branch. Timing starts before connecting; tight completion-time upper bounds were removed. |
| 25 | NettyConfigurationTest:263 | Slow handler waits 1 s against a 300 ms idle limit. | Retained: application inactivity must not become socket inactivity. Oversleeping preserves this stimulus. |
| 26 | NettyConfigurationTest:265 | Handler abandons reading and waits 1 s before answering. | Retained: tests idle state after application-side read timeout. The 50 ms `withTimeoutOrNull` is also real-time stimulus, not an ordering barrier. |
| 27 | NettyConfigurationTest:266 | Quiet response producer waits 1 s between chunks. | Retained: distinguishes application-side quiet from a stalled reader. Oversleeping preserves the intended condition. |
| 28 | NettyConfigurationTest:274 | Upload sleeps 5 s so the handler abandons its read first. | `awaitCancellation()` makes absence of further upload data explicit; no guessed duration. |
| 29 | NettyConfigurationTest:275 | Upload progresses every 100 ms against a 300 ms idle timeout. | Retained, CI-sensitive: this real progress test has a maximum allowed scheduler gap. |
| 30 | NettyConfigurationTest:307 | Reader waits 1.5 s, hoping the server already closed it. | Await that connection's `channelInactive`, then drain buffered data. |
| 31 | NettyConfigurationTest:310 | Reader progresses every 60 ms against a 400 ms idle timeout. | Retained, CI-sensitive: scheduler stalls can turn a progressing reader into an idle reader. |
| 32 | EngineContract:461 | SSE producer runs every 10 ms until its reader leaves. | Emit one event then `awaitCancellation()`; await existing cross-process cancellation progress. |
| 33 | EngineContract:491 | Observe producer count after withholding reads for 500 ms. | Retained **bounded negative observation**. A pass cannot prove permanent backpressure: a slow producer can hide a missing bound. A portable quiescence/transport-stall observation is needed; a “producer entered” event alone is insufficient. |
| 34 | EngineContract:613 | 200 ms hopes exchange cleanup completed before reading an escaped request body. | Capture and join the exchange job, with `Dispatchers.Unconfined` for this non-suspending handler. Netty starts it on the event loop and resumes writes there, so `onLoop` cleanup runs inline before the job ends; Fetch also marks the request over before completion. This preserves the open server lifetime. The separate HTTP/2 case covers Default dispatch plus an event-loop fence. |
| 35 | EngineContract:711 | 10 ms gaps hope the client sees three separate chunks before cancelling. | Emit once and suspend forever; stop reading after the first data and await cancellation through `Progress`. Exact raw chunk counts are not part of this cancellation property. This also preserves adapters that implement only one cross-process progress channel. |
| 36 | EngineContract:964 | 20 ms in each of 40 handlers biases overlap. | `yield()` offers a scheduling point. The client already launches requests concurrently and `awaitAll` verifies all answers; exact simultaneous handler entry was never required. |
| 37 | EngineContract:1089 | 300 ms hopes the first upload segment reached the server. | Server reading acknowledges through `Progress`; producer then emits the remainder. Works with half-duplex clients too, because it does not wait for their response callback. |
| 38 | EngineContract:1119 | Shared broken-upload helper delays 200 ms to choose before/after response failure. | Before-response path needs no pause. After-response path waits for response callback entry. JDK and non-duplex OkHttp fixtures explicitly exclude this unsupported after-response phase, alongside their existing full-duplex exclusion; before-response failure still runs. |

## Evidence and limits

`duplex-probe.py` temporarily reinstates the original after-response method with an observation
assertion. It also runs a gated version. On the JDK-backed `NettyHttp2Test`, the old exception
assertion passes without observing a response; the gate exposes that unreachable phase. Netty's
own client reaches it. This is a demonstrated false pass, not an observed random CI failure.
The script restores both files in `finally` and requires an executed test, not a compiler failure.

`cleanup-proof.py before` delays completion of a write promise by 750 ms after its bytes
are delivered, through the fixture pipeline only. The old 200 ms wait fails with an escaped
body still readable. `cleanup-proof.py after` passes under the identical write-promise delay.
The dispatcher choice is part of the arrangement: joining a Default-dispatched job alone
would still race queued cleanup.

`connection-proof.py before` postpones the first HTTP/2 handler by 750 ms: the short second
response legitimately completes before the socket fills, and the old assertion fails. The
`after` arrangement waits for connection closure and producer termination. **Coverage choice
to review:** this is a connection-idleness test now; it no longer claims the second stream
was queued behind a saturated socket. The old assertion had no ordering guarantee.

`remaining-risks.py` demonstrates a deliberately **unfixed** real-timer failure: postponing
the reader by 800 ms crosses its 400 ms idle timeout and the frame reader ends in EOF. These
are controlled models of valid slow scheduling, not natural CI failure-rate measurements.

The first audit's three replay scripts remain applicable. Its two controlled flaky failures and
one false pass are separate from this 38-site follow-up. Neither a static race argument nor a
hundred passing repeats is reported as an empirical failure rate.

`HeldDispatcherTest` checks queued start and cancellation of a queued continuation. The controller
releases the queue in `finally`; timeout/cancellation must not strand child cleanup. Lifecycle events
are one-shot and non-blocking. Resource scopes close their foreign producers before scenario verification.

## What the DSL can and cannot promise

An event records a fact; a gate permits the next phase. The chosen observation must be **after** the
operation it describes. For example, “response on the client” does not mean “server cleanup done”,
and “channel unwritable” does not mean “kernel buffer permanently full”. Named events improve failure
diagnostics, but names alone cannot establish those implications.

Real-time timer tests still have finite socket/scenario watchdogs. They must not be called scheduling-
independent. A fully deterministic idle/linger test needs a fixture that owns both the transport and
its clock. Advancing `runTest` time does not advance Netty's event loops or `System.nanoTime` deadlines.
A separate embedded-transport timer suite is the next design to investigate; merely increasing sleeps,
adding retries, or hiding them inside a DSL is not a fix. No production clock or reservation hooks
were introduced here.

Row 33 still needs a stronger backpressure oracle. The progress/idle rows remain integration
risks under an arbitrarily stalled CI runner, with their mechanisms and margins recorded individually above.

## Validation

- Final unfiltered `./kotlin test` passed (exit **0**) with every repaired file restored.
  Log: `build/deep-delay-full.log`. This validates the final tree, including the later shared
  cleanup and connection-test changes. No merge or push was performed.

- Initial engine-suite run: Netty 426, Java 137, OkHttp 211 tests passed. The combined
  command selected an unavailable Fetch JS test task; an explicit Wasm run passed all 67 Fetch tests.
- `ClientClosedTest` and `FullDuplexTest`: ten runs each, zero failures (50 test-method executions).
  Both `HeldDispatcherTest` cases passed, including cancellation while a continuation is queued.
- `duplex-probe.py`: Netty reaches the response callback; JDK HTTP/2 fails both observation
  and gated probes as expected. All four executions were checked, and fixtures restored.
- `cleanup-proof.py before/after`: one executed failure, then one pass with the identical
  750 ms write-completion delay.
- `connection-proof.py before/after`: one executed failure, then one pass with the identical
  750 ms first-handler delay. The coverage change is explained above.
- Both cases in `scheduling-proofs.py after` and `coverage-proof.py after` still pass.
- The retained slow-reader test fails under `remaining-risks.py` as expected. This is
  deliberately reported as an unresolved real-time integration risk, not hidden by retries.
- Production source diff against `84ec398` is empty for HTTP, Netty, Fetch, Java and OkHttp.
  Main checkout stays on `main`; all edits are in `/private/tmp/typed-http-event-tests`.

IDE diagnostics cannot import this Kotlin Toolchain build (`noBuildSystemFound`). Compilation
and executed suites provide validation. Support archive for JetBrains:
`/Users/simonvergauwen/Library/Application Support/idecli/support-dumps/idecli-support-20261230-112026.zip`.
