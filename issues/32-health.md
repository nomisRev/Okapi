# 32. Liveness and readiness

Offer ordinary typed routes that applications mount explicitly. The application's own
`health` endpoint must continue working. Liveness says the process can respond.
Readiness says the instance can serve traffic and can include named dependency checks.

[Application setup](30-server-app.md) supplies a supervised `server` for explicitly
sampled checks such as `check.sampledIn(server, every = 5.seconds)`. Keep on-demand
checks available. Bound each check, propagate cancellation and omit sensitive
diagnostics from the response. A database outage can make the service unready
while liveness still succeeds.

This issue owns how probes learn about startup and drain. Setup returning routes
precedes binding. It cannot certify readiness. The host exposes no public
`ServerLifecycle` or `markReady`. Keep that integration decision open here.

Test an admin listener while a second listener is binding. Expect readiness 503
until both are bound, then 200 with healthy dependencies. Cover slow checks,
recovery and a check that finishes during drain. While a request finishes,
readiness returns 503 and liveness stays up. Confirm both paths are absent unless
mounted and a custom `/health` continues to work.
