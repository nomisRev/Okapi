# 11. Where the engines break their contract

The review of 2026-12-20 read `http-netty` and `http-fetch` against `docs/engines.md`. Each item names the rule it
breaks. "Confirmed" means that a probe test reproduced it. Each fix comes with a test in `http-engine-tests`, so that
every engine is held to the rule.

## Confirmed

1. **Netty does not see a client leave while a streamed request body is still unread (S9).**
   `http-netty/src/Server.kt`, `settle()`. With auto-read off, nothing is read once the handler stops asking for the
   body, so the end of the connection is never seen. A `POST` with `Content-Length: 1000000`, three bytes and then a
   close does not cancel a handler that waits: `cancelled within 3s: false`. Fix: keep one read pending while the
   exchange runs, and hold at most one read of the body.
2. **The `fetch` engine does not check the length that a stream says (S11, B3, C4).** `Leaving.send` in
   `http-fetch/src/Fetch.kt` sends what the flow emits. A response `Content.Stream(10, flowOf("abc"))` reaches the
   client as three bytes, and nobody is told. On Node, `Content-Length: 10` still goes out, and a client waits for
   seven bytes that never come. The same holds for a request that the `fetch` client sends. Netty checks both. Fix:
   count in `Leaving.send` and fail with `IllegalStateException` when the flow ends short or goes long, as Netty does.
3. **`nodeServer` hands the handler `OPTIONS *` and an absolute-form target as wrong paths (S13).**
   `Servers.kt` builds the URL as `'http://' + host + req.url`:
   - `OPTIONS *` with `Host: x` becomes `OPTIONS /`;
   - `GET http://evil/x` becomes the path `["", "evil", "x"]`.

   Fix: answer 400 unless `req.url` starts with `/`. `OPTIONS *` can be answered later, with issue 10.
4. **A body on `GET` or `HEAD` is a `ConnectionFailed` on `fetch`, and Netty sends it.** `fetch` throws a `TypeError`,
   which the client reports as a network failure. Fix: `require(…)` before sending, as is done for `CONNECT` and
   `TRACE`: an `IllegalArgumentException` on every engine. Issue 6 says that `fetch` "sends none": correct it.

## Not confirmed: read in the code

5. **A graceful stop does not wait for an exchange that starts during `grace` (S2).**
   `exchanges.children.toList().joinAll()` in `Server.kt` and in `Servers.kt` (two places) waits for a snapshot. These
   exchanges start after it, and are cancelled without grace:
   - a request whose body finishes arriving during `grace`;
   - a pipelined request on Netty when `finished(keep = true)` races with `stopping`;
   - a keep-alive request on Node before `closeAllConnections`.

   Fix: loop until no child is left or `grace` is over, and stop taking the next request on a connection once stopping.
6. **A service binding of Cloudflare cannot be the `fetch` of `fetchClient`.** `http-fetch/src/Js.kt` calls the value
   as a function. A binding is an object with a `fetch` method, and its method called without `this` throws "Illegal
   invocation" in workerd. Fix: `typeof f === 'function' ? f(url, init) : f.fetch(url, init)`. See issue 9.
7. **Continuations of different requests share one queue of the dispatcher on Wasm.** In theory, workerd could
   refuse a continuation of one request that runs in the callback of another ("Cannot perform I/O on behalf of a
   different request"). Probed in the Worker spike with 24 concurrent requests: streams, uploads and outgoing
   `fetch`. No error. Kept here until it runs on Cloudflare itself.

## Where the engines differ

- A 205 with a body: `fetch` drops the body and Netty sends it. `Status.bodiless` leaves 205 out. Decide, and make both
  engines do it.
- A handler that answers 1xx: Netty writes it as the final response, and the client hangs. `fetch` throws a
  `RangeError`, which becomes a 500. Refuse it in `Response`, or answer 500 on both.
- A keep-alive request of HTTP/1.0 gets no `Connection: keep-alive`, and Netty keeps the connection open anyway.
- The `fetch` servers do not enforce B6: a request body collected after the response is sent does not fail.

## Rules that no test checks

S2 (cancellation after `grace`, and exchanges that start during it), S5, S7 (a dispatcher in `context`), S8, S9 (item
1), S11 (a handler that cancels itself, and a stream of the wrong length), B1 (the 64 KiB boundary), B2 (a stream
collected twice), B3 and C4 (item 2), B5 (204, 304, 1xx), B6 (the 1 MiB boundary), C2, C3, S13 on Node and Deno (item
3).
