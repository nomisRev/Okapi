package tickets

import arrow.core.Either
import arrow.core.raise.either
import http.*
import http.openapi.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class DslTest {
    @Test
    fun `generated clients keep the instance and its typed refusals`() = runTest {
        val other = Holds("v2/reservations")
        val server = routes(
            Office.holds.confirm.server { [key, order] ->
                if (order.seats < 1) raise(Refusal.Expired)
                Ticket(key)
            },
            other.lookup.server { key -> Ticket(key + 1) },
            Office.available.server { 42 },
        )
        val http = HttpClient(server)
        val office = Office.client(http)
        val confirm = office.holds.confirm
        val success = either { confirm(7 to Order(2)) }
        val refusal = either { confirm(7 to Order(0)) }
        assertEquals(Either.Right(Ticket(7)), success)
        assertEquals(Either.Left(Refusal.Expired), refusal)
        assertEquals(Ticket(8), other.client(http).lookup(7))
        assertEquals(42, office.available())
    }

    @Test
    fun `property names reach OpenAPI`() {
        assertNull(unnamed.documentation.id)
        assertEquals("index", index.documentation.id)
        assertEquals("ping", health.documentation.id)
        assertSame(Office.holds.confirm, Office.operations.first())
        val document = openApi(ApiInfo("Office", "1"), Office.operations + index + health)
        val paths = document.getValue("paths").jsonObject
        fun id(path: String, verb: String) = paths.getValue(path).jsonObject.getValue(verb).jsonObject.getValue("operationId").jsonPrimitive.content
        assertEquals("confirm", id("/v1/holds/{key}/confirm", "post"))
        assertEquals("index", id("/", "get"))
        assertEquals("ping", id("/health", "get"))
    }

    @Test
    fun `a reusable path keeps its parameters`() {
        val path = Path { "v1" / string("venue") / int("key") }
        val typed: Path<Pair<String, Int>> = path
        val lookup = Endpoint.get(typed).returns(ok(text()))
        assertEquals("/v1/main/3", lookup.encode("main" to 3).target())
        val update = Endpoint.post(path)
            .parameters { venue, key -> Parts.Triple(venue, key, text()) }
            .returns(noContent())
        assertEquals("/v1/main/3", update.encode(Triple("main", 3, "new")).target())
    }

    @Test
    fun `a built path is shared and a stored builder runs per declaration`() {
        var calls = 0
        val build: PathDSL.() -> Path1<Int> = {
            calls++
            "holds" / int("key")
        }
        val path = Path(build)
        val read = Endpoint.get(path).returns(ok(text()))
        val edit = Endpoint.post(path).parameters { key -> Parts.Pair(key, text()) }.returns(noContent())
        assertSame(read.path, edit.path)
        assertEquals(1, calls)

        val another = Endpoint.get(build).returns(ok(text()))
        val last = Endpoint.post(build).returns(noContent())
        assertEquals(3, calls)
        repeat(5) {
            assertEquals("/holds/$it", another.encode(it).target())
            assertEquals("/holds/$it", last.encode(it).target())
        }
        assertEquals(3, calls)
    }

    @Test
    fun `zero and nine captures both support custom inputs`() {
        val create = Endpoint.post { "holds" }.parameters { json<Order>() }.returns(ok(json<Ticket>()))
        assertEquals("/holds", create.encode(Order(2)).target())
        val nine = Path {
            "a" / int("a") / int("b") / int("c") / int("d") / int("e") /
                int("f") / int("g") / int("h") / int("i")
        }
        val read = Endpoint.get(nine).returns(ok(text()))
        val post = Endpoint.post(nine).parameters { a, b, c, d, e, f, g, h, i ->
            Parts.Tuple9(a, b, c, d, e, f, g, h, i)
        }.returns(noContent())
        val input = arrow.core.Tuple9(1, 2, 3, 4, 5, 6, 7, 8, 9)
        assertEquals("/a/1/2/3/4/5/6/7/8/9", read.encode(input).target())
        assertEquals(read.encode(input).target(), post.encode(input).target())
    }

    @Test
    fun `duplicate names are diagnosed when writing the document`() {
        val other = Holds("v2/reservations")
        val error = assertFailsWith<IllegalArgumentException> {
            openApi(ApiInfo("Office", "1"), Office.operations + other.operations)
        }
        assertContains(error.message.orEmpty(), "Duplicate OpenAPI operationId 'confirm'")
    }

    @Test
    fun `a missing capture fails when the endpoint is built`() {
        val error = assertFailsWith<IllegalStateException> {
            Endpoint.post { "holds" / int("key") }.parameters { _ -> text() }.returns(noContent())
        }
        assertContains(error.message.orEmpty(), "does not use it")
    }
}
