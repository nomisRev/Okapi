# 36. Cross-origin requests

**Status (2026-12-22): built.** [`cors`](../http/src/Cors.kt) is a `Middleware` around `routes(…)`, tested in
[`CorsTest`](../http/test/CorsTest.kt) on every platform and in headless Chrome against Netty in
[`CorsBrowserTest`](../http-netty/test/CorsBrowserTest.kt). The header names that it uses are in [`HeaderName`](../http/src/HeaderName.kt).

```kotlin
routes(api).with(cors(origins = [Origin("https://app.example.com")], methods = [PUT, DELETE],
    headers = [HeaderName.Authorization, "X-Trace"], exposed = ["X-Total"], credentials = true, maxAge = 10.minutes))
routes(api).with(cors(methods = [PUT]) { it.secure && it.host.endsWith(".example.com") })
```

## Where the preflight runs

Around `routes(…)`, before any route and so before the security of an endpoint. It cannot be a `Route.around`: a preflight
is an `OPTIONS`, which the middleware of a `PUT` route never sees. All six servers compared below answer a preflight before
the handlers and before authentication (Spring Security puts its `CorsFilter` before every authentication filter).
A browser sends no credential with a preflight, so one that went through a security would be refused.

## What was compared

Read from the source of Ktor's `CORS` plugin, http4k's `ServerFilters.Cors`, Spring's `DefaultCorsProcessor` and `CorsFilter`,
Go's `rs/cors`, ASP.NET Core's `CorsMiddleware` and Rust's tower-http `CorsLayer`, on their default branches on 2026-12-22,
and the CORS protocol of the Fetch standard.

| | Ours | Ktor | http4k | Spring | rs/cors | ASP.NET | tower-http |
|---|---|---|---|---|---|---|---|
| A preflight is | `OPTIONS` + `Origin` + ACRM | any `OPTIONS` of an allowed origin | any `OPTIONS` | `OPTIONS` + `Origin` + ACRM | `OPTIONS` + ACRM | `OPTIONS` + ACRM | any `OPTIONS` |
| Allowed preflight | 204 | 200 | 200 | 200 | 204 | 204 | 200 |
| Refused preflight | 403, no headers | 403 | 200, no headers | 403 | 204, no headers | 204, no headers | 200, no `ACAO` |
| Method and headers checked | yes | yes | no | yes | yes | no | no |
| Refused actual request | served, no headers | 403 | served | 403 | served | served | served |
| `Access-Control-Allow-Origin` | the origin, echoed | `*` or echoed | `*` or echoed | `*` or echoed | `*` or echoed | `*` or echoed | `*`, fixed or echoed |
| `*` with credentials | cannot happen | echoes | echoes | run-time error | sends both (broken) | configuration error | panics |
| `Vary: Origin` | every response | every response | when echoed | every response, with ACRM and ACRH | every response | when echoed from a list | worked out from the configuration |
| Origin compared | parsed to `Origin` | with case, port and `/` normalised | as text | without case | lowercased | as text | as bytes |

ACRM is `Access-Control-Request-Method`, ACRH `Access-Control-Request-Headers`.

## Choices, to review

- **A preflight is `OPTIONS` with `Origin` and `Access-Control-Request-Method`** (Fetch, 3.3.2), as Spring has it. Any other
  `OPTIONS` reaches the routes, which answer 405 with `Allow`, or an `OPTIONS` route of the application.
- **A refused preflight gets 403**, as in Ktor and Spring, and not an ok status without the headers. The browser fails either
  way; a 403 says it in a server's log.
- **An actual request of another origin is served**, without the headers, as rs/cors, ASP.NET, http4k and tower-http do:
  the browser keeps the page from reading it. Refusing it with 403, as Ktor and Spring do, is stricter than the standard asks.
- **The origin is always echoed, never `*`.** One behaviour, which works with credentials, so `*` with credentials cannot be
  configured. The price is `Vary: Origin` on every response, which the standard asks for whenever the origin is echoed.
- **No wildcard** for origins, methods or headers. A rule `(Origin) -> Boolean` covers patterns. `Access-Control-Allow-Headers: *`
  never covers `Authorization` anyway (Fetch, 2.2.2).
- **No default `maxAge`.** The browser's default is 5 seconds. Only Ktor has one (a day); Spring's permissive defaults use 30 minutes.
- **A response that says `Access-Control-Allow-Origin` itself is left alone**, as in Spring.
- **A handler that throws gets no headers**: the engine's 500 is made after the middleware. http4k and tower-http are the same.

## Not built

- **Private Network Access** (`Access-Control-Allow-Private-Network`), which Spring, rs/cors and tower-http support.
- **A `null` origin.** A sandboxed page or a file sends `Origin: null`, which is no `Origin`, so it is never allowed.
