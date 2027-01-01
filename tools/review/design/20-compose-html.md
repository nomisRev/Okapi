# 20. Server-rendered HTML with Compose

**First milestone implemented.** [Run the example](../../../docs/compose-html.md) to serve a profile,
search results and a typed HTML error over Netty. The server calls ordinary view functions.
Only [the renderer](../../../http-compose-html/src/Compose.kt) and [the views](../../../examples/example-compose-html/views/src/Pages.kt)
use the Compose compiler. Forms and browser hydration remain separate work.

Start with the [shared body](#the-shared-representation), [renderer](#the-jvm-renderer) and
[build configuration](#dependencies-and-build). The [implementation checklist](#implementation-and-verification)
separates the first milestone from [forms](#navigation-and-forms) and [hydration](#optional-hydration).

## What the application writes

The page is an endpoint that a client can call and another page can link to. These declarations live in
shared Kotlin. They need only `http`.

```kotlin
val detail = Endpoint(GET, "users" / Path.int("id"), ok(html), case(Status.NotFound, html))
val search = Endpoint(GET, "search", ok(html)) { Query.string("q") }
```

The views live on the JVM. Each renders one complete document. A reusable view has the type
`(User) -> HtmlDocument`, so the handler can use it without knowing how Compose works.

```kotlin
val profile = composePage<User>("profile") { user ->
    Html {
        Head { Title { Text(user.name) } }
        Body {
            H1 { Text(user.name) }
            A(href = search.encode(user.name).target()) { Text("Search by name") }
        }
    }
}

val missing = composePage<Int>("missing") { id ->
    Html {
        Head { Title { Text("Not found") } }
        Body { H1 { Text("No user with ID $id") } }
    }
}
```

The handler can suspend while it loads the data. A missing user is an ordinary typed error.

```kotlin
val route = detail.server { id ->
    val user = repository.find(id) ?: raise(missing(id))
    profile(user)
}
```

For a single use, write `composeDocument("profile") { ProfileDocument(user) }` in the handler.
A client of `detail` gets the rendered document on success and raises the rendered error document on
404. Both cases carry `HtmlDocument`. The status selects the case. A client that needs a `User` should
call a separate data endpoint. Both handlers can call the same repository function.

## The shared representation

Proposed in `http/src/Html.kt`, with no new dependency in `http`.

```kotlin
@JvmInline
value class HtmlDocument(val bytes: ByteString)

val html: Body<HtmlDocument> =
    bytes(MediaType("text/html; charset=utf-8")).transform(::HtmlDocument, HtmlDocument::bytes)
```

[Body](../../../http/src/Format.kt) reads and writes the same type. The bytes round-trip exactly. A client
cannot recover a composable or its original model from the HTML. This is why the endpoint describes the
document and the server chooses its renderer. A custom renderer can return the same value.

- `HtmlDocument` labels UTF-8 bytes. Constructing it performs no parsing, sanitising or transcoding.
  Use Compose's `Text` and attribute APIs for dynamic data. A document received from a client is untrusted.
- The [endpoint](../../../http/src/Endpoint.kt) derives `Accept: text/html`. The body writes
  `Content-Type: text/html; charset=utf-8`. The existing [media type rules](../../../http/src/MediaType.kt)
  allow an omitted charset and reject an explicitly conflicting one. A missing content type uses the
  first reader, as for other bodies. `html.limit(n)` limits reads. Rendering still buffers the whole page.
- Keep ordinary [cases](../../../http/src/Output.kt), `secured`, middleware and error handling. An unreadable
  query still gets the usual problem response unless the API maps it with `malformed`. A path that does
  not match still falls through the router. Rendering a branded 404 for an unknown user covers neither.
- [Issue 4](4-openapi.md) proposes a binary schema for `bytes()`. When both features meet, document the
  HTML representation under `text/html` as a string. Check how `transform` carries the schema. The
  model and hydration state belong outside the response schema.

## The JVM renderer

Register `http-compose-html` in `project.yaml`. Its `http.compose` package depends on `http` and has no
engine dependency. The following is the proposed API and rendering path. The validation switch follows the earlier
Ktor integration. The scratch build exercised both the default and strict branches.

```kotlin
fun composeDocument(
    key: String? = null,
    validateStrictly: Boolean? = null,
    content: @Composable () -> Unit,
): HtmlDocument {
    val buffer = Buffer()
    val sink: (String) -> Unit = { buffer.writeString(it) }
    val snapshot = Snapshot.takeMutableSnapshot()
    try {
        snapshot.enter {
            if (validateStrictly == null) {
                renderHydratedDocumentToStream(sink = sink, key = key, content = content)
            } else {
                renderHydratedDocumentToStream(
                    sink = sink, key = key, validateStrictly = validateStrictly, content = content,
                )
            }
        }
    } finally {
        snapshot.dispose()
    }
    return HtmlDocument(buffer.readByteString())
}

fun <M> composePage(
    key: String? = null,
    validateStrictly: Boolean? = null,
    content: @Composable (M) -> Unit,
): (M) -> HtmlDocument =
    { model -> composeDocument(key, validateStrictly) { content(model) } }
```

The EAP entry point in `org.jetbrains.compose.web` writes a doctype and expects a single `Html` root.
It works with zero or more hydration roots. Pass validation through to Compose. A null flag preserves
the EAP default, including `COMPOSE_HTML_VALIDATE_STRICTLY`. Exercise strict validation in tests.

1. Load a consistent model before entering composition. Composition is synchronous and the entered
   snapshot is bound to the current thread. Never suspend inside it. Dispose without applying the
   snapshot, including on failure. This isolates Compose state writes. It cannot undo writes to a
   database or ordinary mutable objects. Keep effects out of the render.
2. Use a fresh buffer per render. An optional key such as `"profile"` lets the EAP reuse renderer
   storage. It never names cached output. The EAP prototype reports a finite pool with no key eviction.
   Keep the default null and supply stable keys per template, never a URL, user ID or session ID.
3. Consume the synchronous sink immediately and finish the document before returning. The handler
   can still fail before headers go out. Let exceptions propagate. The [Netty server](../../../engines/http-netty/src/Server.kt)
   can return 500 with no partial HTML. A failure in a composable is distinct from a declared business error.
4. The body writes `Content.Bytes`. The engine owns framing and computes the byte length. The existing
   [HEAD fallback](10-head-and-405.md) runs the GET handler, including rendering, and the engine
   suppresses the body (RFC 9110, 9.3.2 and 8.6). Leave compression to middleware and assets to the
   static file work. No change to the [engine contract](../../../docs/engines.md) is needed.

This trades memory proportional to each in-flight page for a known length and clean failure handling.
A synchronous sink cannot suspend when a `Flow` collector is slow. Defer HTTP streaming until a workload
justifies a bounded bridge, cancellation and a policy for failures after the first write. Netty runs
handlers on the connection thread by default. Measure large pages under load before choosing a dispatcher.
An application can move the entire synchronous call to a CPU dispatcher outside `snapshot.enter`.

## Dependencies and build

The scratch builds used Kotlin Toolchain 0.15.0 and Kotlin 2.5.0. The earlier Gradle prototype used
Kotlin 2.4.21. Keep the two extra repositories and the Compose compiler plugin in the modules compiling
Compose. This is a proposed library configuration, with the public Compose types exported for view authors.

```yaml
product: jvm/lib

repositories:
  - https://packages.jetbrains.team/maven/p/cmp/dev
  - https://dl.google.com/dl/android/maven2

dependencies:
  - ../http: exported
  - androidx.compose.runtime:runtime:1.12.0: exported
  - org.jetbrains.compose.html.eap:html-core-eap:0.0.2+dev8: exported
  - org.jetbrains.compose.html:kotlinx-browser-common-subset:0.0.1+dev2: exported
  - org.jetbrains.kotlinx:kotlinx-io-core:0.9.3

settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs: ["-XXLanguage:+CollectionLiterals", "-XXLanguage:+CompanionBlocks"]
    compilerPlugins:
      - id: androidx.compose.compiler.plugins.kotlin
        dependency: org.jetbrains.kotlin:kotlin-compose-compiler-plugin-embeddable:2.5.0
```

| Code | Targets | What it needs |
|---|---|---|
| Endpoint declarations | JVM, Wasm, macOS | `http` only |
| Renderer and document views | JVM | Compose compiler and libraries above. Only the renderer uses `kotlinx-io-core` |
| Server wiring | JVM | Views and `http-netty`. The compiler plugin is unnecessary when calling ordinary view functions |
| Optional shared components | JVM and Wasm | Compose compiler, runtime, EAP HTML and browser subset. Add shared endpoints for typed links |
| Optional browser entry point | Wasm | Shared components, Compose compiler and libraries, `http-fetch` for typed calls |

Removing the runtime broke compilation of `@Composable` and `Snapshot`. Removing the browser subset
broke compilation of the JVM tags because they expose DOM types such as `HTMLHtmlElement`. Both
already appear transitively at runtime. A separate views module compiled against the exports
above and rendered a strict counter page. Its server called the views without the Compose plugin.

### Why there is a desktop JAR

The common coordinate `androidx.compose.runtime:runtime:1.12.0` resolved to `runtime-desktop` for
the JVM and `runtime-wasm-js` for Wasm. The former supplies composition and snapshot state on the
server. The graph contained no Compose UI or Skia. The Netty checks also passed with `java.desktop`
excluded by `--limit-modules` and module resolution printed. The application needed no window system.

Compared with the same shared endpoints and Netty, the buffered prototype added **nine runtime JARs,
5,121,254 bytes (4.88 MiB)**. Sizes are files on disk, excluding project outputs and the compiler plugin.
No existing library changed version. Arrow 2.3.0, Netty 4.2.22.Final, coroutines 1.11.0, serialization
1.13.0 and kotlinx-io ByteString 0.9.3 stayed in place.

| Additional JVM artifact | Version | Bytes |
|---|---|---:|
| `runtime-desktop` | 1.12.0 | 1,948,637 |
| `kotlinx-browser-common-subset-jvm` | 0.0.1+dev2 | 1,213,937 |
| `collection-jvm` | 1.5.0 | 877,998 |
| `html-core-eap-jvm` | 0.0.2+dev8 | 848,123 |
| `kotlinx-io-core-jvm` | 0.9.3 | 149,560 |
| `annotation-jvm` | 1.9.1 | 60,577 |
| `runtime-annotation-jvm` | 1.12.0 | 9,379 |
| `internal-html-serialization-eap-jvm` | 0.0.2+dev8 | 9,012 |
| `internal-html-core-runtime-eap-jvm` | 0.0.2+dev8 | 4,031 |

### Why buffer the document

The alternative `renderHydratedDocument(...).encodeToByteString()` passed the same functional checks
and saved the 149,560-byte IO Core JAR. Prefer the buffer to avoid an intermediate document-sized
String. These **rendering-only** results came from the earlier Ktor project's single-thread JMH run
with ten todos, outside typed-http. They say nothing about Netty request throughput.

| Renderer | HTML lowering | Stable key | Pages/s | Bytes allocated/page |
|---|---|---|---:|---:|
| Buffer | yes | yes | 66,450 | 69,324 |
| Writer to bytes | yes | yes | 57,398 | 83,236 |
| String then encode | yes | yes | 55,111 | 107,548 |
| Buffer | yes | no | 60,604 | 103,396 |
| Buffer | no | yes | 40,331 | 98,868 |
| String then encode | no | yes | 36,459 | 137,068 |

The typed-http builds used the standard Compose compiler plugin only. Verify compatibility and measure
again on Kotlin 2.5.0 before recommending the optional `org.jetbrains.compose.html.lowering` plugin.

## Navigation and forms

Use `endpoint.encode(input).target()` first. [Request.target](../../../http/src/Engine.kt) already escapes
segments and query values. The test followed `/search?q=A%26B%20%2B%20C` through Netty and recovered
`A&B + C`. Let the HTML renderer escape the resulting attribute once.

A later `detail.href(id)` or `Link(detail, id) { Text(name) }` should state which endpoints it supports.
An anchor carries a URL. `target()` alone drops the method, body and headers. A GET can still require
a body, or a credential the browser cannot supply. Also check how a browser resolves leading double
slashes and dot segments before treating an arbitrary target as a same-origin link
([issue 19](19-too-strict-in-the-core.md)). Start with known path and query inputs. Investigate what
the FIR checker can prove before offering a generic helper.

Once form bodies land, try a no-JavaScript todo application. This is a sketch of the proposed form API.

```kotlin
val createTodo = Endpoint(
    POST, "todos",
    case(Status.SeeOther, Header.string("Location")),
    case(Status.UnprocessableContent, html),
) { form<NewTodo>() }

val create = createTodo.server { todo ->
    ensure(todo.title.isNotBlank()) { invalidTodoPage(todo) }
    val id = repository.create(todo)
    todoDetail.encode(id).target()
}
```

The browser follows the 303 to a GET (RFC 9110, 15.4.4). A rejected title gets a 422 page with the
submitted values (15.5.21). Decide how a form that fails to decode retains the original fields. Explore
`Form(createTodo)` and `TextInput(NewTodo::title)` only after names, repeated fields, defaults and
validation have one definition shared with the form decoder. Keep sessions and request forgery protection
in the application design. Add any new HTTP behaviour to [standards.md](../../../docs/standards.md) when built.

## Optional hydration

The counter checks the handoff from server HTML to browser state. Both targets compile the same
`Counter` composable. The server captures the initial value once. The browser reads it from the
document before any network call. Only include state intended to be visible to the visitor.

```kotlin
// Shared endpoint declarations
val counter = Endpoint(GET, "counter", ok(html)) { Query.int("count").default(0) }
val increment = Endpoint(POST, "increment", ok(json<Int>())) { json<Int>() }

// Shared JVM and Wasm UI
const val COUNTER = "counter"

@Composable
fun Counter(initial: Int, increment: suspend (Int) -> Int) {
    var count by remember { mutableStateOf(initial) }
    val scope = rememberCoroutineScope()
    Output { Text(count.toString()) }
    Button(attrs = { onClick { scope.launch { count = increment(count) } } }) { Text("Increment") }
    A(href = counter.encode(count).target()) { Text("Permalink") }
}
```

```kotlin
// JVM view
val counterPage = composePage<Int>("counter-page") { count ->
    Html {
        Head { Title { Text("Counter") } }
        Body {
            HydrationRoot(count, Int::toString, hydrationId = COUNTER) {
                Counter(it) { error("Only the browser handles clicks") }
            }
            Script(attrs = { type(ScriptType.Module); src("/browser.mjs") })
        }
    }
}

// JVM routes, alongside the browser assets
val pages = routes(
    counter.server { count -> counterPage(count) },
    increment.server { it + 1 },
)
```

```kotlin
// Wasm entry point
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
fun main() {
    val update = increment.client(fetchClient())
    hydrateRoot(String::toInt, hydrationId = COUNTER) { Counter(it, update) }
}
```

The demo increments the submitted number and stores nothing. A real application must handle overlapping
clicks and failed calls. The prototype served the generated modules and Wasm as explicit byte endpoints
under the same origin. Use the planned static file support for a real deployment. Keep the document,
module entry point and versioned assets compatible across deployments. Test multiple islands with unique
IDs and matching state encoders and decoders. The renderer pool key and hydration ID serve different purposes.

For a larger example, port race control. Render and hydrate the same versioned dashboard snapshot, then
subscribe to a stream of complete snapshots and ignore older revisions. Share typed POST commands with the
browser. [json.events](../../../http/src/Stream.kt) handles data events. The original uses named events,
IDs and heartbeat comments. Choose a simpler stream or extend SSE and define reconnect behaviour before
claiming parity. Keep the simulation and its lifetime in application code.

### Measured Wasm cost

On 2026-12-21 five Kotlin Toolchain release builds passed the same Chrome test. Each row sums one
Wasm file and three JS modules. Gzip level 6 was applied separately to each file offline. The server
sent uncompressed files. These figures describe a small counter, with no extra optimisation pass.

| Browser implementation | Bytes | Gzip bytes |
|---|---:|---:|
| Compose, manual URL and native fetch | 2,093,392 | 559,417 |
| Typed link, only the counter endpoint declared, native fetch | 2,729,322 | 743,413 |
| Shared page declarations, JSON endpoint in another file, native fetch | 2,733,457 | 745,267 |
| Same declarations in one file, native fetch | 3,249,334 | 860,754 |
| Shared typed link and typed POST through `http-fetch` | 3,473,792 | 925,777 |

Moving just the unused JSON endpoint to its own file saved 115,487 compressed bytes in the two
comparable native-fetch builds. File initialisation retaining serialization code is a hypothesis.
Reproduce with the same compiler and inspect the retained code before making a general rule.
A page with no interactive islands needs none of these downloads.

## Implementation and verification

The experiments used a scratch copy of typed-http at `5fc41e7`. The earlier reference project lives
at `~/Developer/ktor-compose-html`. Its `plans/ktor-compose-html.md`, `benchmarks/results/report.md`,
`ktor-server-compose-html`, nested `spring-compose-html` and `examples` cover the renderer, benchmark,
Spring MVC and WebFlux comparison, todo, islands and race control. The implementation and tests here
should run independently of that checkout.

**What passed in the prototypes**

| Where | Observed |
|---|---|
| Shared declarations | Compiled for JVM, Wasm and macOS without Compose |
| In memory and over Netty | Typed 200 and 404, HEAD without a body, escaped query round trip, 64 concurrent renders with the same key and isolated Compose state |
| JVM renderer | Large emoji strings survived different chunk boundaries. Default and strict rendering both worked with the proposed module exports |
| Netty | GET and HEAD reported the same UTF-8 byte length. An exception during composition produced an empty 500 |
| Chrome | All five builds preserved the original button node, issued a POST, updated the count and followed the permalink |

**What to implement and keep under test**

1. **Shared body.** Add `HtmlDocument` and `html` to `http`. Test byte equality for UTF-8, declared
   media type, omitted and conflicting charset, client `Accept`, size limit and both status cases in
   `http/test` on JVM, Wasm and macOS. Leave the dependencies of `http` and both engines unchanged.
2. **JVM rendering.** Add `http-compose-html/src` and tests, then a small standalone profile and search
   example. Keep the existing API example free of Compose. Test the doctype, escaping, non-ASCII text
   across sink boundaries, strict duplicate hydration IDs and snapshot disposal on success and failure.
   Repeat the prototype's 64 concurrent renders with one key and distinct models. Assert each result and
   the unchanged outer state. Test isolation from shared mutable data separately in the application.
3. **First milestone.** Run the example in memory and over Netty. Follow the generated search link,
   call the typed client on 200 and 404, compare the HEAD length with the GET body size, and force a render failure
   after writing part of the page. Expect an empty 500 on Netty. Build the server without a Compose
   compiler plugin and repeat without `java.desktop`. Compare the resolved dependencies. Run
   `./kotlin test` on all platforms before committing. This milestone needs no forms or browser build.
4. **Follow-ups.** Develop navigation and forms with the form work. Hydration can proceed independently.
   In Chrome, hold back the module, verify the server rendered 41, release the module and click once.
   Check the same button node survives, the POST returns 42 and the permalink reloads at 42. Record
   release bundle sizes alongside this test. Then try multiple islands and race control.

**Choices to review** are the public names and placement of `HtmlDocument` and `html` in core,
the optional `composePage` helper, and opting into pooling with an explicit key. The prototype supports
all three choices. Navigation helpers, form controls, HTML lowering and streaming remain separate decisions.
