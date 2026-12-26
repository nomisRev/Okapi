# A Cloudflare Worker from `http`

An experiment, not a part of the library: does an API written with `http` run as a Cloudflare Worker, with
`fetchHandler` of `http-fetch` as it is? It does, in workerd (the runtime of Workers), on 2026-12-20. It was not
deployed to Cloudflare: that needs an account.

## Run it

    ./kotlin build -m cloudflare-worker -v release
    cd experiments/cloudflare-worker/worker
    npx wrangler@4 dev --port 8799   # workerd; `/proxy` calls this port
    npx wrangler@4 deploy         # needs `wrangler login` first

`src/main.kt` is the API, and it exports `serve(request)`. `worker/worker.mjs` is the Worker. The `.mjs` that the
toolchain writes cannot be the entry: it reads the `.wasm` from a file (Node, Deno) or fetches it (a browser), and a
Worker can do neither. A Worker gets a Wasm module as a compiled import, so `worker.mjs` instantiates it with the
`importObject` that the toolchain wrote. The module is compiled without `builtins: ['js-string']`, and the import
object brings the polyfills for those, so it works unchanged.

## Check SSE and WebSockets locally

The same Wasm application can run in workerd and in a browser. Build it
from the repository root, then serve the generated files as local assets.

```sh
./kotlin build -m cloudflare-worker -v release
cd experiments/cloudflare-worker/worker
assets=../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease
cp streams.html "$assets/"
npx wrangler@4 dev --local --port 8799 --assets "$assets"
```

Open [the browser check](http://127.0.0.1:8799/streams) to run
[`fetchClient`](src/browser.kt) against the Worker. It reads a typed event
stream and exchanges text, binary and empty messages on one WebSocket.
From another shell in `worker`, `node streams.mjs` checks the wire format and
the normal close code independently with Node 22.15 or later. It also checks
the bytes of `/health` for gzip, Brotli, Zstandard, weighted preferences and
identity, and decodes the embedded Brotli file at `/assets/health.txt` once.
The Worker bundle needs no npm `ws` package.

## What was measured (wrangler 4.176.0, workerd local)

| | Result |
|---|---|
| Size | `.wasm` 1.78 MB in release, 1.89 MB uploaded, **528 KB gzip**. The free plan allows 3 MB gzip, the paid one 10 MB. Debug is 2.97 MB, 766 KB gzip. |
| Start | In Node 22: compile 4 ms, instantiate and `main` 9 ms, first request 12 ms. Workers limit the start to 1 s of CPU. |
| `GET`, JSON body, typed 404, route 404 | as on every other engine |
| Upload of 5 MB, and a chunked one | read as a stream, every byte counted |
| A response that is a stream (`json.lines`) | chunks arrive 50 ms apart, as made |
| 8 requests that wait at once, 6 that call `fetchClient` while others wait | all answered, no "I/O on behalf of a different request" error |
| A client that leaves during a stream | the handler's flow is cancelled: `CancellationException: The client is gone` |
| `HEAD` on a `GET` route | **404**: `routes` has no `HEAD` for a `GET`. Not specific to Workers. |

## What breaks when requests share coroutines (2026-12-21, wrangler 4.176.1)

`src/probes.kt`, under `/probe-…`. Issue 9 has the tables and what follows from them.

| | Result |
|---|---|
| Two requests take one `Mutex` (`/probe-locked/500` twice at once) | The one that waits is cancelled as hung, and the lock stays held for every later request. |
| Two requests of 3000 `yield()` at once, with others that call `fetchClient` | Those others and one of the two are cancelled as hung, and the isolate stays stuck. |
| `GlobalScope.launch` of 40 `yield()` with no `waitUntil` (`/probe-floating/40`) | It never finishes, and the isolate stays stuck. |

The local workerd enforces the rules about requests, and not the limits: 600 ms of CPU and a `waitUntil` of 45 s both ran.

## What repairs it locally

`worker.mjs` answers `/js/fresh?timers=as-is|same-turn&dispatcher=default|same-turn|of-request&keep=0|1|2|3` with a new Kotlin
runtime in that configuration, and `/js/state` with what the dispatcher asked the runtime for since then.

| Configuration | Result |
|---|---|
| `timers=same-turn`: a `setTimeout(…, 0)` runs as a microtask | The rows of 3000 `yield()` and of `/probe-floating` pass. The lock does not. |
| `dispatcher=same-turn`: one `SameTurn` for all requests | The same. |
| `dispatcher=of-request&keep=1`: an `OfRequest` and a timer of its own for each request | The lock passes too, also in the middle of a streamed body (`/probe-locked-stream/300`) and when its holder leaves (`/probe-locked-ticks/100`). `Dispatchers.Default` inside a request (`/probe-default/100`) still hangs after `/probe-floating`. |
| `timers=same-turn&dispatcher=of-request&keep=1` | Every probe passes, and 400 mixed requests do. |
| `…&keep=3`: a beat every 100 ms in place of the timer | The same. A request that the runtime drops while it holds the lock (`/probe-dropped`, `/probe-dropped-fetch`) keeps it for good. |
| `…&keep=2`: that beat, and requests unwind one whose beat stopped | The dropped request is cancelled by another after three beats, its `finally` runs, and the lock is free. No request that lived was unwound, also under `/probe-burn/400`. |

`/js/instances?n=500&serve=1` starts 500 new instances of the module and asks each for `/health`: about 1 ms each.
Issue 9, "What makes them work", has what this does not repair.

## What is missing for a real Worker

1. **`env` and `ctx` do not reach a handler.** `fetchHandler` gives the handler the `Request` only. Bindings (KV,
   D1, R2, secrets, other Workers) arrive in `env`, per request, and `ctx.waitUntil` is how work outlives the
   response. A handler cannot read a secret today, other than through a global that `worker.mjs` sets.
2. **The scope is `GlobalScope`.** After the response, a Worker may be frozen or evicted; a coroutine left running
   is not guaranteed to finish. `waitUntil` is the way to keep it.
3. **The client's address** is the header `CF-Connecting-IP`; `connection()` is `null` (as `docs/engines.md`, 8.3, says).
4. **No build step for the Worker.** `worker.mjs` points into `build/tasks/…`. A toolchain product for Workers, or
   a template that the toolchain copies, would remove it.
