<!-- okapi-history-attachment:issues/22-http-cloudflare.diff -->
## Historical attachment: issues/22-http-cloudflare.diff

Original snapshot material; this is not a new review or authorization to apply the patch.

```diff
diff --git a/experiments/cloudflare-worker/src/bindings.kt b/experiments/cloudflare-worker/src/bindings.kt
deleted file mode 100644
index aaf7f6b..0000000
--- a/experiments/cloudflare-worker/src/bindings.kt
+++ /dev/null
@@ -1,62 +0,0 @@
-@file:OptIn(ExperimentalWasmJsInterop::class)
-
-import http.Endpoint
-import http.HttpHandler
-import http.Method.GET
-import http.Method.PUT
-import http.Path
-import http.Status
-import http.case
-import http.div
-import http.json
-import http.ok
-import http.routes
-import http.server
-import http.text
-import kotlin.js.Promise
-import kotlinx.coroutines.await
-import kotlinx.coroutines.delay
-import kotlinx.serialization.Serializable
-
-// The bindings of this Worker, as `wrangler.toml` declares them. The user writes these, as for any JavaScript API.
-
-external interface KvNamespace : JsAny {
-    fun get(key: String): Promise<JsString?>
-    fun put(key: String, value: String): Promise<JsAny?>
-}
-
-external interface Env : JsAny {
-    /** A variable of `[vars]`, or a secret: a string. */
-    val GREETING: String
-    val NOTES: KvNamespace
-}
-
-/** A typed store over the binding: the API does not see `JsAny`. */
-class Notes(private val kv: KvNamespace) {
-    suspend fun get(id: String): String? = kv.get(id).await<JsString?>()?.toString()
-    suspend fun put(id: String, text: String) { kv.put(id, text).await<JsAny?>() }
-}
-
-val greeting = Endpoint(GET, "greeting", ok(text()))
-val readNote = Endpoint(GET, "notes" / Path.string("id"), ok(text()), case(Status.NotFound))
-@Serializable
-data class Note(val id: String, val text: String)
-
-val writeNote = Endpoint(PUT, "notes", ok(text())) { json<Note>() }
-
-/** The app is a function of what it needs, as `example.app(issuer)` is: here a greeting and a store. */
-fun notes(hello: String, notes: Notes, afterResponse: AfterResponse): HttpHandler = routes(
-    readNote.server { id -> notes.get(id) ?: raise(Unit) },
-    writeNote.server { (id, text) ->
-        notes.put(id, text)
-        // After the response: the platform keeps the Worker for it, through `ctx.waitUntil`.
-        afterResponse { delay(300); println("after the response: note $id has ${text.length} characters") }
-        "saved"
-    },
-    greeting.server { hello },
-)
-
-private val serveNotes = worker<Env> { env, afterResponse -> notes(env.GREETING, Notes(env.NOTES), afterResponse) }
-
-@JsExport
-fun serveWorker(request: JsAny, env: Env, ctx: ExecutionContext): Promise<JsAny?> = serveNotes(request, env, ctx)
diff --git a/experiments/cloudflare-worker/src/cloudflare.kt b/experiments/cloudflare-worker/src/cloudflare.kt
new file mode 100644
index 0000000..7c47bda
--- /dev/null
+++ b/experiments/cloudflare-worker/src/cloudflare.kt
@@ -0,0 +1,147 @@
+@file:OptIn(ExperimentalWasmJsInterop::class)
+package http.cloudflare
+
+import http.*
+import http.fetch.*
+import kotlin.coroutines.*
+import kotlin.js.Promise
+import kotlin.time.Duration
+import kotlinx.coroutines.*
+import kotlinx.serialization.builtins.ListSerializer
+import kotlinx.serialization.json.Json
+import kotlinx.serialization.serializer
+
+external interface KvNamespace : JsAny
+external interface D1Database : JsAny
+external interface R2Bucket : JsAny
+external interface Queue : JsAny
+external interface Service : JsAny
+external interface RateLimit : JsAny
+external interface DurableObjectNamespace : JsAny
+external interface DurableObjectState : JsAny
+external interface ExecutionContext : JsAny { fun waitUntil(promise: Promise<JsAny?>) }
+
+// ── a Body<A> as text: the format is a value, as in an endpoint
+fun <A> Body<A>.textOf(value: A): String { val out = Outgoing(); write(value, out); return (out.body as Content.Bytes).toString() }
+fun <A> Body<A>.valueOf(text: String): A = read(Incoming(emptyMap(), QueryParameters.Builder().build(), Headers.Builder().build(), Content(text)))
+
+// ── KV
+private fun kvGet(kv: JsAny, key: String): Promise<JsString?> = js("kv.get(key)")
+private fun kvPut(kv: JsAny, key: String, value: String, ttl: Int): Promise<JsAny?> = js("kv.put(key, value, ttl > 0 ? { expirationTtl: ttl } : {})")
+suspend fun KvNamespace.get(key: String): String? = kvGet(this, key).await<JsString?>()?.toString()
+suspend fun KvNamespace.put(key: String, value: String, expiresIn: Duration? = null) { kvPut(this, key, value, expiresIn?.inWholeSeconds?.toInt() ?: 0).await<JsAny?>() }
+suspend fun <A> KvNamespace.get(key: String, body: Body<A>): A? = get(key)?.let(body::valueOf)
+suspend fun <A> KvNamespace.put(key: String, value: A, body: Body<A>, expiresIn: Duration? = null) = put(key, body.textOf(value), expiresIn)
+
+// ── D1
+private fun array(): JsAny = js("[]")
+private fun push(a: JsAny, v: JsAny?): Unit = js("void a.push(v)")
+private fun params(values: Array<out Any?>): JsAny = array().also { a -> values.forEach { push(a, when (it) {
+    null -> null; is String -> it.toJsString(); is Int -> it.toJsNumber(); is Double -> it.toJsNumber(); is Boolean -> it.toJsBoolean()
+    else -> throw IllegalArgumentException("D1 cannot bind $it") }) } }
+private fun d1All(db: JsAny, sql: String, params: JsAny): Promise<JsString> = js("db.prepare(sql).bind(...params).all().then(r => JSON.stringify(r.results))")
+private fun d1Run(db: JsAny, sql: String, params: JsAny): Promise<JsNumber> = js("db.prepare(sql).bind(...params).run().then(r => r.meta.changes)")
+private fun d1Prepare(db: JsAny, sql: String, params: JsAny): JsAny = js("db.prepare(sql).bind(...params)")
+private fun d1Batch(db: JsAny, statements: JsAny): Promise<JsAny?> = js("db.batch(statements)")
+@PublishedApi internal suspend fun D1Database.rows(sql: String, values: Array<out Any?>): String = d1All(this, sql, params(values)).await<JsString>().toString()
+@PublishedApi internal val rowJson = Json { ignoreUnknownKeys = true }
+suspend inline fun <reified A> D1Database.query(sql: String, vararg values: Any?): List<A> = rowJson.decodeFromString(ListSerializer(serializer<A>()), rows(sql, values))
+suspend fun D1Database.execute(sql: String, vararg values: Any?): Int = d1Run(this, sql, params(values)).await<JsNumber>().toInt()
+class Batch internal constructor(private val db: D1Database) { internal val all = array(); fun execute(sql: String, vararg values: Any?) = push(all, d1Prepare(db, sql, params(values))) }
+suspend fun D1Database.batch(block: Batch.() -> Unit) { d1Batch(this, Batch(this).apply(block).all).await<JsAny?>() }
+
+// ── R2
+class Stored(val content: Content, val size: Long, val etag: String)
+private fun r2Get(b: JsAny, key: String): Promise<JsAny?> = js("b.get(key)")
+private fun r2Put(b: JsAny, key: String, v: JsAny): Promise<JsAny?> = js("b.put(key, v)")
+private fun sizeOf(o: JsAny): Double = js("o.size")
+private fun etagOf(o: JsAny): String = js("o.httpEtag")
+private fun bodyOf(o: JsAny): JsAny = js("o.body")
+private fun fixed(s: JsAny, n: Double): JsAny = js("s.pipeThrough(new FixedLengthStream(n))")
+suspend fun R2Bucket.get(key: String): Stored? = r2Get(this, key).await<JsAny?>()?.let { Stored(Content.Stream(sizeOf(it).toLong(), Arriving(bodyOf(it)).chunks), sizeOf(it).toLong(), etagOf(it)) }
+suspend fun R2Bucket.put(key: String, content: Content): Unit = coroutineScope {
+    val value = when (content) {
+        Content.Empty -> "".toJsString()
+        is Content.Bytes -> content.bytes.toJs()
+        is Content.Stream -> { val l = leaving(); launch { l.send(content.chunks, content.length, "file") }
+            val n = content.length; if (n == null) l.stream else fixed(l.stream, n.toDouble()) }
+    }
+    r2Put(this@put, key, value).await<JsAny?>()
+}
+
+// ── Queues
+private fun qSend(q: JsAny, text: String): Promise<JsAny?> = js("q.send(JSON.parse(text), { contentType: 'json' })")
+suspend fun <A> Queue.send(value: A, body: Body<A>) { qSend(this, body.textOf(value)).await<JsAny?>() }
+private fun queueOf(b: JsAny): String = js("b.queue")
+private fun messagesOf(b: JsAny): JsArray<JsAny> = js("b.messages")
+private fun messageText(m: JsAny): String = js("JSON.stringify(m.body)")
+private fun ack(m: JsAny): Unit = js("m.ack()")
+private fun retry(m: JsAny): Unit = js("m.retry()")
+
+// ── other Workers and Durable Objects: an HttpClient
+fun Service.client(origin: String = "https://service"): HttpClient = fetchClient(origin, this)
+private fun byName(ns: JsAny, name: String): JsAny = js("ns.getByName(name)")
+fun DurableObjectNamespace.client(name: String): HttpClient = fetchClient("https://object", byName(this, name))
+private fun sGet(s: JsAny, key: String): Promise<JsString?> = js("s.storage.get(key).then(v => v ?? null)")
+private fun sPut(s: JsAny, key: String, v: String): Promise<JsAny?> = js("s.storage.put(key, v)")
+suspend fun DurableObjectState.get(key: String): String? = sGet(this, key).await<JsString?>()?.toString()
+suspend fun DurableObjectState.put(key: String, value: String) { sPut(this, key, value).await<JsAny?>() }
+private fun rl(r: JsAny, key: String): Promise<JsBoolean> = js("r.limit({ key }).then(o => o.success)")
+suspend fun RateLimit.allows(key: String): Boolean = rl(this, key).await<JsBoolean>().toBoolean()
+
+// ── one dispatcher for each request: a wake-up from another request goes through a promise that this request made
+private fun gate(run: () -> Unit): JsAny = js("(() => { let open; new Promise(r => { open = r; }).then(() => run()); return open; })()")
+private fun open(gate: JsAny): Unit = js("void gate()")
+class RequestDispatcher : CoroutineDispatcher() {
+    private val queue = ArrayDeque<Runnable>()
+    private var scheduled = false
+    private var next = arm()
+    private fun arm(): JsAny = gate { scheduled = false; next = arm(); repeat(queue.size) { queue.removeFirst().run() } }
+    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block); if (!scheduled) { scheduled = true; open(next) } }
+}
+private fun kvSyncGet(s: JsAny, key: String): JsString? = js("(s.storage.kv.get(key) ?? null)")
+private fun kvSyncPut(s: JsAny, key: String, v: String): Unit = js("void s.storage.kv.put(key, v)")
+operator fun DurableObjectState.get(key: String, now: Unit): String? = kvSyncGet(this, key)?.toString()
+fun DurableObjectState.set(key: String, value: String) = kvSyncPut(this, key, value)
+
+// ── the app
+class Later(val ctx: ExecutionContext, val scope: CoroutineScope) : AbstractCoroutineContextElement(Later) { companion object Key : CoroutineContext.Key<Later> }
+typealias Background = suspend (suspend () -> Unit) -> Unit
+class WorkerScope internal constructor() {
+    val background: Background = { block -> val l = currentCoroutineContext()[Later] ?: error("not in a Worker"); l.ctx.waitUntil(l.scope.promise { block(); null }) }
+    internal val crons = HashMap<String, suspend () -> Unit>()
+    internal val queues = HashMap<String, suspend (JsAny) -> Unit>()
+    fun cron(expression: String, block: suspend () -> Unit) { crons[expression] = block }
+    fun <A> queue(name: String, body: Body<A>, each: suspend (A) -> Unit) {
+        queues[name] = { batch -> supervisorScope { messagesOf(batch).toList().forEach { m -> launch {
+            try { each(body.valueOf(messageText(m))); ack(m) } catch (e: CancellationException) { throw e } catch (e: Throwable) { println("retry: ${e.message}"); retry(m) } } } } }
+    }
+}
+private fun own(request: JsAny): Boolean = js("request.url.includes('own')")
+private class Made(val env: JsAny, val scope: WorkerScope, val http: HttpHandler)
+private fun cronOf(c: JsAny): String = js("c.cron")
+private fun handlers(fetch: (JsAny, JsAny, JsAny) -> Promise<JsAny?>, scheduled: (JsAny, JsAny, JsAny) -> Promise<JsAny?>, queue: (JsAny, JsAny, JsAny) -> Promise<JsAny?>): JsAny = js("({ fetch, scheduled, queue })")
+private fun exportsOf(handlers: JsAny, objects: JsAny): JsAny = js("({ handlers, objects })")
+private fun obj(): JsAny = js("({})")
+private fun set(o: JsAny, k: String, f: (JsAny, JsAny) -> ((JsAny) -> Promise<JsAny?>)): Unit = js("void (o[k] = f)")
+
+class ObjectApp internal constructor(internal val make: (DurableObjectState, JsAny) -> HttpHandler)
+fun <Env : JsAny> durableObject(app: (DurableObjectState, Env) -> HttpHandler) = ObjectApp { s, e -> app(s, e.unsafeCast()) }
+private fun JsAny.ctx() = unsafeCast<ExecutionContext>()
+
+class WorkerApp<Env : JsAny> internal constructor(private val app: WorkerScope.(Env) -> HttpHandler) {
+    private var made: Made? = null
+    var madeCount = 0
+    private val root = CoroutineScope(SupervisorJob() + Dispatchers.Default)
+    private fun of(env: JsAny): Made = made?.takeIf { it.env == env } ?: WorkerScope().let { Made(env, it, it.app(env.unsafeCast())) }.also { made = it; madeCount++ }
+    fun export(vararg objects: Pair<String, ObjectApp>): JsAny {
+        val os = obj()
+        for ((name, o) in objects) set(os, name) { state, env -> val h = o.make(state.unsafeCast(), env); { request -> exchange(root + (if (own(request)) RequestDispatcher() else Dispatchers.Default), h, request, null, originOrNull(originOf(request))) } }
+        return exportsOf(handlers(
+            { request, env, ctx -> exchange(root + Later(ctx.ctx(), root) + (if (own(request)) RequestDispatcher() else Dispatchers.Default), of(env).http, request, null, originOrNull(originOf(request))) },
+            { c, env, ctx -> root.promise(Later(ctx.ctx(), root)) { (of(env).scope.crons[cronOf(c)] ?: error("No cron(\"${cronOf(c)}\") in this app"))(); null } },
+            { b, env, ctx -> root.promise(Later(ctx.ctx(), root)) { (of(env).scope.queues[queueOf(b)] ?: error("No queue(\"${queueOf(b)}\") in this app"))(b); null } },
+        ), os)
+    }
+}
+fun <Env : JsAny> workerApp(app: WorkerScope.(Env) -> HttpHandler) = WorkerApp(app)
diff --git a/experiments/cloudflare-worker/src/main.kt b/experiments/cloudflare-worker/src/main.kt
index 3000eb4..8128b07 100644
--- a/experiments/cloudflare-worker/src/main.kt
+++ b/experiments/cloudflare-worker/src/main.kt
@@ -1,68 +1,90 @@
-@file:OptIn(ExperimentalWasmJsInterop::class, DelicateCoroutinesApi::class)
-
-import http.Endpoint
-import http.div
-import http.Method.GET
-import http.Method.POST
-import http.stream
-import http.lines
-import http.client
-import http.fetch.fetchClient
-import kotlinx.coroutines.delay
-import kotlinx.coroutines.flow.flow
-import kotlinx.coroutines.flow.fold
-import kotlinx.coroutines.flow.onCompletion
-import http.Path
-import http.Status
-import http.case
-import http.fetch.fetchHandler
-import http.json
-import http.ok
-import http.routes
-import http.server
-import http.text
-import kotlin.js.Promise
-import kotlinx.coroutines.DelicateCoroutinesApi
-import kotlinx.coroutines.GlobalScope
+@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)
+import http.*
+import http.Method.*
+import http.cloudflare.*
+import kotlinx.coroutines.*
+import kotlinx.coroutines.sync.*
 import kotlinx.serialization.Serializable
+import kotlinx.serialization.SerialName
 
-@Serializable
-data class User(val id: Int, val name: String)
-
-@Serializable
-data class NotFound(val what: String)
-
-val health = Endpoint(GET, "health", ok(text()))
-
-val user = Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), case(Status.NotFound, json<NotFound>()))
-
-// Probes of what a Worker does to an exchange: an upload read as it arrives, a response sent as it is made,
-// a handler that waits, and one that calls another service while other requests wait.
-val count = Endpoint(POST, "count", ok(json<Long>())) { stream() }
-
-val ticks = Endpoint(GET, "ticks" / Path.int("n"), ok(json.lines<Int>()))
-
-val slow = Endpoint(GET, "slow" / Path.int("ms"), ok(text()))
-
-val proxy = Endpoint(GET, "proxy" / Path.int("ms"), ok(text()))
-
-private val self = fetchClient("http://127.0.0.1:8799")
+external interface Env : JsAny {
+    val GREETING: String
+    val NOTES: KvNamespace
+    val DB: D1Database
+    val FILES: R2Bucket
+    val EMAILS: Queue
+    val SELF: Service
+    val COUNTERS: DurableObjectNamespace
+    val LIMIT: RateLimit
+}
+@Serializable data class Note(val text: String)
+@Serializable data class User(val id: Int, val name: String, val nick: String? = null)
+@Serializable data class NewUser(val name: String)
+@Serializable data class Email(val to: String)
 
-private val users = mapOf(1 to User(1, "Ada"), 2 to User(2, "Grace"))
+val greeting = Endpoint(GET, "greeting", ok(text()))
+val readNote = Endpoint(GET, "notes" / Path.string("id"), ok(json<Note>()), case(Status.NotFound))
+val writeNote = Endpoint(PUT, "notes" / Path.string("id"), noContent()) { id -> Parts.Pair(id, json<Note>()) }
+val createUser = Endpoint(POST, "users", ok(json<List<User>>())) { json<NewUser>() }
+val batchUsers = Endpoint(POST, "batch", ok(json<List<User>>()))
+val putFile = Endpoint(PUT, "files" / Path.string("name"), ok(text())) { name -> Parts.Pair(name, stream()) }
+val getFile = Endpoint(GET, "files" / Path.string("name"), ok(stream()), case(Status.NotFound))
+val sendMail = Endpoint(POST, "emails", ok(text())) { json<Email>() }
+val count = Endpoint(GET, "count" / Path.string("name") / Path.string("how"), ok(text())) { name, how -> Parts.Pair(name, how) }
+val increment = Endpoint(POST, "increment" / Path.string("how"), ok(json<Int>()))
+val via = Endpoint(GET, "via", ok(text()))
+val limited = Endpoint(GET, "limited", ok(text()))
+val slow = Endpoint(GET, "slow", ok(text()))
+val shared = Endpoint(GET, "shared" / Path.string("key") / Path.int("n"), ok(text())) { key, n -> Parts.Pair(key, n) }
+val load = Endpoint(GET, "load" / Path.int("n"), ok(text()))
+val keep = Endpoint(GET, "keep" / Path.string("name"), ok(text()))
+val use = Endpoint(GET, "use", ok(text()))
 
-private val app = routes(
-    health.server { "up" },
-    user.server { id -> users[id] ?: raise(NotFound("user $id")) },
-    count.server { bytes -> bytes.fold(0L) { size, chunk -> size + chunk.size } },
-    ticks.server { n -> flow { repeat(n) { delay(50); emit(it) } }.onCompletion { println("ticks ended: ${it ?: "all sent"}") } },
-    slow.server { ms -> delay(ms.toLong()); "slept $ms" },
-    proxy.server { ms -> "via " + slow.client(self)(ms) },
-)
+private val sharedWork = HashMap<String, Deferred<String>>()
+private val lock = Mutex()
+private var kept: Stored? = null
 
-private val handle = fetchHandler(GlobalScope, app)
+private val app = workerApp<Env> { env ->
+    val self = env.SELF.client()
+    cron("0 3 * * *") { println("cron ran, note=" + env.NOTES.get("a", json<Note>())) }
+    queue("emails", json<Email>()) { mail -> if (mail.to == "bad") error("no such address") else println("sent to ${mail.to}") }
+    routes(
+        greeting.server { env.GREETING },
+        readNote.server { id -> env.NOTES.get(id, json<Note>()) ?: raise(Unit) },
+        writeNote.server { (id, note) -> env.NOTES.put(id, note, json<Note>()); background { delay(200); println("after the response: $id " + env.NOTES.get(id)) } },
+        createUser.server { new ->
+            env.DB.execute("create table if not exists users(id integer primary key, name text not null, nick text)")
+            env.DB.execute("insert into users(name) values (?)", new.name)
+            env.DB.query<User>("select * from users where name = ?", new.name)
+        },
+        batchUsers.server {
+            try { env.DB.batch { execute("insert into users(name) values (?)", "half"); execute("insert into users(name) values (?)", null) } } catch (e: Throwable) { println("batch failed: ${e.message}") }
+            env.DB.query<User>("select * from users where name = 'half'")
+        },
+        putFile.server { (name, bytes) -> env.FILES.put(name, Content(bytes, 5_000_000)); "stored" },
+        getFile.server { name -> env.FILES.get(name)?.content?.chunks() ?: raise(Unit) },
+        sendMail.server { mail -> env.EMAILS.send(mail, json<Email>()); "queued" },
+        count.server { (name, how) -> increment.client(env.COUNTERS.client(name))(how).toString() },
+        via.server { "via " + greeting.client(self)() },
+        limited.server { if (env.LIMIT.allows("me")) "ok" else "too many" },
+        slow.server { delay(300); "slow" },
+        // One request starts the work, the others wait for the same Deferred: what a cache of keys does.
+        shared.server { (key, n) ->
+            val work = lock.withLock { sharedWork[key] ?: CoroutineScope(Dispatchers.Default).async { slow.client(self)() }.also { sharedWork[key] = it } }
+            withTimeoutOrNull(3000) { "$n " + work.await() + " then " + env.NOTES.get("a") } ?: "$n TIMEOUT"
+        },
+        load.server { n -> repeat(20) { env.NOTES.put("k$n", "v$n-$it"); yield(); delay(1); check(env.NOTES.get("k$n") == "v$n-$it") }; "ok" },
+        keep.server { name -> kept = env.FILES.get(name); "kept" },
+        use.server { kept!!.content.toByteString().size.toString() },
+    )
+}
 
-/** What the Worker's `fetch` calls: a `Request` in, a promise of a `Response` out. */
-@JsExport
-fun serve(request: JsAny): Promise<JsAny?> = handle(request)
+private val counter = durableObject<Env> { state, _ ->
+    routes(increment.server { how ->
+        if (how.startsWith("sync")) { val n = (state.get("s", Unit)?.toInt() ?: 0) + 1; state.set("s", "$n"); n }
+        else { val n = (state.get("n")?.toInt() ?: 0) + 1; state.put("n", "$n"); n }
+    })
+}
 
+@JsExport fun worker(): JsAny = app.export("Counter" to counter)
 fun main() {}
diff --git a/experiments/cloudflare-worker/src/worker.kt b/experiments/cloudflare-worker/src/worker.kt
deleted file mode 100644
index 88542f1..0000000
--- a/experiments/cloudflare-worker/src/worker.kt
+++ /dev/null
@@ -1,55 +0,0 @@
-@file:OptIn(ExperimentalWasmJsInterop::class)
-
-import http.HttpHandler
-import http.fetch.fetchHandler
-import kotlin.coroutines.AbstractCoroutineContextElement
-import kotlin.coroutines.CoroutineContext
-import kotlin.js.Promise
-import kotlinx.coroutines.CoroutineScope
-import kotlinx.coroutines.Dispatchers
-import kotlinx.coroutines.SupervisorJob
-import kotlinx.coroutines.currentCoroutineContext
-import kotlinx.coroutines.promise
-
-// A prototype of issue 9: what would be in `http-fetch` (or `http-cloudflare`), written here so that it runs in workerd.
-
-/** What Cloudflare gives a Worker for each request, besides the request: `ctx`. */
-external interface ExecutionContext : JsAny {
-    fun waitUntil(promise: Promise<JsAny?>)
-}
-
-/** Work that may go on after the response, for as long as the platform lets it: `ctx.waitUntil` in a Worker. */
-class Later internal constructor(
-    private val ctx: ExecutionContext,
-    private val scope: CoroutineScope,
-) : AbstractCoroutineContextElement(Later) {
-    companion object Key : CoroutineContext.Key<Later>
-
-    fun launch(block: suspend () -> Unit) = ctx.waitUntil(scope.promise { block(); null })
-}
-
-/**
- * Work that goes on after the response is sent: a plain function type, so `http` has nothing for it.
- * The Worker gives one that reads `ctx` of the request it runs in; a server that listens gives `scope::launch`.
- */
-typealias AfterResponse = suspend (block: suspend () -> Unit) -> Unit
-
-private val waitUntil: AfterResponse = { block ->
-    val later = currentCoroutineContext()[Later] ?: error("Not in the exchange of a Worker: nothing can run after its response.")
-    later.launch(block)
-}
-
-/**
- * A Worker: [app] is made once from the bindings, when the first request brings them, and answers every request.
- * `export default { fetch: serve }`, where `serve` is this function.
- */
-fun <Env : JsAny> worker(app: (Env, AfterResponse) -> HttpHandler): (JsAny, Env, ExecutionContext) -> Promise<JsAny?> {
-    val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
-    var handler: HttpHandler? = null
-    return { request, env, ctx ->
-        val made = handler ?: app(env, waitUntil).also { handler = it }
-        // A scope without a job for each request: `fetchHandler` gives each exchange a root supervisor, which is
-        // collected with it. In the library the element would go into the exchange, as `Connection` does.
-        fetchHandler(CoroutineScope(Dispatchers.Default + Later(ctx, background)), made)(request)
-    }
-}
diff --git a/experiments/cloudflare-worker/worker/check.sh b/experiments/cloudflare-worker/worker/check.sh
new file mode 100755
index 0000000..0bc9a3f
--- /dev/null
+++ b/experiments/cloudflare-worker/worker/check.sh
@@ -0,0 +1,40 @@
+#!/bin/bash
+# Runs the probe of issue 22 in workerd and prints what each binding did. Build it first:
+#   ./kotlin build -m cloudflare-worker -v release
+# A URL with "own" in it runs on a dispatcher of its request, and every other one on Dispatchers.Default.
+cd "$(dirname "$0")" || exit 1
+P=${1:-8811}; U=http://localhost:$P; D=$(mktemp -d); rm -rf .wrangler/state
+WRANGLER_SEND_METRICS=false npx wrangler@4 dev --port "$P" >"$D/log" 2>&1 & W=$!
+trap 'kill $W 2>/dev/null; wait $W 2>/dev/null; rm -rf "$D"' EXIT
+for _ in $(seq 60); do curl -s -m 1 -o /dev/null $U/greeting && break; sleep 0.5; done
+c() { curl -s -m 15 "$@"; }
+say() { printf '%-34s %s\n' "$1" "$2"; }
+codes() { sort | uniq -c | tr -s ' ' | tr '\n' ';'; }
+J='content-type: application/json'
+say 'variable' "$(c $U/greeting)"
+say 'KV put, get, miss' "$(c -o /dev/null -w '%{http_code}' -X PUT -H "$J" -d '{"text":"hi"}' $U/notes/a) $(c $U/notes/a) $(c -o /dev/null -w '%{http_code}' $U/notes/none)"
+say 'D1 insert and query' "$(c -H "$J" -d '{"name":"ada"}' $U/users)"
+say 'D1 batch that fails: rows left' "$(c -X POST $U/batch)"
+head -c 5000000 /dev/urandom >"$D/in"
+c -o /dev/null -T "$D/in" -H 'content-type: application/octet-stream' $U/files/f; c -o "$D/out" $U/files/f
+say 'R2, 5 MB there and back' "$(cmp "$D/in" "$D/out" && echo same) miss $(c -o /dev/null -w '%{http_code}' $U/files/none)"
+say 'other Worker' "$(c $U/via)"
+say 'Durable Objects x, x, y' "$(c $U/count/x/async) $(c $U/count/x/async) $(c $U/count/y/async)"
+say 'rate limit, 3 in 60 s' "$(for _ in 1 2 3 4 5; do c $U/limited; echo; done | codes)"
+say 'cron, and one not in the app' "$(c -o /dev/null -w '%{http_code}' "$U/cdn-cgi/local/scheduled?cron=0+3+*+*+*") $(c -o /dev/null -w '%{http_code}' "$U/cdn-cgi/local/scheduled?cron=1+1+*+*+*")"
+c -o /dev/null -H "$J" -d '{"to":"ada"}' $U/emails; c -o /dev/null -H "$J" -d '{"to":"bad"}' $U/emails
+for own in '' own; do
+  for i in $(seq 40); do c -o /dev/null -w '%{http_code}\n' "$U/load/$i?$own" & P2="$P2 $!"; done >"$D/load"; wait $P2; P2=
+  say "40 at once, 20 KV rounds, $own" "$(codes <"$D/load")"
+done
+for key in plain own; do
+  for i in $(seq 12); do c -o /dev/null -w '%{http_code}\n' $U/shared/$key/$i & P2="$P2 $!"; done >"$D/$key"; wait $P2; P2=
+  say "12 wait for one Deferred, $key" "$(codes <"$D/$key")"
+done
+for how in async sync; do for own in '' own; do
+  for i in $(seq 20); do c -o "$D/$how$own$i" $U/count/$how$own/$how$own & P2="$P2 $!"; done; wait $P2; P2=
+  say "20 increments at once, $how $own" "$(for i in $(seq 20); do cat "$D/$how$own$i"; echo; done | sort -n | uniq | wc -l | tr -d ' ') different numbers"
+done; done
+say 'a stream kept for a later request' "$(c $U/keep/f) $(c -o /dev/null -w '%{http_code}' $U/use)"
+sleep 4
+echo '--- the log'; grep -E '^(sent|retry|after|cron|batch)|Cannot perform I/O' "$D/log" | cut -c1-150 | sort | uniq -c
diff --git a/experiments/cloudflare-worker/worker/worker.mjs b/experiments/cloudflare-worker/worker/worker.mjs
index ff95f82..322763b 100644
--- a/experiments/cloudflare-worker/worker/worker.mjs
+++ b/experiments/cloudflare-worker/worker/worker.mjs
@@ -1,20 +1,12 @@
-// The Worker. The `.mjs` that the toolchain writes cannot be its entry: it reads the `.wasm` from a file (Node, Deno)
-// or fetches it (a browser), and a Worker can do neither. Here the module arrives compiled, as an import, and is
-// instantiated with the imports that the toolchain wrote. Build first: ./kotlin build -m cloudflare-worker -v release
 import module from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.wasm';
 import { importObject } from '../../../build/tasks/_cloudflare-worker_buildWasmJsAppWasmJsRelease/cloudflare-worker.import-object.mjs';
-// The bindings, without a request: Cloudflare gives them to the module too (issue 9).
-import { env as bindings } from 'cloudflare:workers';
-
+import { DurableObject } from 'cloudflare:workers';
 const instance = new WebAssembly.Instance(module, importObject);
 instance.exports._start();
-console.log('bindings when the module loads: GREETING=' + bindings.GREETING);
-
-export default {
-  fetch(request, env, ctx) {
-    const path = new URL(request.url).pathname;
-    // `/notes` and `/greeting` are the prototype of issue 9, with `env` and `ctx`. The rest are the probes of main.kt.
-    if (path.startsWith('/notes') || path === '/greeting') return instance.exports.serveWorker(request, env, ctx);
-    return instance.exports.serve(request);
-  },
+const { handlers, objects } = instance.exports.worker();
+const object = (name) => class extends DurableObject {
+  constructor(state, env) { super(state, env); this.serve = objects[name](state, env); }
+  fetch(request) { return this.serve(request); }
 };
+export default handlers;
+export const Counter = object('Counter');
diff --git a/experiments/cloudflare-worker/worker/wrangler.toml b/experiments/cloudflare-worker/worker/wrangler.toml
index d6cae10..802bb1e 100644
--- a/experiments/cloudflare-worker/worker/wrangler.toml
+++ b/experiments/cloudflare-worker/worker/wrangler.toml
@@ -1,10 +1,37 @@
-name = "typed-http-spike"
+name = "probe"
 main = "worker.mjs"
 compatibility_date = "2026-12-01"
-
 [vars]
-GREETING = "hello from wrangler.toml"
-
+GREETING = "hello"
+[triggers]
+crons = ["0 3 * * *"]
 [[kv_namespaces]]
 binding = "NOTES"
 id = "local-notes"
+[[d1_databases]]
+binding = "DB"
+database_name = "db"
+database_id = "local-db"
+[[r2_buckets]]
+binding = "FILES"
+bucket_name = "files"
+[[queues.producers]]
+binding = "EMAILS"
+queue = "emails"
+[[queues.consumers]]
+queue = "emails"
+max_batch_timeout = 1
+max_retries = 1
+[[services]]
+binding = "SELF"
+service = "probe"
+[[durable_objects.bindings]]
+name = "COUNTERS"
+class_name = "Counter"
+[[migrations]]
+tag = "v1"
+new_sqlite_classes = ["Counter"]
+[[ratelimits]]
+name = "LIMIT"
+namespace_id = "1"
+simple = { limit = 3, period = 60 }
diff --git a/http-fetch/src/Fetch.kt b/http-fetch/src/Fetch.kt
index 7828361..557e134 100644
--- a/http-fetch/src/Fetch.kt
+++ b/http-fetch/src/Fetch.kt
@@ -174,7 +174,7 @@ private suspend fun whole(message: JsAny, cancelled: () -> Unit = {}): Content {
 }
 
 /** A body on its way out: a `ReadableStream`, and the chunks that go into it when its reader asks for one. */
-private class Leaving(val stream: JsAny, private val controller: JsAny, private val wanted: Channel<Unit>) {
+class Leaving(val stream: JsAny, private val controller: JsAny, private val wanted: Channel<Unit>) {
     /** Sends [chunks], and fails with an [IllegalStateException] when they are not the [length] bytes that they said (B3). */
     suspend fun send(chunks: Flow<ByteString>, length: Long?, what: String) {
         try {
@@ -200,7 +200,7 @@ private class Leaving(val stream: JsAny, private val controller: JsAny, private
 }
 
 /** [cancelled] is called when the reader of the stream leaves. */
-private fun leaving(cancelled: () -> Unit = {}): Leaving {
+fun leaving(cancelled: () -> Unit = {}): Leaving {
     val wanted = Channel<Unit>(Channel.CONFLATED)
     val made = newStream({ wanted.trySend(Unit) }, cancelled)
     return Leaving(made[0]!!, made[1]!!, wanted)
@@ -232,7 +232,7 @@ fun fetchHandler(scope: CoroutineScope, handler: HttpHandler): (JsAny) -> Promis
     return { request -> exchange(exchanges, handler, request, null, originOrNull(originOf(request))) }
 }
 
-internal fun exchange(scope: CoroutineScope, handler: HttpHandler, incoming: JsAny, connection: Connection?, origin: Origin?): Promise<JsAny?> =
+fun exchange(scope: CoroutineScope, handler: HttpHandler, incoming: JsAny, connection: Connection?, origin: Origin?): Promise<JsAny?> =
     Promise { resolve, _ ->
         val exchange = scope.launch(connection ?: EmptyCoroutineContext, start = CoroutineStart.UNDISPATCHED) { answer(handler, incoming, origin) { resolve(it) } }
         whenAborted(incoming) { exchange.cancel(CancellationException("The client is gone")) }
diff --git a/http-fetch/src/Js.kt b/http-fetch/src/Js.kt
index 295f515..bad01cc 100644
--- a/http-fetch/src/Js.kt
+++ b/http-fetch/src/Js.kt
@@ -27,7 +27,7 @@ private fun binaryOfBytes(bytes: JsAny): String =
     js("(() => { let binary = ''; for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192)); return binary; })()")
 
 /** A `Uint8Array` with these bytes. */
-internal fun ByteString.toJs(): JsAny {
+fun ByteString.toJs(): JsAny {
     val chars = CharArray(size)
     for (index in 0 until size) chars[index] = (this[index].toInt() and 0xFF).toChar()
     return bytesOfBinary(chars.concatToString())
@@ -35,7 +35,7 @@ internal fun ByteString.toJs(): JsAny {
 
 /** The bytes of a `Uint8Array`. */
 @OptIn(UnsafeByteStringApi::class)
-internal fun JsAny.toByteString(): ByteString {
+fun JsAny.toByteString(): ByteString {
     val binary = binaryOfBytes(this)
     return UnsafeByteStringOperations.wrapUnsafe(ByteArray(binary.length) { binary[it].code.toByte() })
 }
@@ -70,7 +70,7 @@ internal fun methodOf(request: JsAny): String = js("request.method")
 internal fun targetOf(request: JsAny): String = js("(() => { const url = new URL(request.url); return url.pathname + url.search; })()")
 
 /** The scheme, the host and the port of the URL of a `Request`: `https://api.example.com`. */
-internal fun originOf(request: JsAny): String = js("new URL(request.url).origin")
+fun originOf(request: JsAny): String = js("new URL(request.url).origin")
 
 /** The origin of the page, in a browser. A worker and a server have no page. */
 internal fun pageOrigin(): String? = js("(typeof location !== 'undefined' && location && typeof location.origin === 'string' && location.origin.startsWith('http')) ? location.origin : null")
@@ -156,7 +156,7 @@ private fun leave(reader: JsAny): Unit = js("void reader.cancel().catch(() => {}
  * The body of a `Request` or a `Response` as it arrives. It is read when its collector asks, so a slow collector is a slow sender.
  * A collector that leaves before the end cancels the stream, and that closes its connection.
  */
-internal class Arriving(private val stream: JsAny) {
+class Arriving(private val stream: JsAny) {
     private var started = false
 
     val chunks: Flow<ByteString> = flow {

```