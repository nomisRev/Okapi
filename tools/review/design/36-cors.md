# 36. Cross-origin requests

**Status (2026-12-22): built.** [`cors`](../../../http/src/Cors.kt) is a `Middleware` around `routes(…)`, tested in
[`CorsTest`](../../../http/test/CorsTest.kt) on every platform and in headless Chrome against Netty in
[`CorsBrowserTest`](../../../engines/http-netty/test/CorsBrowserTest.kt). The header names that it uses are in [`HeaderName`](../../../http/src/HeaderName.kt).
An independent review (Fable, 2026-12-22, against the Fetch standard and the six libraries below, with Chrome) led to the
changes listed under "After the review". Refusing a request of another site is [issue 39](39-cross-origin-protection.md).

```kotlin
routes(api).with(cors(origins = [Origin("https://app.example.com")], methods = [PUT, DELETE],
    headers = [HeaderName.Authorization, HeaderName.ContentType], exposed = ["X-Total"], credentials = true, maxAge = 10.minutes))
routes(api).with(cors(methods = [PUT]) { it.secure && it.port == it.scheme.defaultPort && it.host.endsWith(".example.com") })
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
| A preflight is | `OPTIONS` + `Origin` + ACRM | any `OPTIONS` of an allowed origin | any `OPTIONS` | `OPTIONS` + `Origin` + ACRM | `OPTIONS` + ACRM | `OPTIONS` + `Origin` + ACRM | any `OPTIONS` |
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
- **An actual request of another origin is served, without the headers**, as rs/cors, ASP.NET, http4k and tower-http do; the
  browser keeps the answer from the page. Simon first chose 403, as Ktor and Spring answer, so that a form's `POST` of another
  site would not run a handler. The review then showed what that 403 refuses besides: the server's own pages behind a proxy that
  ends TLS (the engine sees `http`, the browser says `https`), a form of the server's own page under `Referrer-Policy: no-referrer`
  (`Origin: null`, which no list can allow), and the callbacks that an identity provider's page posts (OAuth 2's `form_post`,
  SAML). Refusing a request is protection against cross-site request forgery, which Spring Security and Go keep apart from CORS.
  So it is [`crossOriginProtection`](39-cross-origin-protection.md), on Go's rules, and `cors` decides only what a page reads.
- **The origin is always echoed, never `*`.** One behaviour, which works with credentials, so `*` with credentials cannot be
  configured. The price is `Vary: Origin` on every response, which the standard asks for whenever the origin is echoed.
- **No wildcard** for origins, methods or headers. A rule `(Origin) -> Boolean` covers patterns. `Access-Control-Allow-Headers: *`
  never covers `Authorization` anyway (Fetch, 2.2.2).
- **No default `maxAge`.** The browser's default is 5 seconds. Only Ktor has one (a day); Spring's permissive defaults use 30 minutes.
- **A response that says `Access-Control-Allow-Origin` itself is left alone**, but still gets `Vary: Origin`, as in Spring, whose
  `DefaultCorsProcessor` adds `Vary` before it looks. A header of the middleware that a response has already is not added again:
  two `Access-Control-Allow-Credentials` are `true, true` to a browser, which fails the check (Fetch, 4.10).
- **What cannot be sent is refused when the middleware is made**: a name in `headers` or `exposed` that is not a token, or is `*`,
  and a `maxAge` that is negative or infinite. Ktor and ASP.NET check too.
- **A handler that throws gets no headers**: the engine's 500 is made after the middleware. http4k and tower-http are the same.

## Not built, on purpose

- **Private Network Access** (`Access-Control-Allow-Private-Network`), which Spring, rs/cors and tower-http support. Chrome
  put it on hold and replaced it with a permission prompt, Local Network Access, launched in Chrome 142
  (https://developer.chrome.com/blog/local-network-access).
- **A `null` origin.** A sandboxed page or a file sends `Origin: null`, which is no `Origin`, so it is never allowed. Any site can
  make a sandboxed frame, so allowing `null` allows every site.
- **Origins of another scheme**, as `capacitor://localhost`, `tauri://localhost` and `chrome-extension://…`, which apps in a
  web view and extensions send. `Origin` is `http` or `https` (`Scheme`), so they cannot be allowed; the six libraries match text
  and can. To build when an application needs it: a rule that sees the text of `Origin`.

## After the review

Fixed: the examples list `Content-Type`, which JSON needs (Chrome refused every JSON write of the old example); the rule pins the
port; a response's own CORS headers are not doubled and still vary; configuration is checked; citations corrected (2.2.2 for the
lowercase sorted names, 3.3.2 for the request headers); the 403 for actual requests moved to issue 39. Tests added for each, and
in Chrome for JSON with `Authorization`.

Known and left: an answer that an engine makes itself (a 400, a 413, a 500 for a handler that throws) has no CORS headers, as
in http4k and tower-http; IPv6 origins compare as written, so `[::1]` must be listed compressed, as browsers send it.
