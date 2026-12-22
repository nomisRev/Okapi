# Validation

Declare a rule on the value that crosses the wire. The library checks it after decoding
and before encoding. A scalar can carry the same rules to several endpoints.

```kotlin
val score = Scalar.int.range(0..100)
val rankings = Endpoint(POST, "players" / Path.int("id").min(1), ok(text())) { id ->
    Parts.Pair(id, Query("score", score).list(min = 1, max = 5))
}
```

A request for `/players/7?score=10&score=10` gives the handler `7 to listOf(10, 10)`.
A score of 101 or six scores give a 400. A request for `/players/0` misses this route
because the router checks the capture. A client given any of these inputs fails
with [`Rejected`](../http/src/Part.kt) before sending the request. A capture keeps its
original type for route selection through validation and transforms. A narrowed string
still yields to a numeric capture, and overlapping numeric routes are refused at registration.

## Values and presence

| Declaration | What it checks |
|---|---|
| `Query.long("id").min(1L).max(10L)` | An inclusive range, in the value's own type |
| `Header.string("X-Tag").length(1, 8).pattern("^[A-Z]+$").nullable()` | An absent header gives null. A present one needs one to eight uppercase letters |
| `Query.int("limit").range(1..100).default(10)` | An absent limit gives 10. The default must satisfy the range when declared |
| `Query.int("id").set(2, 4)` | Two to four distinct decoded integers |
| `json<List<Int?>>().size(1, 4)` | One to four entries, including any nulls |
| `text().validate("blank note") { it.isNotBlank() }.limit(1024)` | A nonblank string and at most 1024 bytes buffered on read |
| `bytes().byteSize(1, 1024)` | One to 1024 bytes on read and write |

Apply value rules before choosing a single modifier for absence or repetition.
`nullable()` and `optional()` give the same result. Duplicate single values and malformed
values still fail. A missing list or set is empty, which fails a positive minimum.
Repeated headers count the members that the receiver reads. For example, `"red, blue"`
counts as two members even when written as one line. Empty members are ignored and
a comma inside quotes stays in its member. The writer checks those members against
the same rules before sending. Query values keep their commas. A list retains duplicates
and order.

[Form fields](forms.md) use the same scalar rules, including `.range(1..10)`.
For a complete record use `Field.int("copies").nullable()`. For a streaming section
use `Section.int("copies").maybe()`. An omitted section produces no callback.
File `byteSize` applies per occurrence, even if the handler skips the file.

A range rejects non-finite floating point bounds and inputs, and treats both signs of zero
as equal. String length counts Unicode code points. A pattern searches for a substring
unless anchored. Choose regex syntax supported on all of your target platforms.

Rules run in declaration order. The first failure stops that value, and other fields
can still report their own problems. A rule placed before a `transform` applies to the
type on the wire and one after it applies to the new type. Within each type the library
rejects contradictory bounds at declaration. `Doc.constraints` carries the combined
bounds and the reasons of custom predicates. `Doc.occurrences` records list or set
bounds separately. A reason describes a predicate without making it a portable schema.

## Streams and errors

```kotlin
val file = stream().byteSize(max = 1_000_000)
val samples = json.lines<Int>().items(1, 100, "negative sample") { it >= 0 }
val updates = json.events<String>().items(min = 1)
```

A binary body's `byteSize` measures the encoded payload before decoding and after
encoding, including any bytes added by a custom codec. A raw stream counts bytes.
Lines and events count complete items, independent of how
the network cuts the stream. The stream checks each maximum and predicate before
forwarding the offending chunk or item. A minimum is checked only at normal completion.
Reading a prefix leaves the rest unchecked, and a late failure cannot undo an earlier write.

For a request the server applies the endpoint's `malformed` mapping or answers 400
by default. A byte ceiling gives 413. A client reading an invalid response receives
`Rejected`, as does a handler writing an invalid result. A streaming failure may arrive
after the HTTP status was sent. Keep `limit` on a whole body when the amount of data
buffered matters. A validation rule on the decoded value runs after buffering.
