package observation

import arrow.core.raise.recover
import http.*
import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class RouteTest {
    private val hello = Endpoint(GET, "hello" / Path.int("id"), ok(text()))

    @Test
    fun `one route through its endpoint with virtual time`() =
        runHttpTest(hello.server { id -> delay(1.hours); "hello $id" }) {
            assertEquals("hello 42", hello(42))
            assertEquals(Status.NotFound, contextOf<HttpClient>()(Request(GET, ["missing"])).status)
        }

    @Test
    fun `routes compose and child work completes with a no-op tracer`(): kotlinx.coroutines.test.TestResult {
        val other = Endpoint(GET, "other", ok(text()))
        val work = Span("work")
        var finished = false
        val first: Routes = context(Tracer.None, Meter.None) {
            [
                hello.server { id ->
                    work {
                        coroutineScope {
                            launch {
                                delay(1.hours)
                                finished = true
                            }
                        }
                        "$id"
                    }
                },
            ]
        }
        val second: Routes = [other.server { "other" }]
        return runHttpTest(first + second) {
            assertEquals("1", hello(1))
            assertTrue(finished)
            assertEquals("other", other())
        }
    }

    @Test
    fun `span descriptions preserve the result without evaluating projections when disabled`() = runHttpTest(
        context(Tracer.None) {
            val load = Span("load")
            val batch = Span("batch")
            val input = AttributeKey.long("id").from<Int> { error("unused input") }
            val output = AttributeKey.string("reply").from<String> { error("unused output") }
            val read = Span("read", attributes = input, result = output)
            val check = Span("check", error = ErrorClassifier.from<String, http.Status.Kind>("reason") { error("unused") })
            hello.server { id ->
                val source = load { currentSpanLink() }
                batch(links = [source], parent = SpanParent.Root) {
                    recover<String, String>({ check { raise("hello") } }) { greeting ->
                        read(id) { "$greeting $id" }
                    }
                }
            }
        },
    ) {
        assertEquals("hello 42", hello(42))
    }
}
