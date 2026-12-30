package http

import arrow.core.raise.context.raise
import arrow.core.raise.recover
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.*

class GivenExchangeTest {
    private val invalid = case(Status.UnprocessableContent, json.lines<ValidationProblem>())
    private fun problems() = flow {
        emit(ValidationProblem("title", "Required"))
        yield()
        emit(ValidationProblem("date", "Invalid"))
    }

    @Test fun `given exchanges preserve the field and collect independent errors while open`() = runTest {
        val endpoint = Endpoint.get { "given" / int("id") }.errors(Status.NotFound, invalid)
            .returns(Status.NoContent).given(Header.int("Version"))
        val network = ScopedNetwork(routes(endpoint.server { version, id ->
            assertEquals(7, version)
            if (id == 0) raise(Status.NotFound)
            if (id == 2) raise(problems())
            Status.NoContent
        }), suspended = true)
        var supplied = 0
        suspend fun call(id: Int): List<String> = endpoint.exchange(network.client, id, given = { supplied++; 7 }) {
            response: ScopedResponse2<Status.NotFound, Flow<ValidationProblem>, Status.NoContent> ->
            recover({ recover({ response.decode(); ["ok"] }) { _: Status.NotFound -> ["missing"] } }) {
                failures: Flow<ValidationProblem> -> failures.map {
                    assertEquals(1, network.held)
                    yield()
                    assertEquals(1, network.held)
                    it.field
                }.toList()
            }
        }
        assertEquals(["ok"], call(1))
        assertEquals(["missing"], call(0))
        assertEquals(["title", "date"], call(2))
        assertEquals(3, supplied)
        assertEquals(1, network.closed)
        assertEquals(0, network.held)
    }

    @Test fun `given absent input and explicit Unit keep different argument lists`() = runTest {
        val absent = Endpoint.get(Path("absent")).errors(Status.NotFound, Status.Conflict)
            .returns(Status.NoContent).given(Header.string("Tenant"))
        val explicit = Endpoint.get(Path("unit")).parameters { fixed(Unit) }.errors(Status.NotFound, Status.Conflict)
            .returns(Status.NoContent).given(Header.string("Tenant"))
        val client = HttpClient(routes(
            absent.server { tenant -> assertEquals("Ada", tenant); Status.NoContent },
            explicit.server { tenant, input: Unit -> assertEquals("Ada", tenant); assertEquals(Unit, input); Status.NoContent },
        ))
        suspend fun decode(response: ScopedResponse2<Status.NotFound, Status.Conflict, Status.NoContent>): Status.NoContent =
            recover({ recover({ response.decode() }) { _: Status.NotFound -> fail("Not found") } }) { _: Status.Conflict -> fail("Conflict") }
        assertSame(Status.NoContent, absent.exchange(client, given = { "Ada" }) { decode(it) })
        assertSame(Status.NoContent, explicit.exchange(client, Unit, given = { "Ada" }) { decode(it) })
    }

    @Test fun `a failing given supplier opens no exchange`() = runTest {
        val endpoint = Endpoint.get("given").returns(Status.NoContent).given(Header.int("Version"))
        var sent = false
        val client = HttpClient { sent = true; Response(Status.NoContent) }
        val failure = assertFailsWith<IllegalArgumentException> {
            endpoint.exchange(client, given = { throw IllegalArgumentException("supplier") }) { fail("Not sent") }
        }
        assertEquals("supplier", failure.message)
        assertFalse(sent)
    }

    @Test fun `given unread and cancelled streamed errors release their resource`() = runTest {
        val endpoint = Endpoint.get("given").errors(Status.NotFound, invalid).returns(Status.NoContent).given(Header.int("Version"))
        for (read in [false, true]) {
            val network = ScopedNetwork(routes(endpoint.server { version -> assertEquals(7, version); raise(problems()) }))
            var supplied = 0
            val entered = CompletableDeferred<Unit>()
            val waiting = launch {
                endpoint.exchange(network.client, given = { supplied++; 7 }) { response ->
                    if (!read) { entered.complete(Unit); awaitCancellation() }
                    recover({ recover({ response.decode() }) { _: Status.NotFound -> fail("Wrong slot") } }) {
                        failures: Flow<ValidationProblem> -> failures.collect { entered.complete(Unit); awaitCancellation() }; Status.NoContent
                    }
                }
            }
            entered.await()
            assertEquals(1, network.held)
            waiting.cancelAndJoin()
            assertEquals(1, supplied)
            assertEquals(0, network.held)
            assertEquals(1, network.closed)
        }
    }

    @Test fun `a given response handle cannot keep a live error body open`() = runTest {
        val endpoint = Endpoint.get("given").errors(Status.NotFound, invalid).returns(Status.NoContent).given(Header.int("Version"))
        val network = ScopedNetwork(routes(endpoint.server { _ -> raise(problems()) }))
        val escaped = endpoint.exchange(network.client, given = { 7 }) { it }
        assertEquals(0, network.held)
        val failure = assertFailsWith<IllegalStateException> {
            recover({ recover({ escaped.decode() }) { _: Status.NotFound -> fail("Wrong slot") } }) {
                failures: Flow<ValidationProblem> -> failures.collect {}; Status.NoContent
            }
        }
        assertContains(failure.message.orEmpty(), "that block is over")
        assertEquals(1, network.closed)
    }

    @Test fun `clients with streamed errors point to the exchange that can recover them`() = runTest {
        val endpoint = Endpoint.get("given").errors(Status.NotFound, invalid).returns(Status.NoContent).given(Header.int("Version"))
        val network = ScopedNetwork(routes(endpoint.server { _ -> raise(problems()) }))
        val ordinary = assertFailsWith<IllegalStateException> { endpoint.client(network.client) { 7 } }
        val streaming = assertFailsWith<IllegalStateException> {
            recover({ recover({ endpoint.streaming(network.client) { 7 }.call { it } }) { _: Status.NotFound -> Status.NoContent } }) {
                _: Flow<ValidationProblem> -> Status.NoContent
            }
        }
        assertContains(ordinary.message.orEmpty(), "exchange(http")
        assertContains(streaming.message.orEmpty(), "exchange(http")
        assertEquals(0, network.opened)
    }
}
