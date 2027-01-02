package http.openapi

import http.*
import http.Method.POST
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.json.*
import kotlin.test.*

class FormExampleTest {
    private val fields = Parts.Triple(Field.string("title"), Field.int("copies").list(), Field.boolean("gift").default(false))
    private val order = Triple("Ada + tea & 茶", [2, 7], false)
    private val data = Json.parseToJsonElement("""{"title":"Ada + tea & 茶","copies":[2,7]}""")
    private fun media(op: JsonObject) = op.at("requestBody", "content").values.single().jsonObject

    @Test fun `a form and the query can have the same field name`() = runTest {
        val save = Endpoint(POST, "order", ok(text())) { Parts.Pair(Query.string("title"), form(fields)) }
        val value = "another" to order
        val op = operationOf(save.example(value, "ok", "order"))
        val query = op.getValue("parameters").jsonArray.single().jsonObject.at("examples", "order")
        assertEquals(Json.parseToJsonElement("""{"dataValue":"another"}"""), query)
        val example = media(op).at("examples", "order")
        assertEquals(data, example["dataValue"])
        val wire = save.encode(value).body.decodeToString()
        assertEquals("title=Ada+%2B+tea+%26+%E8%8C%B6&copies=2&copies=7", wire)
        assertEquals(JsonPrimitive(wire), example["serializedValue"])
        assertFalse("serializedValue" in op.at("responses", "200").toString())
    }

    @Test fun `both forms describe repeated text fields and keep named examples separate`() {
        for (body in [form(fields), multipart(fields)]) {
            val save = Endpoint(POST, "order", case(Status.NoContent)) { body }
                .requestExample(order, "first")
                .requestExample(Triple("other", [], true), "second")
            val content = media(operationOf(save))
            assertEquals(Json.parseToJsonElement("""{"style":"form","explode":true}"""), content.at("encoding", "copies"))
            assertEquals(data, content.at("examples", "first")["dataValue"])
            assertEquals(Json.parseToJsonElement("""{"title":"other","gift":true}"""), content.at("examples", "second")["dataValue"])
            assertFalse("examples" in content.at("schema").toString())
            assertEquals(content, media(operationOf(save)))
            assertFailsWith<IllegalArgumentException> { save.requestExample(order, "first") }
        }
    }

    @Test fun `empty forms still have an object example`() {
        val empty = Endpoint(POST, "empty", case(Status.NoContent)) { form(Field.string("note").nullable()) }
        val example = media(operationOf(empty.requestExample(null))).at("examples", "default")
        assertEquals(Json.parseToJsonElement("""{"dataValue":{},"serializedValue":""}"""), example)
    }

    @Test fun `multipart leaves out the boundary and refuses any actual file`() {
        val upload = Endpoint(POST, "upload", case(Status.NoContent)) {
            multipart(Parts.Pair(Field.string("title"), Field.file("cover").nullable()))
        }
        val sample = media(operationOf(upload.requestExample("Ada" to null))).at("examples", "default")
        assertEquals(Json.parseToJsonElement("""{"dataValue":{"title":"Ada"}}"""), sample)
        val file = Upload("cover.bin", null, ByteString(0, -1))
        assertFailsWith<IllegalArgumentException> { upload.requestExample("Ada" to file) }
        val files = Endpoint(POST, "files", case(Status.NoContent)) { multipart(Field.file("cover").list()) }
        assertFailsWith<IllegalArgumentException> { files.requestExample([file]) }
        assertFalse("encoding" in media(operationOf(files)))
    }

    @Test fun `normal byte and section limits and read rules also apply to examples`() {
        val positive = Field.int("n").transform({ require(it > 0); it }, { it })
        for (body in [form(positive), multipart(positive)]) {
            assertFailsWith<Rejected> { Endpoint(POST, "n", case(Status.NoContent)) { body }.requestExample(-1) }
            assertFailsWith<Rejected> { Endpoint(POST, "n", case(Status.NoContent)) { body.limit(2) }.requestExample(1) }
        }
        val limited = Endpoint(POST, "limited", case(Status.NoContent)) { multipart(fields, MultipartLimits(maxParts = 2)) }
        assertFailsWith<Rejected> { limited.requestExample(order) }
    }
}
