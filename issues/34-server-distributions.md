# 34. A server in one dependency

Offer a Netty distribution and a Node distribution. Start with a working example of each.
Both should assemble the same independently usable components.

Build on the [managed application](30-server-app.md). For example, a distribution
with no application settings can resolve its port and run a fixed service.

```kotlin
val app = serve { [health.server { "up" }] }
fun main() = app.run(netty(port = Port(8080)))
```

Use the same application with `node(port = Port(8080))` on Node. Keep process
signals, supervision and resource order in the application host.
Combine the listener and application descriptions before acquiring resources. Load once.
Try `PORT` with 8080 as the launcher default. Keep the engine's free-port option intact.
Make arguments, environment and optional local documents replaceable and document precedence.
Leave bootstrap, TLS and tuning to the platform's own APIs.

Compose [configuration](28-kmp-config.md), [inspection](29-config-commands.md),
[shutdown](30-server-app.md) and [logs](31-request-logging.md). Print a startup summary
without values from the application. Provide [health](32-health.md), [metrics](33-metrics.md)
and [OpenAPI](4-openapi.md) as explicit routes. Keep [Workers](22-http-cloudflare.md) separate.

Run a packaged server and client against each other, fail startup with two bad settings,
verify no port was opened, then exercise shutdown during a request. Demonstrate the same
handler using the lower-level engine functions with an in-memory client in tests.
