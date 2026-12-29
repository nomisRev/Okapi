package tickets

import arrow.core.raise.context.raise
import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class DomainTest {
    @Test
    fun `generated clients decode a fixed success and both kinds of domain errors`() = runBlocking {
        val handler = routes(Bookings.release.server { key ->
            when (key) {
                1 -> raise(BookingError.UnknownHold)
                2 -> raise(BookingError.Rejected(3))
                else -> Released
            }
        })
        val client = Bookings.client(HttpClient(handler))
        suspend fun release(key: Int) = attempt(
            { client.release(key) },
            { error: BookingError -> error },
        )
        assertSame(Released, release(0))
        assertSame(BookingError.UnknownHold, release(1))
        assertEquals(BookingError.Rejected(3), release(2))
        assertEquals(Status.NoContent, handler(Bookings.release.encode(0)).status)
        assertEquals(Status.NotFound, handler(Bookings.release.encode(1)).status)
    }

    @Test
    fun `OpenAPI preserves descriptions for generated and explicit fixed values and the JSON schema`() {
        val paths = openApi(ApiInfo("Bookings", "1"), Bookings.operations).getValue("paths").jsonObject
        val responses = paths.getValue("/release/{key}").jsonObject.getValue("post").jsonObject
            .getValue("responses").jsonObject
        fun response(code: Int) = responses.getValue(code.toString()).jsonObject
        assertEquals("Unknown hold", response(404).getValue("description").jsonPrimitive.content)
        assertEquals("Released", response(204).getValue("description").jsonPrimitive.content)
        assertFalse("content" in response(404))
        assertFalse("content" in response(204))
        assertTrue("application/json" in response(409).getValue("content").jsonObject)
    }

    @Test
    fun `a different enum value is refused at write time`() = runBlocking<Unit> {
        val sold = case(Status.Conflict, fixed(Refusal.SoldOut))
        val endpoint = Endpoint.get("sold").errors(sold).returns(Status.NoContent)
        val route = routes(endpoint.server { raise(Refusal.InvalidQuantity) })
        val failure = assertFailsWith<IllegalArgumentException> { route(endpoint.encode(Unit)) }
        assertContains(failure.message.orEmpty(), "fixed response")
    }

    @Test
    fun `a fixed part can map an unnamed status while a header carries real data`() = runBlocking {
        val unnamed = Endpoint.post("unnamed").returns(case(Status(299), fixed(Released)))
        val etag = case(Status.NoContent, Header.string("ETag")).transform(::Tag, Tag::value)
        val tagged = Endpoint.post("tagged").returns(etag)
        val http = HttpClient(routes(unnamed.server { Released }, tagged.server { Tag("\"v1\"") }))
        assertSame(Released, unnamed.client(http)())
        assertEquals(Tag("\"v1\""), tagged.client(http)())
    }
}

private data class Tag(val value: String)
