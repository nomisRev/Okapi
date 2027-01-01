package http.openapi

import http.*
import http.Method.GET
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

internal fun operationOf(operation: Operation): JsonObject {
    val document = openApi(ApiInfo("Test", "1"), [operation])
    return document.getValue("paths").jsonObject.values.single().jsonObject.values.single().jsonObject
}

class ParameterTest {
    private enum class State { Open, Closed }

    @Test
    fun `parameters describe wire types after transforms and preserve repeated field constraints`() {
        val path = "repos" / Path.int("id").description("Number").range(1..10).transform(Int::toString, String::toInt)
        val read = Endpoint(GET, path, case(Status.NoContent)) { id ->
            Parts.Triple(id, Query.enum<State>("state").set(1, 2), Header.string("X-Name").length(2).pattern("^a").list())
        }.given(Query.int("page").description("Page number").default(1))
        val expected = Json.parseToJsonElement("""
            [
              {"in":"path","name":"id","required":true,"description":"Number",
               "schema":{"type":"integer","format":"int32","minimum":1,"maximum":10}},
              {"in":"query","name":"state","required":true,
               "schema":{"type":"array","uniqueItems":true,"minItems":1,"maxItems":2,"items":{"type":"string","enum":["Open","Closed"]}}},
              {"in":"header","name":"X-Name","required":false,
               "schema":{"type":"array","items":{"type":"string","minLength":2,"pattern":"^a"}}},
              {"in":"query","name":"page","required":false,"description":"Page number",
               "schema":{"type":"integer","format":"int32","default":1}}
            ]
        """)
        assertEquals(expected, operationOf(read)["parameters"])
        assertEquals("/repos/2?state=Open&state=Closed", read.encode(Triple("2", [State.Open, State.Closed], ["ada"]), 1).target())
    }

    @Test
    fun `default values retain JSON types and unsigned precision`() {
        val read = Endpoint(GET, "/", case(Status.NoContent)) {
            Parts.Triple(Query.boolean("ok").default(false), Query.string("name").default("123"), Query.ulong("n").default(ULong.MAX_VALUE))
        }
        val fields = operationOf(read).getValue("parameters").jsonArray.map { it.jsonObject.getValue("schema") }
        val expected = Json.parseToJsonElement("""
            [{"type":"boolean","default":false},{"type":"string","default":"123"},
             {"type":"integer","minimum":0,"default":18446744073709551615}]
        """)
        assertEquals(expected, JsonArray(fields))
    }

    @Test
    fun `built in formats and custom scalars use their wire representation`() {
        val formats = mapOf(
            Scalar.int to "int32", Scalar.long to "int64", Scalar.float to "float", Scalar.double to "double",
            Scalar.uuid to "uuid", Scalar.instant to "date-time", Scalar.duration to "duration",
        )
        for ([scalar, format] in formats) {
            val read = Endpoint(GET, "items" / Path("id", scalar), case(Status.NoContent))
            val parameter = operationOf(read).getValue("parameters").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(format), parameter.at("schema")["format"])
        }
        val code = Scalar("points", { it.removeSuffix("pt").toInt() }, { "${it}pt" })
        val read = Endpoint(GET, "/", case(Status.NoContent)) { Query("score", code).default(12) }
        val parameter = operationOf(read).getValue("parameters").jsonArray.single().jsonObject
        assertEquals(Json.parseToJsonElement("""{"type":"string","default":"12pt"}"""), parameter["schema"])
    }

    @Test
    fun `reserved headers are skipped and a query of the same name is retained`() {
        val read = Endpoint(GET, "/", case(Status.NoContent)) {
            Parts.Pair(Parts.Triple(Header.string("Accept"), Header.string("CONTENT-Type"), Header.string("authorization")),
                Query.uuid("Accept").optional())
        }
        val expected = Json.parseToJsonElement("""[{"in":"query","name":"Accept","required":false,"schema":{"type":"string","format":"uuid"}}]""")
        assertEquals(expected, operationOf(read)["parameters"])
    }
}
