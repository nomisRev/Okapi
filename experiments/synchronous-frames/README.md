# Finite examples for framed streams

**Share the item codec and its schema. Keep the sequence in HTTP.** A list of
two books can describe one HTTP exchange and supply two separate message
examples for AsyncAPI. Neither projection needs to collect a flow, call a
handler or run a coroutine during endpoint construction.

This is an isolated experiment. The [patch](framing.patch) and [codec](Frames.kt)
run against `caabc55`. [Production stream examples](../../docs/openapi.md#stream-examples)
use `exampleFlow` on the endpoint so headers and other fields participate in validation.

## What worked

The [test](FramesTest.kt) builds these values at file initialization.

```kotlin
val books = [Book("Ada + 茶"), Book("Second\nline")]
val lines = json.lines<Book>().items(min = 2, max = 2) { it.title.isNotBlank() }
val batch = lines.example(books, "books")
val publish = Endpoint(POST, "import", noContent()) { Parts.Pair(Header.string("Batch"), batch) }

val updates = [
    ServerSentEvent(books.first(), "published", "17", 1200),
    ServerSentEvent(books.last(), "updated"),
]
val feed = Endpoint(GET, "feed", ok(json.serverSentEvents<Book>().example(updates, "books")))
```

The example is attached to the part that knows the element type. This works even
when a request also needs a header. It documents the body alone. The handler
and client still exchange a `Flow`. A transform returning an ordinary `Part`
cannot accidentally supply an arbitrary flow to the example builder.

One synchronous writer produces a complete record. On the network, a flow
adapter encodes that text as UTF-8 and the existing line splitter reads arbitrary
chunks. An example already has the complete record, so it can feed lines directly
into the same SSE parser. A fresh counter checks the count and predicate on
each side of the codec. The second event inherits ID `17` and the retry delay
on read, even though its writer omitted both. A predicate can therefore pass
on write and fail on read.

| Consumer | Projection of the same two books |
|---|---|
| NDJSON | One array of JSON objects and the exact newline-delimited HTTP text |
| SSE | One array of parsed events with string `data` and the exact HTTP text, including multiline data |
| AsyncAPI | One message schema and two named examples, each carrying a single JSON object |

[OpenAPI 3.2 sections 4.14.3–4.14.4](https://spec.openapis.org/oas/v3.2.0.html#media-type-object)
describe the HTTP sequence. For [AsyncAPI 3.0 message examples](https://www.asyncapi.com/docs/reference/specification/v3.0.0#messageExampleObject)
the sample uses the JSON parsed from each encoded payload. This preserves
`@SerialName` and explicit nulls. SSE metadata stays in HTTP. Two different
event names in the sample share one payload type. The channel name and message
key are explicit fixture choices. A sample event name cannot establish a full
channel contract.

The existing [JsonSchemas.describe](../../http-json-schema/src/Values.kt)
already describes one item without its sequence constraints. With Draft 7 and
document-relative component references it produces the same AsyncAPI message
for NDJSON, plain SSE and SSE with metadata. The test compares their send
representations. A receive operation would use `Direction.Decode`.

## What to keep for production

- Extract the synchronous record writer, SSE parser and item checks first.
  Keep chunking, cancellation and backpressure in the existing flow adapters.
  Measure the extra parsed event allocation before changing the runtime.
- Keep the reusable payload independent of both documentation formats.
  This probe stores two JSON arrays on one `Doc` and supports one example
  per part. Production could retain encoded records and project them on demand.
  Decide how named examples compose with headers, transforms and endpoint-level
  checks before exposing `.example`. The probe also changes the return type of
  `.items`, allowing a second call that it rejects at runtime.
- Limit publication separately. The parser enforces line and event ceilings,
  while a finite list still has no total byte budget. The probe handles JSON
  payloads only. It defines no binary representation or AsyncAPI protocol binding.

## Reproduce

Run `sh experiments/synchronous-frames/run.sh` from the repository. It tests
the three modules on the JVM in a fresh directory under `build/`, downloads
the [pinned AsyncAPI schema](https://github.com/asyncapi/spec-json-schemas/blob/469c2b2bf5ed88e0cdf1e48975b93a87c710d229/schemas/3.0.0.json)
once and checks the output with `uv`. Run `sh scripts/test-openapi.sh` first
to include the published OpenAPI document schema check.

The run passed 298 HTTP, 9 JSON Schema and 109 OpenAPI tests. The HTTP tests
exercise the modified runtime. The five new tests compare the encoded request
and response with real HTTP writers and exercise failed item checks.
[check.py](check.py) validates both documents structurally, each item including
nested SSE data, and the two payloads against the referenced schema. This
covers a minimal channel fixture. It does not check all AsyncAPI semantic
rules or exercise a broker.
