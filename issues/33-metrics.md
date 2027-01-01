# 33. HTTP metrics

Provide a common observer for request counts, duration and active exchanges.
An exporter or a scrape endpoint is an explicit application dependency.
Keep the default labels bounded using method, route template, status and outcome.
A miss gets one fixed label. Never use raw paths, query strings, user IDs or request IDs.

Use the same exchange lifetime as [request logging](31-request-logging.md).
One streaming response is active until it finishes or the peer leaves. A handler that
throws and a stream that fails after headers each count once. Preserve cancellation.

Test overlapping requests with a fake clock and a recording sink. Compare in-memory
handlers and the engines. Measure overhead with observation disabled and enabled.
Leave the backend and exporter selection independent of the HTTP core.

[Application setup](30-server-app.md) provides a replaceable Meter with recording
disabled by default. Supplying a meter alone installs no automatic HTTP measurements.
Keep those measurements and the SDK integration here.
