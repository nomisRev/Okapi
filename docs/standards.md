# Standards

What a behaviour of the library follows, and where it does it. The code cites the same section next to the behaviour,
so `RFC 9110, 15.5.1` finds both. A behaviour that departs from a standard on purpose says so under "Departures".

A new behaviour that a standard decides gets its citation in the code and a row here, in the same commit.

## Messages (RFC 9110, RFC 9112)

| Behaviour | Standard | Where |
|---|---|---|
| A method is any token, and the registry is open | RFC 9110, 9.1 and 5.6.2 | `http/src/Method.kt` |
| Safe and idempotent methods | RFC 9110, 9.2.1 and 9.2.2 | `http/src/Method.kt` |
| A `HEAD` is answered by the route of `GET` | RFC 9110, 9.1 | `http/src/Readings.kt` |
| A status is any number from 100 to 599 | RFC 9110, 15 | `http/src/Status.kt` |
| 1xx, 204 and 304 have no body | RFC 9110, 6.4.1 | `Status.bodiless` |
| A case of 1xx, 204, 205 or 304 cannot be declared with a body | RFC 9110, 6.4.1 and 15.3.6 | `http/src/Output.kt` |
| 405 says the methods that the path has in `Allow` | RFC 9110, 15.5.6 | `http/src/Router.kt` |
| A header name compares without case | RFC 9110, 5.1 | `http/src/Headers.kt` |
| CR, LF and NUL are stripped from a header | RFC 9110, 5.5 | `http/src/Headers.kt` |
| A header value is made without the spaces and tabs at its ends | RFC 9110, 5.5; Fetch, "normalize" | `fieldValue` in `http/src/Headers.kt` |
| A header value is one byte for each character (Latin-1), written and read so; a character above U+00FF is refused when the value is made | RFC 9110, 5.5 (obs-text); WebIDL, ByteString | `fieldValue` in `http/src/Headers.kt`; `nodeServer` in `http-fetch/src/Servers.kt` |
| A header that is a list is cut at commas outside quotes | RFC 9110, 5.6.1 | `members` in `http/src/Part.kt` |
| A request of HTTP/1.1 says its `Host` once | RFC 9112, 3.2 | `http-netty/src/Server.kt` |
| A target in the absolute form (`GET http://host/x`) is read, and is the URL of the request: its scheme and its host are taken over those of the connection and of `Host` | RFC 9112, 3.2.2 and 3.3 | `requestOrNull` in `http/src/Engine.kt`; `http-fetch/src/Servers.kt` |
| No `Content-Length` on a 1xx or a 204 | RFC 9110, 8.6 | `http-netty/src/Server.kt` |
| A client stops sending when the server answered and closed | RFC 9112, 9.5 | `http-netty/src/Client.kt` |
| A client of TLS checks the host name | RFC 9110, 4.3.4 | `http-netty/src/Client.kt` |
| A client sends no body with `GET` or `HEAD`: `IllegalArgumentException` | RFC 9110, 9.3.1 and 9.3.2 | `http-netty/src/Client.kt`, `http-fetch/src/Fetch.kt` |
| A handler that answers 1xx has failed: 500 | RFC 9110, 15.2 | `answer` in `http-netty/src/Server.kt` and `http-fetch/src/Fetch.kt` |
| A 205 is sent without content, with `Content-Length: 0` | RFC 9110, 15.3.6 | `http-netty/src/Server.kt`, `http-fetch/src/Fetch.kt` |
| A kept connection of HTTP/1.0 is told `keep-alive` | RFC 9112, 9.3 and C.2.2 | `keepAlive` in `http-netty/src/Server.kt` |
| No request is taken after a response that says `close`; a stopping server says it | RFC 9112, 9.6 and 9.3.2 | `http-netty/src/Server.kt`, `http-fetch/src/Servers.kt` |

### Header values

A value that a handler or a client writes goes through `Headers`, which makes it what RFC 9110, 5.5 calls a field
value, the same way for every engine:

```kotlin
Headers.of("X" to "  a b\t")["X"]   // "a b": the spaces and tabs at the ends are not part of the value
Headers.of("X" to "café")           // sent as 63 61 66 E9: one byte for each character
Headers.of("X" to "日本")            // IllegalArgumentException, so a handler that writes it is answered with 500
```

A value that an engine reads arrives without the spaces at its ends, and each byte from 0x80 up arrives as the
character of Latin-1 with that number: `C3 A9`, which is `é` in UTF-8, arrives as `Ã©`. RFC 9110, 5.5 calls such bytes
opaque data, and every engine reads them so. A field whose text is not Latin-1 needs an encoding of its own, as
`filename*=` in RFC 8187.

Other frameworks differ in three places. The comparison was read from their source in December 2026, and run for Go
1.27, Node 22.22, Deno 2.9, h11 0.16 and Netty 4.2: `issues/18-header-value-ends-and-non-ascii.md` has the details and
the lines.

| | `"  a\t"` written | `é` written | `日本` written | Bytes 0x80–0xFF read |
|---|---|---|---|---|
| **typed-http** | `a` | `E9` | **refused when it is made** | Latin-1 |
| Netty (and Ktor, Tapir and reactor-netty on it) | refused for the space at the start, sent with the tab at the end | `E9` | `??`, without an error | Latin-1 |
| Ktor CIO | sent as is | `C3 A9` (UTF-8) | UTF-8 | UTF-8 |
| http4s Ember | sent as is | `E9` | `??`, without an error | Latin-1 |
| http4k, Spring | the engine's | the engine's | the engine's | the engine's |
| Go `net/http` | `a` | `C3 A9` (UTF-8) | UTF-8 | bytes |
| hyper and axum (`http` crate) | sent as is | refused | refused | bytes |
| ASP.NET Core Kestrel | sent as is | refused | refused | `400` unless UTF-8 |
| FastAPI (uvicorn and h11) | the connection is closed | `E9` | refused | Latin-1 |
| Node `http` | sent as is | `E9`, or `C3 A9` when the head goes out with a string | refused | Latin-1 |
| `fetch` (browsers, Deno, Node, Workers; Hono) | `a` | `E9` | refused | Latin-1 |

What it means for code that moves here:

- **From Ktor CIO or Go**, a value with text beyond Latin-1 was sent as UTF-8 and is now refused. Encode
  it in the value, as RFC 8187 does or with percent-escapes, and decode it on the other side.
- **From Netty or Ember**, such a value was sent as `?` for each character and is now refused, where the handler
  wrote it.
- **From any framework that sends spaces at the ends of a value**, the value arrives as it did before: every parser
  above trims them when it reads (RFC 9112, 5.1). Only the bytes on the wire change.
- **A value of Latin-1 alone, such as `café`**, is sent as before by every framework but Ktor CIO and Go, which send
  UTF-8, and hyper and Kestrel, which refuse it. A reader that decodes UTF-8 sees `caf` and a byte that is not
  UTF-8, so text beyond ASCII in a header is better encoded whatever the framework.

Refusing, instead of sending `?` or UTF-8, is the answer of the Fetch standard, Node, hyper and Kestrel. It is the
one answer that loses nothing without saying so, and that `fetch`, an engine of ours, can give at all. Silent loss has
an advisory against it: Node truncated such characters to one byte until CVE-2018-12116, which let a CR and an LF be
sent in a request. Values that an engine reads are not checked again (`Headers.Builder.addUnsafe`): its decoder gives
one character for each byte.

## Paths and queries (RFC 3986)

| Behaviour | Standard | Where |
|---|---|---|
| Unreserved characters are written as they are, every other byte as `%XX` | RFC 3986, 2.3 | `http/src/Engine.kt` |
| `.` and `..` are no segment, escaped or not: a URL removes them | RFC 3986, 5.2.4 | `Request` in `http/src/Message.kt`, `requestOrNull` |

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
| A body of 1xx, 204, 205 or 304 is refused by the checker when it is written | RFC 9110, 6.4.1 | `http-checker/src/BodilessChecks.kt` |

## Authentication

| Behaviour | Standard | Where |
|---|---|---|
| No credential: 401 with the challenge of the scheme | RFC 9110, 15.5.2 and 11.6.1 | `http/src/Security.kt` |
| A credential that cannot be read: 400 | RFC 9110, 15.5.1 | `http/src/Security.kt` |
| A bearer token is token68 | RFC 6750, 2.1 | `Bearer` in `http/src/Security.kt` |
| A bearer 400 says `error="invalid_request"`; a 401 without a credential says no error | RFC 6750, 3.1 | `route` in `http/src/Security.kt` |
| Basic credentials are `user:password` in base64 and UTF-8, and the challenge says `charset="UTF-8"` | RFC 7617, 2 and 2.1 | `Basic` in `http/src/Security.kt` |

## Streams

| Behaviour | Standard | Where |
|---|---|---|
| An event stream ends a line in CRLF, LF or CR | WHATWG HTML, 9.2.5 | `splitLines` in `http/src/Stream.kt` |
| An empty `data` line makes the event `""`; an event without `data` is dropped | WHATWG HTML, 9.2.6 | `splitEvents` in `http/src/Stream.kt` |

## Tokens (`http-jwt`)

| Behaviour | Standard | Where |
|---|---|---|
| A `crit` header is refused: no extension is understood | RFC 7515, 4.1.11 | `http-jwt/src/Jwt.kt` |
| `application/jwt` and `JWT` are the same `typ` | RFC 7515, 4.1.9 | `http-jwt/src/Jwt.kt` |
| A time is seconds and can have a fraction | RFC 7519, 2 | `http-jwt/src/Jwt.kt` |
| A token for another audience is refused | RFC 7519, 4.1.3; RFC 8725, 3.9 | `http-jwt/src/Jwt.kt` |
| An access token says `typ: at+jwt` and has `exp` | RFC 9068, 2.1 and 2.2 | `http-jwt/src/Jwt.kt` |
| The algorithms, and the least sizes of HMAC secrets and RSA keys | RFC 7518, 3.2 and 3.3; RFC 8037 | `http-jwt/src/Keys.kt` |
| A key of a JWKS that is of no use is left out | RFC 7517, 5 | `http-jwt/src/Keys.kt` |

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
| `iso-8859-1` is ISO-8859-1, not windows-1252 | WHATWG Encoding reads it as windows-1252 | As http4s, Spring and Ktor read it. The two differ in 0x80–0x9F only. `http/src/Charset.kt` |
| A token without `exp` is refused unless `requireExpiry = false` | RFC 7519 makes every claim optional | A token that never expires is rarely meant. `http-jwt/src/Jwt.kt` |
