package observation

import http.*
import http.Method.GET
import invitations.Api
import invitations.ApiError.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*
import org.junit.jupiter.api.Test

class ReasonTest {
    @Test
    fun `a local policy can name one case without changing the others or the API`() {
        val lookup = after.reasons("lookup.reason", After.Absent::class to "missing")
        val delivery = after.reasons("delivery.reason", After.Absent::class to "undeliverable")
        val absent = After.Absent("private")
        assertEquals("missing", lookup(absent).label)
        assertEquals("undeliverable", delivery(absent).label)
        assertEquals("invitation.missing", after.reasons()(absent).label)
        assertEquals("denied", lookup(After.Unauthorized).label)
        assertFailsWith<IllegalArgumentException> { after.reasons("reason", After::class to "all") }
        assertFailsWith<IllegalArgumentException> {
            after.reasons("reason", After.Absent::class to "a", After.Absent::class to "b")
        }
    }

    @Test
    suspend fun `a renamed case keeps its serial name and the HTTP body stays concrete`() {
        val old = Before.NotFound("private")
        val current = After.Absent("private")
        assertEquals(Json.encodeToString<Before>(old), Json.encodeToString<After>(current))
        val json = Json.parseToJsonElement(Json.encodeToString<After>(current)).jsonObject
        assertEquals("invitation.missing", json.getValue("type").jsonPrimitive.content)
        assertEquals("invitation.missing", before.reasons()(old).label)
        assertEquals("invitation.missing", after.reasons()(current).label)

        val lookup = Endpoint(GET, "lookup", ok(text()), after)
        val app = application { [lookup.server { raise(current) }] }
        val trace = app.record {
            val response = contextOf<HttpClient>()(Request(GET, ["lookup"]))
            assertEquals(Status.NotFound, response.status)
            assertEquals("""{"what":"private"}""", response.body.decodeToString())
        }
        assertEquals("invitation.missing", trace.server(lookup).single().reason)
    }

    @Test
    fun `only the declared class name or an explicit case label supplies the reason`() {
        val labels = after.reasons()
        assertEquals("invalid_input", labels(After.InvalidInput("private")).label)
        assertEquals("denied", labels(After.Unauthorized).label)
        val custom = Cases.After(
            absent = case(Status.NotFound, json(), reason = "missing"),
            invalidInput = case(Status.BadRequest, json()),
            unauthorized = case(Status.Unauthorized),
        )
        assertEquals("missing", custom.reasons()(After.Absent("private")).label)
        assertEquals("unauthorized", custom.reasons()(After.Unauthorized).label)
        assertEquals("unauthorized", Api.find.errors.reasons()(Unauthorized).label)
    }
}
