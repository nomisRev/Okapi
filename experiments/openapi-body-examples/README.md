# Examples for forms, streams and binary bodies

This comparison runs on a private copy of revision `8ba6ffb` to preserve the original
viewer results. [Form examples](../../docs/openapi.md#form-examples) have since shipped
with fixes for Swagger UI. The [synchronous framing experiment](../synchronous-frames/README.md)
continues the stream investigation. Raw binary content remains unsupported.

## What other frameworks do

I read the following sources directly. Paths are relative to the
[framework checkouts](../../research-frameworks/README.md). Each finding is about the
named code path and revision.

| Source | Findings |
|---|---|
| http4k `b301403` · `http4k/core/api/openapi/src/main/kotlin/org/http4k/contract/openapi/v3/OpenApi3.kt:276–302,329–336` | Looks up URL-encoded and multipart text examples by field name. An `InputStream` example yields a binary schema. |
| Tapir `fea785d5f` · `tapir/core/src/main/scala/sttp/tapir/EndpointIO.scala:797–802` | `StreamBodyIO.encodedExample` takes an already encoded value because the stream lacks the later deserializer. In `tapir/docs/openapi-docs/src/main/scala/sttp/tapir/docs/openapi/`, `EndpointToOpenAPIPaths.scala:100` forwards those examples for requests. `EndpointToOperationResponse.scala:134` forwards ordinary examples and passes an empty list for the encoded ones. |
| TypeSpec `4412052` · `typespec/packages/openapi3/src/openapi.ts:1290–1340,1407–1438` and `examples.ts:299–322` | Emits multipart properties, encodings and operation examples. The raw file branch returns a binary schema. A successful OpenAPI 3.2 SSE item schema is returned before the normal example projection. |
| FastAPI `48f3584` · `fastapi/fastapi/params.py:615–785` and `fastapi/fastapi/openapi/utils.py:245–255,412–447` | Form and File accept explicit examples. Request body examples are JSON-encoded. The automatic JSONL and SSE response paths derive item schemas without iterating a generator. |
| Ktor `5adf9f793` · `ktor/ktor-shared/ktor-openapi-schema/common/src/io/ktor/openapi/ExampleObject.kt:22–31` | Models an embedded value or a URL through `externalValue`. |
| Swagger Core `900fa56` · `swagger-core/modules/swagger-core/src/main/java/io/swagger/v3/core/util/AnnotationsUtils.java:434–459` | Copies the explicit external URI. For an inline literal it tries JSON, then falls back to text. |

## What compiled and ran

### Forms need no new DSL

```kotlin
val fields = Parts.Triple(Field.string("title"), Field.int("copies").list(), Field.boolean("gift").default(false))
val order = Endpoint(POST, "order", noContent()) { form(fields) }
    .requestExample(Triple("Ada + tea & 茶", [2, 7], false))
```

The [experiment](projection.patch) observes the inner message already written by
[FormBody.write](../../http/src/Form.kt). This works inside a record even when a query
parameter has the same name. The normal writer, reader and byte ceiling still run.
The existing parameter conversion projects the field strings to numbers, booleans and arrays.
The named example on the request media type contains both representations.

```json
{
  "dataValue": {"title":"Ada + tea & 茶","copies":[2,7]},
  "serializedValue": "title=Ada+%2B+tea+%26+%E8%8C%B6&copies=2&copies=7"
}
```

Switching to `multipart(fields)` gives the same object. The wire boundary varies with
each write, so only the object is published. Match the declared media type independently
of the boundary. Keep the inner message local to example construction in production.
The probe adds a reference to every `Outgoing` for simplicity.

An absent optional file works. The probe refuses present files. Dropping a required file
would yield an incomplete example. A filename or URL alone would misrepresent its bytes.
An external multipart example would have to contain the whole serialized entity with
matching boundary metadata. Start with text fields and keep file selection manual.

### Framed streams can use a finite list

```kotlin
val lines = json.lines<Update>().items(min = 2, max = 2) { it.title.isNotBlank() }
val read = Endpoint(GET, "lines", ok(lines))
val documented = read.responseExample(items = [Update("FirstBook"), Update("LastBook")])
```

The [suspending overloads](BodyExamples.kt) accept a list for a whole streamed input or
output. They exercise the existing writer, item count and predicate, then read the
buffered bytes back. [splitLines](../../http/src/Stream.kt) and
[readEvents](../../http/src/ServerSentEvent.kt) turn those same bytes into structured
examples. SSE preserves multiline JSON as a string, numeric retry and inherited ID and
retry state. The original text stays available in `serializedValue`. The two representations
follow [OpenAPI 3.2 §4.14.3–4](https://spec.openapis.org/oas/v3.2.0.html#complete-vs-streaming-content)
and [§4.19](https://spec.openapis.org/oas/v3.2.0.html#example-object).

Three constraints affect the API decision.

* Kotlin 2.5 reports overload ambiguity for `read.responseExample([…])` alongside the
  current generic overload. A named `items` argument or a separately typed list compiles.
* A finite input alone cannot guarantee safety. A transformed part can substitute a
  live flow. The probe accepts only the built-in JSON framers and their checked variants,
  refuses ordinary flows and bounds the complete fixture at 1 MiB for the experiment.
  It does not cover nested flows, streamed multipart, raw chunks or multi-case outputs.
* Collection suspends. The calls above therefore need a suspending context. For ordinary
  top-level endpoint values, extract synchronous item encoding, decoding and count checks
  from the existing framers. Share those with the flow operators. A body-level example
  could then work inside a record. This alternative has not been implemented.

The synchronous option worth prototyping puts the example next to the framer. It would
need to preserve the item type through `items`, which currently returns a general `Part`.

```kotlin
val feed = Endpoint(GET, "feed", ok(
    json.events<Update>().items(min = 1).example([Update("FirstBook")])
))
```

For AsyncAPI the reusable part is the typed payload example and its serializer. Keep
HTTP status, form encoding, SSE framing and NDJSON line breaks in the HTTP projection.

### Binary content needs an explicit publication decision

`download.responseExample(externalValue = "./cover.bin")` compiled for a single
`ByteString` response. The generator emits the URI without reading or publishing a file.
It cannot validate the remote bytes. All three viewers attempted to fetch the example
while displaying the docs. The browser test intercepted those requests. Prefer a trusted
asset served under the same access policy as the docs. Do not generate a route for
arbitrary uploads or turn raw bytes into a base64 string unless the codec specifies that
encoding. See [OpenAPI 3.2 §4.19.2](https://spec.openapis.org/oas/v3.2.0.html#working-with-examples).

## Browser observations

[Chrome 159 probe](viewers.mjs), local bundles, intercepted requests, untouched controls.
The first 21 runs used the generated pages, including our current Swagger UI adapter.
The remaining 14 runs varied the document delivered to a single viewer at a time.

| Fixture | Scalar 1.89.0 | Swagger UI 5.36.0 | Redoc CE 3.4.2 |
|---|---|---|---|
| URL-encoded form | Sent the exact encoded body | Sent generated defaults | Displayed the supplied title |
| Multipart | Sent the title but omitted optional copies | Sent generated defaults | Displayed the supplied title |
| Absent optional file | Sent only the title | Added a placeholder file field | Displayed the supplied title |
| SSE and NDJSON responses | Showed both records with framing | Showed the data array | Showed both records with framing |
| NDJSON request | Sent the two lines including final LF | Sent a JSON array | Displayed both records |
| Binary URI | Attempted fetch | Attempted fetch | Attempted fetch |

Swagger UI builds form inputs from individual schemas in
`swagger-ui/src/core/plugins/oas3/components/request-body.jsx:129–173`. Copying the
field examples into the viewer's property schemas filled the title, but joined copies
as `2,7`. Adding [explicit form encoding](https://spec.openapis.org/oas/v3.2.0.html#encoding-object)
with `style: form` and `explode: true` sent separate copies in both encodings.
Swagger still sent the defaulted boolean. With a binary string schema it sent an empty
part for the absent file. A serialized NDJSON string in `value` was sent quoted,
even with a string schema. A simple key rename cannot fix it.

Scalar's multipart curl sample included both copies. Its actual submission omitted the
unchecked optional field even with explicit encoding. Marking it required sent both
copies, but changes the contract. Removing `serializedValue` still produced the correct
NDJSON request in Scalar. These results concern one named example per media type.

## Corpus and reproduction

[Census](census.py) of the 2026-12-03 OpenAPI-kt snapshot. Counts refer to media entries
on fixed methods under OpenAPI 3 paths, following local references. Schema-only examples
are excluded. A map with several named examples counts as one media entry.

| Media entries | With explicit media examples | Total |
|---|---:|---:|
| URL-encoded requests | 73 | 1,744 |
| Multipart form requests | 24 | 819 |
| SSE responses | 0 | 4 |
| JSON lines and sequences, both directions | 2 | 6 |
| Selected binary media, both directions | 592 | 2,455 |

Object examples outnumbered strings 70 to 11 for URL-encoded requests and 21 to 6 for
multipart requests. Binary media here means image, audio, video, PDF, ZIP and octet-stream.
No explicit external example was found in those entries. Media type alone does not
establish that a string is valid binary content. The stream sample is too small to infer usage.

```sh
sh experiments/openapi-body-examples/run.sh
work=build/body-examples.XXXXXX  # substitute the printed directory
# Once for local schemas and viewer bundles. Requires Chrome and Docker.
sh scripts/test-openapi.sh --viewers
uv run --no-project --with jsonschema==4.25.1 python experiments/openapi-body-examples/check.py "$work"
node experiments/openapi-body-examples/viewers.mjs "$work"
python3 experiments/openapi-body-examples/census.py ~/Developer/OpenAPI-kt/exploration/build/census-2026-12-03/specs
```

Six [JVM tests](BodyExamplesTest.kt) and nine document checks passed. [check.py](check.py)
also checks the inline values, individual stream items and the nested JSON inside SSE data.
The binary check verifies only the reference.
