package http

import kotlinx.io.bytestring.ByteString
import kotlin.jvm.JvmInline

/** A complete document in UTF-8. Its bytes are neither parsed nor sanitised. */
@JvmInline
value class HtmlDocument(val bytes: ByteString)

/** A buffered HTML document. Use [Body.limit] to bound how many bytes are read. */
val html: Body<HtmlDocument> =
    bytes(MediaType("text/html; charset=utf-8")).transform(::HtmlDocument, HtmlDocument::bytes)
