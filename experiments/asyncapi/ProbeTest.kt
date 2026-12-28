package probe

import http.*
import http.Method.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

@Serializable private sealed interface Update {
    @Serializable @SerialName("added") data class Added(val title: String) : Update
    @Serializable @SerialName("removed") data class Removed(val id: Int) : Update
}
@Serializable private data class Command(@SerialName("book_id") val id: Int)

private val format = Format(MediaType.Application.Json, Json { classDiscriminator = "kind" })
private val updates: List<Update> = [Update.Added("Café"), Update.Removed(17)]
private val feed = Endpoint(GET, "books" / Path.int("shelf").min(1) / "feed",
    ok(format.serverSentEvents<Update>().items(min = 1)),
) { shelf -> Parts.Pair(shelf, Query.int("after").min(0)) }
    .example(12 to 0, exampleFlow(updates.map { ServerSentEvent(it, "changed", "17", 1200) }), "changes")
    .documented(id = "updates", summary = "Watch a shelf", tags = ["books"])
    .secured(Security.bearer())

private val ingest = Endpoint(POST, "import", noContent()) {
    format.lines<Update>().items(min = 2, max = 10)
}.requestExample(exampleFlow(updates), "batch").given(Query.boolean("dryRun").default(false))

private val sync = Endpoint(POST, "sync", ok(format.events<Update>())) {
    format.lines<Update>()
}.example(exampleFlow(updates), exampleFlow(updates), "sync")

private val socket = WebSocketEndpoint("chat" / Path.int("room")).messages(
    receive = json<Command>().validate("positive book number") { it.id > 0 },
    send = format<Update>(),
)
private val echo = WebSocketEndpoint("echo").messages(receive = json<String>(), send = json<String>())
private val origin = Origin("https://library.example:8443")
private val pretty = Json { prettyPrint = true }

class ProbeTest {
    @Test fun `one document comes from endpoints and typed socket values`() {
        val plain = Endpoint(GET, "health", ok(text()))
        val raw = Endpoint(GET, "file", ok(stream()))
        val operations = [plain, feed, raw, ingest, sync]
        val doc = asyncApi(origin, operations, [socket, echo])
        assertEquals(5, doc.getValue("channels").jsonObject.size)
        assertEquals(8, doc.getValue("operations").jsonObject.size)
        assertEquals(doc, asyncApi(origin, operations, [socket, echo]))
        File(System.getenv("PROBE_DIR"), "asyncapi.json").writeText(pretty.encodeToString(doc))
    }

    @Test fun `the typed WebSocket call uses the same body codecs as the schema`() = runBlocking {
        val handler = routes(socket.server { room ->
            assertEquals(3, room)
            val command = requireNotNull(receive())
            send(Update.Removed(command.id))
        })
        val session = requireNotNull(handler(Request(GET, ["chat", "3"])).webSocket)
        var incoming: WebSocketMessage = WebSocketMessage.Text("""{"book_id":17}""")
        var sent: WebSocketMessage? = null
        val peer = object : WebSocket {
            override suspend fun receive() = incoming
            override suspend fun send(message: WebSocketMessage) { sent = message }
        }
        session.handle(peer)
        val wire = assertIs<WebSocketMessage.Text>(sent).text
        assertEquals("""{"kind":"removed","id":17}""", wire)
        File(System.getenv("PROBE_DIR"), "socket.json").writeText(wire)
        incoming = WebSocketMessage.Text("""{"book_id":0}""")
        assertFailsWith<Rejected> { session.handle(peer) }
        incoming = WebSocketMessage.Text("""{"id":17}""")
        assertFailsWith<Rejected> { session.handle(peer) }
        Unit
    }

    @Test fun `ambiguous stream choices are visible`() {
        assertFailsWith<IllegalArgumentException> { asyncApi(origin, [feed, feed]) }
        val both = Endpoint(POST, "both", ok(json.events<String>())) { json.lines<String>() }
        val different = both.example(exampleFlow(["a"]), exampleFlow(["b"]))
        assertFailsWith<IllegalArgumentException> { asyncApi(origin, [different]) }
    }
}
