# Netty interoperability

From the repository root, run any of the following with Python 3, Docker,
curl and OpenSSL (with `-addext`) available.

```sh
python3 scripts/test-interop.py
python3 scripts/test-interop.py h1spec
python3 scripts/test-interop.py proxies
python3 scripts/test-interop.py --strict
```

The runner packages this JVM app with `./kotlin` and runs it on an internal
Docker network with no published ports. It downloads the pinned
[h1spec script](https://github.com/uNetworking/h1spec/blob/f0a5650a20c575fbea0f7179a3a9cfa50f20ba6e/http_test.ts)
and verifies its SHA-256 before running it with Deno on the origin's loopback.
Eight echo requests warm up the JVM before the suite starts its timers.
Logs stay under the printed `build/interop-*` directory. The runner removes its
containers, network and temporary TLS key on exit. Direct clients trust the
generated certificate. The proxy configs omit upstream certificate verification
and are for this isolated fixture only.

## What the clients check

The workloads and proxy configs come from `uring-bench/scripts/interop`.
Node checks HTTP/1.1 and HTTP/2 directly, with and without TLS, plus fetch.
Go runs the same assertions over four direct paths and 22 proxy paths.
Each proxy accepts HTTP/1.1 and cleartext HTTP/2 with prior knowledge.
The port selects the connection from proxy to Netty.

| Proxy | 9001 | 9002 | 9003 |
|---|---|---|---|
| nginx | HTTP/1.1 | unused | HTTP/1.1 over TLS |
| Envoy, HAProxy, Caddy | HTTP/1.1 | h2c | HTTP/2 over TLS |

Go checks the response protocol and the origin's `X-Origin-Protocol` header
on every exchange. The Netty pipeline sets the header from the actual channel.
The matrix covers GET, HEAD, reuse, a 1 MiB echo with and without a known
length, Expect, a 2 MiB upload rejected with 413, a streamed response, 4.5 MiB
of numbered lines and two batches of 50 concurrent requests. It compares
the bytes across chunk boundaries.

On `/stream`, the fixture announces `Trailer: X-Parts`. Its Netty pipeline
counts complete lines as the body is written and sends the count at the end.
Node checks the announcement and the trailer separately over HTTP/1.1 and
HTTP/2. Go requires exactly one `X-Parts: 3` trailer on every path, then
reuses the connection for `HEAD /stream` and `GET /plaintext`. Both must
end without trailers. A value in the initial headers fails the check.
The nginx config explicitly enables
[`proxy_pass_trailers`](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_pass_trailers).

The public `Response` model has no trailer field. The regular Netty client tests
check that trailers end the body, stay separate from the initial headers and
leave the connection usable for the next request.

All paths run together for two further checks. Clients make requests across
two pauses longer than the origin's idle timeout. Then the runner waits until
all 26 slow requests have reached the handlers before sending SIGTERM to
the origin. Each handler finishes its response during the grace period.

## Reading the result

By default the runner reports two known differences and fails on new failures,
incomplete runs or unexpected exit codes. `--strict` fails on either difference too.

* Netty returns 200 to h1spec's `HTTP/9.9` request. The suite expects a 4xx or 5xx.
  [RFC 9110, 6.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-6.2)
  permits a server to refuse an unsupported major version with 505.
* With h2c into nginx on 9001 and 9003 the client sees no interim 100.
  Go sends the body after one second as allowed by
  [RFC 9110, 10.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.1.1).
  Both paths must still return 200 and echo every byte. Every other path
  must also deliver 100 Continue.
