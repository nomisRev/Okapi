# Forms and file uploads

Use `form` for `application/x-www-form-urlencoded`. For `multipart/form-data`, choose
`multipart` when you need the whole record before the handler runs or `multipartStream`
when you want to process sections as they arrive. All three are request bodies. Each
takes one position in an endpoint alongside captures, query parameters and headers.

## Combine a form with a path and query

```kotlin
@Parts
data class Draft(val title: String, val tags: List<String>, val note: String?)

@Parts
data class SaveDraft(val id: Int, val preview: Boolean, val draft: Draft)

val draft = form(Parts.Draft(
    title = Field.string("title").length(1, 80),
    tags = Field.string("tag").list(max = 5),
    note = Field.string("note").nullable(),
))

val save = Endpoint(POST, "projects" / Path.int("id").min(1) / "drafts", ok(text())) { id ->
    Parts.SaveDraft(id, Query.boolean("preview").default(false), draft)
}

val route = save.server { request -> request.draft.title }
val send = save.client(http)
val title = send(SaveDraft(42, true, Draft("A + B", ["one", "two"], null)))
```

The client posts to `/projects/42/drafts?preview=true` with the body
`title=A+%2B+B&tag=one&tag=two`. A null note is absent. An empty note sends `note=`.
A query parameter named `title` would be independent of the form field.
A single field needs no generated record, as in `form(Field.string("code"))`.

## Read a complete upload

```kotlin
@Parts
data class Submission(val title: String, val copies: Int?, val files: List<Upload>)

val submission = multipart(Parts.Submission(
    title = Field.string("title").length(1, 80),
    copies = Field.int("copies").range(1..10).nullable(),
    files = Field.file("file").byteSize(max = 8_000_000).list(min = 1, max = 3),
)).limit(25_000_000)

val submit = Endpoint(POST, "files", ok(text())) { submission }
val route = submit.server { value -> "${value.files.size} files for ${value.title}" }
val send = submit.client(http)
val result = send(Submission("Chart", null, [Upload("chart.png", MediaType.Image.Png, png)]))
```

`Upload` holds a nullable filename, a nullable media type and a `ByteString`. A file field
can have no filename. An empty filename or a zero-byte payload still counts as a file.
Choose storage names yourself. A submitted name is untrusted metadata.

Both bounded forms read at most 1 MiB by default. `limit` changes the read ceiling for
the entire encoded request, including the headers of each section and the delimiters.
`byteSize` applies to the payload of each file on both read and write. Independent field
errors are collected before the handler runs. The writer emits fields in declaration order.

## Stream the same fields

```kotlin
@Cases
sealed interface UploadPart {
    data class Title(val value: String) : UploadPart
    data class Copies(val count: Int) : UploadPart
    data class Attachment(val file: FilePart) : UploadPart
}

val uploads = multipartStream(Cases.UploadPart(
    title = Section.string("title").length(1, 80),
    copies = Section.int("copies").range(1..10).maybe(),
    attachment = Section.file("file").byteSize(max = 8_000_000).occurs(min = 1, max = 3),
))

val upload = Endpoint(POST, "files", ok(text())) { uploads }
val route = upload.server { parts ->
    parts.fold(0L) { total, part ->
        when (part) {
            is UploadPart.Title -> total
            is UploadPart.Copies -> total
            is UploadPart.Attachment -> part.file.bytes.fold(total) { n, chunk -> n + chunk.size }
        }
    }.toString()
}

val send = upload.client(http)
val result = send(Multipart(
    UploadPart.Attachment(FilePart("chart.png", MediaType.Image.Png, source)),
    UploadPart.Title("Chart"),
))
```

The handler receives `Multipart<UploadPart>`. KSP generates the mapping for a sealed
type whose direct cases are data classes with one readable constructor property each.
The endpoint supplies the wire names and [validation rules](validation.md).
Use `Section("price", moneyScalar)` for a custom scalar. The
[example](../examples/example/src/Forms.kt) also combines this body with a capture and a query.

| Arrivals for one name | Complete record | Stream |
|---|---|---|
| Exactly one | `Field.int("n")` gives `Int` | `Section.int("n")` gives one callback |
| Zero or one | `.nullable()` gives `Int?` | `.maybe()` is `.occurs(0, 1)`. Absence produces no callback |
| One to three | `.list(1, 3)` gives `List<Int>` | `.occurs(1, 3)` gives one callback per occurrence |

For dynamic field names, use `multipartStream()`. Each callback receives a raw
`Section(name, filename, mediaType, bytes)`. Typed readers ignore unknown names.
The raw reader delivers them. Repeated names keep their order and duplicates.

### Lifetime and failures

Read incoming parts once with `fold` or `forEachPart`. Collect a file's `Flow<ByteString>`
once inside that callback. Returning discards the rest of the file and checks its byte bounds.
Later reads fail. Finish any concurrent work that reads the file before returning.

A typed stream checks maxima before delivering a section and verifies minima at the end.
Returning success without reading drains and validates the typed stream. Catching a read
failure cannot turn it into success. Domain errors, exceptions and cancellation leave
cleanup to the engine. Stage file writes until the fold succeeds if later errors must
leave no published files.

The client checks known cases in `Multipart(a, b)` before opening file streams. With
`Multipart(flow { … })`, checks happen as the producer runs. File byte limits are
checked as bytes pass. A late failure can follow bytes already sent. Use a client
runtime that supports streaming requests for large files.

Malformed fields and framing default to 400, an unsupported media type or charset
to 415, and excessive bytes or section counts to 413. An endpoint can map these
problems through `malformed`. A declared occurrence maximum gives a field error (400).

## Configure multipart limits

Pass one immutable [`MultipartLimits`](../http/src/MultipartLimits.kt) value to any
number of endpoint bodies. Use `copy` to change a setting for a single endpoint.

```kotlin
val limits = MultipartLimits(maxParts = 50, maxHeaderBytes = 8 * 1024)
val bounded = multipart(fields, limits = limits)
val typed = multipartStream(cases, limits = limits)
val raw = multipartStream(limits = limits.copy(maxParts = null))
```

| Setting | Default | Scope |
|---|---:|---|
| `maxParts` | 1,024 | All sections in one request, including repeated and unknown names. Use `null` to disable this count. |
| `maxHeaderBytes` | 16 KiB | One section's encoded headers, including the final empty line |
| `maxPaddingBytes` | 1 KiB | Spaces and tabs after each incoming delimiter. Zero disallows padding. |

These limits are inclusive. Readers and writers both check section counts and headers.
The writer never adds delimiter padding. A count limit on the whole request leaves
the individual field rules such as `.occurs(1, 3)` in force.

Each typed text part has a separate default read limit of 1 MiB.
Set `Section.string("title", limit = 4096)` to change it.
Use `multipartStream(cases).limit(25_000_000)` or `multipartStream().limit(25_000_000)`
to cap the entire incoming body, including framing and unknown sections. This limit
is opt-in. A raw stream with a limit is also drained before returning success.

See the [wire conventions](standards.md#forms), [departures](standards.md#departures)
and the checks against `URLSearchParams` and `FormData` of Node and Deno in
[http-fetch-live](../engines/live/http-fetch-live/src/main.kt).
