# 9. `env` and `ctx` of a Cloudflare Worker

The [workerd probe](https://github.com/nomisRev/Okapi/tree/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/cloudflare-worker)
below is preserved at the revision used before cleanup. Continue engine work on
[the Cloudflare branch](https://github.com/nomisRev/Okapi/tree/design/22-cloudflare).

**Status (2026-12-20): findings, thoughts and open questions only.** Simon: "I don't think we want to do anything
except write down our findings / thoughts/ open questions". Nothing is built, and `experiments/cloudflare-worker` stays
a probe.

**2026-12-21:** [issue 22](22-http-cloudflare.md) proposes a module, `http-cloudflare`, and answers open questions 1, 5, 6, 7 and 9 below, as far as workerd
on a laptop can. It waits for Simon's answer.

## Problem

A Worker is a function that Cloudflare calls with three values:

```js
export default {
  fetch(request, env, ctx) { … }
}
```

- `request` is the `Request`. `fetchHandler` turns it into ours.
- `env` holds the **bindings**: variables and secrets (strings), KV, D1, R2, queues, Durable Objects, and other
  Workers (service bindings). It is the only way a Worker reaches a secret or a store.
- `ctx` is the **execution context**: `ctx.waitUntil(promise)` keeps the Worker alive after the response until the
  promise settles. Work left running without it may be frozen or dropped. `ctx.passThroughOnException()` also exists.

`fetchHandler(scope, handler)` takes the `request` only. So a handler can't read a secret or a store, and it has no way
to do work after its response. `experiments/cloudflare-worker` runs `http` in workerd (README there). It is a
prototype of the options below, and every snippet here ran in workerd with `wrangler dev` on 2026-12-20.

What `env` is, measured:
- **One object for the isolate**, not one per request. Cloudflare also gives it to the module, without a request:
  `import { env } from 'cloudflare:workers'` read `GREETING` at load time in the prototype.
- **Typed in Kotlin/Wasm by the user**, as any JavaScript API is, with external interfaces:

```kotlin
external interface KvNamespace : JsAny {
    fun get(key: String): Promise<JsString?>
    fun put(key: String, value: String): Promise<JsAny?>
}

external interface Env : JsAny {
    val GREETING: String   // [vars] or a secret
    val NOTES: KvNamespace // [[kv_namespaces]]
}
```

## Question 1: how the bindings reach a handler

### A. The app is a function of what it needs, made once (chosen, 2026-12-20)

As `example.app(issuer: HttpClient)` is today. The Worker hands the bindings to that function, once, and handlers
close over typed values. A handler never sees `JsAny`, and the same `notes(…)` runs on Netty with another `Notes`.

```kotlin
class Notes(private val kv: KvNamespace) {
    suspend fun get(id: String): String? = kv.get(id).await<JsString?>()?.toString()
    suspend fun put(id: String, text: String) { kv.put(id, text).await<JsAny?>() }
}

fun notes(hello: String, notes: Notes): HttpHandler = routes(
    readNote.server { id -> notes.get(id) ?: raise(Unit) },
    writeNote.server { (id, text) -> notes.put(id, text); "saved" },
    greeting.server { hello },
)

// In the library: the app is made when the first request brings `env`, and answers every request.
@JsExport
fun serve(request: JsAny, env: Env, ctx: ExecutionContext): Promise<JsAny?> = worker(request, env, ctx)

private val worker = worker<Env> { env -> notes(env.GREETING, Notes(env.NOTES)) }
```

```js
// worker.mjs
export default { fetch: (request, env, ctx) => instance.exports.serve(request, env, ctx) };
```

Variant A2 makes the app when the module loads, from `cloudflare:workers`, and not at the first request. Then
`worker.mjs` calls `instance.exports.start(env)` once. The first request is not slower, and a binding that is missing
fails at deploy and not at the first request. It needs the import, which is Cloudflare-only, in `worker.mjs`.

### B. The bindings in the coroutine context, as `connection()`

```kotlin
readNote.server { id ->
    val env = bindings<Env>() ?: error("Not in a Worker") // unchecked: Env is what the caller says
    Notes(env.NOTES).get(id) ?: raise(Unit)
}
```

Each handler reaches for the platform. The type is an unchecked cast, and the same handler fails on Netty at run
time. `Connection` works this way because the peer is a fact of the exchange. The bindings are a fact of the
deployment, and A gives them once.

## Question 2: work after the response

Open. Simon on A below (2026-12-20): "I am unsure on the behavior between normal engine and worker. Not sure we
want to pollute core modules with this". C keeps it out of `http`.

### C. A function that the Worker gives the app, as it gives the bindings

Nothing in `http`, and no rule for the engines. `worker(…)` hands the app a plain function type next to `env`. The
Worker's function reads `ctx` from the exchange it runs in, through an element internal to `http-fetch`. On Netty,
whoever builds the app passes what they want there, for example a launch in a scope they own. Ran in workerd.

```kotlin
typealias AfterResponse = suspend (block: suspend () -> Unit) -> Unit // the app's, or http-fetch's

fun notes(hello: String, notes: Notes, afterResponse: AfterResponse): HttpHandler = routes(
    writeNote.server { (id, text) ->
        notes.put(id, text)
        afterResponse { audit.log("note $id saved") }
        "saved"
    },
)

private val worker = worker<Env> { env, afterResponse -> notes(env.GREETING, Notes(env.NOTES), afterResponse) }

// On Netty: the app's owner says what "after" means.
val app = notes(hello, notes(db)) { block -> background.launch { block() } }
```


### A. `afterResponse { }` on every engine (recommended)

Not specific to Workers: a function in `http`, read from the coroutine context of the exchange, as `connection()` is.

```kotlin
writeNote.server { (id, text) ->
    notes.put(id, text)
    afterResponse { audit.log("note $id saved") } // runs after the response is sent
    "saved"
}
```

| Engine | What `afterResponse` does |
|---|---|
| Worker (`fetchHandler` with a `ctx`) | `ctx.waitUntil(scope.promise { block() })` |
| Netty, `nodeServer`, `denoServer` | launched in the scope of the server's exchanges, so a stop with `grace` waits for it (S2) |
| Called in memory, as in a test | `IllegalStateException`, or run at once. A decision. |

In the prototype, `afterResponse { delay(300); println(…) }` printed after `PUT /notes` had answered.

The name is mine. Alternatives: `later { }`, `waitUntil { }` (Cloudflare's name, but on Netty nothing waits),
`background { }`.

### B. `ctx` itself, for Workers only

```kotlin
executionContext()?.waitUntil(scope.promise { audit.log("…"); null })
```

The handler is tied to Cloudflare, and the user brings a scope.

## Question 3: where it lives

1. `worker<Env>(app)`, and `fetchHandler` with a `ctx`: in `http-fetch`. The `Later` element of `afterResponse` goes
   into the exchange, next to `Connection`, so a request allocates nothing more. The prototype builds a
   `fetchHandler` for each request because it cannot reach `exchange`.
2. `afterResponse`: in `http`, with an implementation in each engine (`docs/engines.md`, a new rule).
3. Types for KV, D1, R2 and the rest: not ours for now. The user writes the external interfaces they use, as above.
   An `http-cloudflare` module with them is a later choice. A service binding becomes an `HttpClient` through
   `fetchClient(fetch = env.OTHER)` once issue 11, item 6, is fixed.
4. `worker.mjs`, about ten lines, is the entry of a Worker. The toolchain's `.mjs` cannot be: it reads or fetches the
   `.wasm`. For now `docs/` shows it. Later, a toolchain product or a template could write it.

## Also in scope

- `scope`: `worker(…)` makes its own `SupervisorJob`. The user passes no `GlobalScope`, as the spike's `serve` does.
- The client's address: `CF-Connecting-IP`. `connection()` stays `null` (`docs/engines.md`, 8.3).
- `request.cf` (country, colo, TLS facts): not read. A later element, if a need comes.

## The edge of the world: a `WorkerApp`

Simon (2026-12-20): make "the edge of the world" Arrow's `SuspendApp`, so that a `CoroutineScope` is a resource of
the lifecycle, or copy it and improve it for this case, and possibly a `WorkerApp` that behaves differently.

`SuspendApp` (arrow-libs/suspendapp) runs a `main` until `SIGTERM` or `SIGINT`, cancels the app on either, and waits
`timeout` for the finalizers. On JS and Wasm, `runScope` keeps Node alive with a loop of `delay(1.hours)`.

Probed in workerd, while the module loads and before any request:
- `launch`, `yield`, `resourceScope` and `install` run;
- the first `delay` fails: "Disallowed operation called within global scope. Asynchronous I/O (ex: fetch() or
  connect()), setting a timeout, and generating random values are not allowed within global scope."
  The `resourceScope` released its resource with that failure.

So `SuspendApp` as it is cannot be the edge of a Worker: its heartbeat is a timer. A Worker also has no signal, no
shutdown and no exit, so a finalizer of the isolate never runs. Cloudflare's documentation also says that an I/O
object (a stream, a socket, a `fetch` in flight) belongs to the request that made it, and another request cannot use
it. Not probed here.

### Two lifetimes where a server has one

| | A server (JVM, Node, Deno) | A Worker |
|---|---|---|
| The app | the process. `SIGTERM` cancels it, and resources are released after `grace`. | the isolate. Made once, with no I/O and no timer while the module loads, and never released. |
| One request | an exchange of the engine | an exchange, and what `ctx.waitUntil` keeps alive after its response |
| Work after the response | a launch in the app's scope, which shutdown waits for | `ctx.waitUntil` |

### A thought, not a design: `ServerApp` and `WorkerApp`

Our own copy of `SuspendApp` for a server. Its timeout would be the engine's `grace`, not a second one, and it would
not call `process.exit`, so it can be tested. Next to it, a `WorkerApp` for the two lifetimes above. Work after the
response, and resources for one request, would be members of the scope that each edge gives its block, as `exitApp`
is a member of `SuspendAppScope`. Then nothing goes into `http` or into the contract of the engines. That answers the
doubt on option A of question 2. The names are mine.

```kotlin
fun main() = ServerApp {
    val db = install({ Database.connect(url) }) { db, _ -> db.close() }
    nettyServer(app(db), Port(8080))  // a resource already: SIGTERM, then grace, then release
    awaitCancellation()
}

@JsExport
val worker = WorkerApp<Env> { env ->  // once for the isolate, while the module loads: no I/O
    val notes = Notes(env.NOTES)
    val sql = perRequest { install(connect(env.HYPERDRIVE)) { c, _ -> c.close() } }
    routes(
        writeNote.server { (id, text) ->
            notes.put(id, text)
            afterResponse { sql().insert(Audit(id)) }
            "saved"
        },
    )
}
```

An app that runs on both would still take these as parameters, `app(db, afterResponse)`, and each edge would pass its own.

## What the local runtime enforces (2026-12-21)

`wrangler dev` runs workerd, and it needs no account. Probed with wrangler 4.176.1 and `compatibility_date = "2026-12-01"`,
first in plain JavaScript and then with `experiments/cloudflare-worker/src/probes.kt`.

The rules about requests are enforced locally, with the errors that Cloudflare documents:

| Probe (JavaScript) | Result |
|---|---|
| A stream of one request, read by another | "Cannot perform I/O on behalf of a different request." |
| A `fetch` in flight of a request that has ended, awaited by another | "This promise was created by a request that has since ended, so it can never settle." |
| A request that waits for a promise that only another request settles | cancelled at once: "…detected that your Worker's code had hung and would never generate a response" |
| A timer or a `fetch` left running with no `waitUntil` | never runs once the response is sent. A timer of 0 ms does not run either. |
| The same work given to `ctx.waitUntil` | runs |

The limits are not: a request burned 600 ms of CPU, and a `waitUntil` ran for 45 s. So the limits, eviction, several
isolates and the upload itself need an account. The rules above do not.

### Coroutines of several requests

workerd has `process.nextTick`, so `Dispatchers.Default` is the `NodeDispatcher` of kotlinx-coroutines 1.11.0. All requests
share its one queue. It runs the queue in the turn that enqueued, and after 16 steps it goes on in a `setTimeout(0)`
(`MessageQueue.yieldEvery`). That timer belongs to the request that was running, it is dropped when that request ends,
and the queue then never runs again. Counted in `worker.mjs`, which wraps `setTimeout`: in the stuck isolate of the third
row 374 timers of 0 ms were set and 373 ran, and in the fourth row one was set and none ran.

| Probe (Kotlin, `fetchHandler(GlobalScope, …)`) | Result |
|---|---|
| Two requests take one `Mutex` | The one that waits is cancelled as hung. The lock then stays held: every later request that takes it is cancelled. The log shows that the request that was given up still gets the lock when the holder unlocks, and then never ends. What fits, and was not observed: it resumed in the holder's turn, so the timer of its `delay` is the holder's, and goes with it. |
| One request of 3000 `yield()`, with 6 that call `fetchClient` and 6 that `delay` | all answered |
| Two requests of 3000 `yield()`, with the same 12 | The 6 that call `fetchClient` and one of the two are cancelled as hung. Afterwards every request that suspends through the dispatcher is cancelled, until the isolate is replaced. Twice out of two runs. |
| `GlobalScope.launch { repeat(40) { yield() } }` with no `waitUntil` | It never finishes, and afterwards every request that suspends through the dispatcher is cancelled. |

A handler that does not suspend, and one that only waits in `delay`, still answered in a stuck isolate: neither goes through the queue.
The runs of 2026-12-20 passed because no request took more than 16 steps in one turn.

A request that the runtime gives up is neither resumed nor cancelled: its coroutine stays where it was, no `finally` runs,
and what it holds stays held.

### What makes them work

Three measures, each probed alone and together (`probes.kt`, and `worker.mjs` for `/js/fresh?timers=…&dispatcher=…&keep=…`,
which starts a new Kotlin runtime in the same isolate). All three are needed:

| Measure | What it repairs | What shows that it is needed |
|---|---|---|
| **The queue of a dispatcher never waits for a timer.** Either `setTimeout(…, 0)` runs as a microtask, which repairs `Dispatchers.Default` itself, or the requests run on a dispatcher that drains in the turn that enqueued (`SameTurn`). | The two requests of 3000 `yield()`, the work left with no `waitUntil`, and 400 mixed requests: all answered. As it is today, 239 of those 400 were cancelled. | With the two measures below and timers as they are, work left on `Dispatchers.Default` still sticks its queue: a later `withContext(Dispatchers.Default)` got no answer in 5 s. |
| **A dispatcher for each request, whose steps run in turns of that request** (`OfRequest`). It is woken through a promise that the request made: the runtime runs what follows a promise in the request that made it, whoever settles it. | A step that another request asks for, by releasing a lock, runs as the request that waits, so what it opens is its own. | On one `SameTurn` for all requests, two requests on one `Mutex` fail as on `Dispatchers.Default`. |
| **A timer of its own for each request, for as long as its exchange runs.** The runtime calls a request hung when nothing of its own is pending. | A request that waits for another is left alone. | `OfRequest` without it: the one that waits is cancelled as hung, and the lock stays held. With a timer only until the response is there: requests that wait in the middle of a streamed body are cancelled. `ctx.waitUntil` of a promise in its place: cancelled (JavaScript). |

With all three, every case answered, and the same requests answered one at a time afterwards:

- two requests on one `Mutex` held over a timer, and two and five on one held over a call with `fetchClient`: each had the lock in turn;
- three streamed responses that take the lock in the middle of the body;
- the holder of the lock leaves while it writes its body: the runtime aborts its signal, the exchange is cancelled,
  the lock is released and the two that waited got it;
- two requests of 3000 `yield()` with 12 others, and `Dispatchers.Default` used inside requests after work was left on it;
- 4 streamed responses, 4 uploads of 3 MB in chunks and 6 calls at once, and 6 clients that leave in the middle;
- 400 mixed requests, 20 at a time; and 10 rounds of 20 requests, 14 of them on the one lock and 2 of those with a
  client that leaves: 140 took the lock, 20 were cancelled, none was called hung.

What these measures do not repair, and what they cost:

- **A request that the runtime drops while it holds a lock keeps it for good**, unless the others unwind it: see the
  next section. Locally that no longer happens by itself. On
  Cloudflare a request can be dropped for its CPU limit, and "when the client disconnects or the response is complete,
  tasks associated with that request may be canceled" (limits page, read on 2026-12-21). The signal of the request is aborted when the client
  disconnects, from compatibility date 2026-11-17 (request page), and an abort cancels the exchange, which unlocks.
  Whether that abort always comes first is not something the local runtime shows: here a client that left before the
  response, or while nothing was written, was not noticed at all, and its request ran to its end.
- **A request that really hangs is no longer told so.** With a timer of its own it waits until its client leaves, where
  the runtime would have answered 500 at once.
- **An object of I/O still belongs to its request.** A stream, or a call in flight, of one request cannot be used by
  another, with any dispatcher.
- **The timer in place of `ctx.waitUntil`, and the changed `setTimeout`, are workarounds.** The first rests on how the
  runtime decides that a request hangs. The second changes a global, or one entry of the imports that kotlinx-coroutines
  generates (`kotlinx.coroutines.setTimeout_$external_fun`), which is a name of theirs.

### A dropped request, unwound by the ones that are still there

A dropped request is not a matter of Kotlin. In JavaScript too, the `finally` of an `async` function did not run for a
request that was given up as hung, nor for work that was left running when the response was sent. For the same work
given to `ctx.waitUntil` it ran. The runtime ends a request as a system ends a process, but what the request shared
with the others stays.

So the others can do what the runtime does not. Probed as `Alive` in `probes.kt` (`keep=2`):

- every request counts beats with a timer of its own, every 100 ms. That timer is also the one that keeps the runtime
  from calling it hung. A dropped request has no timers any more;
- a request whose count did not move over three beats of another is taken for dropped. That other cancels it, and
  from then on the steps of the dropped one run in the turn of whoever asks for them. Its `finally` blocks run there.

| Probe | With the beat alone (`keep=3`) | With the unwinding (`keep=2`) |
|---|---|---|
| The runtime gives a request up as hung while it holds the lock; two more ask for the lock | The lock stays held: the two, and one later, got no answer in 5 s. | After three beats one of the two cancels it with "The runtime dropped this request", its `finally` unlocks, and all three had the lock. |
| A request ends while work of it holds the lock in the middle of a call of 3 s | the same | The same. Cancelling a call of a request that is gone, from the turn of another, raised nothing. |
| Requests that are not dropped | | None was unwound: in every case of the section above, and while two clients burned CPU in turns, in steps of 0.1 s and of 0.38 s, with 7 requests waiting. |

What this gives is weaker than what a server gives:

- **Late.** A `finally` of a dropped request runs when another request has lived for three beats next to it, so
  0.3 s after someone waits, and not before. If the isolate goes first it never runs, but then what it would have
  put right is gone too.
- **In the turn of another request.** It can put right what is Kotlin's: a lock, a count, an entry in a map. It cannot
  use what the dropped request had open, which the runtime has taken back.
- **On a sign and not on a fact.** A request that lives and does not beat for three beats of another would be cancelled
  wrongly. That did not happen here, also under CPU, and the three beats can be more.
- The runtime prints one warning when the response of an unwound request is settled from the turn of another:
  "A promise was resolved or rejected from a different request context than the one it was created in."
- Probed where a request is dropped as hung, and where it ends with work left. Not on Cloudflare, where a request is
  dropped for a client that left and for its CPU limit.

The other way out is **a Kotlin runtime for each request**: a new instance of the module, so no queue, lock or global is
shared. Measured in the same isolate: 500 instances started in 0.48 to 0.59 s, and 500 started and asked for `/health`
in 0.59 to 0.77 s, so about 1 ms a request on this machine, for a module of 2.05 MB. Nothing then lives from one request
to the next: no cache of keys, and the app is built for every request.

What follows for any design of a Worker edge:

- **The edge has to give every request a dispatcher of its own**, and keep the queue of `Dispatchers.Default` from waiting for a timer. `Dispatchers.Default` cannot carry the requests of a Worker.
- **What requests share should not make one wait for another.** With the measures above a `Mutex` that requests share works locally, but a request that Cloudflare drops takes the lock with it. `Jwks` of `http-jwt` takes a `Mutex` while the keys are read for the first time (`auth/http-jwt/src/Jwks.kt`). Not run with `Jwks` itself.
- **Work that outlives the response has to be given to `ctx.waitUntil`**, or it is dropped.

### How JavaScript on Workers reads the keys of an issuer (read on 2026-12-21)

- `jose` 6.3.1 (`src/jwks/remote.ts`) keeps the keys in memory and lets callers share one fetch in flight, `pendingFetch`.
  On Cloudflare Workers it does not. Its comment: "Do not assume a fetch created in another request reliably resolves",
  with its issues 355 and 509. Then `if (pendingFetch && isCloudflareWorkers()) { pendingFetch = undefined }`. So each
  request that needs the document fetches it, and what requests share is the keys that arrived.
- Cloudflare's page on validating a token of Access makes the key set inside `fetch`, so for every request, where its
  example for Node makes it once. "By default, Access rotates the signing key every 6 weeks", and the page says to
  validate against the endpoint and not against a saved key.
- Hono's `jwk` middleware fetches `jwks_uri` for every request that it verifies. Its source has no cache.

None of them lets a request wait for another. `Jwks` of `http-jwt` does, in two places: `tryLock` while old keys are
read again, and `withLock` while no document was read yet or a `kid` is unknown.

### And how servers read them (sources read on 2026-12-22)

Asked because a server could read the keys once, before it listens, where a Worker cannot: it has no I/O at load.

| | First read | Callers at the same time | Read again |
|---|---|---|---|
| Go, `coreos/go-oidc` v3 | Discovery when the provider is made, and its failure is returned. The keys at the first verification. | Share one request: "inflight suppresses parallel execution of updateKeys". | For a `kid` it has not seen. No loop. |
| Go, `auth0/go-jwt-middleware` | At the first verification. Making the provider does no I/O. | `fetchMu sync.Mutex // Ensures only one fetch per URI at a time` | In the background, started by a request once the keys are past 80% of 15 minutes. |
| Go, `MicahParks/jwkset` `jwksclient` | `New` "returns after the first fetch of every source". A first fetch that fails "does not stop `New`: it is retried in the background", unless `RequireFirstFetch`. | Share the fetch in flight. | A goroutine for each source, every hour. For an unknown `kid` at most once in five minutes. |
| Rust, `jwt-authorizer` | Discovery in `build().await`, and its failure is an error. The keys at the first verification. | A `tokio::sync::Mutex` held across the fetch. | On demand, for a key that is not found. No task. |
| Rust, `axum-jwks` | The constructor awaits the fetch and returns its failure. | No lock: the keys are a map. | Never, as far as its source shows. |
| Rust, `tower-oauth2-resource-server` | Discovery in `build().await`: "otherwise startup will fail". The keys by a task that `build` starts and does not wait for. | A request never fetches. | That task, every 60 s. A failure is logged. |
| Spring Security | Deferred to the first request with a token: "Resource Server startup is not coupled to the authorization server's availability." | not shown | "caches in-memory the authorization server's JWK set for 5 minutes" |

axum has nothing of its own, and the `jsonwebtoken` crate reads a key set and does not fetch one. What `MicahParks/keyfunc`
itself does when it is made could not be read from its source.

Three shapes: read at the first request and let callers share that request (what `Jwks` does), read when the program
starts, and a task that owns the keys so that no request reads them. Where the read is at the start, a failure either
stops the start or is put up with, and then a request has to be able to read the document after all.

## Open questions

1. **Work after the response** (question 2): A, B, C, or a member of a `WorkerApp`'s scope. Simon's doubt about A: the
   behaviour differs between a server and a Worker, and it would be in the core modules.
2. **Depend on `SuspendApp`, or copy it?** A copy because of the reasons above. A dependency keeps one edge for Arrow
   users. Is `SuspendApp`'s `process.on` there on Deno? Not checked.
3. **Where an edge would live:** a new module (`http-app`), or `WorkerApp` in `http-fetch` and no `ServerApp` yet.
4. **When the isolate's block runs.**
   - At load, with `import { env } from 'cloudflare:workers'` in `worker.mjs`: I/O there is refused, and a missing binding fails at deploy.
   - At the first request: I/O is allowed, but what it opens belongs to that request (if Cloudflare's documentation holds) and fails for every later one.
5. **Resources for one request** (`perRequest`): needed now, or only when a binding that holds a connection comes up (Hyperdrive, `connect()`)?
6. **An I/O object used by a request that did not make it.** Answered on 2026-12-21: it fails in local workerd as the
   documentation says. See "What the local runtime enforces".
7. **The dispatcher on Wasm** (issue 11, item 7): all requests share one queue. Answered on 2026-12-21: it fails in local
   workerd once a request takes more than 16 steps in a turn, and it can leave the isolate stuck. A dispatcher for
   each request, a timer for each request and a queue that never waits for a timer repair it locally: see "What makes
   them work". Open: whether to build on these three, with or without the unwinding of dropped requests, or on a Kotlin
   runtime for each request.
8. **The entry `worker.mjs`:** documented, made by a template, or made by the toolchain.
9. **Types for bindings** (KV, D1, R2, queues): the user's external interfaces, or an `http-cloudflare` module.
10. **Deploying for real:** nothing was deployed. Before anyone relies on these results, deploy once to an account.
    The limits and the version of V8 are then those of Cloudflare and not of the local workerd. The rules about
    requests are enforced by the local workerd too (2026-12-21), so they need no deploy to be probed.
    What only a deploy shows: what becomes of a request whose client leaves (is its signal aborted before its work is
    dropped, and does a `finally` then run), what becomes of the isolate when a request passes its CPU limit, and
    whether the timer that keeps a request from being called hung is honoured there as it is locally. And whether the
    timers of a request that Cloudflare drops stop, which is what the unwinding goes by.
