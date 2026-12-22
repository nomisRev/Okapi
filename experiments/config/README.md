# Functional configuration for Kotlin Multiplatform

Research and a runnable experiment, 2026-12-22. No module in the main build uses it.

[The server experiment](../app-edge/App.kt) reads `PORT` with `System.getenv("PORT")?.toInt() ?: 8080`
and drains for one second. Suppose both settings can change at deployment. We want the same
server description in a JVM process, in a Wasm host and in a test. If both values are wrong,
the operator should be able to fix both in one deployment.

**Recommendation.** Keep a small, independent `Config<A>` in common Kotlin. Give it two uses,
`fields` to document the deployment and `load` to build an ordinary Kotlin value. Pass that
value to the application at startup. Only the code starting the app knows which sources to try.

## What that looks like

The [test](ConfigTest.kt) defines two settings for the server and adds a token for the application.

```kotlin
data class Server(val port: Port, val drain: Duration)
data class App(val server: Server, val token: Secret)

val port = Decoder("port in 1..65535") { it.toIntOrNull()?.takeIf(Port::valid)?.let(::Port) }
val drain = Decoder("finite non-negative duration") { text ->
    Duration.parseOrNull(text)?.takeIf { it.isFinite() && !it.isNegative() }
}

val server = config(
    port("PORT").default(Port(8080)),
    drain("DRAIN").default(1.seconds),
    ::Server,
)
val app = config(server, secret("TOKEN").required(), ::App)
```

The domain decides what a port is. `http.Port` lives in the test dependency alone.
Kotlin checks the constructor arguments and the types of defaults. At run time, loading checks
the text from the chosen source. A typed default bypasses parsing, so the caller is responsible
for any rule the type itself leaves open, such as a finite, non-negative duration.

At the JVM entry point, the environment can override a file already parsed into a map.

```kotlin
context(_: Raise<Problems>)
fun settings(file: Map<String, String>): App {
    val env = Source("env") { System.getenv(it) }
    val local = Source("app.properties") { file[it] }
    val loaded = app.load(env, local)
    // loaded.origins gives the key, source and presence policy without its value.
    return loaded.value
}
```

Given `PORT=0` and `DRAIN=-1s` in the environment, a valid port in the file and no token,
the caller gets one [Arrow Raise](https://arrow-kt.io/learn/typed-errors/working-with-typed-errors/)
failure with three problems, in declaration order. Here is one possible rendering.

```text
PORT   env                         expected port in 1..65535
DRAIN  env                         expected finite non-negative duration
TOKEN  env, app.properties         missing
```

For each key, search left to right. Only absence advances to the next source. An empty
string reaches the decoder. A denied read raises `Unreadable`. After every source misses,
`required()` reports the search, `optional()` yields null and `default(x)` uses x.
This keeps a typo in a deployment override visible even with a working local file.

## What to borrow

| Library | Useful design | Consequence for Kotlin |
|---|---|---|
| [ZIO Config](https://zio.dev/reference/configuration/) and [its documentation generator](https://zio.dev/zio-config/) | A description is independent of the provider. The same description can drive documentation. | Keep the list of fields alongside the reader. A deployment reference can be built without credentials or network access. |
| [Ciris](https://cir.is/api/ciris/ConfigValue.html) | Independent settings accumulate failures. A dependent read needs the previous result. Fallback distinguishes missing values. | Use Arrow’s `zipOrAccumulate` for constructor arguments. Keep defaults on individual keys so a partial record cannot disappear behind a default. |
| [Effect](https://effect.website/docs/configuration/) and [http4k](https://www.http4k.org/ecosystem/http4k/reference/config/) | Both have explicit types for secrets. http4k also makes source precedence visible at the call site. | Type the field as `Secret` and use explicit source order. The server receives a regular `App`. |
| [Konfig](https://github.com/npryce/konfig) and [Clear Config](https://github.com/japgolly/clear-config) | Konfig names the underlying key in a failure. Clear Config explains which source won even on success. | Report the winning source. Use exact keys initially. A later alias adapter should record the physical key too. |
| [Hoplite](https://github.com/sksamuel/hoplite) and [PureConfig](https://pureconfig.github.io/docs/) | Loading a record directly is concise when one document already matches the domain. | For that case try [kotlinx.serialization Properties](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-properties/kotlinx.serialization.properties/-properties/) and `decodeFromStringMap<T>()` first. Once maps are merged, the winning source of each key needs separate bookkeeping. |
| [Multiplatform Settings](https://github.com/russhwolf/multiplatform-settings) | Common Kotlin can read and write persistent preferences on many targets. | A possible source for user preferences. Keep persistence and updates outside the startup reader. |

### Why a description instead of a block?

For a single application, an ordinary function with Arrow and a map may be enough.
A block like `config { Server(read(port), read(drain)) }` looks attractive. With plain
`Raise`, the first failed call prevents the second. Arrow’s [accumulation scope](https://arrow-kt.io/learn/typed-errors/working-with-typed-errors/#accumulating-errors)
can collect both using delegated values. But arbitrary Kotlin control flow still makes it
impossible to list all possible keys by inspecting the block.

[Config.kt](Config.kt) combines two existing descriptions with a constructor.
The same operation concatenates their field lists and accumulates their errors. `map`
transforms a successful value and preserves the fields and origins. This needs neither
reflection nor code generation. Arity is the trade-off. The experiment has one binary
overload. For a third independent field, try `config(host, port, drain, ::Server)` next
before committing to a family of overloads.

When `TLS_ENABLED` decides whether a certificate is needed, reading both as independent
required fields would be wrong. Start with two explicit loads in application code. If
conditional documentation matters, model a choice with named branches. An unrestricted
`flatMap` would hide the second set of keys until the first value is known.

## Where a source comes from

These are adapter proposals. The experiment runs with maps and a simulated permission failure.

| Host | Input at the edge |
|---|---|
| JVM | [System.getenv](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#getenv(java.lang.String)) and, when explicitly requested, JVM properties. |
| macOS Native | Read POSIX `getenv` at startup and [copy the C string](https://kotlinlang.org/docs/mapping-strings-from-c.html) into Kotlin. |
| Wasm/JS on a server | Use [Kotlin JS interop](https://kotlinlang.org/docs/wasm-js-interop.html) for [Node’s process.env](https://nodejs.org/api/environment_variables.html) or [Deno.env.get](https://docs.deno.com/examples/environment_variables/). Translate denied access to `Unavailable` in the adapter. |
| Worker | Select text from [host bindings](https://developers.cloudflare.com/workers/runtime-apis/bindings/). Pass KV, D1 and other capabilities as typed dependencies as in [issue 9](../../issues/9-workers-env-and-ctx.md). |
| Browser | Inject a map of public settings at startup. Keep server secrets out of [client bundles](https://vite.dev/guide/env-and-mode). |

One global `expect fun getenv` would still leave several incompatible Wasm hosts.
Read files or fetch remote settings once before loading. A failed fetch should be reported
at that boundary. The reader is synchronous and assumes sources are stable during a load.

Keep raw values out of problems and origins, including ordinary strings, following
[OWASP logging guidance](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#data-to-exclude).
`Secret.toString()` masks accidental printing in data classes. It provides no encryption
or memory erasure. Decoders must return null for malformed text and use constant labels.
Exceptions thrown by custom code propagate and may leak input if logged.

## Verification and next step

Run `python3 experiments/config/run.py` from the repository root. [The runner](run.py)
creates a temporary project with Kotlin 2.5.0 and Arrow Core 2.3.0. All seven common tests
passed on JVM, Wasm/JS and macOS Arm64. They cover field descriptions, precedence, typed
defaults, mapping, nested failures, denied access, optional values and redaction.

Before publishing a module, try the same description with a real process environment
and a Worker binding. Have a second app consume it with a different prefix. That will
show whether names belong on a source or on the description. Keep file formats, reload,
automatic key conversion and remote stores out of the first experiment.
