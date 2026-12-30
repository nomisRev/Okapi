package http

import arrow.core.Tuple4
import arrow.core.Tuple5
import arrow.core.Tuple6
import arrow.core.Tuple7
import arrow.core.Tuple8
import arrow.core.Tuple9
import kotlinx.coroutines.test.runTest
import kotlin.test.*

private val unnamed = Endpoint.get { "health" }.returns(Status.NoContent)
private val healthCheck by unnamed

class EndpointPathTest {
    @Test
    fun `delegation names a copy and explicit IDs win at each step`() {
        assertNull(unnamed.documentation.id)
        assertEquals("healthCheck", healthCheck.documentation.id)
        val root = Endpoint.post("orders")
        val request = root.parameters { text() }
        val checked = request.errors(Status.Conflict)
        val create by root.id("add").parameters { text() }.returns(Status.Created)
        val submit by request.id("send").errors(Status.Conflict).returns(Status.Created)
        val retry by checked.id("again").returns(Status.Created)
        assertEquals("add", create.documentation.id)
        assertEquals("send", submit.documentation.id)
        assertEquals("again", retry.documentation.id)
        assertNull(checked.returns(Status.Created).documentation.id)
    }

    @Test
    fun `default inputs follow the captures in order from zero through nine`() {
        val zero = Path("root")
        val one = Path { "root" / int("a") }
        val two = one / Path.int("b")
        val three = two / Path.int("c")
        val four = three / Path.int("d")
        val five = four / Path.int("e")
        val six = five / Path.int("f")
        val seven = six / Path.int("g")
        val eight = seven / Path.int("h")
        val nine = eight / Path.int("i")

        fun <I> check(path: Captures<*, I>, input: I, target: String) {
            val read = Endpoint.get(path).returns(Status.NoContent)
            assertEquals(target, read.encode(input).target())
            assertEquals(Endpoint(Method.GET, path, case(Status.NoContent)).encode(input), read.encode(input))
        }
        check(zero, Unit, "/root")
        check(one, 1, "/root/1")
        check(two, 1 to 2, "/root/1/2")
        check(three, Triple(1, 2, 3), "/root/1/2/3")
        check(four, Tuple4(1, 2, 3, 4), "/root/1/2/3/4")
        check(five, Tuple5(1, 2, 3, 4, 5), "/root/1/2/3/4/5")
        check(six, Tuple6(1, 2, 3, 4, 5, 6), "/root/1/2/3/4/5/6")
        check(seven, Tuple7(1, 2, 3, 4, 5, 6, 7), "/root/1/2/3/4/5/6/7")
        check(eight, Tuple8(1, 2, 3, 4, 5, 6, 7, 8), "/root/1/2/3/4/5/6/7/8")
        check(nine, Tuple9(1, 2, 3, 4, 5, 6, 7, 8, 9), "/root/1/2/3/4/5/6/7/8/9")

        val submit = Endpoint.post(nine).parameters { a, b, c, d, e, f, g, h, i ->
            Parts.Tuple9(i, h, g, f, e, d, c, b, a)
        }.returns(Status.NoContent)
        assertEquals("/root/9/8/7/6/5/4/3/2/1", submit.encode(Tuple9(1, 2, 3, 4, 5, 6, 7, 8, 9)).target())
        val upload = Endpoint.post { "root" }.parameters { text() }.returns(Status.Created)
        assertEquals("/root", upload.encode("hello").target())
    }

    private data class Key(val value: Int)

    @Test
    fun `a reusable path keeps transformed captures and builds parameters once`() = runTest {
        var builds = 0
        val build: PathDSL.() -> Path2<String, Key> = {
            builds++
            "venues" / string("venue") / "holds" / int("key").transform(::Key, Key::value)
        }
        val path = Path(build)
        val read = Endpoint.get(path).returns(ok(text()))
        var parameters = 0
        val confirm = Endpoint.post(path).id("confirmHold").parameters { venue, key ->
            parameters++
            Parts.Triple(venue, key, text())
        }.returns(ok(text()))
        assertSame(read.path, confirm.path)
        assertEquals("confirmHold", confirm.documentation.id)
        val handler = routes(confirm.server { input -> "${input.first}/${input.second.value}/${input.third}" })
        val call = confirm.client(HttpClient(handler))
        assertEquals("/venues/main/holds/3", read.encode("main" to Key(3)).target())
        assertEquals("main/3/ticket", call(Triple("main", Key(3), "ticket")))
        assertEquals("hall/4/seat", call(Triple("hall", Key(4), "seat")))
        assertEquals(1, builds)
        assertEquals(1, parameters)
        assertEquals("/venues/main/holds/4", Endpoint.get(build).returns(case(Status.NoContent)).encode("main" to Key(4)).target())
        assertEquals(2, builds)
    }

    @Test
    fun `missing and repeated captures are rejected when the endpoint is completed`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.post { "users" / int("id") }.parameters { text() }.returns(case(Status.NoContent))
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get { "users" / int("id") }.parameters { id -> Parts.Pair(id, id) }.returns(case(Status.NoContent))
        }
    }
}
