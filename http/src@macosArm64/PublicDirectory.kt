package http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.io.files.Path as FilePath

internal actual fun staticDirectory(
    prefix: List<String>,
    directory: FilePath,
    mediaType: (String) -> MediaType,
): Middleware = systemFiles(prefix, directory, mediaType, Dispatchers.IO)
