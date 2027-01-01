# 3. A `Headers` type: no `Pair` per header, names compared in one place

## Problem

Headers and query parameters are `typealias Values = List<Pair<String, String>>` (`http/src/Message.kt`):

- **Allocation.** Every header is a `Pair` plus its two strings. An engine builds one `Pair` per header for every request and every response, for example `head.headers().entries().map { it.key to it.value }` in `http-netty`, and `pairsOf(...)` in `http-fetch`.
- **Case-insensitive names, by hand.** Header names compare case-insensitively (RFC 9110, 5.1), and every caller has to remember that. `equals(…, ignoreCase = true)` appears in `Fetch.kt` (4 times), `Security.kt` (3), `Format.kt` (2), `Record.kt`, `Engine.kt`, `Middleware.kt` and `Part.kt`, and `Record.kt` lowercases names itself. One forgotten flag is a bug that no type catches.
- **One type for two things.** The query has the same type, but its names are case-sensitive. `Values` cannot say which rule applies.

## Decision

Breaking call sites is fine: the code is not public yet, so this change fixes our own code and nothing else.

## Design

Separate types for the two places, each backed by one flat list:

```kotlin
/** Header fields in order, a name more than once allowed. Names compare without case (RFC 9110, 5.1). */
@JvmInline
value class Headers private constructor(private val flat: List<String>) {   // name0, value0, name1, value1, …
    val size: Int get() = flat.size / 2
    fun name(index: Int): String = flat[2 * index]
    fun value(index: Int): String = flat[2 * index + 1]
    /** The one value of [name], `null` when absent. Two or more: see [all]. */
    operator fun get(name: String): String? = …    // scan, equals(ignoreCase = true) here and nowhere else
    fun all(name: String): List<String> = …
    operator fun contains(name: String): Boolean = …
    operator fun plus(other: Headers): Headers = …
    inline fun forEach(block: (name: String, value: String) -> Unit) { … }   // what engines use: no Pair

    companion object {
        val Empty: Headers = Headers([])
        /** For a literal: `headers = ["Accept" to "application/json"]`. */
        operator fun of(vararg fields: Pair<String, String>): Headers = …
    }
    class Builder { fun add(name: String, value: String) { … }; fun build(): Headers }
}

/** The query, the same shape. Names are case-sensitive. */
@JvmInline
value class Query private constructor(private val flat: List<String>) { … }
```

- **Engines** fill a `Headers.Builder` straight from Netty's or fetch's header iterator, and write a response with `forEach`. No `Pair` is created on the way in or out.
- **Collection literals.** `operator fun of` keeps `["Name" to "value"]` working in tests and handlers. Those `Pair`s are made only where a literal is written, never in an engine.
- **Equality.** `Response` and `Request` are data classes, and the tests compare them with `assertEquals`. Equality comes from the `List`, so it is order-sensitive and case-sensitive on names. That is the same as today. The issue should say so explicitly, so that "the same headers" in a test stays unambiguous.
- **Naming conflicts.** `object Query : Parameters<InRequest>` (`http/src/Part.kt:293`) is what `Query.int("page")` calls, and `object Header : Parameters<Anywhere>` (`http/src/Part.kt:295`) is what `Header.string("If-Match")` calls. A value type named `Query` can't sit beside them in package `http`. `Headers` (plural) doesn't collide, but it reads too close to `Header`. Settle the names first. One option is to keep `Query` and `Header` as the part constructors and name the values `QueryParameters` and `Headers`.

## Measured: a `HeaderName` with case-insensitive equality is not usable

Measured on 2026-12-19 with the 2.5.0 compiler and `-XXLanguage:+CustomEqualsInValueClasses`. The class had a typed `fun equals(other: HeaderName)` and a matching `hashCode`.

| Check | JVM | Wasm | macOS (native) |
|---|---|---|---|
| `a == b` | case-insensitive, no boxing (`equals-impl0`) | case-insensitive | **case-sensitive: the custom `equals` is ignored** |
| `when (b) { a -> … }` | case-insensitive, no boxing | case-insensitive | **case-sensitive** |
| `b in listOf(a)`, `setOf(a)`, `(a as Any) == b` | case-insensitive (boxes, as every value class does in a generic) | case-insensitive | case-insensitive |
| Binaries pre-release | no (`xi=48`) | | |

Ruled out as a measuring mistake:
- **Not the build cache.** The result is the same after `./kotlin clean` and deleting `build/`.
- **Not a missing flag.** The debug log of the native build passes `-XXLanguage:+CustomEqualsInValueClasses`. Without the flag, the declaration doesn't compile at all ("member name 'equals' is reserved for future releases"), and on native it compiled.

With `FullValueClasses` also on, it is worse. The JVM still passes all five checks. Wasm and macOS fail **all five**, boxed ones included: they give wrong answers, not crashes. So the pre-release flag doesn't help; it breaks Wasm too.

**Rerun on 2.5.20-dev-9017** (2026-12-19), the newest nightly in JetBrains' dev repository; Maven Central's newest is still 2.5.0. Same probe, run as a JVM program and a macOS program:

| Setup | JVM | macOS |
|---|---|---|
| `CustomEqualsInValueClasses` | all five ignore case, `xi=48` | unchanged: `==` and `when` are case-sensitive; list, set and `Any` ignore case |
| `inline value class` (new syntax) + `CustomEqualsInValueClasses` | | same as above |
| `+FullValueClasses` or `-Xfull-value-classes` + `CustomEqualsInValueClasses` | refused: "member name 'equals' is reserved" | refused the same way |
| `-Xfull-value-classes` alone | | every comparison case-sensitive, as expected without the feature |

So the nightly refuses the combination with full value classes, where 2.5.0 compiled it and gave wrong answers. The native bug for inline classes is still there.

2.5.20 also warns that a bare `value class` "will no longer be inline by default" and becomes an error in language version 2.6 (KT-89772). The fix is `inline value class` or `@JvmInline`. Our declarations use `@JvmInline` in common code; `http/src/Status.kt` compiles on the nightly with no warning.

So the native backend accepts the feature and then compares the underlying `String` itself when both sides are unboxed. No YouTrack issue was found for this. The feature request itself is KT-24874. A draft report with a reproducer is in `tools/review/upstream-issues/kotlin/1-custom-equals-ignored-on-native/`, not filed.

On native the result of a comparison depends on whether the value happens to be boxed. That is worse than no type at all, so header names stay `String`, and the case-insensitive comparison lives inside `Headers` (`get`, `all`, `contains`), which is the only place that compares them. Measure again when a new compiler arrives. `HeaderName` would be the right type if native honoured the custom `equals`.

Normalising names when they are made (lowercasing them) would give a working `HeaderName` without the feature. But it changes the name that HTTP/1.1 sends: a lowercase name is valid there, but it is not what the handler wrote. This was rejected because of that.

## Settled (2026-12-20)

- **Names**: `Headers` and `QueryParameters`. `Query` and `Header` stay the part constructors, as `object Query` and `object Header` are in http4k next to its `Headers`. A value class `Query` with the part constructors in its companion was turned down: http4s and http4k both keep the two apart.
- **Storage**: the flat list, after a benchmark against `List<Pair>` (http4k), `List<Field(HeaderName, String)>` (http4s) and a map from a case-insensitive name (Ktor, Go). See `benchmarks/headers/README.md`. Per exchange `flat` allocates 248 B, `pairs` 624 B, `fields` 880 B and `map` 1992 B. Only the map looks up faster.
- **`get`** is the first value, as in http4k and Go. `Authorization` must come once: a request with two is not let in. http4s takes the first that parses, and http4k the first.
- **Netty bulk copy**: `iteratorCharSequence()` hands out Netty's own entries. `entries()` made a `StringEntry` for each field and a list around them. No `Pair` is left in the bytecode of `http-netty`.
- **Checking names and values** is issue 5.

## Investigate before starting
- **Netty bulk copy.** Netty's `HttpHeaders` iterator yields `Map.Entry` objects. Check whether `DefaultHttpHeaders` can be copied without making them; if not, `iteratorCharSequence()` may help.

## Affected

This is the largest of the three. It touches every module:

- `http/src`: `Message.kt`, `Engine.kt` (`requestOrNull`, `target`), `Part.kt` (`Incoming`, `Outgoing`, `Parameter`, `members`), `Format.kt`, `Security.kt`, `Middleware.kt`, `Readings.kt`, `Record.kt`, `Endpoint.kt`, `Stream.kt`.
- `engines/http-netty/src/Server.kt`, `engines/http-netty/src/Client.kt`.
- `engines/http-fetch/src/Fetch.kt`, `engines/http-fetch/src/Js.kt` (`pairsOf`, `addPair`).
- `auth/http-jwt/src`.
- Every test that builds headers or a query. `Values` appears in 15 files.

## Done when

- `Values` is gone.
- `ignoreCase = true` for a header name appears only inside `Headers`.
- No engine creates a `Pair` per header. Check this in the bytecode of the Netty server's request read and response write.
- The engine contract tests are green on Netty, Node, Deno and in-memory.
- The JVM, Wasm and native builds are green.
