package http.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import http.HtmlDocument
import kotlinx.io.Buffer
import kotlinx.io.readByteString
import kotlinx.io.writeString
import org.jetbrains.compose.web.renderHydratedDocumentToStream

/**
 * Render one `Html` root synchronously, including the doctype. Compose state writes are
 * discarded after the render. Load the model first and keep other side effects out of [content].
 *
 * A stable [key] per template allows Compose to reuse storage. Leave it null to disable pooling.
 * [validateStrictly] defaults to Compose's setting.
 */
fun composeDocument(
    key: String? = null,
    validateStrictly: Boolean? = null,
    content: @Composable () -> Unit,
): HtmlDocument {
    val buffer = Buffer()
    val sink: (String) -> Unit = { buffer.writeString(it) }
    val snapshot = Snapshot.takeMutableSnapshot()
    try {
        snapshot.enter {
            if (validateStrictly == null) {
                renderHydratedDocumentToStream(sink = sink, key = key, content = content)
            } else {
                renderHydratedDocumentToStream(sink = sink, key = key, validateStrictly = validateStrictly, content = content)
            }
        }
    } finally {
        snapshot.dispose()
    }
    return HtmlDocument(buffer.readByteString())
}

/** A reusable page that a handler can render by passing its model. See [composeDocument]. */
fun <M> composePage(
    key: String? = null,
    validateStrictly: Boolean? = null,
    content: @Composable (M) -> Unit,
): (M) -> HtmlDocument =
    { model -> composeDocument(key, validateStrictly) { content(model) } }
