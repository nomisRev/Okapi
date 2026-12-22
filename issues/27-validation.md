# 27. Value validation and field counts

**Design for review, 2026-12-22.** [Run the experiment](../experiments/forms/README.md).
The runner patches a copy of the library. Existing consumers see no API change.

## What an endpoint says

A value constraint checks one decoded value. An occurrence count (also called cardinality)
says how often a name can appear. A nullable Kotlin property represents a missing value.
Keep the three choices visible in the declaration.

```kotlin
@Parts
data class Scores(val id: Int, val scores: List<Int>, val label: String?, val note: String?)

val score = Scalar.int.range(0..100)

val scores = Endpoint(POST, "players" / Path.int("id").min(1) / "scores", ok(text())) { id ->
    Parts.Scores(
        id = id,
        scores = Query("score", score).list(min = 1, max = 5),
        label = Header.string("X-Label").length(1, 8).pattern("^[A-Z]+$").nullable(),
        note = text().length(max = 80).limit(1024).nullable(),
    )
}
```

[This endpoint runs](../experiments/forms/Values.kt). The same score declaration can be written
`Query.int("score").range(0..100).list(1, 5)`. A single score of 101 fails the value check.
Six scores of 50 fail the count check. An absent label gives `null`. A present empty label fails
the length check. The note has separate limits on decoded characters and incoming bytes.

## Absence, null and repetition

| Declaration | Kotlin value | Meaning |
|---|---|---|
| `Field.int("n")` | `Int` | Exactly one value |
| `Field.int("n").nullable()` | `Int?` | Absence becomes null and a null sends nothing |
| `Field.int("n").default(1)` | `Int` | No occurrence becomes one, one sends none |
| `Field.int("n").list(1, 3)` | `List<Int>` | One to three occurrences, preserving duplicates and order |
| `Field.int("n").set(1, 3)` | `Set<Int>` | One to three distinct decoded values |
| `Section.int("n").maybe()` | One `Int` per callback | Absence gives no callback |
| `Section.file("file").occurs(1, 3)` | One live `FilePart` per callback | One to three files, each consumed in its own callback |
| `json<List<Int?>>().size(1, 3)` | `List<Int?>` | A JSON array with explicit null slots, which count towards its size |

Use one terminal modifier per named declaration. An absent file leaves no slot and has no index.
If a sender omits the second of three files, the receiver observes two files. No field distinguishes
that omission from omitting the third. A zero-byte file is still a file. Standard repeated form
fields cannot round-trip `List<Upload?>` or distinguish `null` from an empty list in `List<Upload>?`.
Use named slots or an explicit manifest when position matters. For example, give each attachment
an ID and include ordered nullable IDs in a JSON manifest.

`nullable()` gives the handler a `T?` for a query parameter, header, bounded field or body.
For example, `Field.file("file").nullable()` gives an `Upload?`. The probe reuses the existing
`optional()` implementation for parameters and bodies. Only streamed multipart sections have
`maybe()`, shorthand for `occurs(0, 1)`. The callback receives a `T` when the section is present
and never runs for an absent section.

A path segment must exist. Authentication has its own optional security policy and remains
separate. `json<Int?>()` requires a body and permits JSON null.
`json<Int>().nullable()` permits a missing body and requires an integer in a present one.
Neither silently maps an invalid value to null.

The [multipart contract](25-multipart.md) specifies completion checks, skipped files and
client preflight. Use `occurs` only on streams. It keeps the case payload singular. A bare case
occurs once, `occurs()` permits zero or more, and `occurs(min = 2)` has no upper bound.
Both list and set default to empty when absent. A positive minimum rejects that result.

## Inclusive ranges

```kotlin
Query.int("limit").range(1..100).nullable()
Path.long("id").min(1L)
Field.double("fraction").range(0.0..1.0)
Header.int("X-Retries").max(5)
```

Give `range` one signature taking `ClosedRange<A>` of the value type. An `IntRange` fits an
`Int` and a `LongRange` fits a `Long`. A named range can be shared across declarations.
Use `min` or `max` for a single inclusive bound. Chaining them remains useful when the bounds
come from different places. A second `range(min, max)` spelling adds no expressiveness.

Kotlin promotes narrow integer ranges to wider types. For a byte or short, write
`Query.byte("limit").min(1).max(100)` to keep the bounds checked against the declared type.
The prototype refuses mismatched range types at compile time. Empty ranges fail when the
endpoint is built. Both signs of floating-point zero compare equal at a boundary.

## Where each rule belongs

| Surface | Checks | Timing |
|---|---|---|
| `Scalar`, captures, query, header, form field, section and formatted body | `min`, `max`, `range` on ordered values, `length` and `pattern` on strings, `validate(reason) { … }` on any value | After decoding, before encoding |
| Query, header and form collections | Per-item checks followed by `list` or `set` bounds | Counts use decoded members, including header splitting and set deduplication |
| Bounded collections inside formatted bodies | `size(min, max)` and custom predicates | Once decoded, before serialization |
| Binary body, raw stream, bounded file, streamed file | `byteSize(min, max)` | Payload bytes only, including skipped multipart content |
| NDJSON and server-sent events | `items(min, max) { … }` | Each framed item, then the minimum at normal completion |
| Generated records and domain types | Check constituent parts. Use a bidirectional transform to enforce relationships on construction and extraction | After the necessary fields are available |
| Status cases and security | Check the selected response's parts. Keep credential verification in authentication | No generic range check on HTTP status selection or an authentication policy |

Bounds are inclusive. Equal endpoints select an exact count or value. A malformed range or
pattern fails when constructing the endpoint. Ordered checks use the value's Kotlin ordering.
A floating-point range requires finite endpoints and finite input. Unconstrained parsers keep
their existing behaviour. A constrained default is checked at declaration. Reuse an invariant
through `Scalar.int.min(1).transform(::ProjectId, ProjectId::value)`.

String length counts Unicode code points. A supplementary character counts once. A base character
and a combining mark count twice. Patterns use substring search with explicit anchors for whole
values, following [JSON Schema Validation 2020-12, 6.3](https://json-schema.org/draft/2020-12/json-schema-validation#section-6.3).
Use portable regex syntax for a published contract. Kotlin regex engines differ across targets.
The existing read limit on `Body` controls buffering. A length or size rule alone cannot cap
the memory needed to decode a body.

## Error and streaming contract

- A path capture participates in route matching, including its cached parse. A refused capture
  leaves the route unmatched, consistent with `Capture.transform`. The client refuses to encode
  the same invalid value. A query, header or body failure uses `Problem` at its original location,
  with the ordinary `malformed` mapping or 400. A byte ceiling gives 413.
- Client input and invalid response output fail locally with `Rejected`. A handler bug must not
  produce a malformed-request response. Invalid response data fails on the reading client.
  Never catch cancellation or a storage failure as a validation error.
- Check every declared rule on both read and write. The first failing rule stops that value.
  Independent record members and repeated parameters keep their existing error accumulation.
  Invalid or duplicate single values remain errors with `nullable`, `maybe` or `default`.
- Check stream maxima before forwarding the offending item or chunk. Check minima only on a
  normal end. Early cancellation gives no guarantee about unread data. A late failure cannot
  undo a write. Raw streams have no stable chunk count. A framed item count uses logical values.
  For typed multipart, [issue 25](25-multipart.md) also checks an untouched request before success.

## Implementation and documentation

[Rules](../experiments/forms/Validation.kt) carry a typed predicate and a descriptive constraint.
[The patch](../experiments/forms/validation.diff) retains the receiver type so a validated
parameter can still become a list and a validated body can still set a read limit.
[Stream checks](../experiments/forms/StreamRules.kt) operate incrementally. Library code uses
the existing rejection path. No new dependency or endpoint annotation is needed.

[OpenAPI](4-openapi.md) places scalar constraints on the item, counts on the property and
presence in the containing object's required names. Store numeric bounds without converting
integers to doubles. Distinguish item counts, byte counts and character counts. Do not promise
a JSON Schema equivalent for an arbitrary Kotlin predicate, cross-field check or interleaving.
The [schema comparison](../experiments/forms/Counts.kt) covers the multipart example only.

Before production, preserve distinctness and the strongest combined bounds in exported schemas,
reject contradictory chained rules at declaration, and restrict `items` to framed streams in
the type system. The probe exposes that extension on any stream and checks chained rules
individually. Check specialized compiler diagnostics, cross-platform regex behaviour and transport
cancellation under load. The probe executes on JVM and compiles the library on all three targets.
