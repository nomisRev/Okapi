# 11. Where the engines break their contract

The review of 2026-12-20 read `http-netty` and `http-fetch` against `docs/engines.md`. Each item names the rule it
breaks. "Confirmed" means that a probe test reproduced it. Each fix comes with a test in `http-engine-tests`, so that
every engine is held to the rule.

## Confirmed

1. **Netty does not see a client leave while a streamed request body is still unread (S9).**
   `engines/http-netty/src/Server.kt`, `settle()`. With auto-read off, nothing is read once the handler stops asking for the
   body, so the end of the connection is never seen. A `POST` with `Content-Length: 1000000`, three bytes and then a
   close does not cancel a handler that waits: `cancelled within 3s: false`. Fix: keep one read pending while the
   exchange runs, and hold at most one read of the body.
2. **The `fetch` engine does not check the length that a stream says (S11, B3, C4).** `Leaving.send` in
   `engines/http-fetch/src/Fetch.kt` sends what the flow emits. A response `Content.Stream(10, flowOf("abc"))` reaches the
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
6. **A service binding of Cloudflare cannot be the `fetch` of `fetchClient`.** `engines/http-fetch/src/Js.kt` calls the value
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

## Done (2026-12-20)

Each fix has a test that failed first: in `http-engine-tests` where the rule holds for every engine, in
`NettyServerTest` or `ClientClosedTest` where it needs a socket or a late dispatcher, and in `http-fetch-live` for what
only Node and Deno do. `http-fetch-live` lists every contract test, and passed on Node 22 and Deno 2.9.

**Fixed**

1. Netty reads up to 64 KiB of a body that the handler has not asked for, so it sees a client leave (S9). The new test
   failed on Deno too, whose server reads the connection only for a reader: the fetch servers read ahead the same way.
2. `Leaving.send` counts the bytes of a stream and fails with `IllegalStateException` (S11, B3, C4). A request whose
   stream fails before its response is handed over fails the call with its own exception, even when the server
   answered first.
3. `nodeServer` answers 400 to a target that does not start with `/`. Deno had the gap for the absolute form; it is
   refused where the host of its URL is not the `Host` that was sent. Deno gives `OPTIONS *` a URL that no server can
   tell from one for the path `/*`: it reaches the handler as `["*"]` (docs/engines.md, 8.1).
4. (Undone on 2026-12-21, issue 19: the Netty client sends it.) Both clients refuse a body on `GET` or `HEAD` with `IllegalArgumentException` (RFC 9110, 9.3.1 and 9.3.2). An
   empty body is no body. Issue 6 is corrected.
5. A stop gives grace to exchanges that begin during it. Netty waits until every exchange has ended and every
   connection has closed, and takes no request after the one a connection is in. Node also closed every connection
   before it had written the last response: a response written while stopping now says `close`, and the server waits
   for its connections.
6. `fetchClient(fetch = binding)` calls the `fetch` method of an object on that object.

**Found on the way, and fixed**

- The Netty client freed a connection only when the coroutine that sent the request resumed, so a caller that had its
  response could open a second connection. That was the flake of `requests after each other go over one connection`
  under load. The last write now frees it, on the event loop.
- `fetch` made a new reader for each collection of a body, so a second one failed with a `TypeError` instead of B2's
  `IllegalStateException`.

**Where the engines differed: decided**

- 205: no content and `Content-Length: 0` on both (RFC 9110, 15.3.6). Netty's encoder already did this; the fetch
  servers said the length of the body they dropped.
- 1xx: a handler that answers one has failed: 500, and an `IllegalStateException` to the exception handler
  (RFC 9110, 15.2).
- HTTP/1.0: a kept connection is told `Connection: keep-alive` (RFC 9112, 9.3 and C.2.2). Node closes such a
  connection, which the RFC allows; Deno says `keep-alive`.
- B6: the fetch servers fail a collection of the request body after the response was sent.

**Rules that had no test**: S2 (after grace), S5, S7, S8, S11 (a handler's own timeout), B1, B2, B5 (204, 304), B6
(under 1 MiB) and S13 on Node and Deno now have one. Left, with the reason:

- B6 past 1 MiB: after the server closes the connection, the Netty client may already have pooled it, and the next
  request fails with `ConnectionFailed`. That is the retry on a connection the server had just closed, which is not
  built (docs/engines.md, 11). A test waits for it.
- C2: that nothing of a call runs after it returns is not visible from outside an engine; `FullDuplexTest` and the C6
  tests cover what is.
- C3 has the `SocketContract` tests; a browser's `fetch` is half duplex, so there is no more to test there.

**A flake seen twice, found on 2026-12-21**: `FullDuplexTest`, `a request is stopped when its response is all here`, timed
out waiting for the body of the request to say that it was stopped. On a busy machine the whole response came before the
coroutine that sends had resumed from writing the head. Its sending was cancelled there, as it should be, so the body was
never collected and its `finally` never ran. The client was right and the test was not: with each resume 50 ms late it
hung every time, and of 5,000 requests on a machine kept busy 32 hung, all with a body that had not begun. The server of
the test now waits until the body has begun, and the test runs on a late dispatcher too.

**Left open**

7. Continuations of different requests on one queue in workerd: it needs Cloudflare itself, and no Worker has been
   deployed.

**Choices to review**

- Item 4: every client refuses a body on `GET` and `HEAD`. The alternative is that Netty sends it and only `fetch`
  refuses; RFC 9110 says a client should not send one.
- Item 3, decided (2026-12-20): the absolute form is read, as RFC 9112, 3.2.2 says, with the host of the target
  over `Host`, on Netty, Node and Deno. Its scheme is taken as it says, whatever the connection (RFC 9112, 3.3).
- 1xx: answered 500 by the engines. The alternative is to refuse a 1xx when a `Response` is made, which would also
  refuse it in memory.
- Item 1, decided (2026-12-20): the read-ahead stays at 64 KiB, the size of a body that is read whole. A client that
  has sent more than that and leaves is seen when the handler reads or answers. The servers that see a client leave
  read ahead too, each by its general buffer between socket and application: Node 64 KiB (`highWaterMark`), Kestrel
  1 MiB (`MaxRequestBufferSize`), Ktor about 1 MiB (`ByteChannel`, and it cancels only with `HttpRequestLifecycle`),
  Tapir on Netty without a bound. Go, hyper (axum), Deno, http4s Ember and http4k do not read ahead, and do not see
  the client leave until the handler reads or writes, or at all.
- Item 5: a stopping Netty server takes no pipelined request after the one in progress, even when that response was
  written before the stop (RFC 9112, 9.3.2 has the client ask again). The alternative is to answer it within grace.
