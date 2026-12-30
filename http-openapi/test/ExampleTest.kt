package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.test.*

class ExampleTest {
    private fun JsonObject.value(name: String = "default") = at("examples", name).getValue("dataValue")

    private class Holds(root: String) : Group() {
        val lookup by Endpoint.get { root / int("key") }.returns(ok(json<Int>())).example(1, 42)
        val confirm by Endpoint.post { root / int("key") / "confirm" }
            .parameters { key -> Parts.Pair(key, json<String>()) }
            .returns(ok(json<Int>())).example(1 to "Ada", 7).id("confirmHold")
    }

    private class Office(child: Holds) : Group() {
        val holds by child
        val alias by child
        val health by Endpoint.get("health").id("ping").returns(Status.NoContent)
        val local = Endpoint.get("local").returns(Status.NoContent)
    }

    @Test fun `nested groups expose delegated operations once and keep examples and IDs`() {
        val office = Office(Holds("v1/holds"))
        val holds = office.holds
        assertSame(holds, office.alias)
        assertEquals([holds.lookup, holds.confirm, office.health], office.operations)
        assertSame(holds.lookup, office.operations.first())
        assertNull(office.local.documentation.id)
        val paths = openApi(ApiInfo("Office", "1"), office.operations).at("paths")
        assertEquals(["/v1/holds/{key}", "/v1/holds/{key}/confirm", "/health"], paths.keys)
        val lookup = paths.at("/v1/holds/{key}", "get")
        assertEquals(JsonPrimitive("lookup"), lookup["operationId"])
        assertEquals(JsonPrimitive(42), lookup.at("responses", "200", "content", "application/json").value())
        val confirm = paths.at("/v1/holds/{key}/confirm", "post")
        assertEquals(JsonPrimitive("confirmHold"), confirm["operationId"])
        assertEquals(JsonPrimitive("Ada"), confirm.at("requestBody", "content", "application/json").value())
        assertEquals(JsonPrimitive(7), confirm.at("responses", "200", "content", "application/json").value())
        assertEquals(JsonPrimitive("ping"), paths.at("/health", "get")["operationId"])
    }

    @Test fun `separate operations with the same ID still reach OpenAPI validation`() {
        val office = object : Group() {
            val first by Holds("first")
            val second by Holds("second")
        }
        assertEquals(4, office.operations.size)
        assertFailsWith<IllegalArgumentException> { openApi(ApiInfo("Office", "1"), office.operations) }
    }

    @Test fun `a pair describes the selected status and its headers independently of the error`() {
        val save = Endpoint(PUT, "users" / Path.int("id"),
            created(Parts.Pair(Header.string("Location"), json<String>())), case(Status.BadRequest, json<Int>()),
        ) { id -> Parts.Triple(id, Header.string("If-Match").optional(), json<String>()) }
        val published = save.example(Triple(42, "rev-A", "Ada"), "/users/42" to "Stored", "created")
            .errorExample(3, "invalid").documented(summary = "Save").secured(Security.bearer())
        val op = operationOf(published)
        val fields = op.getValue("parameters").jsonArray
        assertEquals(JsonPrimitive(42), fields[0].jsonObject.value("created"))
        assertEquals(JsonPrimitive("rev-A"), fields[1].jsonObject.value("created"))
        assertEquals(JsonPrimitive("Ada"), op.at("requestBody", "content", "application/json").value("created"))
        val created = op.at("responses", "201")
        assertEquals(JsonPrimitive("/users/42"), created.at("headers", "Location").value("created"))
        assertEquals(JsonPrimitive("Stored"), created.at("content", "application/json").value("created"))
        val bad = op.at("responses", "400", "content")
        assertEquals(JsonPrimitive(3), bad.at("application/json").value("invalid"))
        assertFalse("examples" in bad.at("text/plain; charset=utf-8"))
        assertFalse("examples" in operationOf(save).toString())
    }

    @Test fun `one side at a time preserves omission repeats and unsigned precision`() {
        val read = Endpoint(GET, "search", ok(text())) {
            Parts.Triple(Query.ulong("n"), Query.boolean("flags").list(), Query.int("page").default(1))
        }.requestExample(Triple(ULong.MAX_VALUE, [true, false], 1)).responseExample("ok")
            .given(Header.string("Version")).documented(id = "search")
        val op = operationOf(read)
        val params = op.getValue("parameters").jsonArray.map { it.jsonObject }
        assertEquals(ULong.MAX_VALUE.toString(), params[0].value().toString())
        assertEquals(Json.parseToJsonElement("[true,false]"), params[1].value())
        assertFalse("examples" in params[2])
        assertFalse("examples" in params[3])
        assertEquals(JsonPrimitive("ok"), op.at("responses", "200", "content", "text/plain; charset=utf-8").value())
    }

    @Serializable private sealed interface Payment {
        @Serializable @SerialName("bank") data class Bank(val iban: String) : Payment
    }

    @Test fun `a custom discriminator and JSON null are values on the media type`() {
        val format = Format(MediaType.Application.Json, Json { classDiscriminator = "via" })
        val pay = Endpoint(POST, "pay", ok(json<String?>())) { format<Payment>() }
            .example(Payment.Bank("BE"), null)
        val op = operationOf(pay)
        val request = op.at("requestBody", "content", "application/json")
        assertEquals(Json.parseToJsonElement("""{"via":"bank","iban":"BE"}"""), request.value())
        assertEquals(JsonNull, op.at("responses", "200", "content", "application/json").value())
        assertFalse("examples" in request.at("schema"))
    }

    @Test fun `only the selected format gets each example and its rules apply`() {
        val body = text().length(min = 5) or json<String>().length(max = 2)
        val echo = Endpoint(POST, "echo", ok(body)) { body }
        assertFailsWith<Rejected> { echo.requestExample("ok") }
        val examples = echo.requestExample("ok", "short", ["application/json"])
            .requestExample("hello", "long").responseExample("hello", "long")
        val content = operationOf(examples).at("requestBody", "content")
        assertEquals(["short"], content.at("application/json", "examples").keys.toList())
        assertEquals(["long"], content.at("text/plain; charset=utf-8", "examples").keys.toList())
        assertFailsWith<Rejected> { echo.responseExample("hello", accept = ["application/json"]) }
        assertFailsWith<IllegalArgumentException> { examples.requestExample("again", "long") }
    }

    @Test fun `examples must pass the reader and its byte ceiling without calling a handler`() {
        val positive = Query.int("n").transform({ require(it > 0); it }, { it })
        val short = text().limit(2)
        val check = Endpoint(POST, "check", ok(short), case(Status.BadRequest, short)) { Parts.Pair(positive, short) }
        assertFailsWith<Rejected> { check.requestExample(-1 to "ok") }
        assertFailsWith<Rejected> { check.example(1 to "€", "ok") }
        assertFailsWith<Rejected> { check.responseExample("€") }
        assertFailsWith<Rejected> { check.errorExample("€") }
        check.example(1 to "é", "é")
        val read = Endpoint(GET, "read", ok(text().transform({ require(it.isNotBlank()); it }, { it })))
        assertFailsWith<Rejected> { read.responseExample("") }
    }

    @Test fun `the default limit applies to requests only`() {
        val echo = Endpoint(POST, "echo", ok(text())) { text() }
        val large = "x".repeat(Body.DEFAULT_LIMIT.toInt() + 1)
        val refused = assertFailsWith<Rejected> { echo.requestExample(large) }
        assertEquals(Status.ContentTooLarge, refused.problems.single().status)
        echo.responseExample(large)
    }

    @Test fun `names are local to each field and values precede URL escaping`() {
        val read = Endpoint(GET, "tags" / Path.string("owner"), ok(Header.string("Tags").list()))
            .requestExample("a/b", "one").requestExample("café", "two")
            .responseExample(["a, b", "\"c,d\""], "one")
        val op = operationOf(read)
        val owner = op.getValue("parameters").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("a/b"), owner.value("one"))
        assertEquals(JsonPrimitive("café"), owner.value("two"))
        val tags = op.at("responses", "200", "headers", "Tags")
        assertEquals(JsonArray(["a", "b", "\"c,d\""].map(::JsonPrimitive)), tags.value("one"))
    }

    @Test fun `examples snapshot mutable values and omit cookies and authorization headers`() {
        val data = mutableListOf("first")
        val save = Endpoint(POST, "save", ok(json<List<String>>())) {
            Parts.Pair(Header.string("Authorization"), Cookie.string("session"))
        }.example("private" to "private-cookie", data)
        data += "later"
        val op = operationOf(save)
        assertFalse("private" in op.toString())
        assertTrue(save.documentation.examples.first().values(save.input.docs.first()).isEmpty())
        assertEquals(Json.parseToJsonElement("""["first"]"""), op.at("responses", "200", "content", "application/json").value())
    }

    @Test fun `unsupported bodies fail without collecting a stream`() {
        val upload = Endpoint(POST, "upload", case(Status.NoContent)) { bytes() }
        assertFailsWith<IllegalArgumentException> { upload.requestExample(ByteString()) }
        val events = Endpoint(GET, "events", ok(stream()))
        assertFailsWith<IllegalArgumentException> { events.responseExample(flow { error("must never run") }) }
    }
}
