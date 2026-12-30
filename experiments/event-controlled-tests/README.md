# Event-controlled test prototype

See [the first audit](AUDIT.md) for the initial reproduced failures and
[the 38-site follow-up](DELAY-AUDIT.md) for the complete delay inventory, further fixes, and remaining risks.

Isolated branch: `prototype/event-controlled-tests`, based on `84ec398`.
The branch has no production-library source changes relative to its base. The DSL is a
test-support module, used only through test dependencies. The follow-up selectively migrates ordering
assumptions while retaining and documenting actual real-time integration stimuli.

## Integration scope

The integration into main includes the test DSL, test-only lifecycle synchronization, the
flaky-test fixes, and their audit/replay evidence. Clock abstractions and Netty virtual-time
changes remain postponed. No production reservation instrumentation is included.
The audits below preserve the history and validation of the isolated prototype.

The full unfiltered `./kotlin test` passed (exit 0) on the clean merge of main `f5d4507`
and prototype `7a49e45`. Log: `/private/tmp/typed-http-event-merge/build/event-controlled-merge-test.log`.
Unrelated changes in the main working tree were excluded from this validation.

## API

`scenario` borrows the caller's dispatcher and clock and owns its child coroutines.
`event(name)` remembers one signal and broadcasts it to current and future waiters.
`gate(name)` announces arrival and suspends the worker until the controller releases it.
Both use named events; scenario timeout reports which were signalled and which remain pending.
Cancellation propagates. A duplicate signal remains a failure even if a callback catches its exception.
Unused events, early release and duplicate arrival/release are errors.

```kotlin
scenario {
    val responseStarted = event("response block entered")
    val upload = launch {
        sendFirstChunk()
        responseStarted.await()
        failUpload()
    }
    receiveResponse { responseStarted.signal() }
    upload.join()
}
```

This is illustrative code. Executable uses live in `http-netty/test/EventControlledTest.kt`.
All registered events are mandatory in this first version. Names and this strictness are choices to review.
No global registry, custom scheduler, detached scope, blocking latch, polling loop or sleep is used.
An enclosing timeout bounds cooperative suspension; it cannot interrupt arbitrary blocking foreign code.
Calls arriving after scenario completion are outside its lifecycle and must be prevented by fixture cleanup.

## Before and after: response before remaining upload

The TLS echo test used to approximate overlap with:

```kotlin
val body = Content(flow { emit(first); delay(300.milliseconds); emit(rest) })
```

It now orders the two phases by a fact the test can observe:

```kotlin
scenario {
    val read = event("response head received")
    val body = Content(flow { emit(first); read.await(); emit(rest) })
    val size = http.exchange(Request(POST, ["echo"], body = body)) { response ->
        read.signal()
        response.body.toByteString().size
    }
    assertEquals(first.size + rest.size, size)
}
```

This is an excerpt from `FullDuplexTest`; `first`, `rest`, and the TLS fixture surround it.
The producer cannot send the remainder before the response callback enters, however slowly
that callback is scheduled. A scenario timeout reports a missing event rather than guessing
when the other actor probably finished. `HeldDispatcher` adds a JVM test fixture for callbacks
that cannot suspend: it queues coroutine continuations while Netty's own threads stay free.

## Pilot cases

* Upload failure: release failure only after entering the response callback.
* Graceful shutdown: hold the response, observe the listener's `channelInactive`, then release it.
  The existing server bootstrap hook provides that observation without a source change.
The reservation hook and the pilot that depended on it have been removed. The current suite does
not claim to force closure immediately before the internal reservation. No substitute production
instrumentation was introduced. The three repaired existing tests need no such hook.
The certificate-rejection tests remain. The follow-up replaces `Late` with a test-owned dispatch queue
released by observed lifecycle events. No claim is made that every existing flaky test is fixed.
The shared engine contract's cross-process `Progress` extension point is unchanged.

## Reproduce

```sh
tack test test-coordination ScenarioTest
EVENT_TEST_REPEATS=100 tack test http-netty EventControlledTest -n 5
./kotlin test -m test-coordination
python3 experiments/event-controlled-tests/negative-controls.py
./kotlin test >build/test.log 2>&1
```

`EVENT_TEST_REPEATS` defaults to 10. A repetition covers streaming failure and shutdown:
two independently created scenarios. Iteration-dependent `yield` calls perturb the schedule without being the synchronization mechanism.
The remaining negative control changes only the upload test fixture, restores it in `finally`,
and requires an executed test failure, not a compilation failure. Run them with no other build running in the worktree.

## Historical validation before removing the reservation pilot

These counts describe the earlier prototype, including the now-removed reservation pilot.
The reservation and server-source mutations listed below are no longer in the replay script.
Current validation is recorded below.

* Initial pilot: seven DSL tests and three engine tests passed.
* Five runs with `EVENT_TEST_REPEATS=100`: 2,000 engine scenarios, no failures.
* One run with 100 repetitions and `--jvm-args='-XX:ActiveProcessorCount=1 -Dkotlinx.coroutines.debug=off'`:
  another 400 engine scenarios, no failures.
* Final nine DSL tests passed on JVM, macOS Arm64 and Wasm JS. These cover broadcast,
  late observers, cancellation, child failure and cleanup, timeout diagnostics, duplicate signals,
  duplicate gate arrival/release, unused events and real-dispatcher callbacks.
* Three negative controls each executed one test and failed for the intended reason:
  * Closed reservation guard removed: failure moved to opening a stream; expected reservation rejection was missing.
  * Upload event wait removed: `Event never signalled: response block entered`.
  * Grace skipped by cancelling exchanges before closing the listener: connection ended before response began.
* Every negative control was restored. The server source has no diff.

Logs are in `build/tb/http-netty.{1,2,3,4,5}.log`, `build/event-single-cpu.log`,
`build/coordination-platforms.log`, and `build/event-controls/`. These are generated, not committed.
The repeat totals count scenario executions, not distinct schedules or a statistical proof of no flakiness.
The established happens-before relationships remove the elapsed-time assumptions in these pilot cases.
Real sockets, certificates and toolchain infrastructure can still fail independently.

IDE CLI diagnostics could not import the Toolchain project (`noBuildSystemFound`). Compilation and
executed tests provide validation instead. Support dump:
`/Users/simonvergauwen/Library/Application Support/idecli/support-dumps/idecli-support-20261230-084718.zip`.

The required unfiltered `./kotlin test` was attempted. It exited 1 because Apple simulator cleanup failed:
`xcrun simctl shutdown A8753AC8-95A0-4854-B4EA-D00D5A1CEDD6`, exit 149 (signal 21).
No failed test cases were reported in that log. This is not recorded as an all-platform pass.
The simulator was not altered manually. Full log: `build/test.log`.

The full repository rerun on the prototype's platforms passed:
`./kotlin test -p jvm -p macosArm64 -p wasmJs` exited 0.
Log: `build/test-prototype-platforms.log`.


## Validation after removing production instrumentation (before the 38-site follow-up)

* `git diff --exit-code 84ec398 -- http-netty/src` passed: Netty library source matches the branch base.
* The only source addition outside test directories is `test-coordination/src/Scenario.kt`,
  a test-support module referenced by `http-netty` through `test-dependencies` only.
* No `BeforeReservation` references remain in `http-netty`.
* The remaining upload negative control executed one test and detected the missing event wait.
* The required full `./kotlin test` exited **0**. Log: `build/test-only-full.log`.
* The three repaired existing tests, DSL tests, and two test-only engine pilots remain.
* All replay scripts now edit test fixtures only; none edits library source.

IDE CLI still cannot import this Toolchain project. Latest support archive:
`/Users/simonvergauwen/Library/Application Support/idecli/support-dumps/idecli-support-20261230-094357.zip`.
