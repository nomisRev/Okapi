# Standards

What a behaviour of the library follows, and where it does it. The code cites the same section next to the behaviour,
so `RFC 9110, 15.5.1` finds both. A behaviour that departs from a standard on purpose says so under "Departures".

A new behaviour that a standard decides gets its citation in the code and a row here, in the same commit.

For URLs, origins and headers, compare the [Web Platform Tests](../http/test/WptTest.kt)
and [RFC examples](../http/test/RfcTextTest.kt) with [other JVM parsers](../http/test@jvm/OthersTest.kt)
and [bytes on the wire](../engines/http-engine-tests/src/BytesContract.kt).
[Issue 41](https://github.com/nomisRev/Okapi/issues/41) explains the test coverage.
Run `scripts/fuzz.sh` for generated inputs and `scripts/mutate.sh` to check which changes the tests detect.

## Messages (RFC 9110, RFC 9112)

| Behaviour | Standard | Where |
|---|---|---|
| An origin can decline an unsupported major version with 505. Netty serves the h1spec HTTP/9.9 request | RFC 9110, 6.2 | `scripts/test-interop.py` |
| A client can send the body after a bounded wait for 100 Continue | RFC 9110, 10.1.1 | `tools/verification/interop/matrix_test.go` |
| Response trailers are announced before the body, produced after it, and kept separate from initial headers; repeated and unannounced fields are retained | RFC 9110, 6.5 and 6.6.2 | `http/src/Trailers.kt`, `engines/http-engine-tests/src/TrailersContract.kt` |
| HTTP/1.1 trailers use chunked framing even for a known length; HTTP/2 trailers end the stream; HEAD and bodiless responses suppress producers | RFC 9112, 6.3 and 7.1.2; RFC 9113, 8.1 | `engines/http-netty/src/Server.kt`, `engines/http-netty/test/EarlyAnswerTest.kt`, `engines/http-netty/test/Http2ClientTest.kt`, `engines/http-engine-tests/src/TrailersContract.kt` |
| A response to HEAD ends at the headers even when GET has trailers | RFC 9112, 6.3 | `tools/verification/interop/src/Main.kt`, `tools/verification/interop/matrix_test.go` |
| A client offers `TE: trailers` with `Connection: TE` on HTTP/1.1 and without `Connection` on HTTP/2 | RFC 9110, 10.1.4; RFC 9113, 8.2.2 | `tools/verification/interop/matrix_test.go`, `tools/verification/interop/client.mjs` |
| A method is any token, and the registry is open | RFC 9110, 9.1 and 5.6.2 | `http/src/Method.kt` |
| Safe and idempotent methods; `QUERY` is safe | RFC 9110, 9.2.1 and 9.2.2; RFC 10008, 2 | `http/src/Method.kt` |
| A `HEAD` is answered by the route of `GET` | RFC 9110, 9.1 | `http/src/Readings.kt` |
| The WASI handler refuses a final 1xx and suppresses the body for `HEAD`, 204, 205 and 304 | RFC 9110, 9.3.2, 15.2, 15.3.5, 15.3.6 and 15.4.5 | `engines/http-wasi/src/WasiHandler.kt` |
| The WASI client watches for a response during upload and treats replies to `HEAD`, 204, 205 and 304 as bodiless | RFC 9112, 9.5 and RFC 9110, 9.3.2, 15.3.5, 15.3.6 and 15.4.5 | `engines/http-wasi/src/WasiClient.kt` |
| After an early response the WASI handler drains a bounded amount of the upload to reduce the risk of a reset | RFC 9112, 9.6 | `engines/http-wasi/src/WasiHandler.kt` |
| The WASI dispatcher waits for readiness and the HTTP adapter checks each write permit | `wasi:io/poll@0.2.9`, `poll` and `wasi:io/streams@0.2.9`, `output-stream.check-write` | `wasi/wasi-dispatcher/src/WasiLoop.kt` and `engines/http-wasi/src/Streams.kt` |
| A status is any number from 100 to 599 | RFC 9110, 15 | `http/src/Status.kt` |
| 1xx, 204 and 304 have no body | RFC 9110, 6.4.1 | `Status.bodiless` |
| A 304 says no `Content-Length`: it could say only the length of the 200 that it stands for | RFC 9110, 8.6 and 15.4.5 | B5 in `docs/engines.md`; `engines/http-netty/src/Server.kt`, `engines/http-fetch/src/Fetch.kt` |
| A case of 1xx, 204, 205 or 304 cannot be declared with a body | RFC 9110, 6.4.1 and 15.3.6 | `http/src/Output.kt` |
| 405 says the methods that the path has in `Allow` | RFC 9110, 15.5.6 | `http/src/Router.kt` |
| A header name compares without case | RFC 9110, 5.1 | `http/src/Headers.kt` |
| A CR, an LF or a NUL in a header is refused by the runtime of an engine, and never makes another header | RFC 9110, 5.5 | H4 in `docs/engines.md`; `EngineContract` |
| Header list constraints count nonempty members separated by commas outside quotes on read and write | RFC 9110, 5.6.1 | `members` in `http/src/Part.kt`, `http/test/ValidationTest.kt` |
| A request of HTTP/1.1 says its `Host` once | RFC 9112, 3.2 | `engines/http-netty/src/Server.kt` |
| A target sent with bytes past ASCII is read as UTF-8, and refused when it is not UTF-8: `caf\xC3\xA9` is `café`, as on Go and Deno. A target with `#` or `\` is refused: OkHttp, Netty and WHATWG cut at `#` and make `\` a `/`, Go and Node keep both, so a proxy and the handler could read two paths. `"{}\|^`` ` `` reach the handler as on Go, Netty and Node, though RFC 3986, 3.3, leaves them out of a path | RFC 9112, 3.2 and 3.2.1; RFC 3986, 3.3 (`pchar`) and 3.5 (a fragment is separated before a request); RFC 3987, 3.1 | `requestOrNull` in `http/src/Engine.kt`, `utf8` in `engines/http-netty/src/Server.kt`, `BytesContract`, `OthersTest` |
| A target in the absolute form (`GET http://host/x`) is read, and is the URL of the request: its scheme and its host are taken over those of the connection and of `Host` | RFC 9112, 3.2.2 and 3.3 | `requestOrNull` in `http/src/Engine.kt`; `engines/http-fetch/src/Servers.kt` |
| A response says when it was made in `Date`, unless the handler set one | RFC 9110, 6.6.1 | `DateHeader` in `engines/http-netty/src/Server.kt`; Node does it by itself |
| No `Content-Length` on a 1xx or a 204 | RFC 9110, 8.6 | `engines/http-netty/src/Server.kt` |
| A client goes on sending after a 2xx, and stops when the server answered and closed | RFC 9112, 9.5 | `answered` in `engines/http-netty/src/Client.kt` |
| A client of TLS checks the host name | RFC 9110, 4.3.4 | `engines/http-netty/src/Client.kt` |
| A request that does not come in time: 408, and the connection is closed | RFC 9110, 15.5.9 | `late` in `engines/http-netty/src/Server.kt`; Node does it by itself |
| A plain 1xx as a final response produces a 500 | RFC 9110, 15.2 | `answer` in `engines/http-netty/src/Server.kt` and `engines/http-fetch/src/Fetch.kt` |
| A 205 is sent without content, with `Content-Length: 0` | RFC 9110, 15.3.6 | `engines/http-netty/src/Server.kt`, `engines/http-fetch/src/Fetch.kt` |
| A kept connection of HTTP/1.0 is told `keep-alive` | RFC 9112, 9.3 and C.2.2 | `keepAlive` in `engines/http-netty/src/Server.kt` |
| No request is taken after a response that says `close`; a stopping server says it | RFC 9112, 9.6 and 9.3.2 | `engines/http-netty/src/Server.kt`, `engines/http-fetch/src/Servers.kt` |

## HTTP/2 (RFC 9113)

On the Netty server and client, and the Node server. What Netty or Node does by itself has no row. The tests are in `engines/http-netty/test/Http2Test.kt`, and h2spec runs in
`engines/http-netty/test/H2specTest.kt`, which lists the checks that fail and why.

| Behaviour | Standard | Where |
|---|---|---|
| Over TLS the version is agreed on with ALPN, `h2` before `http/1.1` | RFC 9113, 3.2; RFC 7301 | `BOTH_VERSIONS` in `engines/http-netty/src/Http2.kt` |
| Without TLS a connection is HTTP/2 when it begins with the preface; `Upgrade: h2c` is ignored | RFC 9113, 3.1, 3.3 and 3.4 | `KnownByPreface` in `engines/http-netty/src/Http2.kt` |
| After a whole response the rest of a request is not wanted: `RST_STREAM` with `NO_ERROR` | RFC 9113, 8.1 | `end` in `engines/http-netty/src/Server.kt` |
| It is sent when nothing of the request is on its way, because Netty does not ignore what comes after it | RFC 9113, 5.1 | `usedUp` in `engines/http-netty/src/Http2.kt` |
| A malformed request ends its stream with `PROTOCOL_ERROR`, and not its connection | RFC 9113, 8.1.1 | `exceptionCaught` in `engines/http-netty/src/Server.kt` |
| A request without `:method`, which Netty takes for trailers, ends its stream with `PROTOCOL_ERROR` | RFC 9113, 8.3.1 and 8.1.1 | `process` in `engines/http-netty/src/Server.kt` |
| A request without `:method`, `:scheme` or `:path` ends its stream with `PROTOCOL_ERROR`: Netty is told to check, as Ktor tells it | RFC 9113, 8.3.1 | `http2` in `engines/http-netty/src/Http2.kt` |
| A request that is refused is not reset with its 400: what it still sends is dropped, as above | RFC 9113, 5.1 | `refuse` in `engines/http-netty/src/Server.kt` |
| A stream that the client resets is not reset back | RFC 9113, 5.4.2 | `userEventTriggered` in `engines/http-netty/src/Server.kt` |
| The client offers `h2` and `http/1.1` with ALPN, and the server chooses | RFC 9113, 3.2; RFC 7301 | `connect` in `engines/http-netty/src/Client.kt` |
| The client opens no more streams at once than the server's `SETTINGS_MAX_CONCURRENT_STREAMS`, and 100 until it is said | RFC 9113, 5.1.2 and 6.5.2 | `Http2ClientConnection` in `engines/http-netty/src/Client.kt` |
| The client asks for no push | RFC 9113, 8.4 and 6.5.2 | `connect` in `engines/http-netty/src/Client.kt` |
| A `RST_STREAM` after a whole response ends the sending of the request, and the response stands | RFC 9113, 8.1 | `userEventTriggered` in `engines/http-netty/src/Client.kt` |
| After `GOAWAY` a connection takes no new request | RFC 9113, 6.8 | `Http2ClientConnection` in `engines/http-netty/src/Client.kt` |
| An unprocessed request (`REFUSED_STREAM` or beyond the last stream in `GOAWAY`) is retried once unless a streamed upload has already begun | RFC 9113, 8.7 | `exchange` in `engines/http-netty/src/Client.kt`, `engines/http-netty/test/Http2ClientTest.kt` |
| Exhausting one stream's window leaves other streams free to send. A reset releases its blocked writer | RFC 9113, 6.4 and 6.9 | `engines/http-netty/test/Http2Test.kt` |
| A server that stops sends `GOAWAY` with the last stream that it answers | RFC 9113, 6.8 | `closeWhenIdle` in `engines/http-netty/src/Http2.kt` |
| A stream that comes as the server stops is refused with `REFUSED_STREAM`, so the client can send it again | RFC 9113, 8.7 | `start` in `engines/http-netty/src/Server.kt` |
| Node: the pseudo-headers are not fields of the request, and a request has a body when its `HEADERS` do not end its stream | RFC 9113, 8.3 and 8.1 | `listen` in `engines/http-fetch/src/Servers.kt` |
| Node: a response that fails after its head resets its stream with `INTERNAL_ERROR`, and not with `NO_ERROR`, which would be a whole one | RFC 9113, 8.1 | `listen` in `engines/http-fetch/src/Servers.kt` |
| Node: a server that stops closes its sessions with `GOAWAY`, and their streams go on | RFC 9113, 6.8 | `stopListening` in `engines/http-fetch/src/Servers.kt` |

## Cross-origin requests (Fetch standard, the CORS protocol)

| Behaviour | Standard | Where |
|---|---|---|
| A preflight is an `OPTIONS` with `Origin` and `Access-Control-Request-Method`; any other `OPTIONS` goes to the routes | Fetch, 3.3.2 | `cors` in `http/src/Cors.kt` |
| A preflight is answered with an ok status (204), and refused with 403 and none of the headers | Fetch, 3.3.3 and 4.8 | `cors` in `http/src/Cors.kt` |
| `GET`, `HEAD` and `POST` need no allowed method; every other method, and every header beyond the CORS-safelisted ones, `Authorization` and a JSON `Content-Type` included, is listed by name | Fetch, 2.2.1, 2.2.2 and 4.8 | `cors` in `http/src/Cors.kt` |
| The origin is named as the request says it, never as `*`, so credentials can be allowed with it | Fetch, 3.3.5 | `cors` in `http/src/Cors.kt` |
| An answer that depends on `Origin` says `Vary: Origin`, on every response, those without `Origin` included | Fetch, "CORS protocol and HTTP caches"; RFC 9110, 12.5.5 | `varied` in `http/src/Cors.kt` |

## Cross-site requests (Fetch Metadata)

| Behaviour | Standard | Where |
|---|---|---|
| A request that is not safe goes through when `Sec-Fetch-Site` is `same-origin` or `none`, and is refused with 403 for any other value (a departure, below) | Fetch Metadata, 2.3; RFC 9110, 9.2.1; RFC 10008, 2 | `crossOriginProtection` in `http/src/CrossOrigin.kt` |
| Without `Sec-Fetch-Site`, one with no `Origin` or an `Origin` of the request's host and port goes through, and any other is refused with 403: Go's rule, as browsers since 2023 send `Sec-Fetch-Site` | Fetch, 3.2 (when `Origin` is sent) | `crossOriginProtection` in `http/src/CrossOrigin.kt` |
| An endpoint whose credential is a cookie applies these rules itself, with the origins that its security trusts: nothing is added for it | Fetch Metadata, 2.3 and 5; RFC 9110, 9.2.1 | `ApiKey.refusal` in `http/src/Security.kt` |

## Headers for browsers

| Behaviour | Standard | Where |
|---|---|---|
| `Strict-Transport-Security` is written to a request that came over TLS only, or behind a proxy that the application says ends it | RFC 6797, 6.1 and 7.2 | `securityHeaders` in `http/src/SecurityHeaders.kt` |
| `X-Content-Type-Options: nosniff` on every response | Fetch, "X-Content-Type-Options header" | the same |
| `X-Frame-Options` and `Content-Security-Policy: frame-ancestors` say the same of frames | RFC 7034, 2.1; CSP 3, 6.4.2 | the same |

## Paths and queries (RFC 3986)

| Behaviour | Standard | Where |
|---|---|---|
| Unreserved characters are written as they are, every other byte as `%XX` | RFC 3986, 2.3 | `http/src/Engine.kt` |
| An empty port, as in `Host: a.example:`, is the port of the scheme | RFC 3986, 3.2.3 and 6.2.3 | `originOrNull` in `http/src/Message.kt` |
| A host is an IPv6 address in brackets or a reg-name of unreserved characters, sub-delims and escapes, kept as WHATWG URL writes it: in small letters, escapes decoded, IPv6 as RFC 5952, 4, has it, and a port without leading zeros; a name not in ASCII, raw or escaped, is refused, where WHATWG applies IDNA: a browser sends its A-label, and the constructor's message says to write that | RFC 5890, 2.3.2.1; RFC 3986, 3.2.2 and 3.2.3; RFC 9110, 7.2; RFC 4291, 2.2; RFC 5952, 4; URL Standard, 3.5 and 3.6 | `canonicalHost` and `originOrNull` in `http/src/Message.kt`, `http/test/WptTest.kt`, `EngineTest`, `LawsTest` |
| A lone surrogate in a segment or a query is written as U+FFFD, and read as U+FFFD, the same on every platform | WHATWG URL, 4.4 (a scalar value string); RFC 3986, 2.5 | `escaped` and `unescaped` in `http/src/Engine.kt`, `http/test/LawsTest.kt`, `RfcTextTest` |
| The `fetch` client refuses the segments `.` and `..`: a URL removes them. Elsewhere they are segments | RFC 3986, 5.2.4 | `engines/http-fetch/src/Fetch.kt` |

## Media types and content negotiation

| Behaviour | Standard | Where |
|---|---|---|
| `type/subtype` and parameters; type, subtype, names and `charset` compare without case | RFC 9110, 8.3.1 | `http/src/MediaType.kt` |
| A quoted value holds no control character but a tab | RFC 9110, 5.6.4 | `http/src/MediaType.kt` |
| A parameter given twice is no media type | RFC 9110, 8.3.1 (no rule says which wins) | `http/src/MediaType.kt` |
| A body is in a media type, not a range: `image/*` is only for `Accept` | RFC 9110, 8.3 and 12.5.1 | `MediaType.declared` |
| A weight `q` is 0 to 1 with three decimals at most; a range with another is ignored | RFC 9110, 12.4.2 | `weight` in `http/src/Format.kt` |
| `text/javascript` is the name of JavaScript | RFC 9239 | `MediaType.Text.JavaScript` |
| A number in a path or a query is a JSON number | RFC 8259, 6 | `Scalar.double` in `http/src/Part.kt` |
| A UUID is written in lowercase, read in either case, and has its dashes | RFC 9562, 4 | `Scalar.uuid` in `http/src/Part.kt` |
| A body of 1xx, 204, 205 or 304 is refused by the checker when it is written | RFC 9110, 6.4.1 | `compiler/http-checker/src/BodilessChecks.kt` |

## Authentication

| Behaviour | Standard | Where |
|---|---|---|
| No credential: 401 with the challenge of the scheme | RFC 9110, 15.5.2 and 11.6.1 | `http/src/Security.kt` |
| A credential that cannot be read: 400 | RFC 9110, 15.5.1 | `http/src/Security.kt` |
| A bearer token is token68 | RFC 6750, 2.1 | `Bearer` in `http/src/Security.kt` |
| The WASI examples require an access token with `typ` of `at+jwt` or `application/at+jwt` and read `scope` as a space-separated string | RFC 9068, 4 and RFC 8693, 4.2 | `wasi/examples/wasi-http/src/Crypto.kt` and `wasi/tests/consumers/toolchain-crypto/app/src/Main.kt` |
| A bearer 400 says `error="invalid_request"`; a 401 without a credential says no error, and one for a token that is refused says `error="invalid_token"` | RFC 6750, 3 and 3.1 | `route` in `http/src/Security.kt` |
| A token of OAuth 2 without the scopes of an endpoint is answered with 403 and `error="insufficient_scope"` with those scopes: the route compares them, and no verification does | RFC 6750, 3.1 | `route` in `http/src/Security.kt` |
| A token whose login falls short of the step-up of an endpoint is answered with 401 and `error="insufficient_user_authentication"`, with `acr_values` in the order of preference and `max_age` in seconds; one of the classes is enough, compared as text | RFC 9470, 3 | `StepUp`, `stepUp` and `route` in `http/src/Security.kt` |
| A token without the time of its login does not pass a `maxAge`: the time it was issued changes with a refresh, and the time of the login does not | RFC 9068, 2.2.1; RFC 9470, 6.1 | `StepUp.metBy` in `http/src/Security.kt` |
| A browser session whose login falls short of a page is sent to the issuer with `acr_values` and `max_age`, and back to the page. The login is kept with the session, and the callback holds it to what the page asked as the page will, so a login that falls short ends there and not in a circle | RFC 9470, 4 and 5; OpenID Connect Core, 3.1.2.1 | `orLogin`, `start` and `callback` of `OAuthLogin` in `auth/http-oauth/src/Login.kt` |
| A client reads `acr_values` and `max_age` from that challenge: a `StepUpRequired`, whose values go into the next authorization request. The client that renews a token on a 401 leaves it alone | RFC 9470, 4 | `StepUp.asked` in `http/src/Security.kt`, `renewedOnce` in `auth/http-oauth/src/AccessTokens.kt` |
| Basic credentials are `user:password` in base64 and UTF-8, and the challenge says `charset="UTF-8"` | RFC 7617, 2 and 2.1 | `Basic` in `http/src/Security.kt` |

## Streams

| Behaviour | Standard | Where |
|---|---|---|
| A typed socket routes GET and extended CONNECT through the same authentication and preserves the negotiated method | RFC 6455, 4.2 and RFC 8441, 5 | `http/src/WebSocketEndpoint.kt`, `http/src/Readings.kt` |
| WebSocket proof preparation binds the selected GET or CONNECT method, HTTP target without query or fragment, and access token | RFC 9449, 4.2–3 and 7.1, RFC 6455, 4.1 and RFC 8441, 5 | `http/src/WebSocket.kt`, `http/src/WebSocketEndpoint.kt`, `auth/http-oauth/src/DPoP.kt` |
| Netty prepares headers after negotiation and waits for extended CONNECT support before signing an HTTP/2 WebSocket request | RFC 8441, 3–5 and RFC 9449, 4.2 | `engines/http-netty/src/Client.kt`, `engines/http-netty/src/WebSocketClient.kt` |
| Node and Deno sign GET or wait for the peer setting before signing CONNECT. They preserve repeated challenge fields and use success headers only after acceptance | RFC 6455, 4.1, RFC 8441, 3–5, RFC 9110, 5.2 and RFC 9449, 4.2 and 9 | `engines/http-fetch/src/RuntimeWebSocket.kt`, `engines/http-fetch/src/NodeWebSocketClient.kt` |
| OkHttp signs GET for the original URL, prevents automatic follow-ups and checks the selected protocol and compression parameters before accepting a nonce | RFC 6455, 4.1, RFC 7692, 7.1 and RFC 9449, 4.2 and 9 | `engines/http-okhttp/src/WebSocket.kt` |
| A refused WebSocket can retry once with a fresh proof for the resource server's nonce. A successful handshake can supply the next nonce | RFC 9449, 8.2 and 9, RFC 6455, 4.1 and RFC 8441, 5 | `http/src/WebSocket.kt`, `auth/http-oauth/src/DPoP.kt`, `engines/http-netty/src/WebSocketClient.kt` |
| The client checks a single nonce field and an exact error parameter on the DPoP challenge | RFC 9449, 8–9, RFC 6749, Appendix A and RFC 9110, 5.6.1, 5.6.4 and 11.2–3 | `auth/http-oauth/src/DPoPNonce.kt` |
| The WebSocket client refuses an unknown stored access token type | RFC 6749, 5.1 and 7.1 | `auth/http-oauth/src/AccessTokens.kt` |
| A WebSocket upgrade checks version, key and browser origin before switching protocols | RFC 6455, 4.2 and 10.2 | `http/src/WebSocket.kt` and `engines/http-netty/src/Server.kt` |
| A client checks the opening handshake before delivering messages. The transport masks frames from client to server | RFC 6455, 4.1 and 5.3 | `engines/http-netty/src/WebSocketClient.kt`, `engines/http-java/src/WebSocket.kt`, `engines/http-okhttp/src/WebSocket.kt`, `engines/http-fetch/src/RuntimeWebSocket.kt` |
| A client waits for the peer to enable extended CONNECT before sending the WebSocket protocol on an HTTP/2 stream | RFC 8441, 3–5 | `engines/http-netty/src/Client.kt`, `engines/http-netty/src/WebSocketClient.kt`, `engines/http-fetch/src/NodeWebSocketClient.kt` |
| Deno and Workers accept the upgrade with the runtime's socket after the handler approves the request | RFC 6455, 4.2 and 10.2 | `engines/http-fetch/src/Fetch.kt` and `engines/http-fetch/src/RuntimeWebSocket.kt` |
| Reassemble fragments, answer ping and close, validate text as UTF-8 | RFC 6455, 5.4–6, 7.1 and 8.1 | `engines/http-netty/src/WebSocket.kt` |
| The JDK client can combine replies to pending Pings. The last Pong echoes the last Ping payload | RFC 6455, 5.5.3 | `tools/verification/autobahn/check.py`, case 2.10 |
| Distinguish an empty Close from transport loss and preserve the first peer status and reason | RFC 6455, 7.1.5–6 and 7.4.1 | `http/src/SocketSession.kt`, `http/test/SocketLifetimeTest.kt`, `engines/http-engine-tests/src@webSockets/WebSocketContract.kt` |
| Coordinate simultaneous close frames so that each peer sends its close only once | RFC 6455, 7.1.1–2 | `engines/http-java/src/WebSocket.kt` and `engines/http-netty/src/WebSocket.kt` |
| A WebSocket over HTTP/2 uses extended CONNECT and a 200 on one stream. Only an explicit handshake opens the tunnel | RFC 8441, 3–5 and RFC 9110, 9.3.6 | `engines/http-netty/src/Http2.kt`, `engines/http-netty/src/WebSocketHttp2.kt`, `http/src/WebSocket.kt` |
| Node accepts an HTTP/1.1 upgrade or an HTTP/2 extended CONNECT and delegates framing to ws | RFC 6455, 4.2, 5.4–6 and 7.1, RFC 8441, 3–5 and RFC 9110, 9.3.6 | `engines/http-fetch/src/Servers.kt`, `engines/http-fetch/src/WebSocket.kt`, `engines/http-fetch/src/NodeTunnel.kt` and `engines/http-fetch/src/Fetch.kt` |
| Weights, explicit exclusions, wildcards, identity and `Vary` for response compression | RFC 9110, 12.4.2, 12.5.3 and 12.5.5 | `http/src/Compression.kt` |
| The `br` coding carries a Brotli stream | RFC 9110, 8.4 and RFC 7932, 9 | `compression/http-compression-brotli/src/Brotli.kt` |
| The `zstd` coding carries a Zstandard stream with a window of at most 8 MiB | RFC 8878, 7.2 and RFC 9659, 3 | `compression/http-compression-zstd/src/Zstd.kt` |
| Gzip changes representation bytes and invalidates a strong ETag | RFC 9110, 8.4.1.3 and 8.8.3.3 | `http/src/Gzip.kt`, `http/src/Compression.kt` |
| Precompressed files retain the media type, vary by encoding and weakly compare If-None-Match with the selected representation's ETag | RFC 9110, 8.4, 8.8.3.3, 12.5.3, 12.5.5, 13.1.2 and 15.4.5 | `http/src/StaticAssets.kt` |
| Static files serve GET and HEAD and check individual decoded path components | RFC 9110, 9.3.2, 15.5.6 and 17.3 | `http/src/StaticAssets.kt` and `http/src@jvm/StaticFiles.kt` |
| An event stream ends a line in CRLF, LF or CR | WHATWG HTML, 9.2.5 | `splitLines` in `http/src/Stream.kt` |
| An empty `data` line makes the event `""`; an event without `data` is dropped | WHATWG HTML, 9.2.6 | `readEvents` in `http/src/ServerSentEvent.kt` |
| Ignore a leading BOM, reset the event name on dispatch and keep the last ID and retry delay across blocks | WHATWG HTML, 9.2.5–6 | `readEvents` in `http/src/ServerSentEvent.kt` |

## Tokens (`kmp-jwt`)

| Behaviour | Standard | Where |
|---|---|---|
| A `crit` header is refused: no extension is understood | RFC 7515, 4.1.11 | `kmp-jwt/src/Jwt.kt` |
| `application/jwt` and `JWT` are the same `typ` | RFC 7515, 4.1.9 | `kmp-jwt/src/Jwt.kt` |
| A time is seconds and can have a fraction | RFC 7519, 2 | `kmp-jwt/src/Jwt.kt` |
| A token for another audience is refused | RFC 7519, 4.1.3; RFC 8725, 3.9 | `kmp-jwt/src/Jwt.kt` |
| A verifier that names a `type` refuses a token of another `typ`: `type = "at+jwt"` for an access token | RFC 9068, 4 | `type` of `Jwt.verifier` in `kmp-jwt/src/Jwt.kt` |
| A `kid` that the keys of an issuer do not have reads its document again | OpenID Connect Core, 10.1.1 | `Jwks` in `kmp-jwt/src/Jwks.kt` |
| The algorithms, and the least sizes of HMAC secrets and RSA keys | RFC 7518, 3.2 and 3.3; RFC 8037 | `kmp-jwt/src/Keys.kt` |
| The shared JWT parser accepts RSA keys up to 16384 bits | RFC 7518, 8.6 | `RSA_MAX_BITS` in `kmp-jwt/src/Keys.kt` |
| The WASI provider reads fixed-width P-256 JWK coordinates and raw ES256 signatures | RFC 7518, 6.2.1.2, 6.2.1.3 and 3.4 | `wasi/cryptography-provider-wasi/src/WasiCrypto.kt` |
| The WASI provider verifies RS256 with a public JWK, minimal unsigned `n` and `e`, a 2048–8192-bit modulus and a signature of the modulus length in octets | RFC 7518, 2, 3.3, 6.3.1 and 8.6, RFC 8017, 8.2.2 | `wasi/cryptography-provider-wasi/src/Rs256.kt` and `wasi/cryptography-provider-wasi/backend/src/lib.rs` |
| An HMAC is compared in constant time | RFC 7518, 3.2 | `sameBytes` in `kmp-jwt/src/Keys.kt` |
| An ECDSA signature has twice the bytes of a coordinate of its curve, and ES256 is P-256, ES384 is P-384 and ES512 is P-521 | RFC 7518, 3.4 | `Verifying.accepts` and `curves` in `kmp-jwt/src/Keys.kt` |
| A coordinate of an EC key has the full size of its curve | RFC 7518, 6.2.1.2 | `described` in `kmp-jwt/src/Keys.kt` |
| A part of a token, and a member of a JWK that is bytes, is base64url without padding and without any other character | RFC 7515, 2 and 5.2, step 2 | `base64` in `kmp-jwt/src/Keys.kt` |
| Of a name that a header or claims have twice, the last one is read | RFC 7515, 4 | The parser of kotlinx.serialization: `parser` in `kmp-jwt/src/Keys.kt` |
| A `kid` is a hint: a token without one is tried with every key of its algorithm, and so is a key without one | RFC 7515, 4.1.4 | `Key.signs` in `kmp-jwt/src/Keys.kt` |
| A key of a JWKS that is of no use is left out | RFC 7517, 5 | `kmp-jwt/src/Keys.kt` |
| The HTTP client accepts the registered JWK Set media type `application/jwk-set+json` and also accepts `application/json` | RFC 7517, 8.5.1 | `auth/http-jwt/src/Jwks.kt` and `wasi/tests/hosts/test.py` |
| A conditional GET or HEAD checks the selected representation before rendering. Tag preconditions take precedence over their dates | RFC 9110, 5.6.7, 8.8.3, 13.1–2, 15.4.5 and 15.5.13 | [Conditions](../http/src/Conditional.kt), [dates](../http/src/HttpDate.kt), [static files](../http/src/StaticAssets.kt) |
| A private GET cache selects a variant, updates metadata on a matching 304 and invalidates after successful writes | RFC 9110, 7.6.1, RFC 9111, 3.1–2, 4.1–4, 5.1 and 5.2 | [Client cache](../http/src/Cache.kt), [storage and limits](caching.md) |
| The age of a response includes transit and upstream residence. HTTP freshness can shorten the configured key lifetime | RFC 9110, 5.6.7, RFC 9111, 1.2.2, 4.2, 5.1–5.3 and 6 | `http/src/CacheMetadata.kt`, `auth/http-jwt/src/Jwks.kt`, [key reuse policy](caching.md#issuer-key-refresh) |
| A verifier names the algorithms that it takes, and a token of another is refused before a key is looked for | RFC 8725, 3.1 | `algorithms` of `Jwt.verifier` in `kmp-jwt/src/Jwt.kt` |
| A key is used with one algorithm: its `alg`, or what its curve says, and an RSA key without `alg` the one that is said for it, RS256 unless said | RFC 8725, 3.1 | `described` in `kmp-jwt/src/Keys.kt` |
| A header or claims that are not UTF-8 are refused, and not read with U+FFFD | RFC 7519, 7.2, steps 4 and 10; RFC 8725, 3.7 | `jsonText` in `kmp-jwt/src/Jwt.kt` |
| A header or claims that are not JSON by the grammar of RFC 8259 are refused, whatever the parser would read: a value without quotes, a control character in a string | RFC 7515, 10.12; RFC 7519, 7.2, steps 4 and 10 | `isJson` in `kmp-jwt/src/Json.kt` |

## OAuth 2 clients (`http-oauth`)

Getting a token. What an API does with one is under "Authentication" and "Tokens". The [OAuth guide](oauth.md) explains the choices the standards leave open.

| Behaviour | Standard | Where |
|---|---|---|
| The token request is a form, and its answer is JSON whose unknown members are ignored | RFC 6749, 3.2, 4.1.3, 4.4.2, 5.1 and 6 | `tokenEndpoint` in `auth/http-oauth/src/TokenEndpoint.kt`; `oauthJson` in `auth/http-oauth/src/Tokens.kt` |
| A refusal is a 400 or a 401 with `error`, and is raised as it was said | RFC 6749, 5.2 | `refusals` in `auth/http-oauth/src/TokenEndpoint.kt` |
| A client authenticates in `Basic`, with its id and its secret form-encoded first, or in the form; a client without a secret says its id in the form | RFC 6749, 2.3.1, 4.1.3 and appendix B | `ClientAuthentication` and `formEncoded` in `auth/http-oauth/src/OAuthClient.kt` |
| A token of another type than `Bearer` is not used; the type compares without case | RFC 6749, 7.1 and 5.1 | `token` in `auth/http-oauth/src/OAuthClient.kt` |
| A login asks for a code, with a new `state` for each | RFC 6749, 4.1.1 and 10.12 | `authorization` in `auth/http-oauth/src/OAuthClient.kt` |
| Every login has a code challenge, `S256`, of a verifier of 256 random bits | RFC 7636, 4.1, 4.2 and 7.1; RFC 9700, 2.1.1 | `authorization` and `challenge` in `auth/http-oauth/src/OAuthClient.kt` |
| Scalar and Swagger UI use S256 PKCE for the browser authorization code grant | RFC 9700, 2.1.1 and RFC 7636, 4.2 | `documentations/http-openapi/src/Documentation.kt`, `documentations/http-openapi/viewers/grant.mjs` |
| The query of the authorization endpoint is kept, and it has no fragment | RFC 6749, 3.1 | `authorization` in `auth/http-oauth/src/OAuthClient.kt` |
| A redirect with another `state` is refused before anything of it is believed, an error as well | RFC 6749, 10.12 and 4.1.2.1 | `exchange` in `auth/http-oauth/src/OAuthClient.kt` |
| A redirect that names another issuer is refused | RFC 9207, 2.4 | `exchange` in `auth/http-oauth/src/OAuthClient.kt` |
| The token request of a code says the `redirect_uri` of its login and the verifier | RFC 6749, 4.1.3; RFC 7636, 4.5 | `exchange` in `auth/http-oauth/src/OAuthClient.kt` |
| A redirect without `iss` is refused when the issuer's metadata says that it sends one | RFC 9207, 2.4 | `exchange` in `auth/http-oauth/src/OAuthClient.kt` |
| The metadata is read at `/.well-known/openid-configuration` after the issuer's path, then at `/.well-known/oauth-authorization-server` before it | OpenID Connect Discovery, 4.1; RFC 8414, 3.1 | `issuerMetadata` in `auth/http-oauth/src/Metadata.kt` |
| Metadata whose `issuer` is not the one asked for, character for character, is refused | RFC 8414, 3.3; OpenID Connect Discovery, 4.3 | `issuerMetadata` in `auth/http-oauth/src/Metadata.kt` |
| An issuer whose metadata names no `client_secret_basic` alternative takes `client_secret_basic` | RFC 8414, 2 | `IssuerMetadata` in `auth/http-oauth/src/Metadata.kt` |
| An issuer, a token endpoint and an authorization endpoint are URLs of `https` without a fragment, or of `http` on this machine | RFC 8414, 2; RFC 6749, 3.1 and 3.2 | `unsafe` in `auth/http-oauth/src/Metadata.kt` |
| A login is ended by the client and for the issuer that started it; a parameter of a login comes once, and a scope has no space | RFC 9700, 4.4; RFC 6749, 3.1 and 3.3 | `exchange` and `authorization` in `auth/http-oauth/src/OAuthClient.kt` |
| A request of new tokens that was sent is finished when its caller is cancelled, so a rotated refresh token is not lost | RFC 9700, 2.2.2 | `AccessTokens.token` in `auth/http-oauth/src/AccessTokens.kt` |
| A refresh token that the answer does not repeat is kept, and a new one replaces it | RFC 6749, 6; RFC 9700, 2.2.2 | `AccessTokens` in `auth/http-oauth/src/AccessTokens.kt` |
| A cookie's name is a token; its value, its path and its domain have no character that ends them; a `__Host-` cookie is `Secure`, of `/`, without `Domain`, and `SameSite=None` is `Secure`; a request's cookies lose only a space and a tab around them | RFC 6265, 4.1.1 and 5.2; draft-ietf-httpbis-rfc6265bis, 4.1.3 | `SetCookie` and `cookies` in `http/src/Cookies.kt` |
| A request's cookies are one list, whether they came in one header or in several; of a name that comes twice the first is read; a client writes them in one header | RFC 9113, 8.2.3; RFC 6265, 5.4 | `cookiePairs` in `http/src/Cookies.kt`; `Parameter.read` in `http/src/Part.kt`; `Headers.Builder.cookie` in `http/src/Headers.kt` |
| A cookie is a parameter `in: cookie`, and a security in one an API key `in: cookie` | OpenAPI 3.2, 4.12.1 and 4.27.1 | `isParameter` in `documentations/http-openapi/src/Parameters.kt`; `documentations/http-openapi/src/SecuritySchemes.kt` |
| A redirect of the token endpoint or of the metadata is refused and not followed: no client of this library follows one unless it was built to | RFC 6749, 3.2; RFC 8414, 3.1 | `token` in `auth/http-oauth/src/OAuthClient.kt`; `issuerMetadata` in `auth/http-oauth/src/Metadata.kt`; `okHttpClient` in `engines/http-okhttp/src/OkHttp.kt` |
| A response sets cookies with one `Set-Cookie` line each, and an attribute that is not known is ignored. A value that another server wrote with a space or a comma is read, and is not written | RFC 6265, 4.1 and 5.2 | `setCookies` and `setCookie` in `http/src/Cookies.kt` |
| A login that asks for `openid` has a nonce of 256 random bits | OpenID Connect Core, 3.1.2.1 and 15.5.2 | `authorization` in `auth/http-oauth/src/OAuthClient.kt` |
| An ID token is signed by a key of the provider, of this issuer, for this client, not expired, with `sub` and `iat`, with the `azp` of this client when it has one, and with the nonce of its login. One read without a nonce is the ID token of a refresh (12.2). An access token (`typ` `at+jwt`) and a logout token (`events`) are no ID token | OpenID Connect Core, 2 and 3.1.3.7 | `OAuthClient.idTokenClaims` in `auth/http-oauth/src/OAuthClient.kt` |
| A login with `openid` whose answer has no ID token is refused | OpenID Connect Core, 3.1.3.3 | `token` in `auth/http-oauth/src/OAuthClient.kt` |
| The ID token of a refresh is about the user of the login, when the caller says who that is. One that does not hold is left out, and the tokens of the refresh are given: the refresh token is spent. The caller is told why with `refused` | OpenID Connect Core, 12.2; RFC 6749, 6 | `OpenIdClient.signedIn` in `auth/http-oidc/src/OpenIdClient.kt`, `token` in `auth/http-oauth/src/OAuthClient.kt` |
| Logging out at the provider is a URL with `client_id`, and `id_token_hint`, `post_logout_redirect_uri` and `state` when they are given | OpenID Connect RP-Initiated Logout 1.0, 2 | `OpenIdClient.logoutUrl` in `auth/http-oidc/src/OpenIdClient.kt` |
| A client with a key authenticates with a signed token of itself, about itself, for the issuer, with an end and an id of its own | RFC 7523, 2.2 and 3; OpenID Connect Core, 9 | `assertion` in `auth/http-oauth/src/OAuthClient.kt` |
| A client with a secret can sign a token of itself with it, with HS256 by default, and then does not send the secret | OpenID Connect Core, 9; RFC 7523, 2.2 and 3; RFC 7518, 3.2 | `ClientAuthentication.SecretJwt` in `auth/http-oauth/src/OAuthClient.kt` |
| An ID token that has an `at_hash` is refused when that is not the left half of the hash of the access token, with the hash of the token's `alg` | OpenID Connect Core, 3.1.3.6 and 3.1.3.8 | `answered` in `auth/http-oauth/src/OAuthClient.kt` |
| A login says `prompt`, `max_age`, `acr_values`, `login_hint`, `id_token_hint`, `display` and `ui_locales` by name; a list has a space between its values, and the prompt `none` goes with no other | OpenID Connect Core, 3.1.2.1 | `OpenIdClient.authorization` in `auth/http-oidc/src/OpenIdClient.kt` |
| A login that asked for `max_age` is refused when its ID token has no `auth_time`, or one that is longer ago | OpenID Connect Core, 3.1.2.1 and 3.1.3.7 | `answered` in `auth/http-oauth/src/OAuthClient.kt` |
| A UserInfo answer of `application/jwt` is a token that the issuer signed for this client: its signature, `iss` and `aud` are checked, and it need not expire | OpenID Connect Core, 5.3.2 | `OpenIdClient.userInfo` in `auth/http-oidc/src/OpenIdClient.kt` |
| An encrypted token is five parts; its content key is decrypted with the reader's RSA key of 2048 bits or more, with RSA-OAEP or RSA-OAEP-256, and its content with AES GCM, or with AES CBC whose HMAC is compared first. `crit` is refused | RFC 7516, 5.2; RFC 7518, 4.3, 5.2.2 and 5.3 | `DecryptionKey.decrypt` and `opened` in `kmp-jwt/src/Jwe.kt` |
| A token that is not decrypted is refused without saying why | RFC 7516, 11.5 | `DecryptionKey.decrypt` in `kmp-jwt/src/Jwe.kt` |
| An ID token that is encrypted is decrypted and then checked as a signed one; a client with a key for it refuses one that is not encrypted | OpenID Connect Core, 3.1.3.7 (1) and 10.2 | `opened` in `auth/http-oauth/src/OAuthClient.kt` |
| A token is revoked with a form at the revocation endpoint, where the client authenticates as at the token endpoint; a 200 is the answer also for a token that is not known | RFC 7009, 2.1 and 2.2 | `OAuthClient.revoke` in `auth/http-oauth/src/OAuthClient.kt`; `revocations` in `auth/http-oauth/src/TokenEndpoint.kt` |
| A resource server asks the issuer about a token with a form at the introspection endpoint, as a client that authenticates; `active` is required and a boolean, and a token that is not `true` is not in use. One whose `exp` is over or whose `nbf` is not there yet is not in use either | RFC 7662, 2.1 and 2.2 | `OAuthClient.introspect` in `auth/http-oauth/src/OAuthClient.kt`; `Introspection` in `auth/http-oauth/src/Introspection.kt` |
| The metadata of an API is at `/.well-known/oauth-protected-resource`, between the host and the path of the name of the API; a document that names another resource than the one that was asked is refused | RFC 9728, 3.1 and 3.3 | `resourceMetadataUrl` in `http/src/Security.kt`; `protectedResource` in `auth/http-oauth/src/ProtectedResource.kt` |
| A 401 or a 403 of an API that is named says where that document is, `resource_metadata` in `WWW-Authenticate`, next to the error of a bearer token | RFC 9728, 5.1 | `OAuth2.protectedResource` and `route` in `http/src/Security.kt` |
| A login is pushed to an issuer whose metadata has the endpoint: the request goes there as a form, with the client authenticating as at the token endpoint and without a `request_uri` of its own; a 201 answers a `request_uri`, and the URL of the login has only that and `client_id` | RFC 9126, 2.1, 2.2 and 4 | `authorization` in `auth/http-oauth/src/OAuthClient.kt`; `pushedAuthorizations` in `auth/http-oauth/src/TokenEndpoint.kt` |
| An issuer that says `require_pushed_authorization_requests` is refused by a client that pushes none, when its metadata is read | RFC 9126, 5 | `read` in `auth/http-oauth/src/OAuthClient.kt`; `PushedRequests` |
| The APIs that a token is for are said with a `resource` each, an absolute URI without a fragment, at the authorization endpoint and again at the token endpoint; a refresh or a client names them the same way | RFC 8707, 2, 2.1 and 2.2 | `OAuthClient.authorization`, `exchange`, `refresh` and `clientCredentials` in `auth/http-oauth/src/OAuthClient.kt` |
| A client with a key sends a proof of it with each request of the token endpoint: a JWT of type `dpop+jwt` with the public key in its header and `jti`, `htm`, `htu` without the query, and `iat`. A token of type `DPoP` is taken by a client with a key alone | RFC 9449, 4.2 and 5 | `Proofs` in `auth/http-oauth/src/DPoP.kt`; `OAuthClient.token` in `auth/http-oauth/src/OAuthClient.kt` |
| A token that is bound to the key goes to an API as `Authorization: DPoP` with a proof that has `ath`, the hash of the token | RFC 9449, 7.1 | `AccessTokens.send` in `auth/http-oauth/src/AccessTokens.kt`; `OAuthClient.proving` |
| The client keeps a nonce per origin and server role. A replayable request retries once for `use_dpop_nonce` in an issuer's 400 JSON error or an API's 401 DPoP challenge | RFC 9449, 8 and 9 | `Proofs.send` in `auth/http-oauth/src/DPoP.kt` |
| A login of a client with a key says the thumbprint of the key, `dpop_jkt` | RFC 9449, 10; RFC 7638, 3 | `OAuthClient.authorization`; `SigningKey.thumbprint` in `kmp-jwt/src/Keys.kt` |
| An API of bound tokens takes `Authorization: DPoP`, and asks for it with `WWW-Authenticate: DPoP` and the algorithms of a proof in `algs`; a `Bearer` token is no credential there, unless the API takes both | RFC 9449, 7.1 | `DPoP` in `http/src/Security.kt`; `OAuth2.dpop` in `auth/http-oauth/src/DPoP.kt` |
| A request holds with one `DPoP` header: a JWT of type `dpop+jwt`, signed by the public key in its header with an algorithm of a key pair, with `htm` of the method, `htu` of the URL without query and fragment, `ath` of the token, a `jti`, and an `iat` of the last minute. The thumbprint of the key is the one of the token. Otherwise 401 with `invalid_dpop_proof` | RFC 9449, 4.3 and 7.1; RFC 7638, 3 | `proves` in `auth/http-oauth/src/DPoP.kt`; `Jwt.selfSigned` in `kmp-jwt/src/Jwt.kt` |
| A token that is bound to a key is refused as a `Bearer` token, and one that is bound to none as a `DPoP` token | RFC 9449, 7.2 | `route` in `http/src/Security.kt` |
| The default replay store remembers each proof ID with the verified key through the proof and nonce lifetimes | RFC 9449, 11.1 | `SeenOnce` in `auth/http-oauth/src/SeenOnce.kt` and `proves` in `auth/http-oauth/src/DPoP.kt` |
| An API can require a recent nonce, send a 401 DPoP `use_dpop_nonce` challenge before accepting a request, and send one uncached nonce on success including a WebSocket 101 or extended CONNECT 2xx | RFC 9449, 8.1–2, 9 and 11.1–2, RFC 6455, 4.2 and RFC 8441, 5 | `auth/http-oauth/src/DPoPNonces.kt`, `auth/http-oauth/src/DPoP.kt` and `http/src/Security.kt` |
| A client with a key sends no request to its issuer without a proof: its token endpoint is a whole URL | RFC 9449, 4.2 and 5 | `proving` in `auth/http-oauth/src/OAuthClient.kt` |
| A security of bound tokens alone writes `Authorization: DPoP`, never `Bearer` | RFC 9449, 7.1 | `DPoP.write` in `http/src/Security.kt` |
| The nonce of an issuer and the one of an API are kept apart, also at one origin | RFC 9449, 8 and 9 | `Proofs` in `auth/http-oauth/src/DPoP.kt` |
| A proof is taken for a limited time: the window of an API is finite | RFC 9449, 11.1 | `dpop` in `auth/http-oauth/src/DPoP.kt` |
| A callback ends only the login that was started for its redirect URI | RFC 9700, 4.4.2.2 | `OAuthLogin.callback` in `auth/http-oauth/src/Login.kt` |
| An ID token or a logout token with an audience besides the client is refused unless the client was told to trust it | OpenID Connect Core, 3.1.3.7, 3; Back-Channel Logout 1.0, 2.6 | `verified` in `auth/http-oauth/src/OAuthClient.kt` |
| The proof of a token is of the key of who was given the token: tokens of another credential are not proved | RFC 9449, 6 and 7.1 | `AccessTokens.proves` in `auth/http-oauth/src/AccessTokens.kt` |
| `expires_in` of zero or less is a token that is over | RFC 6749, 5.1 | `token` in `auth/http-oauth/src/OAuthClient.kt` |
| A token endpoint that is served answers `Cache-Control: no-store` and `Pragma: no-cache` | RFC 6749, 5.1 | `tokenEndpoint` in `auth/http-oauth/src/TokenEndpoint.kt` |
| A token that the issuer says is for an audience, and not the one that asks, is not in use | RFC 7662, 2.2 | `introspect` in `auth/http-oauth/src/OAuthClient.kt` |
| An introspection or revocation endpoint that lists how a client is known there is asked only in a way that it lists | RFC 8414, 2 | `taken` in `auth/http-oauth/src/OAuthClient.kt` |
| A protected resource is named by a URL of https, and of http only on this machine or a host of `plainHttp`; its metadata is served at the path of the name with its escapes undone | RFC 9728, 1.2 and 3.1 | `OAuth2.protectedResource` in `http/src/Security.kt`; `protectedResource` in `auth/http-oauth/src/ProtectedResource.kt` |
| A resource indicator and the `request_uri` of a pushed login are absolute URIs | RFC 8707, 2; RFC 9126, 2.2; RFC 3986, 3 | `absoluteUri` in `auth/http-oauth/src/OAuthClient.kt` |
| A device asks for its codes, then asks for tokens every `interval` seconds, 5 without one; `authorization_pending` waits on, `slow_down` adds 5 seconds, any other error ends it | RFC 8628, 3.1, 3.2, 3.4 and 3.5 | `deviceAuthorization` and `deviceTokens` in `auth/http-oauth/src/OAuthClient.kt` |
| The UserInfo endpoint is asked with the access token as a Bearer, and an answer whose `sub` is not the one of the ID token is refused | OpenID Connect Core, 5.3.1 and 5.3.4 | `OpenIdClient.userInfo` in `auth/http-oidc/src/OpenIdClient.kt` |
| A logout token is signed by the provider for this client, is the event of a logout, names a `sub` or a `sid`, has an `iat` and a `jti` and no `nonce` member; one that is refused is answered with a 400 | OpenID Connect Back-Channel Logout 1.0, 2.4, 2.6 and 2.8 | `OpenIdClient.logoutToken` and `backChannelLogout` in `auth/http-oidc/src/OpenIdClient.kt` |
| A logout token ends the session of its `sid`, or all of its `sub` when it names none, among the sessions that a login of this issuer started; the answer says `Cache-Control: no-store` | OpenID Connect Back-Channel Logout 1.0, 2.7 and 2.8 | `OpenIdClient.backChannelLogout(sessions)` in `auth/http-oidc/src/OpenIdClient.kt`, `Sessions.endOf` in `auth/http-oauth/src/Sessions.kt` |
| A logout token is taken once: its `jti` is remembered for as long as the token is read, and forgotten when the logout failed, so that it is told again | OpenID Connect Back-Channel Logout 1.0, 2.6 and 2.8 | `OpenIdClient.backChannelLogout` in `auth/http-oidc/src/OpenIdClient.kt`; `SeenOnce` in `auth/http-oauth/src/SeenOnce.kt` |
| No implicit grant and no password grant | RFC 9700, 2.1.2 and 2.4 | `OAuthClient` in `auth/http-oauth/src/OAuthClient.kt` |

## AsyncAPI

| Behaviour | Standard | Where |
|---|---|---|
| An HTTP origin supplies the host. The server protocol distinguishes HTTP from WebSockets and the public mount becomes its pathname | [AsyncAPI 3.1, Server Object](https://www.asyncapi.com/docs/reference/specification/v3.1.0#serverObject) | `documentations/http-asyncapi/src/AsyncApi.kt` |
| Each channel message matches exactly one definition. Each operation references its channel and messages from the application's perspective | [AsyncAPI 3.1, Channel and Operation Objects](https://www.asyncapi.com/docs/reference/specification/v3.1.0#channelObject) | `documentations/http-asyncapi/src/Messages.kt`, `scripts/check-asyncapi.py` |
| Address parameters have string examples. Payload examples describe individual values using Draft 7 schemas | [AsyncAPI 3.1, Parameter, Message Example and Schema Objects](https://www.asyncapi.com/docs/reference/specification/v3.1.0#messageExampleObject) | `documentations/http-asyncapi/src/Bindings.kt`, `documentations/http-asyncapi/src/Messages.kt` |
| The request method and query belong to an HTTP operation. The opening GET and handshake fields belong to the WebSocket channel | [HTTP binding 0.3.0](https://www.asyncapi.com/docs/reference/bindings/http), [WebSockets binding 0.1.0](https://www.asyncapi.com/docs/reference/bindings/websockets) | `documentations/http-asyncapi/src/Bindings.kt` |
| Required scopes belong to the OAuth scheme and available scopes to its flows | [AsyncAPI 3.1, Security Scheme and OAuth Flow Objects](https://www.asyncapi.com/docs/reference/specification/v3.1.0#securitySchemeObject) | `documentations/http-asyncapi/src/SecuritySchemes.kt`, `documentations/http-api-description/src/SecurityScheme.kt` |
| A typed socket reads and writes complete UTF-8 text or binary messages | [RFC 6455, 5.6](https://www.rfc-editor.org/rfc/rfc6455#section-5.6) | `http/src/TypedWebSocket.kt`, `engines/http-netty/test/TypedWebSocketTest.kt` |
| A Protobuf schema is inline text with a schema format identifying proto2 | [AsyncAPI 3.1, Multi Format Schema Object](https://www.asyncapi.com/docs/reference/specification/v3.1.0#multiFormatSchemaObject) | `documentations/http-asyncapi/src/Messages.kt`, `scripts/check-binary.py` |
| Only the JSON-compatible subset of decoded CBOR gets a JSON Schema. Byte strings and non-text map keys need separate handling | [RFC 8949, 3 and 6.1](https://www.rfc-editor.org/rfc/rfc8949#section-6.1) | `documentations/http-api-description/src/Binary.kt`, `documentations/http-asyncapi/test/BinaryTest.kt` |

## OpenAPI

| Behaviour | Standard | Where |
|---|---|---|
| An API has a title and version. A server URL may be relative or include an origin. The public prefix belongs to the server URL and each operation path is appended to it | [OpenAPI 3.2, 4.1, 4.2, 4.5 and 4.8.2](https://spec.openapis.org/oas/v3.2.0.html#server-object) | `documentations/http-openapi/src/OpenApi.kt` |
| Each path template is unique. Literal braces are escaped, a capture name is not empty and holds no brace, and captures are required path parameters | [OpenAPI 3.2, 4.8.2 and 4.12.2](https://spec.openapis.org/oas/v3.2.0.html#path-templating) | `http/src/Path.kt`, `documentations/http-openapi/src/OpenApi.kt` |
| `QUERY` uses `query`. Methods without a fixed field keep their spelling under `additionalOperations` | [OpenAPI 3.2, 4.9.1](https://spec.openapis.org/oas/v3.2.0.html#path-item-object) | `documentations/http-openapi/src/OpenApi.kt` |
| Each operation ID is unique and reserved request headers are omitted | [OpenAPI 3.2, 4.10.1 and 4.12.2](https://spec.openapis.org/oas/v3.2.0.html#operation-object) | `documentations/http-openapi/src/OpenApi.kt`, `Parameters.kt` |
| Each declared status has a response, with at least one response code. Response headers and content belong to their case | [OpenAPI 3.2, 4.16, 4.17 and 4.21](https://spec.openapis.org/oas/v3.2.0.html#responses-object) | `documentations/http-openapi/src/Content.kt` |
| Each body format has a schema. Framed streams describe individual items | [OpenAPI 3.2, 4.13–4.15](https://spec.openapis.org/oas/v3.2.0.html#media-type-object) | `documentations/http-openapi/src/Content.kt` |
| Named examples carry the data value on each parameter, header and selected media type | [OpenAPI 3.2, 4.12, 4.14, 4.19 and 4.21](https://spec.openapis.org/oas/v3.2.0.html#example-object) | `http/src/Examples.kt`, `documentations/http-openapi/src/Parameters.kt`, `documentations/http-openapi/src/Content.kt` |
| Repeated text fields use form style with explode. URL-encoded examples include the serialized form alongside the object | [OpenAPI 3.2, 4.15 and 4.19](https://spec.openapis.org/oas/v3.2.0.html#encoding-object) | `documentations/http-openapi/src/Content.kt`, `documentations/http-openapi/test/FormExampleTest.kt` |
| Framed examples carry the parsed sequence and serialized text. Each parsed record matches the item schema | [OpenAPI 3.2, 4.14.3–4.14.4 and 4.19](https://spec.openapis.org/oas/v3.2.0.html#media-type-object) | `http/src/FrameExamples.kt`, `documentations/http-openapi/test/StreamExampleTest.kt` |
| A parsed event has string data with a content schema. Metadata fields are optional strings for the name and ID and a non-negative integer for the retry delay | [OpenAPI 3.2, 4.14.4](https://spec.openapis.org/oas/v3.2.0.html#special-considerations-for-server-sent-events) | `documentations/http-openapi/src/Content.kt`, `documentations/http-openapi/test/BodyTest.kt` |
| Schemas use component references and explicit mappings for discriminated unions | [OpenAPI 3.2, 4.7 and 4.24–4.25](https://spec.openapis.org/oas/v3.2.0.html#schema-object) | `documentations/http-openapi/src/OpenApi.kt`, `documentations/http-api-description/src/JsonSchema.kt` |
| A required constant tag distinguishes alternatives. Untagged outputs can overlap. Array variants constrain the tag and payload by position | [JSON Schema Core 2020-12, 10.2.1 and 10.3.1.1](https://json-schema.org/draft/2020-12/json-schema-core#section-10.2.1), [Validation 6.1, 6.4 and 6.5](https://json-schema.org/draft/2020-12/json-schema-validation#section-6) | `documentations/http-api-description/src/Polymorphism.kt` |
| Closed records exclude extra properties after all parts of a tagged variant have contributed their fields | [JSON Schema Core 2020-12, 10.3.2 and 11.3](https://json-schema.org/draft/2020-12/json-schema-core#section-11.3) | `documentations/http-api-description/src/JsonFields.kt`, `Polymorphism.kt` |
| A required property needs at least one accepted spelling. Enum inputs use declared names or a case-insensitive pattern | [JSON Schema Core 2020-12, 10.2.1](https://json-schema.org/draft/2020-12/json-schema-core#section-10.2.1), [Validation 6.1.2, 6.3.3 and 6.5.3](https://json-schema.org/draft/2020-12/json-schema-validation#section-6) | `documentations/http-api-description/src/JsonFields.kt` |
| Enum and integer map keys constrain property names. A structured map constrains the first pair and the types of remaining items | [JSON Schema Core 2020-12, 10.3.1 and 10.3.2.4](https://json-schema.org/draft/2020-12/json-schema-core#section-10.3) | `documentations/http-api-description/src/JsonFields.kt` |
| A structured map with no JSON representation excludes all values using `not` on an empty schema | [JSON Schema Core 2020-12, 10.2.1.4](https://json-schema.org/draft/2020-12/json-schema-core#section-10.2.1.4) | `documentations/http-api-description/src/JsonFields.kt` |
| Bounds, lengths, patterns, item counts and defaults belong to the value or array they constrain | [JSON Schema Validation 2020-12, 6 and 9.2](https://json-schema.org/draft/2020-12/json-schema-validation) | `documentations/http-api-description/src/Values.kt` |
| Standalone schemas declare their draft and resolve local references in `$defs` or `definitions`. Draft 7 references go under `allOf` when they need sibling keywords | [JSON Schema Core 2020-12, 8.1 and 8.2](https://json-schema.org/draft/2020-12/json-schema-core#section-8), [Draft 7 Core 8.3](https://json-schema.org/draft-07/draft-handrews-json-schema-01#section-8.3), [Validation 9](https://json-schema.org/draft-07/draft-handrews-json-schema-validation-01#section-9) | `documentations/http-api-description/src/Draft.kt` |
| Draft 7 uses `items` for tuples and `additionalItems` for remaining values. Closed variants declare their tag alongside the record fields | [Draft 7 Validation 6.4 and 6.5.6](https://json-schema.org/draft-07/draft-handrews-json-schema-validation-01#section-6.4) | `documentations/http-api-description/src/Draft.kt`, `Polymorphism.kt`, `JsonFields.kt` |
| Scheme names link security requirements to components. An empty requirement allows anonymous access | [OpenAPI 3.2, 4.27–4.30](https://spec.openapis.org/oas/v3.2.0.html#security-scheme-object) | `documentations/http-openapi/src/SecuritySchemes.kt` |

## Validation

| Behaviour | Standard | Where |
|---|---|---|
| String lengths count Unicode code points and regular expressions match substrings unless explicitly anchored | [JSON Schema Validation 2020-12, 6.3.1–6.3.3](https://json-schema.org/draft/2020-12/json-schema-validation#section-6.3) | `http/src/Validation.kt`, `http/test/ValidationTest.kt` |
| A body in a media type that is refused gets 415, and is not read first | RFC 9110, 15.5.16 | `receiver` in `http/src/Readings.kt`, `http/test/FormatTest.kt` |
| A request above the declared byte maximum gets 413 | RFC 9110, 15.5.14 | `ByteSize` in `http/src/Validation.kt`, `http/test/ValidationTest.kt` |

## Forms

| Behaviour | Standard | Where |
|---|---|---|
| Split on `&` and the first `=`, translate `+` to space, percent-decode and read UTF-8 | [WHATWG URL, 5.1](https://url.spec.whatwg.org/#urlencoded-parsing) | `http/src/Form.kt` |
| Encode UTF-8 with `+` for space and `%2B` for a literal plus | [WHATWG URL, 5.2](https://url.spec.whatwg.org/#urlencoded-serializing) | `http/src/Form.kt` |
| The multipart boundary is case sensitive. Delimiters include the preceding CRLF. The closing delimiter can end at EOF | RFC 7578, 4.1 and RFC 2046, 5.1.1 | `http/src/MultipartWire.kt` |
| Read a form-data disposition with a name and optional filename, unfold header lines, parse quoted parameters and ignore unrelated fields | RFC 7578, 4.2 and 4.8, RFC 5322, 2.2.3, RFC 2183, 2 and RFC 2045, 5.1 | `http/src/MultipartHeaders.kt` |
| Escape CR, LF and quotes in multipart parameters | [HTML, 4.10.22.8](https://html.spec.whatwg.org/multipage/form-control-infrastructure.html#multipart-form-data) | `http/src/MultipartHeaders.kt` |
| Files under the same name arrive as separate sections in order. A text part can specify its own charset | RFC 7578, 4.3–4.5 and 5.2 | `http/src/MultipartBody.kt`, `http/src/Sections.kt`, `http/src/MultipartStream.kt` |
| Both a list of files and repeated streamed files describe an array of binary items under one property | [OpenAPI 3.2, 4.15.4.5](https://spec.openapis.org/oas/v3.2.0.html#example-multipart-form-with-multiple-files) | `documentations/http-openapi/test/BodyTest.kt` |

## Configuration documents

| Behaviour | Standard | Where |
|---|---|---|
| Preserve object keys and ordered array items | [RFC 8259, 4 and 5](https://www.rfc-editor.org/rfc/rfc8259#section-4) | `kmp-config/json/src/Json.kt` |
| Distinguish mappings, sequences and scalars | [YAML 1.2.2, 3.2.1.1](https://yaml.org/spec/1.2.2/#3211-nodes) | `kmp-config/yaml/src/Yaml.kt` |
| Preserve tables and array items | [TOML 1.0, Array and Table](https://toml.io/en/v1.0.0#array) | `kmp-config/toml/src/Toml.kt` |
| Read a secret manager's JSON as UTF-8 and fail on invalid bytes | [RFC 8259, 8.1](https://www.rfc-editor.org/rfc/rfc8259#section-8.1) | `kmp-config/vault/src/Read.kt` |

## Limitations

What a standard allows and the library does not do. Each is pinned by a test, so a change to it is a decision.

| Behaviour | Standard | Test |
|---|---|---|
| A body cannot be declared in a range, such as `image/*`: OpenAPI allows one for a request body ("accept any image"), and 33 APIs of the corpus have one (`*/*` 711 operations, `application/*+json` 344). A body in a range would need the value to carry its media type, to write one. | OpenAPI 3.2, Media Type Object; RFC 9110, 8.3 | `FormatTest`, `text and bytes are bodies as they are` |
| An instant has more than one spelling: an offset, a fraction of a second, `t` and `z` in lowercase. | RFC 3339, 5.6 | `PartTest`, `an instant is read as ISO 8601 with an offset and a fraction of a second` |
| A UUID is read in either case. | RFC 9562, 4 | `PartTest`, `a uuid is read in either case and with its dashes` |

## Departures

| Behaviour | Standard | Why |
|---|---|---|
| The OkHttp WebSocket client can accept malformed UTF-8 in text messages and Close reasons | RFC 6455, 8.1 requires failure | OkHttp 5.5.1 delivers decoded strings. The original bytes are unavailable to the adapter. See [Autobahn results](../tools/verification/autobahn/README.md). |
| An unnamed bearer challenge without credentials is just `Bearer` | RFC 6750, 3 requires at least one authentication parameter | The shared scheme has no realm or resource metadata to advertise. RFC 9449, 7.2, figure 17 also shows a bare `Bearer` alongside a DPoP challenge. |
| The built-in Fetch client on Bun refuses paths beginning with `//` | RFC 3986, 3.3 allows empty segments after the authority | Bun 1.5.0 sends only one leading slash, which can select a different route. See [the reproduction](../tools/review/upstream-issues/bun/fetch-path.mjs). |
| An empty multipart form may consist of just the closing delimiter. A matching prefix with an invalid delimiter suffix stays in the file | RFC 2046, 5.1.1 | Forms with all controls omitted can be empty. Preserving an incomplete delimiter avoids losing binary data. |
| Parameter backslashes are quoted. Text line endings are preserved. The reader decodes literal `%22`, `%0D` and `%0A` in names and filenames | HTML, 4.10.22.8 and RFC 7578, 2 | Preserve values across the MIME quoted-string parser and read browser escapes. These three literal sequences are ambiguous. |
| A missing file media type stays absent. Each text part defaults to UTF-8. A `_charset_` field is ordinary data and nested `multipart/mixed` files are not expanded | RFC 7578, 4.3–4.6 | Preserve the sender's metadata and interpret each part as it arrives, even if a charset field follows it. |
| The Netty client sends a body with `GET` or `HEAD` when the caller gives one | RFC 9110, 9.3.1 and 9.3.2: a client SHOULD NOT | There are APIs that ask for one, such as the search of Elasticsearch, and the clients of http4k, Ktor, Spring, Go and .NET can send it. `engines/http-netty/src/Client.kt` |
| `iso-8859-1` is ISO-8859-1, not windows-1252 | WHATWG Encoding reads it as windows-1252 | As http4s, Spring and Ktor read it. The two differ in 0x80–0x9F only. `http/src/Charset.kt` |
| A `Sec-Fetch-Site` value that the standard does not define refuses a request that is not safe | Fetch Metadata, 2.3: a server SHOULD ignore an invalid value | As Go's `CrossOriginProtection` and Rails refuse it: an unknown value is not proof of the same origin. `http/src/CrossOrigin.kt` |
| A token without `exp` is refused unless `requireExpiry = false` | RFC 7519 makes every claim optional | A token that never expires is rarely meant. `kmp-jwt/src/Jwt.kt` |
| A token whose `iat` is later than now, by more than the leeway, is refused | RFC 7519, 4.1.6 says what `iat` is and asks for no check | Simon: "iat in future needs to be refused", as go-jose and jwx do (issue 8). `kmp-jwt/src/Jwt.kt` |
| An Ed25519 key signs as `EdDSA`, and its JWK says that `alg` | RFC 9864, 4.1.2 deprecates `EdDSA`, and 4.4: its replacement, `Ed25519`, "SHOULD be utilized in new deployments" | `jsonwebtoken` of Rust and `golang-jwt` know `EdDSA` and no `Ed25519`, so a token that says the new name is refused by them. Both names are read. `kmp-jwt/src/Keys.kt` |
| `none` is no algorithm here: a token without a signature is refused | RFC 7519, 8: "only HMAC SHA-256 ("HS256") and "none" MUST be implemented" | RFC 8725, 3.2: a library SHOULD NOT consume a token that uses `none` unless the caller asks for it, and there is no way to ask. `kmp-jwt/src/Jwt.kt` |
| An answer of a token endpoint that has `error` is a refusal on any status, a 200 as well; `expires_in` is read as a number in a string or with a fraction, and `scope` as a list | RFC 6749, 5.1 and 5.2: a refusal is a 400 or a 401, `expires_in` a number and `scope` a string | GitHub refuses with a 200, PayPal sends the string, Twitch the list. Go's `x/oauth2` reads the error on any status and the string. `TokenAnswer` in `auth/http-oauth/src/Tokens.kt` |
| `verification_url` is read where `verification_uri` is missing | RFC 8628, 3.2: `verification_uri` is required | Google answers the name of the draft. `DeviceAnswer` in `auth/http-oauth/src/Device.kt` |
| The `htu` of a proof is compared with the path of the request after its escapes are undone, so `/a%3Bb` and `/a;b` are one | RFC 9449, 4.3: syntax-based normalization, which leaves the escape of a reserved character | The router reads a path that way, so both are one endpoint of this server, and a proof of one opens nothing that a proof of the other does not. `proves` in `auth/http-oauth/src/DPoP.kt` |
