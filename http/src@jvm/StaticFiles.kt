package http

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.OpenOption
import java.nio.file.Path as FilePath
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributeView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.io.bytestring.ByteString

/**
 * Reserve [prefix] for regular files in a trusted public [directory]. Every file under
 * this root is public, including dotfiles. No indexes, listings or symbolic links.
 * Requires a filesystem with [SecureDirectoryStream]. Keep the root and its parents
 * under application control. [mediaType] gets the last filename, without its directory.
 */
fun staticFiles(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware {
    val root = directory.toRealPath()
    Files.newDirectoryStream(root).use {
        require(it is SecureDirectoryStream<*>) { "Serving files requires SecureDirectoryStream on $root" }
    }
    return { next ->
        { request ->
            val path = request.path
            if (path.size < prefix.size || path.subList(0, prefix.size) != prefix) next(request)
            else fileResponse(request.method, root, path.drop(prefix.size), mediaType)
        }
    }
}

private suspend fun fileResponse(method: Method, root: FilePath, path: List<String>, mediaType: (String) -> MediaType): Response {
    // RFC 9110, 17.3. Request.path has already been unescaped once. Each name must stay one relative segment.
    if (path.isEmpty() || path.any { it.isEmpty() || it == "." || it == ".." || '/' in it || '\\' in it || '\u0000' in it })
        return Response(Status.NotFound)
    val size = withContext(Dispatchers.IO) {
        try {
            root.atFile(path) { parent, file ->
                val attrs = parent.getFileAttributeView(file, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                if (attrs.isRegularFile) attrs.size() else null
            }
        } catch (_: IOException) {
            null
        }
    } ?: return Response(Status.NotFound)
    // RFC 9110, 9.3.2 and 15.5.6. The engine writes the length for HEAD without collecting the flow.
    if (method != Method.GET && method != Method.HEAD) return Response(Status.MethodNotAllowed, ["Allow" to "GET, HEAD"])
    val body = flow {
        root.atFile(path) { parent, file ->
            val options: Set<OpenOption> = [READ, NOFOLLOW_LINKS]
            parent.newByteChannel(file, options).use { channel ->
                val buffer = ByteBuffer.allocate(64 * 1024)
                while (channel.read(buffer) >= 0) {
                    if (buffer.position() > 0) emit(ByteString(buffer.array(), 0, buffer.position()))
                    buffer.clear()
                }
            }
        }
    }.flowOn(Dispatchers.IO).buffer(0)
    return Response(Status.Ok, ["Content-Type" to mediaType(path.last()).text, "X-Content-Type-Options" to "nosniff"], Content(body, size))
}

// Open each component relative to its parent, both for the lookup and when the flow is actually collected.
private inline fun <A> FilePath.atFile(path: List<String>, block: (SecureDirectoryStream<FilePath>, FilePath) -> A): A {
    var parent = Files.newDirectoryStream(this) as SecureDirectoryStream<FilePath>
    try {
        for (i in 0 until path.lastIndex) {
            val previous = parent
            parent = previous.newDirectoryStream(fileSystem.getPath(path[i]), NOFOLLOW_LINKS)
            previous.close()
        }
        return block(parent, fileSystem.getPath(path.last()))
    } finally {
        parent.close()
    }
}

private fun fileType(name: String): MediaType = when (name.substringAfterLast('.', "").lowercase()) {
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
