# Event-controlled test prototype

See [the follow-up audit](AUDIT.md) for reproduced failures in existing tests and their repairs.

Isolated branch: `prototype/event-controlled-tests`, based on `84ec398`.
No changes to the main checkout are needed. This is a pilot, not a bulk migration.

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

## Pilot cases

* Upload failure: release failure only after entering the response callback.
* Graceful shutdown: hold the response, observe the listener's `channelInactive`, then release it.
  The existing server bootstrap hook provides that observation without a source change.
* HTTP/2 reservation: hold the caller immediately before the first reservation, close its channel,
  observe `channelInactive` after the engine's handler, then release the caller. Exercise h2c and TLS.
  A prototype-only `BeforeReservation` context element introduces one internal seam in `Client.kt`.
  The test requires the exact reservation-rejection message as well as `ConnectionFailed`.

The reservation pilot deliberately closes an established client channel. It guarantees the closure-before-reservation
branch, but does not replace coverage of certificate rejection or every ordering exercised by `Late`.
The original tests and `Late` are retained for comparison. No claim is made that every existing flaky test is fixed.
The shared engine contract's cross-process `Progress` extension point is unchanged.

## Reproduce

```sh
tack test test-coordination ScenarioTest
EVENT_TEST_REPEATS=100 tack test http-netty EventControlledTest -n 5
./kotlin test -m test-coordination
python3 experiments/event-controlled-tests/negative-controls.py
./kotlin test >build/test.log 2>&1
```

`EVENT_TEST_REPEATS` defaults to 10. A repetition covers h2c reservation, TLS reservation,
streaming failure, and shutdown: four independently created scenarios. Iteration-dependent `yield`
calls perturb the schedule without being the synchronization mechanism.
Negative controls restore their source files in `finally` and require an executed test failure,
not a compilation failure. Run them with no other build running in the worktree.

## Validation on 2026-12-30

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
