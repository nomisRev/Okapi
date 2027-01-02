# 54. Public files in common code

Serve GET and HEAD with the same prefix, file names, content type selection and
status codes as [the JVM directory](48-static-files.md). Take a
`kotlinx.io.files.Path` for files on disk and a map of paths to immutable bytes
for embedded assets, including a browser. Keep disk reads inside the body flow.

The JVM can open each child relative to its parent without following links.
KotlinX-io exposes metadata, canonical paths and a source. It cannot combine
resolution and open into one operation. Use only a trusted, stable public tree
on Node and macOS. Check resolution both when looking up a file and when
opening it. Test across path boundaries, at the end of a read and when a client
leaves early. Exercise real file I/O on Node, macOS and the JVM.

## Use

```kotlin
import kotlinx.io.files.Path as Directory

val site = api.with(staticFiles(["assets"], Directory("public")))
val embedded = api.with(staticFiles(["assets"], mapOf(["site.css"] to stylesheet)))
```

Here `stylesheet` is a `ByteString`. Both examples answer `GET /assets/site.css`.
The disk version checks file metadata before returning the response and opens the
source on collection. HEAD needs only the length. The embedded version never asks
for a filesystem.

| Host | Directory reads | Embedded bytes |
|---|---|---|
| JVM | Both path types use the same NIO secure directory handles on Dispatchers.IO | Yes |
| macOS Arm64 | KotlinX-io on Dispatchers.IO, tested with an in-memory handler | Yes |
| Node with Wasm/JS | KotlinX-io reads synchronously on the Node event loop | Yes |
| Browser | No [system filesystem](https://kotlinlang.org/api/kotlinx-io/kotlinx-io-core/kotlinx.io.files/-system-file-system.html) | Yes |

For Node, prefer embedded bytes for frequently read small files. A disk mount
does blocking work on the event loop. There is still no macOS network engine.

## Precompressed representations

```kotlin
val site = api.with(staticFiles(["assets"], Directory("public"), Precompressed("build-42")))
```

With this option, keep the original file and place any of `site.css.br`,
`site.css.zst` and `site.css.gz` beside `site.css`. The same relative names
work in the map overload on every target. Produce the files offline, keeping
the Zstandard window within 8 MiB (RFC 9659, 3). The server uses the same
[negotiation](46-compression.md) as dynamic compression, preferring Brotli,
Zstandard and gzip in that order on ties. A missing sibling leaves the next
choice available. The response keeps the original media type and varies by
`Accept-Encoding`. HEAD uses the selected length without opening the file.

The revision identifies an immutable build. Change it whenever any representation
changes. Each coding, including identity, has a distinct strong ETag. A matching
`If-None-Match` returns 304. Use `Precompressed()` to omit ETags. As with all
files under this mount, a caller can request a sibling by its own name.
