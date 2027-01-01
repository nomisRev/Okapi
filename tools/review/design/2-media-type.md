# 2. `MediaType` instead of strings

## Problem

A media type is a `String` everywhere: `Format("application/json", Json)`, `text("text/csv")`, `bytes("image/png")`,
`stream(…)`, `lines(mediaType = …)`, `Doc.mediaTypes`, and the `Content-Type` and `Accept` headers.
Comparison goes through a private helper, `String.essence()` in `http/src/Format.kt`, which **drops the parameters** and lowercases the rest.
About 45 places in `http/src` and `auth/http-jwt/src` handle media types as text: `Format.kt`, `Stream.kt`, `Endpoint.kt`, `Record.kt`, `Part.kt`, `Readings.kt`, `Jwt.kt`.

Dropping the parameters loses meaning that a parameter can carry:

- `text/plain; charset=utf-8` and `text/plain; charset=iso-8859-1` are read as the same body.
- `application/json; profile=…` (RFC 6906), `multipart/form-data; boundary=…` and `application/vnd.api+json; ext=…` all lose the part that matters.

## Decisions

### Parameters are kept

They are part of the value, and matching uses them (see below).

### Case sensitivity follows the RFC, with no option

RFC 9110 fixes which parts compare case-insensitively, so there is nothing to configure. A setting would only let an API be wrong:

| Part | Case | Source |
|---|---|---|
| type, subtype | insensitive | RFC 9110, 8.3.1 |
| parameter name | insensitive | RFC 9110, 5.6.6 |
| parameter value | depends on the parameter | RFC 9110, 5.6.6 |
| value of `charset` | insensitive | RFC 9110, 8.3.2 |
| value of `boundary` and most others | sensitive | RFC 2046, 5.1.1 |

Recommendation:

- When parsing, lowercase the type, the subtype and the parameter names.
- Lowercase the value of `charset`.
- Keep every other value as it was sent.
- Strip the quotes around a quoted value: `charset="utf-8"` is `charset=utf-8`.

Two media types are then equal exactly when their normalised text is equal.

### Matching: what a received `Content-Type` must be to be read as an expected one

- The type and subtype must be equal.
- No parameter that both name may have another value. A parameter that the received type leaves out is allowed (decided 2026-12-20: requiring it, as Ktor's `match` does, refused a bare `text/plain`).
- Parameters the expected type doesn't name are allowed.

So `json` (`application/json`) reads `application/json; charset=utf-8`. A body declared as `text("text/plain; charset=utf-8")` refuses `charset=iso-8859-1` with a 415 instead of decoding it wrongly.

`Accept` keeps its own rules (RFC 9110, 12.5.1): `*/*`, `type/*`, `q=`, and the most specific range wins. That logic moves from `preferred(...)` onto the type.

## Design

As built (2026-12-20): `MediaType("…")` through `operator fun invoke` on a `companion object` (`parse` on the JVM), with a private constructor;
the constants grouped by type as in Ktor (`MediaType.Image.Png`), without parameters; `text()` adds `charset=utf-8` to a `text/…` type.
The sketch below is the earlier one.

```kotlin
/** A `String` at run time, normalised once when it is made: `application/json; charset=utf-8`. */
@JvmInline
value class MediaType private constructor(val text: String) {
    val type: String get() = …       // a substring of `text`
    val subtype: String get() = …
    fun parameter(name: String): String? = …   // a scan of `text`: no map is built
    /** Matching, as described above. */
    fun accepts(received: MediaType): Boolean = …
    override fun toString(): String = text

    companion object {
        fun parse(text: String): MediaType      // throws IllegalArgumentException
        fun valid(text: String): Boolean         // for engines, as Status.valid
        val Json = parse("application/json")
        val NdJson = parse("application/x-ndjson")
        val EventStream = parse("text/event-stream")
        val OctetStream = parse("application/octet-stream")
        val PlainText = parse("text/plain; charset=utf-8")
        val Cbor = parse("application/cbor")
        // …
    }
}
```

- **One field, so it can be `@JvmInline`.** A multi-field value class is refused, and a regular class would allocate for every received `Content-Type`.
- Only `type`, `subtype` and `parameter()` return new substrings. `accepts` and the equality checks scan `text` and allocate nothing.
- The suffix (`+json`) may get `structuredSuffix: String?` if a format needs it. It isn't needed now.

## Affected

- `http/src/Format.kt`: `Wire`, `Body`, `Format`, `text()`, `bytes()`, `preferred`, `unexpectedMediaType`, `essence()` (removed).
- `http/src/Stream.kt`: `Streamed`, `stream()`, `lines()`, `events()`.
- `http/src/Part.kt`: the type of `Doc.mediaTypes`. `Doc.type` stays a `String`, because it is documentation.
- `http/src/Endpoint.kt`: the `Accept` a client sends.
- `auth/http-jwt/src/Jwt.kt`, `auth/http-jwt/src/Jwks.kt`: `application/jwk-set+json`.
- The tests and `examples/example/` that pass strings.

## Done when

- No public function takes a media type as a `String`.
- The tests show that:
  - `Application/JSON; Charset="UTF-8"` is read by `json`;
  - a `charset` that a body declares is enforced (415);
  - `boundary` keeps its case;
  - `Accept` with `q=` and wildcards still picks the same format as today.
- The JVM, Wasm and native builds are green.

## Interaction with #3

`Content-Type` is found in the headers through `Values.header(…)`. Once #3 lands, that lookup has one home. This issue does not depend on #3.
