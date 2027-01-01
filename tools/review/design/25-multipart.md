# 25. Multipart forms and file uploads

**Implemented in `http`.** See [Forms and file uploads](../../../docs/forms.md) for the API, limits
and failure semantics. The [interoperability checks](../../../engines/live/http-fetch-live/src/main.kt)
use the library's [incremental parser](../../../http/src/MultipartWire.kt).

## What should the handler receive?

A browser can send a large file before its title, then another file under the same name. To construct
a complete record with the title, a reader has to get past the first file. Keeping a live stream for
that earlier file requires storage or a constraint on order. Make the choice explicit at the endpoint.

| Endpoint input | Handler receives | When it can start | Storage |
|---|---|---|---|
| `multipart(fields)` | A typed record with `Upload` values | After the whole body has been read and validated | Bounded in memory |
| `multipartStream(cases)` | `Multipart<UploadPart>` in wire order | One typed section at a time | Current buffers and bounded text fields |
| `multipartStream()` | `Multipart<Section>` with dynamic names | One raw section at a time | Current buffers, application owns persistence |
| Existing `stream(MediaType.Image.Png)` | `Flow<ByteString>` | As bytes arrive | No multipart framing, suitable for a raw PUT |

### Small, bounded forms

```kotlin
@Parts
data class Submission(val title: String, val files: List<Upload>)

val submission = multipart(Parts.Submission(
    title = Field.string("title"),
    files = Field.file("file").list(),
)).limit(8L * 1024 * 1024)

val attach = Endpoint(POST, "attachments", ok(text())) { submission }
val route = attach.server { value -> repository.store(value.title, value.files) }
```

```kotlin
data class Upload(val filename: String?, val mediaType: MediaType?, val bytes: ByteString)

val send = attach.client(http)
val id = send(Submission("Report", listOf(Upload("chart.png", MediaType.Image.Png, png))))
```

The limit is an example, applied to the complete encoded body including headers and delimiters.
Keep the existing one MiB default for reads. The sender does not get a size guarantee from a read limit.
Use `Field.file("file")` for exactly one, `.nullable()` for zero or one and `.list()` for
zero or more in arrival order. The probe counts a section with an empty filename as present and
preserves the empty filename. The application can decide whether to accept it as an upload.

A declared file can have no filename. Use the field declaration to decode it. An explicit file sent
under a declared text name needs a diagnostic rather than silent conversion to text. Keep original
metadata separate from any effective default. A content type and a filename are data supplied by the
sender. The application chooses its own storage name. Cross-field errors are available before the
handler writes anything. Reuse the form receiver, `malformed` policy and nested docs from issue 24.

### Typed streaming

`Multipart<A>` visits one `A` per recognized section in arrival order. The sealed type describes
one occurrence. [The example](../../../examples/example/src/Forms.kt) has an endpoint like the following.

```kotlin
@Cases
sealed interface UploadPart {
    data class Title(val value: String) : UploadPart
    data class Copies(val count: Int) : UploadPart
    data class Attachment(val file: FilePart) : UploadPart
}

val uploads = multipartStream(Cases.UploadPart(
    title = Section.string("title").length(max = 80),
    copies = Section.int("copies").range(1..10).maybe(),
    attachment = Section.file("file").occurs(min = 1, max = 3),
))

val upload = Endpoint(POST, "uploads", ok(text())) { uploads }
```

The inferred type is `Endpoint<Multipart<UploadPart>, Nothing, String>`. The same body combines
with captures and query parameters as one part of a request.

```kotlin
@Parts
data class ProjectUpload(val id: Int, val preview: Boolean, val parts: Multipart<UploadPart>)

val uploadFiles = Endpoint(POST, "projects" / Path.int("id") / "files", ok(text())) { id ->
    Parts.ProjectUpload(id, Query.boolean("preview").default(false), uploads)
}
```

The client supplies the same values. A file can come first. Use `Multipart(flow { … })` for a
producer that discovers more sections as it runs.

```kotlin
val send = uploadFiles.client(http)
val result = send(ProjectUpload(42, true, Multipart(
    UploadPart.Attachment(FilePart("scan.png", MediaType.Image.Png, source)),
    UploadPart.Title("Report"),
    UploadPart.Copies(2),
)))
```

A handler can keep the title, count and storage identifiers. Here the suspending `store` function
consumes the file inside the callback and returns a storage identifier.

```kotlin
data class Receipt(val title: String? = null, val copies: Int = 1, val files: List<String> = emptyList())

val route = upload.server { parts ->
    val receipt = parts.fold(Receipt()) { acc, part ->
        when (part) {
            is UploadPart.Title -> acc.copy(title = part.value)
            is UploadPart.Copies -> acc.copy(copies = part.count)
            is UploadPart.Attachment -> acc.copy(files = acc.files + store(part.file.bytes))
        }
    }
    receipt.files.joinToString()
}
```

The accumulator starts with a nullable title because a file can arrive first. A successful fold
guarantees one title and one to three files. The application chooses a default of one copy in
the initial state. Keeping `copies: Int? = null` preserves the distinction between omission and
an explicit one. A late error can follow a successful file write. Stage files and publish them
after the fold succeeds when partial writes are unacceptable.

### One wire contract, two Kotlin shapes

The very same POST can also be described as a record.
Choose one representation for a route.

```kotlin
@Parts
data class UploadForm(val title: String, val copies: Int?, val files: List<Upload>)

val uploadForm = Endpoint(POST, "uploads", ok(text())) {
    multipart(Parts.UploadForm(
        title = Field.string("title").length(max = 80),
        copies = Field.int("copies").range(1..10).nullable(),
        files = Field.file("file").list(min = 1, max = 3),
    ))
}
```

| Wire occurrences per name | Bounded field | Complete record | Streamed section | Handler sees |
|---|---|---|---|---|
| Exactly one | `Field.string("title")` | `String` | `Section.string("title")` | One `Title(String)` |
| Zero or one | `Field.int("copies").nullable()` | `Int?` | `Section.int("copies").maybe()` | Zero or one `Copies(Int)` |
| Zero or more | `Field.file("file").list()` | `List<Upload>` | `Section.file("file").occurs()` | One `Attachment(FilePart)` per file |
| One to three | `.list(min = 1, max = 3)` | Checked `List<Upload>` | `.occurs(min = 1, max = 3)` | One to three separate attachments |

On a section, `maybe()` is shorthand for `occurs(0, 1)`. The bare declaration means exactly one,
as for query parameters. Both repetition functions default to `min = 0, max = null` (unbounded). The
minimum is nonnegative, a finite maximum must be positive and at least the minimum. Equal
positive bounds express an exact count. `.list(max = 1)` still yields a list. A second cardinality
modifier fails compilation. Bounds are endpoint values, so invalid ranges fail at construction.
Use `Section("price", moneyScalar)` for a custom conversion of one value.

An omitted optional field decodes to `null` in the record and produces no callback in the stream.
The bounded client omits `null` and empty lists. The streaming client emits zero cases for either.
An empty string or zero-byte file counts once. An empty integer field fails parsing. Repeated
names preserve duplicates and per-name order. A record also loses the ordering between names.
There is no wire distinction between an absent list and zero occurrences, so `List<T>?` would
introduce an ambiguity. An optional list element would need a separate value encoding for null.
The API supplies neither a sentinel nor a synthetic end-of-stream case. A scalar codec explicitly
encoding a collection inside one text value is a different contract from repeating the name.

### When counts are checked

Each message gets its own [counters](../../../http/src/MultipartStream.kt). Count declared names
independently, including files skipped by the handler. Unknown names are drained and ignored by
both typed readers. The raw reader exposes them. Resource limits also apply to unknown input.

| Point | Result |
|---|---|
| Record read or write | Check all fields before calling the handler or sending the request. The Kotlin type alone cannot enforce the bounds on a list. |
| Stream receives a header | Check the upper bound before decoding or delivering the excess section. The fourth file never reaches storage. |
| Stream ends normally | After valid closing framing, report all unmet minima together in declaration order. `fold` and `forEachPart` return only after validation. |
| Handler returns success without reading | Consume and validate the typed stream before encoding the success, discarding file bytes. A caught read failure still prevents success. |
| Handler raises a domain error, throws or is cancelled | Preserve the original outcome. Do not read another section to check minima. Leave cleanup to the engine. |
| Client constructs `Multipart(a, b, …)` | Check known cases during `encode`, before opening any file flow. |
| Client constructs `Multipart(flow { … })` | Check each emitted case before its header and check minima before writing the closing delimiter. Stop the write on failure. Earlier bytes may already have left the process. |

The [route hook](../../../http/src/Readings.kt) runs only on successful return. A handler
that needs validated input before a side effect must finish the fold first. Typed streaming bodies
and raw streams with an explicit `.limit(bytes)` install the hook. That limit includes all framing
and skipped fields. An unread raw stream without a limit follows the engine lifecycle.

Report a bad count as a field problem with the wire name, bound and observed count. `missing`
means the count is zero. A count of one against a minimum of two is insufficient but present.
The server uses the ordinary `malformed` path or 400. A byte limit remains 413. The client
raises `Rejected` locally. Truncation, transport errors and cancellation do not masquerade as
missing fields. Streaming validation can reject a request after some callbacks have run.

### How the mapping works

The [KSP processor](../../../compiler/http-ksp/src/PartsProcessor.kt) generates a second overload of
`Cases.UploadPart` alongside the existing status cases. It takes one `SectionCodec<T>` per
subclass, where `T` is the type of its single constructor property. The generator needs only
the Kotlin shape. All wire names and conversions live in the call. For instance, renaming
`Attachment` leaves the wire name `"file"` unchanged.

| Wire name | Decode one section | Encode one value |
|---|---|---|
| `title` | Read bounded text and construct `Title(text)` | Write `part.value` |
| `copies` | Parse text with `Scalar.int` and construct `Copies(n)` | Render `part.count` with that scalar |
| `file` | Construct `Attachment(FilePart(filename, mediaType, bytes))` | Stream `part.file` with its metadata |

On read the library looks up the codec by name. On write generated code selects the codec with
an exhaustive `when`. No reflection, handwritten getters or discriminator field. A missing case
or mismatched codec fails compilation. Duplicate declared names are ambiguous and fail when the
endpoint is built. Allowed repeated names produce separate values. The probe skips undeclared
names like the bounded form. Use raw sections when the application needs to see every name.

The extra overload is limited to direct data subclasses with one accessible constructor property.
A multi-property case would need its own codec or a single payload type wrapping those properties.
Before shipping, check overload diagnostics and generated code size for existing status-only sums.

### OpenAPI

Both representations carry one body doc with a field kind and occurrence bounds per child.
The [schema test](../../../documentations/http-openapi/test/BodyTest.kt) projects both into the same object under
`requestBody.content["multipart/form-data"].schema`. The body itself is required. A positive
minimum puts the wire name in `required`. Optional properties allow omission. Their values keep
the original type. Repeated fields are arrays with the declared bounds. The empty item schema
for a file follows [OpenAPI 3.2, 4.15.4.5](https://spec.openapis.org/oas/v3.2.0.html#example-multipart-form-with-multiple-files).

```json
{
  "type": "object",
  "required": ["title", "file"],
  "properties": {
    "title": { "type": "string", "maxLength": 80 },
    "copies": { "type": "integer", "minimum": 1, "maximum": 10 },
    "file": { "type": "array", "items": {}, "minItems": 1, "maxItems": 3 }
  }
}
```

The sealed choice concerns one occurrence. A request can contain all three properties at once.
The object schema omits interleaving and handler defaults. Keep additional properties open to
match ignored names. The experiment treats custom scalars as text and projects this fragment only.
[Issue 4](4-openapi.md) covers the complete document and richer schemas.

### Sequential access and dynamic names

```kotlin
data class FilePart(val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>)
data class Section(val name: String, val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>)

val transfer = Endpoint(POST, "transfer", ok(text())) { multipartStream() }

val route = transfer.server { sections ->
    var count = 0L
    sections.forEachPart { section ->
        if (section.name == "file") section.bytes.collect { chunk -> count += chunk.size }
    }
    count.toString()
}
```

Both typed and raw inputs expose `fold(initial, step)` and `forEachPart(action)`. The client can
supply `Multipart(Section("file", "scan.bin", MediaType.Application.OctetStream, source))`.
The outer flow stays private so operators such as `buffer()` and `toList()` cannot accidentally
advance the parser past a live file.

Read the incoming multipart once. Each incoming file owns a slice of the same forward-only
stream. Read its bytes once inside the current callback. Returning skips any remainder. A second
read or a read started after return fails at run time. Kotlin still allows saving the reference
or launching work that outlives the callback. The reader rejects overlapping reads. Finish all
file reads before returning. Cancellation must stop the producer and unread requests remain
subject to the [engine's request lifecycle](../../../docs/engines.md).

The local Ktor `content/Multipart.kt` exposes sequential `readPart` and `forEachPart` as well as a flow.
http4s `multipart/Multipart.scala` carries a collection of parts with a boundary. The split above gives
the common small form a typed record while keeping a sequential path available.

## HTTP and MIME rules

- [MultipartLimits](../../../docs/forms.md#configure-multipart-limits) configures section counts,
  header bytes and delimiter padding per body. The defaults are application policy. The same
  limits can be shared by the client and server, bounded and streaming. Keep the aggregate
  read limit and per-field validation independent of these settings.
- The endpoint declares `multipart/form-data`. Generate a fresh boundary on each write, once for
  both the header and the body. Parse the actual request's media type with [MediaType](../../../http/src/MediaType.kt).
  Preserve case and accept quoted boundaries. The [fixed media type of Streamed](../../../http/src/Stream.kt)
  cannot supply a different boundary per request. Use a request part that writes both together.
- Follow [RFC 7578, 4.1–4.4](https://www.rfc-editor.org/rfc/rfc7578.html#section-4.1) and
  [RFC 2046, 5.1.1](https://www.rfc-editor.org/rfc/rfc2046.html#section-5.1.1). Handle the initial
  delimiter, transport padding, closing delimiter, preamble and epilogue. Respect the boundary grammar
  and 70-character maximum. The CRLF before a delimiter belongs to the delimiter. Never decode file
  bytes as text. Test delimiter prefixes and every possible cut across chunks. A sender must avoid
  collisions. A generated boundary makes one unlikely. Decide how to handle a detected collision
  without replaying a one-shot source.
- Read `Content-Disposition: form-data` and its `name`. Support quoted parameters and escapes.
  `filename` is optional. Do not emit `filename*`. For browser interoperability follow the
  [HTML multipart algorithm, 4.10.22.8](https://html.spec.whatwg.org/multipage/form-control-infrastructure.html#multipart-form-data)
  for escaping quotes and line breaks in names and filenames. Literal percent sequences can be
  ambiguous. Document how they round-trip. Never use a submitted filename as a path.
- Send multiple files as separate sections with the same name. Preserve duplicates and their order
  ([RFC 7578, 5.2](https://www.rfc-editor.org/rfc/rfc7578.html#section-5.2)). Streamed sections
  preserve interleaving. A typed record only retains order within each list. Decide on legacy nested
  `multipart/mixed` reading before declaring broad compatibility.
- Respect per-part charset for text. Discuss the `_charset_` convention and late declarations for
  streaming ([RFC 7578, 4.5–4.8](https://www.rfc-editor.org/rfc/rfc7578.html#section-4.5)).
  Default missing part content type to text/plain when interpreting text. Send a known file media
  type or use `application/octet-stream` when appropriate. Keep the streamed bytes available as-is.
- A different outer media type gives 415. A missing boundary for multipart or truncated framing
  gives 400. Enforced size limits give 413. Map parser errors through the existing request refusal
  path, including during collection. Keep cancellation, network failure and handler exceptions distinct.
  Once a response has begun, the engine can only fail the exchange. A later error cannot undo earlier
  application writes. Stage uploads until validation succeeds if partial writes are unacceptable.

## Original implementation checklist

1. Reuse the field placement checks from issue 24. Represent file kind and multiplicity explicitly
   for [OpenAPI](4-openapi.md). Keep a single body doc. A file list is an array under one property.
   Do not add a per-request file map to the general message path as the scratch adapter does.
2. Build one incremental byte parser for both modes. Keep delimiter lookahead and header buffering
   bounded. Decide limits for header bytes, part count, text sizes, individual files and total bytes
   with concrete workloads. Apply counters even to skipped input. Avoid buffering a whole streamed
   upload or building a queue of unread sections. Add standards rows alongside the shipped code.
3. Verify both views against the same requests. Check browser and native client bytes,
   Unicode metadata, optional and repeated files, unknown fields, wrong part kind, empty forms,
   truncation and exact limits. Compare a typed client with a plain HTML file input.
4. Before shipping streaming, test early exit, partial reads, failed storage, cancellation, slow
   readers, retained streams, arbitrary chunk splits and a file much larger than the memory budget
   over real sockets. Test `fetch` where the runtime supports streamed requests. Use the buffered
   path for small requests on browsers that cannot send a request stream. Avoid a silent fallback
   that collects an unbounded upload into memory.
