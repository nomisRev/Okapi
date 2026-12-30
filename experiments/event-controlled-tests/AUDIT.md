# Timing audit and reproduced failures

This records the first audit. See [the 38-site follow-up](DELAY-AUDIT.md) for subsequent changes
and the current classification of the remaining timing sites.

Work stays on `prototype/event-controlled-tests`. Main checkout and main branch are not edited.
The original prototype added a reservation hook, which has now been removed along with its pilot
test. The branch has no production-library source changes relative to its base. The DSL and all
three repaired existing tests remain. Replay scripts now change only test fixtures.
`http-netty/test/DelayedStart.kt` is a test-only dispatcher used by the reproduction scripts.

## What the evidence establishes

The original tests passed in the previous full suite. Changing only fixture scheduling produced:

| Original test | Adversarial schedule | Observed result | Repair |
|---|---|---|---|
| `Http2Test.a connection that ends cancels a handler whose upload waits unread` | First handler dispatch waits 750 ms; Netty event loop stays free | Test's 300 ms sleep expires before handler entry. Closing cancels the queued coroutine; its user `finally` never runs. Test fails at its 3 s wait. | Observe handler entry before closing and cancellation afterward. |
| `NettyServerTest.a request that waits behind one answered while the server stops is not taken` | Controller resumes 700 ms late after first handler entry | Both responses arrive, including `<2>`, before shutdown; original assertions fail. | Keep first response waiting for listener closure; explicitly observe second request sent before starting shutdown. |
| `EarlyAnswerTest.a stream of the request that fails after the whole answer fails the call` | Server reply waits 2 s | Original exception assertion passes before either reply is written. An added observation assertion fails. This is a coverage gap, not an observed flaky failure. | Read the entire response inside `exchange`, signal an event, then fail the upload. |

The first two are controlled reproductions of valid slow scheduling, not naturally occurring
failure-rate measurements. The artificial delays are in the reproduction fixtures only, not the fixes.
They do not change Netty or the client algorithm. The repaired versions passed the same schedules.
The third replay passed after the repair with its response-observation assertion intact.

The earlier three mutation controls deliberately broke production/fixture behavior to check sensitivity
of the new pilot tests. Those controls alone did **not** prove original-test flakiness.

## Reproduce before and after

Run in the isolated worktree, with no concurrent build/edit in it:

```sh
python3 experiments/event-controlled-tests/scheduling-proofs.py before
python3 experiments/event-controlled-tests/scheduling-proofs.py after
python3 experiments/event-controlled-tests/coverage-proof.py before
python3 experiments/event-controlled-tests/coverage-proof.py after
```

`before` reads the original test from commit `39a2832`; `after` uses the working test.
Each script restores current files in `finally`. An executed test failure is required for the
before checks; compilation failure is not accepted. Logs: `build/scheduling-proofs/`.
The historical files temporarily replace current tests only within these explicitly requested replays.

## Inventory and limits

The main suite has 42 delay/sleep source sites in eight files at the audited base. Four sites are
removed by these repairs. The scan also included yields and scheduler advancement: 68 matching
lines in the main suite. The three existing test files changed here match the corresponding
files on main at audit time, before these fixes. This is an audit of scheduling assumptions,
not a claim to enumerate every possible source of flakiness (ports, external services, randomness, etc.).

| File | Original delay/sleep sites | Assessment |
|---|---:|---|
| `http-netty/test/NettyServerTest.kt` | 7 | Two sites fixed with reproduced failure. Other shutdown and overlap arrangements remain timing risks without reproduced failures in this audit. |
| `http-netty/test/Http2Test.kt` | 8 | One site fixed with reproduced failure. Cleanup and reset waits are candidates; idle-timeout and flow-control tests also deliberately exercise real time. |
| `http-netty/test/EarlyAnswerTest.kt` | 6 | One site fixed with demonstrated false pass. Response segmentation and close timing remain candidates; linger/progress tests deliberately pace reads. |
| `http-netty/test/FullDuplexTest.kt` | 2 | Upload pacing does not prove overlap. Candidate for explicit response observation; endless-producer pacing is not itself a completion assertion. |
| `http-netty/test/ClientClosedTest.kt` | 1 | `Late` biases scheduling across four methods. No spontaneous failure reproduced. The reservation pilot has been removed; no deterministic replacement for this coverage is claimed. |
| `http-netty/test/DescriptorsTest.kt` | 3 | External-process retry/backoff plus a settling sleep. Requires process-level observability before claiming a deterministic replacement. |
| `http-netty/test/NettyConfigurationTest.kt` | 8 | Real flush/idle/linger timing is under test. Replacing these waits with events would change the behavior tested. Tight timing margins remain a possible infrastructure risk. |
| `http-engine-tests/src/EngineContract.kt` | 7 | Cleanup, overlap and after-response failure are candidates; producer pacing and backpressure observation also use time. Shared contracts require preserving cross-process `Progress` and testing all engines before migration. |

Repeated `yield()` in `AccessTokensTest` is a fragile scheduler-step assumption, but runs under the
single-threaded test scheduler; it is not evidence of a wall-clock flake. Seeded yields in race tests
intentionally explore interleavings. `runCurrent()` in virtual-time tests is deliberate scheduler control.
Ten further sites occur in five experimental test files in the main checkout, including uncommitted
experiments. They were inventoried but not modified or claimed fixed on this isolated baseline.

## Reviewing the DSL

An event is a one-shot fact: `signal()` is non-suspending and `await()` suspends. A gate combines
arrival and explicit permission to continue: `pause()`, `awaitArrival()`, `release()`.
All registered events are mandatory. Duplicate signals/releases are errors even if a callback catches
the thrown assertion. A scenario borrows the caller's dispatcher/clock and owns child coroutines.
Real engine scenarios use a real dispatcher; their timeout is a failure bound, not synchronization.

The reservation hook and the pilot that depended on it have been removed at review. Existing
library source is unchanged relative to the branch base. The DSL is used through test dependencies;
the repaired tests synchronize through their handlers and existing Netty lifecycle callbacks.
The remaining negative control and historical scheduling replays edit test files only.

IDE static diagnostics remain unavailable (`noBuildSystemFound`). Compilation and executed tests
are the checks used here. Diagnostic archive:
`/Users/simonvergauwen/Library/Application Support/idecli/support-dumps/idecli-support-20261230-092513.zip`.

## Repetition results

Each affected suite selection ran ten times after the repairs:

* `tack test http-netty Http2Test -n 10`: 147 tests per run, 0 failures (includes matching HTTP/2 contract suites).
* `tack test http-netty NettyServerTest -n 10`: 23 tests per run, 0 failures.
* `tack test http-netty EarlyAnswerTest -n 10`: 10 tests per run, 0 failures.

That is 1,800 executed test cases. The scripts' `after` runs additionally passed under the exact
scheduling perturbations used for their `before` failures. This establishes repaired ordering for
these cases, not a measured zero flake probability for the entire codebase.

Final validation: the required unfiltered `./kotlin test` exited **0** with the repaired files restored.
Log: `build/audit-full-test.log`. The earlier simulator cleanup error did not recur in this run.
No merge or push was performed.


After removal of the production reservation hook and dependent pilot, the full `./kotlin test`
passed again (exit 0; `build/test-only-full.log`). All three repairs remain. Library source matches
`84ec398`; replay scripts edit test fixtures only.
