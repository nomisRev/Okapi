package comparison

import http.Cases
import http.cache.CacheMetadata

@Cases
sealed interface ReadReply {
    data class Fresh(val value: Catalogue, val language: String, val metadata: CacheMetadata) : ReadReply
    data class Same(val metadata: CacheMetadata) : ReadReply
}

@Cases
sealed interface ReadError {
    data object Missing : ReadError
    data object Unacceptable : ReadError
    data class Changed(val revision: String) : ReadError
}
