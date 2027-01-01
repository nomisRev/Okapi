# 31. Structured request logs and request IDs

Ship a middleware and a small adapter to the launcher. Applications can supply a sink or
disable access logs. Give each exchange an ID which the handler and error reporter can read.
Decide explicitly which upstream IDs are trusted and whether to echo one in a response.

Emit method, route template when known, status, elapsed time and completion outcome.
Exclude raw query strings, credentials, request and response bodies and configuration values.
An unhandled exception gets one report with the request ID. Never send its details to the peer.

Pin the boundary between returning headers and finishing a stream against the
[engine contract](../docs/engines.md). Test completion, a cancelled client, a failure after
headers, a route miss and simultaneous requests. Verify a marker secret never reaches the sink.
Share the completion signal with [metrics](33-metrics.md).

[Application setup](30-server-app.md) provides a replaceable Tracer with recording
disabled by default. Keep request identity and exchange completion scoped to a
request. A worker launched with `server.launch` can outlive that request.
