# 19. Checks in `http` that the engines or the application should make

Issue 18 ended in one rule: a value goes to the engine as it is, and `http` does not rebuild what an engine does. This
issue holds the checks of the other items of `PLAN.md` against that rule, and against what other frameworks do.

## Measured (2026-12-21)

The same requests, byte for byte, were sent to each server, and what each client wrote was recorded: http4k 6.61 (Netty,
Jetty), Ktor 3.6.3 (Netty, CIO), Spring Boot 4.2.1 (MVC on Tomcat, WebFlux on Reactor Netty; with and without Spring
Security), Go 1.27.1 `net/http`, ASP.NET Core 10.0 (Kestrel). Ours is the Netty server before this issue; what our
clients do is read from the code.

| Input | Ours, before | http4k | Ktor | Spring | Go | ASP.NET Core |
|---|---|---|---|---|---|---|
| A handler writes CR LF in a header value | stripped | stripped | 500 | WebFlux and Spring Security 500, MVC alone writes spaces | writes spaces | 500 |
| A client sends a body with `GET` | refused | sent; OkHttp drops it | sent | sent; `HttpURLConnection` drops it | sent | sent |
| `/files/../secret` | 400 | 404 | 404 | 404; with Spring Security 400 | 307 to `/secret` | answers `/secret` |
| `/files/%2e` for `files/{name}` | 400 | Netty `.`, Jetty 400 | `.` | `.`; with Spring Security 400 | `.` | 404, removed |
| Basic password bytes that are not UTF-8 | 400 | U+FFFD | U+FFFD | U+FFFD | the bytes | no Basic |
| `Host: a:` | 400 | Netty 200, Jetty 400 | Netty 200, CIO 400 | MVC 200, WebFlux 400 | 200 | 400 |
| A client sends the bearer token `a b c` | refused | sent | sent | sent | sent | sent |
| A server reads the bearer token `a b c` | 400 | taken | 400 | 401 | no helper | taken |
| `charset` twice in `Content-Type` | 415 | ignores the charset | the first | 415 | the parser fails | the first |
| Two `Authorization` headers | 400 | the first | the first | the first | the first | joined |
| `/users/` for `users/{name}` | 404 | the route `/users` | 404 | 404 | 404 | the route `/users` |
| A handler answers 600 | 500 | sent | sent | sent | sent | sent |
| `%FF` in a path | 400 | Netty U+FFFD, Jetty 400 | U+FFFD | MVC 400, WebFlux U+FFFD | the byte | left as `%FF` |

## Decision

**Loosened:**

1. **CR, LF and NUL in a header are not stripped** (undoes issue 5). The engine's runtime refuses them, and scans for them
   whatever `http` does.
2. **A body with `GET` or `HEAD` is sent by the Netty client** (undoes issue 11, item 4). RFC 9110, 9.3.1 says SHOULD NOT,
   and there are APIs that need it. The `fetch` client refuses it, because `fetch` cannot send it.
3. **`.` and `..` are segments** (undoes issue 12, item 13). `..%2Fsecret` reached a handler as `../secret` all along, so
   a handler that makes a file name of a segment had to check it anyway. The `fetch` client refuses them, because a URL
   removes them and the request would go to another path.
4. **Basic credentials that are not UTF-8 are read with U+FFFD** (undoes issue 12, item 14). They are verified, and fail
   there.
5. **An empty port in `Host` or an origin is the port of the scheme** (RFC 3986, 3.2.3).

**Kept:** a bearer token is token68 for a server and for a client. Simon: follow Ktor and Spring, and RFC 6750, 2.1. The
clients of both send `a b c`, so ours is stricter there. The other rows stay as they were.
