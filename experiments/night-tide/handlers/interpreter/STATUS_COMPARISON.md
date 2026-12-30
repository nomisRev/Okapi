# Status types in Effect and http4s

Checked 2026-12-30 to close the E2 design review. Simon approved the tested open
Status representation with custom singleton support. This comparison does not
change that decision. The typed status and response-codec foundation is now
implemented in the library; direct interpreter integration remains next.

## Effect

Effect v4 has type-level status information, but no common nominal Status class
hierarchy like the proposed Kotlin API:

- `HttpStatus.fromLiteral("NotFound")` has numeric literal type `404`. The named
  lookup keys form a closed union. This is a literal mapping, not subclassing.
  [HttpStatus API](https://effect.website/docs/v4/api/effect/http/HttpStatus)
- HTTP responses still store `status: number`. Custom numeric statuses are not
  restricted to the named lookup keys.
  [HttpServerResponse API](https://effect.website/docs/v4/api/effect/http/HttpServerResponse)
- The API layer has distinct errors such as `HttpApiError.NotFound`, usable in
  the typed failure channel. Users can define additional error schemas and
  problem classes with their own status. This error model is extensible; it is
  not a closed enumeration of status subclasses.
  [HttpApiError API](https://effect.website/docs/v4/api/effect/http-api/HttpApiError)
- A schema's status annotation accepts a number or a known name. `NoContent`
  represents a void result annotated with 204, rather than a returned 204 value.
  [HttpApiSchema API](https://effect.website/docs/v4/api/effect/http-api/HttpApiSchema)

For example, the following preserves the exact numeric type:

```typescript
const missing: 404 = HttpStatus.fromLiteral("NotFound")
```

The closest counterpart to `Raise<Status.NotFound>` is Effect's distinct API
error type, rather than its raw response status field. TypeScript's literal and
union types provide mechanisms that Kotlin's nominal singleton design replaces.

## http4s

Checked the released `v0.23.39` and `v1.0.0-M50` sources. Both implement Status
as a sealed abstract case class with a private constructor. External applications
cannot subclass it. Named statuses such as NotFound and NoContent are values
declared as Status, not individual library-defined status subclasses.

The values are nevertheless open to additional codes: `fromInt` accepts valid
codes from 100 through 599, including ones absent from the named constants.
Thus a closed inheritance hierarchy does not mean a closed set of status codes.
[0.23.39 Status source](https://github.com/http4s/http4s/blob/v0.23.39/core/shared/src/main/scala/org/http4s/Status.scala),
[1.0.0-M50 Status source](https://github.com/http4s/http4s/blob/v1.0.0-M50/core/shared/src/main/scala/org/http4s/Status.scala).

Scala can name the singleton type of a stable value, but ordinary http4s
responses do not preserve a particular code as a response type parameter. DSL
response builders return an effect containing a Response; its status remains
a value. [Response generator source](https://github.com/http4s/http4s/blob/v0.23.39/dsl/src/main/scala/org/http4s/dsl/impl/ResponseGenerator.scala).

One separate difference: http4s 0.23 deprecates custom reason phrases and the
1.0 milestone removes that constructor support. This does not change numeric
custom-code support. Our prototype explored custom reasons, but the subsequent
review deferred that API: the library keeps canonical reasons and accepts only
a numeric code when declaring a custom singleton. [Status source and deprecation](https://github.com/http4s/http4s/blob/v0.23.39/core/shared/src/main/scala/org/http4s/Status.scala).

## Consequence for typed-http

Keep the approved open Status design. A declared status object supplies both
the wire code and an exact Kotlin value type, including for custom singleton
statuses. Endpoint codecs recover the declared object. Numeric equality and
lookup remain separate from this type identity. The [implementation notes](FIRST_MIGRATION.md)
record the affected library APIs and validation. The library is unpublished;
callers are updated directly without compatibility aliases.
