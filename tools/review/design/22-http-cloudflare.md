# 22. `http-cloudflare`: a module for Cloudflare Workers

The [engine branch](https://github.com/nomisRev/Okapi/tree/design/22-cloudflare/http-cloudflare)
contains the adapter and the [live checks](https://github.com/nomisRev/Okapi/tree/design/22-cloudflare/http-cloudflare-live).
Follow [issue 22](https://github.com/nomisRev/Okapi/issues/22) for the API decision.
The earlier patch and commands below use the original workerd checkout.

**Status (2026-12-21): a proposal, waiting for Simon's answer.** Nothing is built in the library. The code below was tried in
a copy of this repository, which is kept as a patch: [`22-http-cloudflare.diff`](22-http-cloudflare.diff). It ran in
workerd, the runtime of Workers, on a laptop. **Nothing was deployed to Cloudflare.**

Simon asked for it on 2026-12-21:

> We have a goal to build proper Cloudflare support. Can you do a http-Cloudflare module with support for common features?
> Bindings (KV, D1, R2, queues, other Workers) are values on env. There is nothing to open or close.
> ?? I have no idea how this works, and should be isolated in a separate module. Before you do anything propose the Kotlin
> solution to me, and explain how it works.

So a separate module is decided, and its shape is not. This issue builds on [issue 9](9-workers-env-and-ctx.md), and answers
some of its open questions (see the end). `workerApp` and `background` are names that Simon used or accepted. **Every other name
here is a suggestion.**

## How a Worker works

A server is a process: it starts, opens a port and a pool of connections, serves, and shuts down. A Worker has none of that.

- **Cloudflare calls functions.** You upload a module that exports `fetch(request, env, ctx)`, and optionally `scheduled` (cron) and
  `queue` (messages). There is no `main` that waits, no port and no shutdown.
- **The module stays in memory between requests**, in an *isolate*: a small sandbox, of which there can be many, all over the
  world. One isolate serves many requests, also at the same time, on one thread. Cloudflare drops an isolate whenever it wants
  and tells nobody, so memory is a cache and never a store.
- **While the module loads, I/O and timers are refused**, and it has 1 second to load.

### Why there is nothing to open or close

A *binding* is a resource that you declare in `wrangler.toml`, the configuration of the Worker:

```toml
[[d1_databases]]
binding = "DB"             # the name in `env`
database_name = "users"
database_id = "…"
```

Cloudflare then passes an `env` whose property `DB` is an object with methods to query that database. It has no address, no password
and no pool in it: the platform holds the connection and did the authorisation when you deployed. So `env.DB` is a value, as a string
is, and there is no `connect()`, no `close()` and no `Resource`.

Hyperdrive (your own Postgres or MySQL) is the exception. It gives a connection string, and a database driver makes a client from it
for each request.

### Two lifetimes

| | Made | Ends | May hold |
|---|---|---|---|
| The app | once for an isolate, from `env` | never told | bindings, routes, `HttpClient`s, plain values |
| A request | for each call | with its response, and what `ctx.waitUntil` keeps | streams, bodies, a `fetch` in flight |

What belongs to a request can't be used by another one: Cloudflare fails it with "Cannot perform I/O on behalf of a different
request". That is a rule of the platform, and the next section is about where it hurts coroutines.

## Fix first: requests that wait on each other

**A Worker fails today when one request waits for work of another.** 12 requests that awaited one shared `Deferred`, and then read KV:

| Dispatcher | 200 | 500 |
|---|---|---|
| `Dispatchers.Default`, as `http-fetch` uses it | 1 | 11 |
| one dispatcher for each request | 12 | 0 |

Why: on Wasm all coroutines share one queue. The request that completes the `Deferred` also resumes the others, so their code runs inside
*its* call, and Cloudflare refuses their I/O. Requests that do not wait on each other are fine: 40 at once, with 20 writes
and reads of KV each, all answered. That fits the README of `experiments/cloudflare-worker`, whose requests waited at the same time but not on each other, and saw no error.

The fix is a dispatcher that each request makes. It waits on a promise that this request created, and Cloudflare runs what
follows a promise in the request that created it (seen in workerd, not found in the documentation):

```kotlin
private fun gate(run: () -> Unit): JsAny =
    js("(() => { let open; new Promise(r => { open = r; }).then(() => run()); return open; })()")
private fun open(gate: JsAny): Unit = js("void gate()")

class RequestDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    private var scheduled = false
    private var next = arm()
    private fun arm(): JsAny = gate { scheduled = false; next = arm(); repeat(queue.size) { queue.removeFirst().run() } }
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
        if (!scheduled) { scheduled = true; open(next) }
    }
}
```

- `Jwks` in `kmp-jwt` guards its fetch of the keys with a shared `Mutex`, so it should fail the same way when requests meet there. **Not tested.**
- The fix belongs in `http-fetch`, since `fetchHandler` has the problem without this module too.
- Not tested: the request that started the shared work ends or is cancelled before the work is done. The work was its I/O, so the
  others may then fail or hang.
- Not measured: what a promise for each round of dispatching costs.

## The features, most important first

"Ran" means that it ran in workerd with the patch; the snippets are shortened from it, with names that read better. The limits are Cloudflare's, read in its documentation on 2026-12-21.

| | Feature | State |
|---|---|---|
| 1 | The Worker, variables and secrets | ran (a variable; a secret arrives the same way) |
| 2 | Work after the response | ran |
| 3 | D1, a SQL database | ran |
| 4 | KV, a key-value store | ran |
| 5 | R2, files | ran, with a known length only |
| 6 | Other Workers | ran (a Worker bound to itself) |
| 7 | Queues | ran |
| 8 | Cron | ran |
| 9 | Durable Objects | ran |
| 10 | Rate limiting | ran |
| 10 | Secrets Store, Analytics Engine, static assets, cache | not tried |
| – | Hyperdrive, WebSockets, Workflows, Workers AI, Vectorize, email, images, browser | later |

### 1. The Worker, variables and secrets

```kotlin
external interface Env : JsAny {   // written by the user, next to wrangler.toml
    val GREETING: String           // a variable, or a secret
    val DB: D1Database             // these types come from http-cloudflare
    val NOTES: KvNamespace
}

private val app = workerApp<Env> { env ->
    routes(
        greeting.server { env.GREETING },
        readNote.server { id -> env.NOTES.get(id, json<Note>()) ?: raise(Unit) },
    )
}

@JsExport fun worker(): JsAny = app.export()
fun main() {}
```

The app is a function of `env`, made once, as decided in issue 9. The last expression of the block is the `HttpHandler`.
`env` belongs at this edge: an app that also runs on Netty takes its own `Notes`, and only this block knows KV.

- **`Env` is not checked against `wrangler.toml`.** A wrong name fails at run time, when the handler uses it.
- **A type of a binding is an external interface without members, and its operations are `suspend` extension functions.** So
  `env.NOTES` has the type of the library at once, with no wrapper to make. A member that returned a `Promise` would win over
  an extension of the same name.
- **A changed secret.** Cloudflare may keep an isolate when only bindings change, so an app that is made once could keep an old secret. The patch makes
  the app again when `env` is another object. Whether Cloudflare passes another object then is not known.
- `worker.mjs` stays, and is the same for every Worker but for the path of the `.wasm`. It loads the module and exports what `worker()` returns.
  The `.mjs` of the toolchain can't do it (issue 9, question 3).
- Size: 2.09 MB for the whole probe, 564 KB with gzip. Cloudflare allows 64 MiB, uncompressed, on both plans. The README of the experiment
  still says 3 MB and 10 MB with gzip.

### 2. Work after the response: `background`

```kotlin
writeNote.server { (id, note) ->
    env.NOTES.put(id, note, json<Note>())
    background { audit(id) }              // after the response, for up to 30 seconds
}
```

It is `ctx.waitUntil`. Without it Cloudflare may stop the work once the response is sent. The 30 seconds are shared by all of the request's work.

`background` is a member of the receiver of `workerApp`, and has a plain function type, so nothing goes into `http`. An app that also runs on Netty takes it as
a parameter, and its owner passes a `launch` in a scope that they own:

```kotlin
typealias Background = suspend (suspend () -> Unit) -> Unit

fun app(notes: Notes, background: Background): HttpHandler = …
```

### 3. D1, a SQL database (SQLite)

```kotlin
val users: List<User> = env.DB.query<User>("select * from users where name = ?", name)
val changed: Int = env.DB.execute("update users set name = ? where id = ?", name, id)
env.DB.batch {                            // one transaction: all of it, or nothing
    execute("insert into orders(id) values (?)", id)
    execute("update stock set n = n - 1 where item = ?", item)
}
```

A row is read into a `@Serializable` class, by the names of its columns. A batch whose second statement failed left no row.

- **SQL is a string**, so a mistake in it, a missing column or a parameter of a type that D1 can't take fails at run time.
- There is no transaction with code between its statements: D1 has only `batch`.
- **A `Boolean` comes back as 0 or 1**, and the decoder of the patch probably refuses that for a `Boolean` property. Not tested; it needs an answer before this ships.
- A number is a JavaScript number, so a `Long` above 2^53 loses digits. The patch refuses a `Long` as a parameter, at run time.
- 10 GB for a database (500 MB on the free plan), and 100 parameters for a query.

### 4. KV, a key-value store

```kotlin
env.NOTES.put("a", note, json<Note>(), expiresIn = 1.hours)
val note: Note? = env.NOTES.get("a", json<Note>())
val text: String? = env.NOTES.get("b")
```

The format is a `Body<A>`, the same value that an endpoint takes, so it is not tied to JSON.

- **Another location can read the old value for 60 seconds or more.** One write a second for each key. So it is for configuration and
  caches, and not for a counter or a lock.
- `expiresIn` is in the patch and was not tried. `delete` and `keys(prefix): Flow<String>` are planned, and not in the patch.

### 5. R2, files

```kotlin
putFile.server { (name, bytes) -> env.FILES.put(name, Content(bytes, length)); "stored" }
getFile.server { name -> env.FILES.get(name)?.content?.chunks() ?: raise(Unit) }
```

A file streams through and is never whole in memory (an isolate has 128 MB). 5 MB went in and came back the same. `get` gives a
`Stored`: its content, size and etag. No block and no `use`: what a request opened is released with it.

- **R2 refuses a stream without a length**, and `stream()` in an endpoint does not give one. `put` could then upload in parts of at least 5 MiB. Not built, not tested.
- A `Stored` that is kept for a later request fails there with a 500. The KDoc must say so.

### 6. Other Workers

```kotlin
val billing: HttpClient = env.BILLING.client()
val invoice = getInvoice.client(billing)  // the endpoint that the other Worker serves
```

A binding to a Worker is an `HttpClient`, so an `Endpoint` that both sides share is the typed contract, and `Raise` carries its errors. Cloudflare says
that such a call adds no latency and no cost. One request may lead to 32 calls of Workers at most.

Cloudflare's own RPC (methods on a JavaScript class) is left out: an endpoint does that already, and also works outside Cloudflare.

### 7. Queues

```kotlin
env.EMAILS.send(Email("ada"), json<Email>())

// in workerApp:
queue("emails", json<Email>()) { mail -> deliver(mail) }
```

If the block returns, the message is done. If it throws, that message alone is tried again, 3 times by default, and `max_retries` in `wrangler.toml` changes that.

- **A message can arrive twice**, so the work must bear that.
- The messages of a batch are handled at the same time in the patch. One after another is the other choice.
- The name of the queue must be the one in `wrangler.toml`. A wrong one fails when a message arrives.

### 8. Cron

```kotlin
// in workerApp:
cron("0 3 * * *") { cleanUp() }
```

The text must be the same as in `wrangler.toml`. One that the app does not know fails when it fires, with a 500. The log then said `[object Object]`, so an
exception of Kotlin must become a JavaScript `Error` before it leaves the module.

### 9. Durable Objects

An object with a name, of which exactly one exists in the world, with storage of its own: a room, a cart, a counter. It is the answer to
what KV can't do.

```kotlin
private val counter = durableObject<Env> { state, env ->
    routes(increment.server { val n = (state.get("n")?.toInt() ?: 0) + 1; state.put("n", "$n"); n })
}

@JsExport fun worker(): JsAny = app.export("Counter" to counter)

// the caller:
val n = increment.client(env.COUNTERS.client("room-1"))()
```

Each object is a small `HttpHandler`, reached with the same typed clients as another Worker.

- Kotlin/Wasm exports top-level functions and Cloudflare wants a class, so **each kind of object needs one line in `worker.mjs`**:
  `export const Counter = object('Counter')`.
- 20 increments at once gave 20 different numbers. **With a `delay` between the read and the write, updates were lost**: the object lets another request in while it waits for
  anything but its storage. So no `fetch` between a read and its write.
- Alarms, SQL in an object and its other storage types are not designed.

### 10. The small ones

- **Rate limiting**: `if (env.LIMIT.allows(user)) …`. With 3 for 60 seconds, the fourth and fifth were refused. It counts for each location, and approximately.
- **Secrets Store**: a secret shared by Workers. Unlike a secret in `env`, it is read with a `suspend fun get()`.
- **Static assets**: a binding with a `fetch`, so an `HttpClient` as in 6.
- **Analytics Engine**: `writeDataPoint`, which returns at once.
- **Cache**: the cache of the location, by request.

### Later

- **WebSockets**: `http` needs them first (PLAN). On Workers, those that many clients share live in a Durable Object.
- **Hyperdrive**: needs a driver in JavaScript, since no driver for Kotlin/Wasm is known. A client for each request.
- **Workflows, Workers AI, Vectorize, email, images, browser**: when someone needs one.

## What `http-fetch` must open

The module needs these, which are `private` or `internal` today. The patch makes them public:

| In `http-fetch` | For |
|---|---|
| `exchange(scope, handler, request, connection, origin)` | a scope and a context for each request |
| `leaving()` and `Leaving` | a `Flow` as a `ReadableStream`: files into R2 |
| `Arriving` | a `ReadableStream` as a `Flow`: files out of R2 |
| `ByteString.toJs()`, `JsAny.toByteString()` | bytes |
| `originOf(request)` | the origin of a request |

`fetchClient(origin, fetch = binding)` already takes another Worker, as it is.

## Decisions for Simon

1. **Build it as above?** The first version would be the dispatcher and 1–8, with a suite that runs in workerd, and Durable Objects after that.
2. **The shape of an app**: `cron(…)` and `queue(…)` are called in the block of `workerApp`, and its last expression is the `HttpHandler`.
   The alternative is a value with three parts, `Worker(http = …, crons = …, queues = …)`: nothing is registered by a call, and an app with cron only needs no handler.
   Recommended: the block, since `background` needs its receiver anyway.
3. **How `http-fetch` opens its parts**: public, or public with a `@RequiresOptIn` marker, so that a user does not find `Leaving` in completion.
   Recommended: the marker.
4. **Which of the names** to keep: `workerApp` and `background` are his; `cron`, `queue`, `query`, `execute`, `batch`, `client`, `allows`, `durableObject`, `Stored` are not.

## Open questions

1. A deployment to Cloudflare itself. Everything here is workerd on a laptop: one location, and local copies of KV, D1, R2 and the queue.
2. Does `env` become another object when only a binding or a secret changes?
3. The request that started shared work ends first (see "Fix first").
4. `Jwks` of `kmp-jwt` in a Worker, with many requests at once. Simon on 2026-12-22, when the lock was kept for servers
   ([issue 26](26-jwt-without-http.md)): "think of something else for Cloudflare (& co)". **Parked** by him later that day:
   "Let's park worker key set". What there is to choose from when it comes back, none of it run:
   - **The cache of Cloudflare holds the document.** A `fetch` with `cf: { cacheTtl: 3600 }` "forces Cloudflare to cache the
     response for this request, regardless of what headers are seen on the response" (Workers documentation, Request, read on
     2026-12-22). Each request then reads the document for itself and the data center answers most of them, so nothing of ours is
     shared and nothing waits. The pages do not say that requests that miss at the same moment become one request, nor that it
     holds for a host outside the zone of the Worker. The cache is of one data center. `fetchClient` has no way to give `cf` yet.
   - **The isolate keeps the keys, and not the read that is under way**, as `jose` does there. A request that finds no keys, or
     old ones, reads for itself and writes what it read. Keys in a global are data; what fails is a wait for another request.
   - **No read in a request.** A Cron Trigger reads the document into KV and a request takes it from there with `Key.jwks(text)`,
     or the document is a variable of the deployment, for an issuer whose keys change by hand.
5. A `Boolean` and a `Long` in D1.
6. A stream of unknown length into R2.
7. Who writes `worker.mjs`: a page of the documentation, a template, or the toolchain.
8. How the suite runs in CI: it needs Node and `wrangler`.

### What this answers of issue 9

| Its question | Answer |
|---|---|
| 1. Work after the response | `background`, a member of the receiver of `workerApp` (option C, and his name). Nothing in `http`. |
| 5. Resources for one request | not needed for 1–9: no binding holds a connection. Only Hyperdrive does. |
| 6. An I/O object in a request that did not make it | fails, as the documentation says (measured with a file of R2) |
| 7. One queue for all requests on Wasm | breaks when requests wait on each other. A dispatcher for each request fixes it in workerd. |
| 9. Types for the bindings | this module |

## Run it

In a copy of the repository, since the patch replaces the sources of the experiment (made on `3334075`):

```sh
patch="$PWD/tools/review/design/22-http-cloudflare.diff"
git worktree add ../typed-http-cloudflare 3334075 && cd ../typed-http-cloudflare
git apply "$patch"
./kotlin build -m cloudflare-worker -v release
experiments/cloudflare-worker/worker/check.sh       # about 10 seconds; needs Node
```

What it printed on 2026-12-21, with wrangler 4.176.1:

```
variable                           hello
KV put, get, miss                  204 {"text":"hi"} 404
D1 insert and query                [{"id":1,"name":"ada"}]
D1 batch that fails: rows left     []
R2, 5 MB there and back            same miss 404
other Worker                       via hello
Durable Objects x, x, y            1 2 1
rate limit, 3 in 60 s               3 ok; 2 too many;
cron, and one not in the app       200 500
40 at once, 20 KV rounds,           40 200;
40 at once, 20 KV rounds, own       40 200;
12 wait for one Deferred, plain     1 200; 11 500;
12 wait for one Deferred, own       12 200;
20 increments at once, async       20 different numbers
20 increments at once, async own   20 different numbers
20 increments at once, sync        20 different numbers
20 increments at once, sync own    20 different numbers
a stream kept for a later request  kept 500
```

"own" is the dispatcher for each request. The log also showed the message that was sent, the failing one tried twice (`max_retries = 1`), the work after the response, and the cron.
The patch is a probe, written to be short: `src/cloudflare.kt` in it is not meant to be copied into the module.

## Sources

Cloudflare: [bindings](https://developers.cloudflare.com/workers/runtime-apis/bindings/) ·
[context and `waitUntil`](https://developers.cloudflare.com/workers/runtime-apis/context/) ·
[limits of Workers](https://developers.cloudflare.com/workers/platform/limits/) ·
[how KV works](https://developers.cloudflare.com/kv/concepts/how-kv-works/) and [its limits](https://developers.cloudflare.com/kv/platform/limits/) ·
[D1 and its types](https://developers.cloudflare.com/d1/worker-api/) and [its limits](https://developers.cloudflare.com/d1/platform/limits/) ·
[R2 in a Worker](https://developers.cloudflare.com/r2/api/workers/workers-api-reference/) and [uploads in parts](https://developers.cloudflare.com/r2/objects/multipart-objects/) ·
[delivery of queues](https://developers.cloudflare.com/queues/reference/delivery-guarantees/) and [retries](https://developers.cloudflare.com/queues/configuration/batching-retries/) ·
[service bindings](https://developers.cloudflare.com/workers/runtime-apis/bindings/service-bindings/) ·
[cron](https://developers.cloudflare.com/workers/configuration/cron-triggers/) ·
[rules of Durable Objects](https://developers.cloudflare.com/durable-objects/best-practices/rules-of-durable-objects/) ·
[rate limiting](https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/) ·
[Hyperdrive](https://developers.cloudflare.com/hyperdrive/concepts/connection-lifecycle/).
Kotlin: [Wasm and JavaScript](https://kotlinlang.org/docs/wasm-js-interop.html).
