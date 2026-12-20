# Plan: domain types without allocation

The goal is that every value with a meaning in HTTP has a type of its own instead of a bare `Int` or `String`, and that the hot path of an engine allocates nothing extra for it.

The rules this plan follows:

- **A domain primitive is a `@JvmInline value class` over one field.** At run time it is the field: `Response.status` compiles to an `int`.
- **A closed set is an enum, and an open set is a value class.** An open set gets named constants and a `valid(...)` function in its companion. Engines call `valid(...)` on what came over the wire before building the value, so the wire never produces an `IllegalArgumentException`, and no nullable boxed value is made.
- **Experimental Kotlin 2.5.0 features are welcome**, as long as they don't make the binaries pre-release (see the language features section below).
- **Call sites may break.** The code isn't public yet: fix our own modules and move on.

## Done

- **`Status`** (`http/src/Status.kt`). An open set of the numbers 100–599, with the IANA-registered statuses as constants. It also has `Status.Kind` for the first digit (a closed set), `reason`, and `bodiless`. It is used in `Response`, `Case`, `CaseDoc`, `UnexpectedStatus`, `Problem`, the routers and all engines. A number is no longer accepted where a status is expected: `case(404, …)` is a compile error that names `Status.NotFound`.
- **`Scheme`** (an enum of `Http` and `Https`) and **`Port`** (1–65535) are used in `Origin`, `Connection` and `Server`. A server listens on `port: Port? = null`, where `null` means any free port.
- **Wire values that aren't statuses** now fail as `ConnectionFailed`. That covers a browser's opaque redirect (status 0 in the fetch client) and a status outside 100–599 in the Netty client.
- **Collection literals** are on in every module.

## Next

The order is chosen so that each step stands alone and the largest one comes last.

| # | Issue | Size | Main decision |
|---|---|---|---|
| 1 | [`Method` is an open set](issues/1-method-is-open.md) | small | value class over `String`; `QUERY` added; engines stop answering 501 for methods they don't know |
| 2 | [`MediaType` instead of strings](issues/2-media-type.md) | medium | parameters are kept; case follows RFC 9110, with no option; one normalised `String` |
| 3 | [A `Headers` type](issues/3-headers.md) | large | a flat list, no `Pair` per header; header names compared without case in one place; query separate |
| 4 | [OpenAPI from the endpoints](issues/4-openapi.md) | large | a schema model in core, written by a new `http-openapi` module; OpenAPI 3.2 JSON; metadata with `documented(…)` on the endpoint; no Redoc or Swagger UI yet |

Open questions, each answered in its issue before work starts:

- **#1, settled:** the constants go in a companion block (`CompanionBlocks`), so `import http.Method.*` and a bare `GET` keep working.
- **#3, open:** the names of the headers and query types, which collide with `object Query` and `object Header` (`http/src/Part.kt:293`, `:295`).
- **#4, settled:** `documented(…)`, OpenAPI 3.2 (so `QUERY` has its own field), and the schemes become public subclasses of `Security`.
- **#3, settled:** there is no `HeaderName` type. Custom equality is ignored on native (see below), so names stay `String` and are compared without case inside `Headers`.

Possible later issue: a `405 Method Not Allowed` with `Allow` when a path has routes but none for the method. It follows from #1.

## Kotlin 2.5.0 language features

Measured on 2026-12-19 with the 2.5.0 compiler.

| Feature | Status | Why |
|---|---|---|
| `CollectionLiterals` | on | `[a, b]` for `List` and `Set`, and for any type with `operator fun of`. Map literals don't parse. Binaries stay release (`xi=48`). |
| `FullValueClasses` | off | Without `@JvmInline`, a value class is an ordinary identity class on the JVM, so it allocates. With `@JvmInline`, the bytecode is identical with or without the flag. The only effect is the pre-release bit (`xi` 48 → 50), and a release compiler refuses to read such binaries. Revisit when the JVM can flatten these classes (Valhalla). |
| Multi-field `@JvmInline` | not available | Refused: "exactly one primary constructor parameter". This is why `Origin` stays a data class. |
| `CompanionBlocks` | to turn on with #1 | `companion { … }` makes real static members, so `import X.*` works with no companion instance. A `when` over them doesn't box. Works on JVM, Wasm and macOS. Binaries stay release (`xi=48`). |
| `CustomEqualsInValueClasses` | off | The custom `equals` is honoured on JVM and Wasm, without boxing for `==`. On macOS (native) it is ignored by `==` and `when` and honoured only when the value is boxed, so a comparison depends on how it is written. Binaries stay release. Unusable while `http` targets native. Adding `FullValueClasses` makes Wasm and native ignore it everywhere, boxed values included. Still broken on native in 2.5.20-dev-9017. That nightly refuses it together with full value classes. |

## Known problems that are not part of this plan

- **`http/test/ContextSketchTest.kt`.** A test whose name contains a comma (`a context that extends another holds it as a part, and its resolver…`) stops the macOS (native) test build, because Kotlin/Native refuses `,` in a name. The JVM and Wasm builds are fine.
