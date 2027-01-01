package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.test.*

class StreamExampleTest {
    @Serializable private data class Book(@SerialName("name") val title: String)
    private val books = [Book("Ada + 茶"), Book("Second\nline")]
    private val lines = json.lines<Book>().items(min = 2, max = 2) { it.title.isNotBlank() }
    private val pretty = Format(MediaType.Application.Json, Json { prettyPrint = true })

    @Test fun `one named example describes both streams and the surrounding fields`() = runTest {
        val save = Endpoint(POST, "save" / Path.int("id").min(1),
            created(Parts.Pair(Header.string("Location"), json.events<Book>())),
            case(Status.BadRequest, json.lines<String>()),
        ) { id -> Parts.Pair(id, lines) }
        val value = exampleFlow(books)
        val published = save.example(42 to value, "/42" to value, "saved")
            .errorExample(exampleFlow(["missing"]), "invalid")
        val op = operationOf(published)
        val param = op.getValue("parameters").jsonArray.single().jsonObject.at("examples", "saved")
        assertEquals(Json.parseToJsonElement("""{"dataValue":42}"""), param)
        val input = op.at("requestBody", "content", "application/x-ndjson", "examples", "saved")
        assertEquals(Json.encodeToJsonElement(books), input["dataValue"])
        assertEquals(JsonPrimitive(save.encode(42 to books.asFlow()).body.decodeToString()), input["serializedValue"])
        val response = op.at("responses", "201")
        assertEquals(JsonPrimitive("/42"), response.at("headers", "Location", "examples", "saved")["dataValue"])
        val output = response.at("content", "text/event-stream", "examples", "saved")
        val sent = routes(save.server { "/42" to books.asFlow() })(save.encode(42 to books.asFlow()))
        assertEquals(JsonPrimitive(sent.body.decodeToString()), output["serializedValue"])
        val first = output.getValue("dataValue").jsonArray.first().jsonObject
        assertEquals("data", first.keys.single())
        assertEquals(JsonPrimitive(Json.encodeToString(books.first())), first["data"])
        val error = op.at("responses", "400", "content", "application/x-ndjson", "examples", "invalid")
        assertEquals(JsonPrimitive("\"missing\"\n"), error["serializedValue"])
        assertFailsWith<Rejected> { save.requestExample(0 to value) }
        assertFailsWith<IllegalArgumentException> { published.requestExample(42 to value, "saved") }
    }

    @Test fun `SSE inherits state on read while the wire contains only explicit metadata`() = runTest {
        val updates = [ServerSentEvent(books.first(), "published", "17", 1200), ServerSentEvent(books.last(), "updated")]
        val feed = Endpoint(GET, "feed", ok(pretty.serverSentEvents<Book>())).responseExample(exampleFlow(updates))
        val sample = operationOf(feed).at("responses", "200", "content", "text/event-stream", "examples", "default")
        val response = routes(feed.server { updates.asFlow() })(feed.encode(Unit))
        val wire = response.body.decodeToString()
        assertEquals(JsonPrimitive(wire), sample["serializedValue"])
        assertContains(wire, "event: published\nid: 17\nretry: 1200\ndata: {\n")
        assertFalse("id:" in wire.substringAfter("event: updated"))
        val last = sample.getValue("dataValue").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("17"), last["id"])
        assertEquals(JsonPrimitive(1200), last["retry"])
        assertEquals(Json.encodeToJsonElement(books.last()), Json.parseToJsonElement(last.getValue("data").jsonPrimitive.content))
        val checked = json.serverSentEvents<Book>().items { it.id == null || it.event == "published" }
        assertFailsWith<Rejected> { Endpoint(GET, "feed", ok(checked)).responseExample(exampleFlow(updates)) }
    }

    @Test fun `named snapshots preserve nullable elements and empty sequences`() {
        val items = mutableListOf<String?>(null)
        val snapshot = exampleFlow(items)
        items.add("later")
        val read = Endpoint(GET, "read", ok(json.lines<String?>()))
            .responseExample(snapshot, "one").responseExample(exampleFlow([]), "empty")
        val examples = operationOf(read).at("responses", "200", "content", "application/x-ndjson", "examples")
        assertEquals(JsonArray([JsonNull]), examples.at("one")["dataValue"])
        assertEquals(JsonPrimitive("null\n"), examples.at("one")["serializedValue"])
        assertEquals(JsonArray([]), examples.at("empty")["dataValue"])
        assertEquals(JsonPrimitive(""), examples.at("empty")["serializedValue"])
    }

    @Test fun `stream limits and outer transforms apply during example construction`() {
        val read = Endpoint(GET, "books", ok(lines))
        assertFailsWith<Rejected> { read.responseExample(exampleFlow(books.take(1))) }
        assertFailsWith<Rejected> { read.responseExample(exampleFlow(books + books)) }
        assertFailsWith<Rejected> { read.responseExample(exampleFlow([Book(""), books.last()])) }
        val refused = lines.transform({ require(false); it }, { it })
        assertFailsWith<Rejected> { Endpoint(GET, "books", ok(refused)).responseExample(exampleFlow(books)) }
        val invalid = Endpoint(GET, "books", ok(pretty.lines<Book>()))
        assertFailsWith<IllegalStateException> { invalid.responseExample(exampleFlow(books)) }
    }

    @Test fun `the line ceiling counts encoded bytes and does not limit the whole sequence`() {
        val line = "茶".repeat((Body.DEFAULT_LIMIT / 3).toInt())
        val upload = Endpoint(POST, "lines", case(Status.NoContent)) { json.lines<String>() }
        assertFailsWith<Rejected> { upload.requestExample(exampleFlow([line])) }
        val half = line.take(line.length / 2 + 1)
        val accepted = upload.requestExample(exampleFlow([half, half]))
        assertEquals(2, accepted.documentation.examples.single().body?.jsonArray?.size)
    }

    @Test fun `example flows are lazy when sent through the ordinary client`() = runTest {
        var seen = 0
        val body = json.lines<Book>().items { seen++; true }
        val save = Endpoint(POST, "save", case(Status.NoContent)) { body }
        val request = save.encode(exampleFlow(books))
        assertEquals(0, seen)
        val server = routes(save.server { values -> assertEquals(books, values.toList()); Status.NoContent })
        assertEquals(Status.NoContent, server(request).status)
        assertEquals(4, seen)
    }

    @Test fun `live or replaced flows and raw byte streams cannot supply examples`() {
        val live = flow<Book> { error("must never run") }
        val replaced = lines.transform({ it }, { live })
        val read = Endpoint(GET, "books", ok(lines))
        assertFailsWith<IllegalArgumentException> { read.responseExample(live) }
        assertFailsWith<IllegalArgumentException> { Endpoint(GET, "books", ok(replaced)).responseExample(exampleFlow(books)) }
        assertFailsWith<IllegalArgumentException> { Endpoint(GET, "file", ok(stream())).responseExample(exampleFlow([ByteString()])) }
    }
}
