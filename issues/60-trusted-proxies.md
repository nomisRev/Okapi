# 60. Trusted proxies and forwarded requests

**Open.** The API, defaults and integration below are proposals.

A browser posts to `https://shop.example/login`. A CDN ends TLS and a load balancer sends
`http://shop.internal:8080/login` to Netty. [The engine contract, R2–R6](../docs/engines.md)
gives the handler the internal origin and the load balancer as `connection()`. Both are useful.
But without `Sec-Fetch-Site`, [issue 39](39-cross-origin-protection.md) compares the browser's
`Origin` with the internal authority and refuses the shop's own form. Which public origin and client
address can the application use?

## A server middleware in `http`

For a single public URL, configure the public origin and OAuth callback directly. There is no
reason to parse a header to discover a constant. For several public origins behind the same ingress,
try this shape in common Kotlin.

```kotlin
val proxies = trustedProxies(
    peers = [Cidr("192.0.2.10/32"), Cidr("2001:db8:1::/64")],
    origins = [Origin("https://shop.example"), Origin("https://shop.example:8443")],
    headers = ProxyHeaders.Forwarded,
)
val app = routes(/* … */).with(proxies, crossOriginProtection())

data class ForwardedRequest(val origin: Origin, val client: IpAddress)
suspend fun forwardedRequest(): ForwardedRequest?
```

Install it once before consumers, including session checks and logging. Scope the result to the
handler invocation like [`connection()`](../http/src/Engine.kt). Leave the peer, `Request.origin`,
path, query and browser `Origin` intact. A copied request can also be sent by a client, so replacing
its destination with a reported one has consequences beyond routing. A context element costs a
lookup and can leak into nested in-memory calls. Bind it to the current exchange and test that
boundary. An alternative is an explicit server request attribute that follows copies.

## Who can speak for whom?

Off by default. Require a nonempty set of proxy networks and public origins. Match numeric
addresses as bytes without DNS, treating IPv4-mapped IPv6 consistently on every engine. Never
trust a whole private network implicitly. Restrict ingress to those proxies and protect links
between them. The public edge must remove incoming forwarding fields and write its own. Each
internal proxy must append the peer it actually observed. A trusted address alone cannot establish
that this happened ([RFC 7239 §8.1](https://datatracker.ietf.org/doc/html/rfc7239#section-8.1),
[OAuth security BCP §4.13](https://datatracker.ietf.org/doc/html/rfc9700#section-4.13)).

1. Start at `connection()?.address`. Without a known trusted peer, ignore all forwarding fields
   and expose no result. This covers in-memory calls and a Workers-style Fetch handler. Any
   platform guarantee would need a separate adapter.
2. For a trusted peer read only the configured family. For `Forwarded`, combine field lines in
   order, respecting quoted strings, escapes and bracketed IPv6 with ports. Reject duplicate
   parameters per element. Bound bytes and elements before allocating a chain
   ([RFC 7239 §§4–6](https://datatracker.ietf.org/doc/html/rfc7239#section-4)).
3. Walk right to left while the current peer is trusted. Each `for` becomes the next peer.
   Stop at the first address outside the set. Take `proto` and `host` from that same element.
   Thus for `client → CDN → balancer → app`, the balancer reports the CDN and the CDN reports
   the client and public URL. Earlier claims have no authority.
4. Parse HTTP or HTTPS and use [`originOrNull(scheme, authority)`](../http/src/Message.kt).
   Require membership in `origins`, including port. Propose 400 for missing or malformed
   evidence from a trusted peer, an exhausted chain of trusted addresses, an unknown or
   obfuscated required node, or an unlisted origin. Some are legal RFC values but cannot
   establish this deployment's chain. Never retry another family.

[Express](https://expressjs.com/en/guide/behind-proxies/) walks addresses this way and warns
that counting hops fails when routes differ in length. [Ktor](https://ktor.io/docs/server-forward-headers.html)
defaults to the first X-Forwarded-For entry. Its
[`skipKnownProxies`](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-forwarded-header/common/src/io/ktor/server/plugins/forwardedheaders/XForwardedHeaders.kt#L119-L156)
matches a configured suffix in order, then applies the same offset to other fields, falling
back to the last value when a list is too short. For an optional
`ProxyHeaders.XForwarded`, walk X-Forwarded-For as above but require one edge-written
X-Forwarded-Host and X-Forwarded-Proto preserved by every internal proxy. Independent lists
need not line up. Should that narrower convention ship initially? Should a proxy-only listener
also refuse direct traffic, or leave that entirely to ingress policy?

## Consumers and acceptance tests

- Use the verified public authority in [the existing fallback](../http/src/CrossOrigin.kt)
  when available. Keep Fetch Metadata precedence and CORS policy unchanged. Test a rewritten
  host, a different port and a cross-site POST.
- Select an explicitly registered OAuth callback by verified origin. Keep the exact URI through
  code exchange ([RFC 9700 §2.1](https://datatracker.ietf.org/doc/html/rfc9700#section-2.1)).
  Test that an unlisted host cannot produce a redirect and internal HTTP never clears
  [session cookies' `Secure`](../http-oauth/src/Sessions.kt) on issue or deletion
  ([RFC 6265 §4.1.2.5](https://datatracker.ietf.org/doc/html/rfc6265#section-4.1.2.5)).
- Run shared vectors across KMP targets for CIDR boundaries, quoted delimiters, repeated
  lines, limits, mixed families, a forged prefix and both short and long paths. Check the
  same public origin and distinct transport peer on Netty, Node and Deno with a loopback
  proxy. Verify no result without a peer and no cross-request state on concurrent streams.
  Record the contract and intentional restrictions in `docs/engines.md` and `docs/standards.md`.
