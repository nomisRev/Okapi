# 1. `Method` is an open set

## Problem

`Method` is `enum class Method { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }` (`http/src/Message.kt`).
HTTP methods are not a closed set: RFC 9110, 9.1 defines a method as any token, and the IANA registry grows.
`QUERY` is now a standard method and cannot be declared at all. Today an engine answers any method outside the enum with `501`:

- `engines/http-netty/src/Server.kt`: `Method.entries.firstOrNull { … } ?: return refuse(NOT_IMPLEMENTED)`
- `engines/http-fetch/src/Fetch.kt`: `Method.entries.firstOrNull { it.name == methodOf(incoming) }`, then `501`

## Decision

Open, like `Status`: a `@JvmInline value class Method(val name: String)` with the registered methods as named constants.
It is a `String` at run time, so a request holds no extra object.

## Design

```kotlin
@JvmInline
value class Method(val name: String) {
    init { require(valid(name)) { "`$name` is not a method: a method is a token (RFC 9110, 9.1)." } }

    /** RFC 9110, 9.2.1. */
    val safe: Boolean get() = …        // GET, HEAD, OPTIONS, TRACE, QUERY
    /** RFC 9110, 9.2.2. */
    val idempotent: Boolean get() = …  // the safe ones, PUT, DELETE

    override fun toString(): String = name

    companion {   // a companion block (-XXLanguage:+CompanionBlocks): static members, so `import http.Method.*` works
        fun valid(name: String): Boolean = …  // tchar+, and case-sensitive: `get` is not `GET`
        val GET = Method("GET"); val HEAD = …; val POST = …; val PUT = …; val DELETE = …
        val CONNECT = …; val OPTIONS = …; val TRACE = …; val PATCH = …; val QUERY = …
    }
}
```

- Methods are case-sensitive (RFC 9110, 9.1), so equality is the plain `String` equality and there is no normalising.
- Engines check `Method.valid(...)` before building a `Method`, so they don't create a boxed `Method?`. This is the same pattern as `Status.valid` and `Port.valid`.
- An engine no longer refuses a method because the library doesn't know it. A request whose method no route declares goes to the routes like any other.

## Things to settle before starting

- **Settled: the constants live in a companion block, not a companion object.** Kotlin cannot star-import the members of a companion object, so with one, `import http.Method.*` and a bare `GET` would stop working. With `-XXLanguage:+CompanionBlocks` they keep working. Measured on 2026-12-19 on the 2.5.0 compiler:
  - `import p.Method.*` with a bare `GET` in a `when` works on JVM, Wasm and macOS.
  - `GET` is a real static field of `Method`, with no companion instance. A `when` compares the strings with `equals-impl0`, with no boxing.
  - The binaries stay release (`xi=48`).

  Turn the flag on in every module.yaml, next to `CollectionLiterals`.

  Found while building it (2026-12-20): **code that uses a member of a companion block needs the flag as well**, qualified (`Method.GET`) or not.
  Without it the compiler says `the feature "companion blocks" is experimental and should be enabled explicitly`.
  So every user of `http` turns on `-XXLanguage:+CompanionBlocks`. Kept on purpose: the feature is expected to stabilise soon,
  and a move to it later would break call sites and binaries. `MisuseTest` compiles its snippets with the flag.
- **A `when` over a method needs an `else`.** No code in `src/` does that today.
- **No route for the method.** Today a path that exists but has no route for this method gets a `404`. With open methods, a `405 Method Not Allowed` with `Allow` is the honest answer. It is out of scope here; open a separate issue if wanted.
- **`fetch` forbids `CONNECT`, `TRACE` and `TRACK` in browsers.** The fetch client should fail with a clear message rather than the runtime's `TypeError`.

## Affected

- `http/src/Message.kt`: the declaration.
- `engines/http-netty/src/Server.kt`, `engines/http-netty/src/Client.kt`: `HttpMethod.valueOf(request.method.name)` already takes any name.
- `engines/http-fetch/src/Fetch.kt`.
- `engines/http-engine-tests/src/EngineContract.kt`: it iterates `Method.entries`. Replace that with an explicit list that includes `QUERY` and one unregistered method.
- Every file that imports `http.Method.*`.

## Done when

- `Endpoint(QUERY, "search", …) { json<Search>() }` serves and is called through Netty and fetch, with the body read on both sides.
- A request with an unregistered method (for example `PURGE`) reaches the routes on every engine instead of getting a `501`.
- A malformed method (`GE T`) is still refused by the engine with `400`.
- The JVM, Wasm and native builds are green.
