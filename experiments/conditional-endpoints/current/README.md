# A typed 428 for a product edit

A client that forgot If-Match needs instructions. A client with a stale tag
needs to resolve a conflict. The [two PUT declarations](contract/Contract.kt)
keep these cases separate. Mount one per router since both use the same path.

```kotlin
val put = Endpoint.put { "products" / long("id") }
val body = json<NewProduct>().limit(128)

val required = put
    .parameters { id -> Parts.Rename(id, requiredMatch(), body) }
    .errors(failures)
    .errors(missingMatch)
    .returns(ok(json<Product>()))

val optional = put
    .parameters { id -> Parts.Edit(id, writeConditions(), body) }
    .errors(failures)
    .returns(ok(json<Product>()))
```

The [fixed factories](../conditions/FixedParts.kt) compose individual tag
and date parts. The sample uses a 128-byte JSON limit to exercise 413.
A store receives a predicate to evaluate on the selected representation under
the same lock as the update. The product in this example always exists.

## Where the explanation comes from

The [tag decoder](../conditions/TagPart.kt) marks an absent required tag with
status 428. The framework's normal unreadable-input path produces UTF-8 text
before the business handler runs. A typical response body is

```text
header 'If-Match': required. Supply the resource's current strong ETag in If-Match and retry.
```

The response declaration teaches the typed client to decode that text and
OpenAPI to describe it. It also lets a handler explicitly raise the same case.

```kotlin
val missingMatch = case(Status.PreconditionRequired, text())
    .transform(::MatchRequired, MatchRequired::message)
    .description("Supply the current strong ETag in If-Match and retry.")
```

The shared `failures` description has three text outputs and an exact
bodyless status. Separate message types let Kotlin distinguish the failures
when a caller handles only one. Mapping every unreadable input through one
`.malformed` callback would require reimplementing status selection.

| Condition | Response | Independent error |
| --- | --- | --- |
| Malformed tag syntax, invalid JSON or mixed field errors | 400 text | `InvalidRequest` |
| The current version fails the conditions | 412 empty | `Status.PreconditionFailed` |
| Body exceeds the sample limit | 413 text | `LargeRequest` |
| Unsupported media type alone | 415 text | `UnsupportedMedia` |
| Missing If-Match alone on required operation | 428 text | `MatchRequired` |

An oversized body fails during the initial size check, even if the required
header is absent. A missing header and an unsupported media type are two
field errors with different statuses. This decoder combines them into 400.
That precedence is a framework choice. A valid optional PUT without a tag
reaches the store.

## Using one endpoint from an editor

```kotlin
val send = required.client(http)
val edit = Rename(id, RequiredMatch(tag), NewProduct("Split keyboard"))
val product = send(edit)
```

Kotlin infers a suspending function from `Rename` to `Product` with five
`Raise` contexts. The optional client takes `Edit` and has four. The call
above assumes a context for each error. A caller can handle only the missing
tag, leaving stale writes and the other errors to its own caller.

```kotlin
val product = recover({ send(edit) }) { error: MatchRequired ->
    explain(error.message)
    null
}
```

A typed required input always supplies a tag. To test a real 428, strip
the field in transport. Do not retry an edit against a newer version without
checking that it still applies. [RFC 6585 §3](https://www.rfc-editor.org/rfc/rfc6585.html#section-3)
calls for resubmission guidance and prohibits caching 428 responses.

## What the tests distinguish

* [Typed clients](contract/ContractTest.kt) compare automatic and explicit
  428 responses, check the exact client signatures and recover 428 while
  propagating 412. A client for the optional policy treats an unexpected 428
  as an undeclared status.
* [OpenAPI](schema/WriteSchemaTest.kt) checks required header flags and the
  actual status sets, response media types and schemas. The negative control
  requires the header but omits the output. The declaration still compiles,
  the router still emits 428, OpenAPI omits it and the client receives
  `UnexpectedStatus`. Pairing the input and error is a convention.
* [Netty](netty/NettyContractTest.kt) reads a cached product, drops the header
  twice and decodes each 428 inside `required.exchange`. Both attempts reach
  the server without a mutation. A successful retry invalidates the cached
  GET, then a 412 leaves the newer GET intact. See
  [RFC 9111 §4.4](https://www.rfc-editor.org/rfc/rfc9111.html#section-4.4).

## Reproduce

Run `python3 -B experiments/conditional-endpoints/current/run.py --wasm`
from the repository root. Omit `--wasm` for JVM only. [The runner](run.py)
uses a temporary archive of `6479f89`, the builder and scoped exchange revision
used for this review. Pass `--base HEAD` to exercise another committed tree.
The staging step installs the existing experimental parts and tag comparison
rules in that copy. It leaves the builder, error interpreters, client, cache,
OpenAPI generator and production working tree unchanged.

The public design question is whether to leave this pairing explicit or add
a check for a missing 428 declaration when finishing an endpoint. This probe
keeps it explicit. A check would need to account for applications that take
over unreadable input mapping or use their own response body.
