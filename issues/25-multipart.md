# 25. Multipart forms and file uploads

**Design for review, 2026-12-21.** Second in the feature track, after [URL-encoded forms](24-form.md).
Both paths ran in the [isolated experiment](../experiments/forms/README.md). The names, shape and
limits are proposals. The experiment is deliberately incomplete as a MIME parser.

## What should the handler receive?

A browser can send a large file before its title, then another file under the same name. To construct
a complete record with the title, a reader has to get past the first file. Keeping a live stream for
that earlier file requires storage or a constraint on order. Make the choice explicit at the endpoint.

| Endpoint input | Handler receives | When it can start | Storage |
|---|---|---|---|
| `multipart(fields)` | A typed record with `Upload` values | After the whole body has been read and validated | Bounded in memory |
| `multipartStream()` | `Flow<Section>` in wire order | As soon as the handler starts collecting | Current buffers, application owns persistence |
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
Use `Field.file("file")` for exactly one, `.list()` for zero or more in arrival order. Consider
`.optional()` for zero or one in the implementation. A zero-byte file can be present. Do not equate
an absent field, a zero-byte named file and the browser's empty filename without an explicit decision.

A declared file can have no filename. Use the field declaration to decode it. An explicit file sent
under a declared text name needs a diagnostic rather than silent conversion to text. Keep original
metadata separate from any effective default. A content type and a filename are data supplied by the
sender. The application chooses its own storage name. Cross-field errors are available before the
handler writes anything. Reuse the form receiver, `malformed` policy and nested docs from issue 24.

### Large files or a dynamic set of parts

```kotlin
data class Section(
    val name: String,
    val filename: String?,
    val mediaType: MediaType?,
    val bytes: Flow<ByteString>,
)

val transfer = Endpoint(POST, "transfer", ok(text())) { multipartStream() }

val route = transfer.server { sections ->
    var count = 0L
    sections.collect { section ->
        if (section.name == "file") {
            section.bytes.collect { chunk -> count += chunk.size }
        }
    }
    count.toString()
}
```

The client sends a flow of the same values. For example, with `source: Flow<ByteString>`,

```kotlin
val send = transfer.client(http)
val total = send(flowOf(Section("file", "scan.bin", MediaType.Application.OctetStream, source)))
```

Each incoming section owns a slice of a single forward-only stream. Read its bytes once inside the
current `collect` call. Moving to the next section skips any remainder. Collecting again or after the
callback returns fails at run time. A handler that stops reading the outer flow leaves the remainder
to the [engine's request lifecycle](../docs/engines.md). Cancellation must stop the producer.

**A concern for review** is that a plain `Flow<Section>` permits `buffer()`, `toList()` and concurrent
operators. They can separate the section from its reader. The prototype demonstrates the failure on
a retained flow. An alternative for the library is a scoped visitor on both sides.

```kotlin
// Alternative only
transfer.server { parts ->
    parts.forEachPart { part -> store(part.name, part.bytes) }
}
```

A visitor could keep the outer flow private and enforce sequential access. It would also need a client
constructor for producing sections. Compare the extra API with using ordinary flow operators and a
clear lifetime error. Do not expose a record of independently readable file flows without a storage
policy. The application can spool to disk or external storage when it needs random access.

The local Ktor `content/Multipart.kt` exposes sequential `readPart` and `forEachPart` as well as a flow.
http4s `multipart/Multipart.scala` carries a collection of parts with a boundary. The split above gives
the common small form a typed record while keeping a sequential path available.

## HTTP and MIME rules

- The endpoint declares `multipart/form-data`. Generate a fresh boundary on each write, once for
  both the header and the body. Parse the actual request's media type with [MediaType](../http/src/MediaType.kt).
  Preserve case and accept quoted boundaries. The [fixed media type of Streamed](../http/src/Stream.kt)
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

## Implementation after review

1. Reuse the field placement checks from issue 24. Represent file kind and multiplicity explicitly
   for [OpenAPI](4-openapi.md). Keep a single body doc. A file list is an array under one property.
   Do not add a per-request file map to the general message path as the scratch adapter does.
2. Build one incremental byte parser for both modes. Keep delimiter lookahead and header buffering
   bounded. Decide limits for header bytes, part count, text sizes, individual files and total bytes
   with concrete workloads. Apply counters even to skipped input. Avoid buffering a whole streamed
   upload or building a queue of unread sections. Add standards rows alongside the shipped code.
3. Ship the bounded record first if its API is accepted. Verify browser and native client bytes,
   Unicode metadata, optional and repeated files, unknown fields, wrong part kind, empty forms,
   truncation and exact limits. Compare a typed client with a plain HTML file input.
4. Before shipping streaming, test early exit, partial reads, failed storage, cancellation, slow
   readers, retained streams, arbitrary chunk splits and a file much larger than the memory budget
   over real sockets. Test `fetch` where the runtime supports streamed requests. Use the buffered
   path for small requests on browsers that cannot send a request stream. Avoid a silent fallback
   that collects an unbounded upload into memory.
