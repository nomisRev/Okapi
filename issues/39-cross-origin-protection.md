# 39. Protection against cross-site requests

**Status (2026-12-22): built.** [`crossOriginProtection`](../http/src/CrossOrigin.kt) is a `Middleware` that refuses with
403 a request that is not safe and that a page of another origin made a browser send. Tested in
[`CrossOriginTest`](../http/test/CrossOriginTest.kt) on every platform and in Chrome against Netty in
[`CrossOriginBrowserTest`](../http-netty/test/CrossOriginBrowserTest.kt).

```kotlin
routes(api).with(
    crossOriginProtection(trusted = [Origin("https://idp.example.com")], exempt = [callback]),
    cors(origins = [Origin("https://app.example.com")], methods = [PUT], headers = [HeaderName.Authorization, HeaderName.ContentType]),
)
```

## Why it is not part of `cors`

It came out of [issue 36](36-cors.md). Simon chose a 403 for a request of an origin that `cors` does not allow, so that a form's
`POST` of another site, which a browser sends without a preflight, would not run a handler. An independent review showed in
Chrome what that 403 also refused: the server's own pages behind a proxy that ends TLS, a form of its own page under
`Referrer-Policy: no-referrer` (`Origin: null`), and the callbacks that an identity provider's page posts. CORS decides what a
page may read; this decides what it may make a browser do. Spring Security keeps the two apart, as `CorsFilter` and `CsrfFilter`
(`FilterOrderRegistration`), and so does Go: `rs/cors` or a handler for CORS, and `net/http.CrossOriginProtection` (Go 1.25)
for forgery.

## The rules: Go's

`crossOriginProtection` is `CrossOriginProtection.Check` of Go (src/net/http/csrf.go, read at 2f38dfa), in the same order:

1. A safe method goes through. Go lets in `GET`, `HEAD` and `OPTIONS`; here it is every safe method of RFC 9110, 9.2.1, which
   adds `TRACE` and `QUERY`. A safe request must change nothing.
2. `Sec-Fetch-Site: same-origin` or `none` goes through (Fetch Metadata, 2.3). Any other value is refused. Browsers have sent it
   since 2023, and it is right behind a proxy, where the server does not know its own scheme.
3. Without `Sec-Fetch-Site`: no `Origin` goes through (an old browser on the same origin, or no browser); an `Origin` with the
   host and port of the request (`Request.origin`, from `Host`) goes through, whatever the scheme; any other is refused.
   Go fails open for `http` on `https` of the same host on purpose, and HSTS closes it.

A refused request goes through when its `Origin` is in `trusted`, or when it is a request of an endpoint in `exempt` (Go's `AddTrustedOrigin` and
`AddInsecureBypassPattern`). The refusal is a 403 with a line that says why, as Go's `Error(w, err.Error(), 403)`.

## Decided (Simon, 2026-12-22)

- **Every safe method of RFC 9110** goes through ("follow rfc 9110"), where Go lets in only `GET`, `HEAD` and `OPTIONS`.
- **`exempt` is a set of endpoints** ("we can just pass routes for exemption"), where Go takes `ServeMux` patterns: the path of an
  endpoint is the pattern, with its method and its typed captures, so no second syntax for paths is needed, and an exemption
  moves with its route. A `Route` gives its endpoint as `route.operation`. A whole subtree, as Go's `/webhooks/`, is each of its
  endpoints.
- **Not on by default**: the application puts it around its routes ("needs to be configured").

## Choices, to review

- **No token.** Spring Security's default is a token per session (`CsrfFilter`), which needs a session; typed-http has none yet.
  Go's rules need no state, and every current browser sends `Sec-Fetch-Site`. A token can come with sessions, after cookies.
- **`trusted` is a set of `Origin`**, so only `http` and `https`, as in `cors` (issue 36, "Not built, on purpose").
- **The order with `cors`**: either. A preflight is an `OPTIONS`, which is safe, so `crossOriginProtection` never refuses one.
