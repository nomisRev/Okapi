# 32. Liveness and readiness

Offer ordinary typed routes that applications mount explicitly. The application's own
`health` endpoint must continue working. Liveness says the process can respond.
Readiness says the instance can serve traffic and can include named dependency checks.

Readiness starts false, becomes true after acquisition and turns false before draining
in [serverApp](30-server-app.md). Bound each dependency check, propagate cancellation
and omit sensitive diagnostics from the public response. A database outage can make the
service unready without failing liveness.

Test startup, a slow check, recovery and shutdown with an in-flight request. Confirm both
paths are absent unless installed. Decide whether checks run on demand or on an explicitly
scoped schedule before adding a background worker.
