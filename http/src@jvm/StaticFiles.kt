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
): Middleware = staticFiles(prefix, directory, null, mediaType)

fun staticFiles(
    prefix: List<String>,
    directory: FilePath,
    variants: Precompressed?,
    mediaType: (String) -> MediaType = ::fileType,
): Middleware {
    val root = directory.toRealPath()
    Files.newDirectoryStream(root).use {
        require(it is SecureDirectoryStream<*>) { "Serving files requires SecureDirectoryStream on $root" }
    }
    return serveFiles(prefix, variants, mediaType) { path -> fileContent(root, path) }
}

internal actual fun staticDirectory(
    prefix: List<String>,
    directory: kotlinx.io.files.Path,
    variants: Precompressed?,
    mediaType: (String) -> MediaType,
): Middleware = staticFiles(prefix, FilePath.of(directory.toString()), variants, mediaType)

private suspend fun fileContent(root: FilePath, path: List<String>): Content? {
    val size = withContext(Dispatchers.IO) {
        try {
            root.atFile(path) { parent, file ->
                val attrs = parent.getFileAttributeView(file, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                if (attrs.isRegularFile) attrs.size() else null
            }
        } catch (_: IOException) {
            null
        }
    } ?: return null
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
    return Content(body, size)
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
