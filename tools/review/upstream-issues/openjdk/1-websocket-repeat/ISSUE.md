# A WebSocket upgrade GET can repeat an application proof

On Temurin 25.0.5+8, run `java Probe.java` in this directory. The loopback
server reads a complete opening request and closes without sending a response.
The default client opens a second connection and repeats the header. There is
one call to `buildAsync`, with no redirect or authentication challenge.

```text
Attempt 1 GET /chat HTTP/1.1
DPoP: one-use-placeholder
Attempt 2 GET /chat HTTP/1.1
DPoP: one-use-placeholder
```

The placeholder stands for a single-use DPoP proof. A resource server can
have recorded the first proof before losing the response. A repeat with the
same proof ID can then fail replay detection
([RFC 9449 §11.1](https://www.rfc-editor.org/rfc/rfc9449.html#section-11.1)).

OpenJDK's [opening handshake](https://github.com/openjdk/jdk25u/blob/master/src/java.net.http/share/classes/jdk/internal/net/http/websocket/OpeningHandshake.java#L127)
uses HTTP/1.1 GET. [MultiExchange](https://github.com/openjdk/jdk25u/blob/master/src/java.net.http/share/classes/jdk/internal/net/http/MultiExchange.java#L500)
can retry on a connection that expired. This is a request for a per-client or
per-handshake way to disable automatic replay, or to regenerate application
headers before each attempt. A JVM-wide retry setting affects unrelated clients.
