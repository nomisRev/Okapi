@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.asyncapi

import http.*
import http.docs.ApiInfo
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.*
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.protobuf.*

class BinaryWireTest {
    @Serializable private data class Book(@ProtoNumber(7) @SerialName("book_id") val id: Int, val title: String)
    @Serializable private data class OptionalBook(val book: Book?)

    @Test fun `a socket transcodes CBOR to Protobuf using the documented codecs`() = runBlocking {
        val cbor = Format(MediaType.Application.Cbor, Cbor)
        val proto = Format(MediaType("application/protobuf"), ProtoBuf)
        val socket = WebSocketEndpoint("books").messages(cbor<Book>(), proto<Book>())
        val book = Book(19, "Café")
        val request = Cbor.encodeToByteArray(book)
        val response = routes(socket.server { send(receive()) })(Request(Method.GET, ["books"]))
        var sent: WebSocketMessage? = null
        response.webSocket!!.handle(object : WebSocket {
            override val inbox = WebSocketInbox(1).apply { messages.trySend(WebSocketMessage.Binary(ByteString(request))) }
            override suspend fun send(message: WebSocketMessage) { sent = message }
        })
        val bytes = assertIs<WebSocketMessage.Binary>(sent).bytes.toByteArray()
        assertEquals(book, ProtoBuf.decodeFromByteArray<Book>(bytes))
        val optional = WebSocketEndpoint("optional").messages(text(), cbor<OptionalBook>())
        val document = asyncApiJson(ApiInfo("Library", "1"), [socket, optional])
        System.getenv("ASYNCAPI_CONFORMANCE_DIR")?.let { dir ->
            File(dir, "binary.json").writeText(document)
            File(dir, "book.cbor").writeBytes(request)
            File(dir, "book.pb").writeBytes(bytes)
            File(dir, "optional.cbor").writeBytes(Cbor.encodeToByteArray(OptionalBook(null)))
        }
        Unit
    }
}
