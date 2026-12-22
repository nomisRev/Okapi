# Kotlin/Wasm on Cloudflare Workers

A prototype for HTTP Workers. Start with [the greeting app](../example-cloudflare/src/Worker.kt).
From the repository root, with the Kotlin toolchain, Node 22 or later and npm installed, run

```sh
http-cloudflare/worker dev
```

Open [localhost:8787/hello/Ada](http://localhost:8787/hello/Ada). The response is `Hello, Ada!`.
Wrangler runs workerd locally. The first run of `npx` may download Wrangler.

## Write a Worker

Copy [example-cloudflare](../example-cloudflare) under a new name, add its directory to
[project.yaml](../project.yaml) and change the name in `wrangler.toml`. Pass the new directory as
the second argument, e.g. `http-cloudflare/worker dev my-worker`.

The toolchain builds a `wasm-js/app`. Keep the empty `main()` and export a function named `worker`.
For a Worker without bindings, the whole application can be as small as

```kotlin
@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import http.*
import http.Method.GET
import http.cloudflare.workerApp

val health = Endpoint(GET, "health", ok(text()))

@JsExport
fun worker() = workerApp {
    routes(health.server { "up" })
}

fun main() {}
```

The [packaging command](worker) generates `build/worker/worker.mjs` inside the app. It imports the
precompiled Wasm and Kotlin's import object, starts Kotlin and calls `worker()` once per isolate.
Cloudflare then calls the returned object's `fetch` method for each request. The app has no listening
port or request loop. `http-fetch` handles HTTP, including streams and cancellation.

## Use bindings

Declare the resources in [Wrangler](https://developers.cloudflare.com/workers/runtime-apis/bindings/).
The example reads `GREETING` from `[vars]`. For a KV namespace called `NOTES`, add the binding
to the app's configuration and describe it in Kotlin. The names must match at run time.

```kotlin
external interface Env : JsAny {
    val NOTES: KvNamespace
}

val read = Endpoint(GET, "notes" / Path.string("id"), ok(text()), case(Status.NotFound))

@JsExport
fun worker() = workerApp<Env> { env ->
    routes(read.server { id -> env.NOTES.get(id) ?: raise(Unit) })
}
```

Import `http.cloudflare.KvNamespace` and `http.cloudflare.get`. See the [local test app](../http-cloudflare-live/src/Worker.kt)
and [its configuration](../http-cloudflare-live/wrangler.toml) for text reads, writes and deletes.
Its local namespace ID is a placeholder. Keep that app local.

The route builder runs on first use and again if the identity of the bindings object changes.
Store the bindings themselves in the routes. Avoid caching derived secrets or keeping a request's
I/O in shared state. Concurrent requests can use the same routes. A service shared with Netty can
take its own storage interface, with the KV implementation supplied here.

Use `background { ... }` inside a handler for work such as logging. It registers a promise with the
current request's [waitUntil](https://developers.cloudflare.com/workers/runtime-apis/context/#waituntil).
It may start before the response, and the platform can stop it. Await a write before returning
success if the client relies on it. Do not retain request or response streams in background work.

## Verify and package

| Command | What it does |
|---|---|
| `./kotlin test -m http-cloudflare` | Tests route reuse, changing bindings and waitUntil in a browser |
| `http-cloudflare/worker check` | Builds the example and test app and runs both in local workerd on temporary ports with fresh KV storage |
| `http-cloudflare/worker build` | Prepares the release files in `example-cloudflare/build/worker` |
| `http-cloudflare/worker dry-run` | Also bundles the example in `example-cloudflare/build/bundle` without uploading |
| `http-cloudflare/worker deploy my-worker` | Publishes the named app using the configured Wrangler account |

Only `deploy` publishes. Check the Worker name, account and resource IDs first. The prototype was
tested locally. Production limits, eviction and rotation of bindings in a live isolate remain untested.

## Concurrency and limits

A coroutine that wakes another request must resume it in its own Cloudflare I/O context.
The [dispatcher](src/RequestDispatcher.kt) registers a promise continuation in the waiting request
before another request can wake it. Keep the inherited dispatcher for Worker I/O. Switching to
`Dispatchers.Default` bypasses this protection.

Workerd can declare a request hung if all it does is wait for another request. A timer keeps
the exchange alive until its job ends, including the last streamed byte or cancellation. Background
jobs do the same for their own lifetimes. This workaround also hides genuine deadlocks from the
runtime's hang detector. Bound waits where the application knows a deadline. An isolate that loses a
request without cancellation can still retain a locked mutex. Never rely on another request reaching
the same isolate. The tests deliberately arrange this locally to exercise resumption.

See [issue 9](../issues/9-workers-env-and-ctx.md) for the failure cases and
[issue 22](../issues/22-http-cloudflare.md) for the wider proposal. The workerd checks exercise
the adapter. Plain `fetchHandler` keeps its existing dispatcher and lifecycle.
