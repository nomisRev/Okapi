package tickets

import arrow.fx.coroutines.resource.context.install
import arrow.core.Either
import arrow.core.raise.either
import http.*
import http.app.Engine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import observation.serve
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import observation.*

class OfficeTest {
    private val prices = Origin("https://prices.example")
    private val buyers = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
        if (token.value != "demo") raise(Unauthorized)
        "Mira"
    }

    @Test
    fun `a typed rejection retains its span, price lookup and counter`() = runBlocking {
        val categories = mutableListOf<String>()
        val meter = object : Meter {
            override fun <A> increment(counter: Counter<A>, value: A) {
                if (counter === refused) categories += counter.category(value)!!.label
            }
        }
        val pricing = routes(Prices.quote.server { 2500 })
        val office = boxOffice(prices, buyers, 1, 2.minutes, Metrics(meter))
        val trace = office.record(upstream = upstreams(prices to { request ->
            assertNull(request.headers["Authorization"])
            pricing(request)
        })) {
            val http = httpClient
            val client = Office.client(http).with(OfficeToken("demo"))
            val result: Either<Unauthorized, Either<Refusal, Ticket>> = either {
                client.holds.reserve.attempt(Order(2))
            }
            assertEquals(Either.Right(Either.Left(Refusal.SoldOut)), result)
            assertEquals(1, client.updates { it.first().remaining })
            assertEquals(Status.Ok, http(Request(Method.GET, ["health", "ready"])).status)
        }
        val exchange = trace.server(Office.holds.reserve.operation).single()
        val attempt = trace.spans(reservation).single()
        assertTrue(attempt.raised(Refusal::class))
        assertEquals(Status.Conflict, exchange.status)
        assertEquals(exchange.id, attempt.parent)
        assertEquals(attempt.id, trace.client(Prices.quote).single().parent)
        assertEquals(RecordedTrace.Completion.Completed, trace.server(Office.updates).single().completion)
        assertEquals(listOf("SoldOut"), categories)
    }

    @Test
    fun `attempt never captures the credential failure`() = runBlocking {
        val office = boxOffice(prices, buyers, 1, 2.minutes)
        val trace = office.record {
            val client = Office.client(httpClient).with { OfficeToken("rejected") }
            val result: Either<Unauthorized, Either<Refusal, Ticket>> = either {
                client.holds.reserve.attempt(Order(1))
            }
            assertEquals(Either.Left(Unauthorized), result)
        }
        assertEquals(Status.Unauthorized, trace.server(Office.holds.reserve.operation).single().status)
        assertTrue(trace.client(Prices.quote).isEmpty())
        assertTrue(trace.spans(reservation).isEmpty())
    }

    @Test
    fun `a failed bind stops workers before releasing resources`() = runBlocking {
        val events = mutableListOf<String>()
        val app = serve {
            install({ Unit }) { _, _ -> events += "release inventory" }
            server.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    events += "stop worker"
                }
            }
            []
        }
        val failing = Engine<Unit>(client = {
            install({ HttpClient { error("no upstream") } }) { _, _ -> events += "close client" }
        }) { _, _ ->
            install({ Unit }) { _, _ -> events += "unbind" }
            error("failed bind")
        }
        val failure = assertFailsWith<IllegalStateException> { app.use(failing) { error("must not serve") } }
        assertEquals("failed bind", failure.message)
        assertEquals(listOf("unbind", "stop worker", "release inventory", "close client"), events)
    }
}
