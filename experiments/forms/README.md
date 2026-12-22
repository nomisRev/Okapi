# Form API review

See [URL-encoded forms](../../issues/24-form.md) and [multipart uploads](../../issues/25-multipart.md).
Start with [value constraints](Values.kt), [typed streaming](Typed.kt) or [bounded forms and raw sections](Main.kt).
No module in the main build uses this code.

Run from the root with Python 3, Node 22, `patch` and the project's Kotlin toolchain.

```sh
python3 experiments/forms/run.py
```

[The runner](run.py) creates a temporary Kotlin project with copies of `http` and `http-ksp`.
It applies [the location type changes](parts.diff), [the extra Cases overload](sections.diff),
[field metadata and completion checks](cardinality.diff) and [validation](validation.diff) only there.
It builds the library with [forms](Form.kt), [multipart framing](Multipart.kt) and
[section codecs](Sections.kt), then runs an in-memory JVM application with KSP.
It compiles [invalid declarations](Misuse.kt) and checks that every example fails.
The temporary project is removed when the runner exits.

## Validation and typed streaming on 2026-12-22

- [Issue 27](../../issues/27-validation.md) covers [value rules](Validation.kt) and
  [stream rules](StreamRules.kt). The probe exercises read and write checks, defaults, transforms,
  Unicode length, route matching, counts, response values and schema metadata.

- [Two endpoints for the same wire contract](Counts.kt) compare a record with `Int?` and
  `List<Upload>` against individual typed events. Both accept one title, an optional integer
  and one to three files. Both produce the same OpenAPI object schema in the probe.
- [Occurrence bounds](Cardinality.kt) are checked on both read and write. The tests cover
  missing and empty values, duplicates, exceeded bounds, an unread request, a swallowed
  rejection, and the difference between preflight checks and a lazy producer.
- The patched library compiled on JVM, Wasm and macOS. The JVM client and server used the
  same body alone and inside a generated record with a path capture and a query parameter.
- Node read the Kotlin client's file, title, integer and second file in order. The handler
  also read Node's form without a count. A gated producer checked incremental file reads.
- The probe checked nested docs, ambiguous names, unknown fields, a file with no filename,
  malformed integers, a text field over one MiB, expired files and repeated reads.
- Kotlin refused an omitted case, two mismatched codecs, collecting the outer value into
  a list and a non-exhaustive handler.

## What was tried on 2026-12-21

- The patched library compiled on JVM, Wasm and macOS. The runnable checks below use the JVM and Node.
- The same generated record constructors accepted form fields and a file list. The compiler refused
  a file in a URL-encoded body, a query inside a form, a bare field as request input and a header
  mixed with a file inside multipart.
- The encoded form matched Node's `URLSearchParams` byte for byte. The handler saw the right title
  when a query had another title. Empty and repeated tags, default and optional fields, malformed
  escapes, duplicate scalars, two errors together and a wrong content type were checked.
- [Node's FormData](fixtures.mjs) sent a binary file, a text field and an empty file under the same
  file key. Kotlin read it as a bounded record and a sequence. Node decoded the Kotlin output of
  both paths. Tests included a quoted boundary, missing and truncated delimiters, and a 1,024-byte
  aggregate limit. That number is just a fixture.
- A stream cut after every byte worked. Skipping a file allowed the next field to be read. Trying
  to collect a retained file failed. A producer sent 4,096 bytes and waited for the handler to
  consume some before sending the last five. The handler saw all 4,101 bytes without deadlock.

## Limits of this experiment

The [decoder](Decoder.kt) is for local fixtures. It accepts a subset of disposition syntax, copies
buffers, and has no separate limits for streamed headers, sections or total length. It does not
cover every MIME delimiter suffix, charset convention, escaping ambiguity or boundary collision.
The bounded writer groups text before files. The temporary field adapter uses a private query builder,
and file maps. The schema check covers the multipart object only. The streaming guard covers
sequential collection only.
Do not use the probe for untrusted traffic. No live engine, browser, resource-use benchmark or FIR
diagnostic suite ran against this prototype. The design issues list what remains before shipping.
