# 16. TLS on the Netty server and client, and the Node and Deno servers

## Problem

No server of ours speaks `https`, and the Netty client refuses an `https` origin:
`require(!origin.secure) { "TLS is not built yet…" }` (`http-netty/src/Client.kt`). On the JVM there is then no client
of ours for an `https` address, so `http-jwt` cannot fetch the key set of a real issuer. The servers say `Scheme.Http`
for every origin they make (`http-netty/src/Server.kt`, `http-fetch/src/Servers.kt`).

## What the platforms take

| | certificate and key | trusting another CA | host name checked |
|---|---|---|---|
| Netty 4.2 server | `SslContextBuilder.forServer(chain, key)`, PEM, a key in PKCS #8 | | |
| Netty 4.2 client | | `SslContextBuilder.forClient().trustManager(pem)` | by default: `SslContext.defaultEndpointVerificationAlgorithm` is `HTTPS` |
| Node 22 server | `https.createServer({ cert, key })`, PEM | | |
| Node 22 `fetch` | | `tls.setDefaultCACertificates`, or `NODE_EXTRA_CA_CERTS` at start | always |
| Deno 2 server | `Deno.serve({ cert, key })`, PEM | | |
| Deno 2 `fetch` | | `Deno.createHttpClient({ caCerts })`, or `--cert` | always |
| Browser `fetch` | | the browser's store only | always |

PEM is what all three servers take, so one value can serve them all.

## Design

In `http`:

```kotlin
/** A certificate chain and its private key, both PEM: what a server says it is. */
class Certificate(val chain: String, val privateKey: String)   // the key is PKCS #8: BEGIN PRIVATE KEY
```

- `nettyServer(handler, port, host, tls = Certificate(…))`, `nodeServer(…, tls = …)`, `denoServer(…, tls = …)`.
  With `tls` the server speaks only `https`, and the origins it makes say `Scheme.Https`.
- `nettyClient(origin, trust = listOf(pem))`: the CAs that it trusts besides the JVM's. The host name is checked, and SNI
  sends it. An origin of `https` is no longer refused.
- HTTP/1.1 only, as now: ALPN offers `http/1.1`. No client certificates (mutual TLS) yet.

`http-engine-tests` gets `TlsContract`, for an engine with a server that speaks TLS and a client that can trust a CA of a
test. Its certificates are in its sources, made once with `openssl`: a CA, a certificate of `localhost` and
`127.0.0.1` that the CA signed, and one of another host. Tests:
- a request over TLS arrives, and its origin says `https`;
- a client that does not trust the CA refuses the server: `ConnectionFailed`;
- a certificate of another host is refused;
- what `EngineContract` sends arrives the same over TLS (a body cut in pieces, a stream).

## Choices to review

- `Certificate` holds PEM text, not a file name: Wasm has no files, and a test or a secret store gives text.
- The client adds CAs to the platform's, and does not replace them.
- `trust` on Node and Deno is the runtime's: `fetch` there takes no CA of its own, so `nodeServer` and `denoServer` are
  tested with a client that the runtime was told to trust (Node: `tls.setDefaultCACertificates`; Deno: `--cert`).

## Done when

- [x] `Certificate` in `http`, and `TlsContract` with the certificates of the tests.
- [x] Netty server and client, `TlsContract` passes. It found issue 17: the contract reads a request whole before answering until that is fixed.
- [ ] Node and Deno servers, `TlsContract` passes in `http-fetch-live`.
- [ ] `docs/engines.md` says what each engine does with TLS.
- [ ] `http-jwt` fetches a key set over `https` with the Netty client, in a test.
