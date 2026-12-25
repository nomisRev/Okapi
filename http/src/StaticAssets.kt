package http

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
 * Serve regular files under [prefix]. The directory and every file in it must be public.
 * Use a trusted tree that stays fixed while served. On macOS and Node the filesystem
 * resolves links separately from opening files. Node reads are synchronous.
 * For a browser or another host without a filesystem use the overload taking bytes.
 */
fun staticFiles(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = staticDirectory(prefix, directory, mediaType)

/** Embedded assets by relative path segments, e.g. `mapOf(listOf("css", "site.css") to styles)`. */
fun staticFiles(
    prefix: List<String>,
    files: Map<List<String>, ByteString>,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware = serveFiles(prefix, mediaType) { path -> files[path]?.let { Content(it) } }

internal expect fun staticDirectory(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType,
): Middleware

internal fun serveFiles(
    prefix: List<String>,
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
        val body = lookup(relative) ?: return@handle Response(Status.NotFound)
        // RFC 9110, 9.3.2 and 15.5.6. For HEAD the engine writes the length without collecting.
        if (request.method != Method.GET && request.method != Method.HEAD)
            return@handle Response(Status.MethodNotAllowed, ["Allow" to "GET, HEAD"])
        Response(Status.Ok, ["Content-Type" to mediaType(relative.last()).text, "X-Content-Type-Options" to "nosniff"], body)
    }
}

internal fun systemFiles(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType,
    dispatcher: CoroutineDispatcher,
): Middleware {
    val fs = SystemFileSystem
    val root = fs.resolve(directory)
    require(fs.metadataOrNull(root)?.isDirectory == true) { "Expected a public directory at $root" }
    return serveFiles(prefix, mediaType) { path ->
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
