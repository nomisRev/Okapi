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
