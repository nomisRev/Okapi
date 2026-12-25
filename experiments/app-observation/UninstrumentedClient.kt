package observation

import http.HttpClient

// Only for the --common baseline, where http has no telemetry hooks.
suspend fun HttpClient.test(check: Check) = context(this) { check() }
