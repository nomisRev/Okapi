# 9. `env` and `ctx` of a Cloudflare Worker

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
6. **An I/O object used by a request that did not make it.** The documentation says it fails. Probe it before a design relies on it.
7. **The dispatcher on Wasm** (issue 11, item 7): all requests share one queue. 24 concurrent requests in workerd
   showed no error. Check it on Cloudflare itself before a design relies on it.
8. **The entry `worker.mjs`:** documented, made by a template, or made by the toolchain.
9. **Types for bindings** (KV, D1, R2, queues): the user's external interfaces, or an `http-cloudflare` module.
10. **Deploying for real:** nothing was deployed. Before anyone relies on these results, deploy once to an account.
    The limits, the version of V8 and the rule on I/O across requests are then those of Cloudflare and not of the
    local workerd.
