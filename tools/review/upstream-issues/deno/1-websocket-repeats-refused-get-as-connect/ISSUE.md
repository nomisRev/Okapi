# Deno WebSocket retries a refused GET as CONNECT with the same headers

Deno 2.9.6 on macOS arm64. Observed locally with a Node 22.22.2 peer.
Nothing filed.

Run `node repro.mjs` in this directory with Deno and OpenSSL on the path.
The script generates a temporary certificate, listens on loopback and
starts Deno with trust for that certificate. It sends a marker in place of
a proof. No accounts, tokens or npm packages are needed.

One call to the native `WebSocket` constructor produces two requests.

```text
HTTP/1.1 GET /chat marker-for-GET
HTTP/2 CONNECT /chat marker-for-GET
NetworkError: failed to connect to WebSocket: Invalid status code 401 Unauthorized
```

The TLS server accepts both HTTP versions and advertises extended CONNECT
([RFC 8441 §3](https://www.rfc-editor.org/rfc/rfc8441.html#section-3)).
It answers the GET with 401 and no redirect. Deno sends the same custom header
on CONNECT before the application sees any error.

I expected the 401 to end the attempt. A DPoP proof binds the method in its
`htm` claim ([RFC 9449 §4.3](https://www.rfc-editor.org/rfc/rfc9449.html#section-4.3)).
The application cannot replace the GET proof before this second request.
For a signed opening request we use Deno's Node compatibility layer to
choose the transport before signing.
