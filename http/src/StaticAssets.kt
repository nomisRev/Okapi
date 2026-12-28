package http

import http.cache.*
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.bytestring.ByteString
import kotlinx.io.files.Path as FilePath
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteString

/**
 * Offer adjacent .br, .zst and .gz files in that order on ties. Always keep the original file.
 * Supply an immutable build [revision] to emit entity tags. Change it whenever any bytes change,
 * including when rebuilding a compressed file. Omit it to serve without validators.
 */
class Precompressed(internal val revision: String? = null) {
    init {
        require(revision == null || revision.isNotEmpty() && revision.all { it.isTokenChar() })
    }
}

private val suffixes = mapOf("br" to ".br", "zstd" to ".zst", "gzip" to ".gz")
private val codings = suffixes.keys.toList()

/**
 * Serve regular files under [prefix]. The directory and every file in it must be public.
 * Use a trusted tree that stays fixed while served. On macOS and Node the filesystem
 * resolves links separately from opening files. Node reads are synchronous.
 * For a browser or another host without a filesystem use the overload taking bytes.
 */
fun staticFiles(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = staticFiles(prefix, directory, null, mediaType)

fun staticFiles(
    prefix: List<String>,
    directory: FilePath,
    variants: Precompressed?,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = staticDirectory(prefix, directory, variants, mediaType)

/** Embedded assets by relative path segments, e.g. `mapOf(listOf("css", "site.css") to styles)`. */
fun staticFiles(
    prefix: List<String>,
    files: Map<List<String>, ByteString>,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = staticFiles(prefix, files, null, mediaType)

fun staticFiles(
    prefix: List<String>,
    files: Map<List<String>, ByteString>,
    variants: Precompressed?,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = serveFiles(prefix, variants, mediaType) { path -> files[path]?.let { Content(it) } }

internal expect fun staticDirectory(
    prefix: List<String>,
    directory: FilePath,
    variants: Precompressed?,
    mediaType: (String) -> MediaType,
): Middleware

internal fun serveFiles(
    prefix: List<String>,
    variants: Precompressed?,
    mediaType: (String) -> MediaType,
    lookup: suspend (List<String>) -> Content?,
): Middleware = { next ->
    handle@{ request ->
        val path = request.path
        if (path.size < prefix.size || path.subList(0, prefix.size) != prefix) return@handle next(request)
        val relative = path.drop(prefix.size)
        // RFC 9110, 17.3. Request.path is already unescaped. Keep each name one relative segment.
        if (relative.isEmpty() || relative.any { it.isEmpty() || it == "." || it == ".." || '/' in it || '\\' in it || '\u0000' in it })
            return@handle Response(Status.NotFound)
        var body = lookup(relative) ?: return@handle Response(Status.NotFound)
        // RFC 9110, 9.3.2 and 15.5.6. For HEAD the engine writes the length without collecting.
        if (request.method != Method.GET && request.method != Method.HEAD)
            return@handle Response(Status.MethodNotAllowed, ["Allow" to "GET, HEAD"])
        var headers = Headers.Builder().apply {
            add("Content-Type", mediaType(relative.last()).text)
            add("X-Content-Type-Options", "nosniff")
        }.build()
        var tag: EntityTag? = null
        if (variants != null) {
            // RFC 9110, 8.4 and 12.5.5. Keep the original media type even when serving a sibling.
            val coding = acceptedCoding(request.headers.all("Accept-Encoding"), codings) { name ->
                val sibling = relative.dropLast(1) + (relative.last() + suffixes.getValue(name))
                val selected = lookup(sibling)
                if (selected != null) body = selected
                selected != null
            } ?: return@handle Response(Status.NotAcceptable, ["Vary" to "Accept-Encoding"])
            headers += "Vary" to "Accept-Encoding"
            if (coding != "identity") headers += "Content-Encoding" to coding
            // RFC 9110, 8.8.3.3. Compare the selected representation after negotiation.
            tag = variants.revision?.let { EntityTag.strong("$it-$coding") }
            if (tag != null) headers += "ETag" to tag.toString()
        }
        when (Conditions.read(request.headers, Clock.System.now()).evaluate(Validators(tag))) {
            Decision.NotModified -> Response(Status.NotModified, headers)
            Decision.PreconditionFailed -> Response(Status.PreconditionFailed)
            Decision.Proceed -> Response(Status.Ok, headers, body)
        }
    }
}

internal fun systemFiles(
    prefix: List<String>,
    directory: FilePath,
    variants: Precompressed?,
    mediaType: (String) -> MediaType,
    dispatcher: CoroutineDispatcher,
): Middleware {
    val fs = SystemFileSystem
    val root = fs.resolve(directory)
    require(fs.metadataOrNull(root)?.isDirectory == true) { "Expected a public directory at $root" }
    return serveFiles(prefix, variants, mediaType) { path ->
        val file = FilePath(root, *path.toTypedArray())
        val size = withContext(dispatcher) {
            try {
                if (fs.resolve(file) == file) fs.metadataOrNull(file)?.takeIf { it.isRegularFile }?.size else null
            } catch (_: IOException) {
                null
            }
        }
        if (size == null) null else Content(flow {
            if (fs.resolve(file) != file) throw IOException("The public file changed before opening")
            fs.source(file).use { source ->
                val buffer = Buffer()
                while (source.readAtMostTo(buffer, 64 * 1024L) != -1L) emit(buffer.readByteString())
            }
        }.flowOn(dispatcher).buffer(0), size)
    }
}

internal fun fileType(name: String): MediaType = when (name.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> MediaType.Text.Html
    "css" -> MediaType.Text.Css
    "js", "mjs" -> MediaType.Text.JavaScript
    "json" -> MediaType.Application.Json
    "wasm" -> MediaType.Application.Wasm
    "txt" -> MediaType.Text.Plain
    "svg" -> MediaType.Image.Svg
    "png" -> MediaType.Image.Png
    "jpg", "jpeg" -> MediaType.Image.Jpeg
    "webp" -> MediaType.Image.Webp
    "gif" -> MediaType.Image.Gif
    else -> MediaType.Application.OctetStream
}
