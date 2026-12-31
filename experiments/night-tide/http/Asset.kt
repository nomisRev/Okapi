package http

import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/** One embedded file. Use staticFiles to own an entire prefix. */
fun asset(path: String, content: ByteString, mediaType: MediaType = fileType(path)): Route =
    Endpoint.get(path).returns(ok(bytes(mediaType))).server { content }

/** Encode the text once when assembling the route. */
fun asset(path: String, content: String, mediaType: MediaType = fileType(path)): Route =
    asset(path, content.encodeToByteString(), mediaType)
