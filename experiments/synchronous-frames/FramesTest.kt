package http.openapi

import http.*
import http.Method.*
import http.jsonschema.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

// Initializers run without a coroutine or a handler.
@Serializable private data class Book(@SerialName("name") val title: String)
private val books = [Book("Ada + 茶"), Book("Second\nline")]
private val lines = json.lines<Book>().items(min = 2, max = 2) { it.title.isNotBlank() }
private val batch = lines.example(books, "books")
private val publish = Endpoint(POST, "import", noContent()) { Parts.Pair(Header.string("Batch"), batch) }
private val updates = [ServerSentEvent(books.first(), "published", "17", 1200), ServerSentEvent(books.last(), "updated")]
private val pretty = Format(MediaType.Application.Json, Json { prettyPrint = true })
private val events = pretty.serverSentEvents<Book>().example(updates, "books")
private val feed = Endpoint(GET, "feed", ok(events))
private val plain = json.events<Book>().example(books, "books")
private val watch = Endpoint(GET, "watch", ok(plain))

// AsyncAPI 3.0 Message Example Object. Each example is one application message.
private fun Doc.message(schemas: JsonSchemas) = buildJsonObject {
    val sample = requireNotNull(sequence)
    put("contentType", "application/json")
    put("payload", schemas.describe(this@message, Direction.Encode))
    putJsonArray("examples") {
        for ([index, payload] in sample.payloads.withIndex()) addJsonObject {
            put("name", "${sample.name}-${index + 1}")
            put("payload", payload)
        }
    }
}

class FramesTest {
    private val schemas = JsonSchemas(Draft.Draft07, referenceTo = { "#/components/schemas/$it" })
    private val dir = File(System.getenv("FRAMES_DIR"))
    private val doc = openApi(ApiInfo("Library", "1"), [publish, feed, watch])

    @Test fun `NDJSON examples match a real request with a header`() = runTest {
        val example = doc.at("paths", "/import", "post", "requestBody", "content", "application/x-ndjson", "examples", "books")
        assertEquals(Json.encodeToJsonElement(books), example["dataValue"])
        val request = publish.encode("id" to books.asFlow())
        assertEquals(JsonPrimitive(request.body.decodeToString()), example["serializedValue"])
        var received: List<Book>? = null
        val server = routes(publish.server { pair -> received = pair.second.toList() })
        server(publish.encode("id" to books.asFlow()))
        assertEquals(books, received)
    }

    @Test fun `SSE examples include sticky state only in parsed events`() = runTest {
        val example = doc.at("paths", "/feed", "get", "responses", "200", "content", "text/event-stream", "examples", "books")
        val response = routes(feed.server { updates.asFlow() })(feed.encode(Unit))
        val wire = response.body.decodeToString()
        assertEquals(JsonPrimitive(wire), example["serializedValue"])
        assertContains(wire, "event: published\nid: 17\nretry: 1200\ndata: {\n")
        assertFalse("id:" in wire.substringAfter("event: updated"))
        val last = example.getValue("dataValue").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("17"), last["id"])
        assertEquals(JsonPrimitive(1200), last["retry"])
        assertEquals(Json.encodeToJsonElement(books.last()), Json.parseToJsonElement(last.getValue("data").jsonPrimitive.content))
    }

    @Test fun `message examples use only the individual payloads`() {
        val message = events.docs.single().message(schemas)
        val examples = message.getValue("examples")
        assertEquals(message, batch.docs.single().message(schemas))
        assertEquals(message, plain.docs.single().message(schemas))
        assertEquals(Json.encodeToJsonElement(books), JsonArray(examples.jsonArray.map { it.jsonObject.getValue("payload") }))
        val async = buildJsonObject {
            put("asyncapi", "3.0.0")
            putJsonObject("info") {
                put("title", "Library")
                put("version", "1")
            }
            putJsonObject("channels") {
                putJsonObject("books") {
                    put("address", "books")
                    putJsonObject("messages") { put("book", message) }
                }
            }
            putJsonObject("components") { put("schemas", schemas.definitions()) }
        }
        File(dir, "openapi.json").writeText(doc.toString())
        File(dir, "asyncapi.json").writeText(async.toString())
    }

    @Test fun `an explicit null is a payload`() {
        val message = json.lines<String?>().example([null]).docs.single().message(schemas)
        assertEquals(JsonNull, message.getValue("examples").jsonArray.single().jsonObject.getValue("payload"))
    }

    @Test fun `both directions enforce the same item checks as the network`() {
        assertFailsWith<Rejected> { lines.example(books.take(1)) }
        assertFailsWith<Rejected> { lines.example(books + books) }
        assertFailsWith<Rejected> { lines.example([Book(""), books.last()]) }
        assertFailsWith<IllegalStateException> { pretty.lines<Book>().example(books) }
        // Only the reader sees the second ID through inheritance.
        val checked = json.serverSentEvents<Book>().items { it.id == null || it.event == "published" }
        assertFailsWith<Rejected> { checked.example(updates) }
    }
}
