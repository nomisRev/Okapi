package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

class BodyExamplesTest {
    private val dir = File(System.getenv("EXAMPLES_DIR"))
    @Serializable data class Update(val title: String)

    private fun emit(endpoint: Endpoint<*, *, *>): JsonObject {
        val spec = openApi(ApiInfo("Library", "1"), [endpoint])
        val key = endpoint.path.template.removePrefix("/")
        File(dir, "$key.json").writeText(spec.toString())
        for ([name, viewer] in ["scalar" to Viewer.Scalar, "swagger" to Viewer.SwaggerUI, "redoc" to Viewer.Redoc]) {
            File(dir, "$key-$name.html").writeText(viewer.render(spec, assets = "./assets"))
        }
        val op = spec.at("paths", endpoint.path.template, endpoint.method.name.lowercase())
        val message = if (endpoint.method == POST) op.at("requestBody") else op.at("responses", "200")
        return message.at("content").values.single().jsonObject.at("examples", "default")
    }

    @Test fun `the ordinary input projection keeps form data and query separate`() = runTest {
        val fields = Parts.Triple(Field.string("title"), Field.int("copies").list(), Field.boolean("gift").default(false))
        val data = Triple("Ada + tea & 茶", [2, 7], false)
        val expected = Json.parseToJsonElement("""{"title":"Ada + tea & 茶","copies":[2,7]}""")
        val url = Endpoint(POST, "order", noContent()) { form(fields) }.requestExample(data)
        val sample = emit(url)
        assertEquals(expected, sample["dataValue"])
        assertEquals(url.encode(data).body.decodeToString(), sample.getValue("serializedValue").jsonPrimitive.content)
        assertEquals("title=Ada+%2B+tea+%26+%E8%8C%B6&copies=2&copies=7", sample.getValue("serializedValue").jsonPrimitive.content)
        val multi = Endpoint(POST, "multi", noContent()) { multipart(fields) }.requestExample(data)
        assertEquals(expected, emit(multi)["dataValue"])
        assertFalse("boundary=" in emit(multi).toString())
        val both = Endpoint(POST, "both", noContent()) { Parts.Pair(Query.string("title"), form(fields)) }
            .requestExample("other" to data)
        assertEquals(expected, emit(both)["dataValue"])
        assertEquals(["other"], both.documentation.examples.single().values(both.input.docs.first()))
        assertFailsWith<Rejected> { Endpoint(POST, "order", noContent()) { form(fields).limit(4) }.requestExample(data) }
    }

    @Test fun `omit absent uploads but refuse to invent a file representation`() {
        val upload = Endpoint(POST, "upload", noContent()) {
            multipart(Parts.Pair(Field.string("title"), Field.file("cover").nullable()))
        }
        assertEquals(Json.parseToJsonElement("""{"title":"Ada"}"""), emit(upload.requestExample("Ada" to null))["dataValue"])
        val file = Upload("cover.bin", null, ByteString(0, -1))
        assertFailsWith<IllegalArgumentException> { upload.requestExample("Ada" to file) }
    }

    @Test fun `finite values pass through stream codecs in both directions`() = runTest {
        val lines = json.lines<Update>().items(min = 2, max = 2) { it.title.isNotBlank() }
        val read = Endpoint(GET, "lines", ok(lines))
        val write = Endpoint(POST, "import", noContent()) { lines }
        val items = [Update("FirstBook"), Update("LastBook")]
        val example = emit(read.responseExample(items))
        assertEquals(example, emit(write.requestExample(items)))
        assertEquals(Json.encodeToJsonElement(items), example["dataValue"])
        assertEquals("{\"title\":\"FirstBook\"}\n{\"title\":\"LastBook\"}\n", example.getValue("serializedValue").jsonPrimitive.content)
        assertFailsWith<Rejected> { read.responseExample(items.take(1)) }
        assertFailsWith<Rejected> { write.requestExample(items + Update("extra")) }
        assertFailsWith<Rejected> { read.responseExample(items = [Update(""), Update("ok")]) }
        assertFailsWith<IllegalArgumentException> { read.responseExample(flow { error("never collected") }) }
    }

    @Test fun `a transform cannot substitute a live flow for the supplied list`() = runTest {
        val replaced = json.lines<Update>().transform({ it }, { flow { error("never collected") } })
        val read = Endpoint(GET, "live", ok(replaced))
        assertFailsWith<IllegalArgumentException> { read.responseExample(items = [Update("test")]) }
    }

    @Test fun `event metadata and multiline JSON survive the real parser`() = runTest {
        val pretty = Format(MediaType.Application.Json, Json { prettyPrint = true })
        val feed = Endpoint(GET, "feed", ok(pretty.serverSentEvents<Update>()))
        val sample = emit(feed.responseExample(items = [
            ServerSentEvent(Update("FirstBook"), "published", "17", 1200),
            ServerSentEvent(Update("LastBook"), "deleted"),
        ]))
        val events = sample.getValue("dataValue").jsonArray
        assertEquals(JsonPrimitive("published"), events.first().jsonObject["event"])
        assertEquals(JsonPrimitive(1200), events.first().jsonObject["retry"])
        assertEquals(JsonPrimitive("17"), events.last().jsonObject["id"])
        assertContains(events.first().jsonObject.getValue("data").jsonPrimitive.content, "\n")
        assertContains(sample.getValue("serializedValue").jsonPrimitive.content, "event: published\nid: 17\nretry: 1200\ndata: {\n")
        val plain = Endpoint(GET, "events", ok(json.events<Update>()))
        assertEquals(["data"], emit(plain.responseExample(items = [Update("FirstBook")])).getValue("dataValue").jsonArray.single().jsonObject.keys)
    }

    @Test fun `binary data can be referenced without guessing its encoding`() {
        val download = Endpoint(GET, "download", ok(bytes()))
        val example = emit(download.responseExample(externalValue = "./cover.bin"))
        assertEquals(Json.parseToJsonElement("""{"externalValue":"./cover.bin"}"""), example)
        assertFailsWith<IllegalArgumentException> { download.responseExample(ByteString(0, -1)) }
    }
}
