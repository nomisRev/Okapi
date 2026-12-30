package http

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Like a transport: opening a streamed response holds a resource until EOF or cancellation. */
internal class ScopedNetwork(server: HttpHandler, suspended: Boolean = false) {
    var held = 0
    var closed = 0
    var opened = 0
    val handler: HttpHandler = { request ->
        val response = server(request)
        if (response.body == Content.Empty) response else {
            held++
            opened++
            var collected = false
            response.copy(body = Content(flow {
                check(!collected) { "A transport response is collected once." }
                collected = true
                try {
                    response.body.chunks().collect {
                        if (suspended) yield()
                        emit(it)
                    }
                } finally {
                    held--
                    closed++
                }
            }))
        }
    }
    val client = HttpClient(handler).with(scopedBearer) { "Ada" }
}

private suspend fun <T> allowed(block: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) () -> T): T =
    recover({ recover({ block() }) { _: Status.NotFound -> fail("Unexpected missing document") } }) {
        _: Status.Unauthorized -> fail("Unexpected authentication failure")
    }

// Coroutine stack-trace recovery may copy a JVM exception, retaining the original as its cause.
private fun assertOriginalException(expected: Throwable, actual: Throwable) {
    assertEquals(expected.message, actual.message)
    assertTrue(generateSequence(actual) { it.cause }.any { it === expected }, "The original exception must be preserved")
}

class ScopedResponseTest {
    @Test fun `streamed validation errors are recovered and collected while their resource is held`() = runTest {
        for (suspended in [false, true]) {
            val network = ScopedNetwork(scopedApplication, suspended)
            val seen = mutableListOf<ValidationProblem>()
            val valid = allowed {
                validateDocument(network.client, 2) { problem ->
                    assertEquals(1, network.held)
                    assertEquals(0, network.closed)
                    seen += problem
                    if (suspended) yield()
                    assertEquals(1, network.held)
                }
            }
            assertFalse(valid)
            assertEquals(["title", "date"], seen.map { it.field })
            assertEquals(1, network.opened)
            assertEquals(1, network.closed)
            assertEquals(0, network.held)
        }
    }

    @Test fun `authentication and missing documents remain independent outside the scoped recovery`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        suspend fun result(client: HttpClient, id: Int): String = recover({
            recover({ if (validateDocument(client, id) { fail("No validation problems expected") }) "accepted" else "invalid" }) {
                _: Status.NotFound -> "missing"
            }
        }) { _: Status.Unauthorized -> "unauthorized" }
        assertEquals("accepted", result(network.client, 1))
        assertEquals("missing", result(network.client, 0))
        assertEquals("unauthorized", result(HttpClient(network.handler).with(scopedBearer) { "wrong" }, 2))
        assertEquals(0, network.held)
    }

    @Test fun `decoding requires errors only where the response is decoded`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        // No Raise is needed here: the callback deliberately leaves the response unread.
        assertEquals("ignored", validate.exchange(network.client, 2) {
            assertEquals(1, network.held)
            "ignored"
        })
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `early collection releases the streamed error`() = runTest {
        val network = ScopedNetwork(scopedApplication, suspended = true)
        val first = allowed {
            validate.exchange(network.client, 2) { response ->
                recover({ response.decode(); val none: List<ValidationProblem> = []; none }) { problems: Flow<ValidationProblem> ->
                    assertEquals(1, network.held)
                    problems.take(1).toList()
                }
            }
        }
        assertEquals(["title"], first.map { it.field })
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `recovering outside the exchange closes the resource before collection`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        val failure = assertFailsWith<IllegalStateException> {
            allowed {
                recover({
                    validate.exchange(network.client, 2) { response -> response.decode() }
                }) { problems: Flow<ValidationProblem> ->
                    assertEquals(0, network.held)
                    assertEquals(1, network.closed)
                    problems.toList()
                    Status.NoContent
                }
            }
        }
        assertContains(failure.message.orEmpty(), "that block is over")
    }

    @Test fun `returning the recovered stream does not extend its lifetime`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        val escaped = allowed {
            validate.exchange(network.client, 2) { response ->
                recover({ response.decode(); emptyFlow<ValidationProblem>() }) { problems: Flow<ValidationProblem> -> problems }
            }
        }
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
        val failure = assertFailsWith<IllegalStateException> { escaped.toList() }
        assertContains(failure.message.orEmpty(), "that block is over")
    }

    @Test fun `keeping the typed response handle does not keep its body open`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        val escaped = validate.exchange(network.client, 2) { it }
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
        val failure = assertFailsWith<IllegalStateException> {
            allowed {
                recover({ escaped.decode(); Unit }) { problems: Flow<ValidationProblem> -> problems.collect {} }
            }
        }
        assertContains(failure.message.orEmpty(), "that block is over")
    }

    @Test fun `exceptions before decoding and during collection release the response unchanged`() = runTest {
        for (decode in [false, true]) {
            val network = ScopedNetwork(scopedApplication)
            val failure = IllegalArgumentException("consumer failed")
            val observed = assertFailsWith<IllegalArgumentException> {
                if (decode) allowed { validateDocument(network.client, 2) { throw failure } }
                else validate.exchange(network.client, 2) { throw failure }
            }
            assertOriginalException(failure, observed)
            assertEquals(0, network.held)
            assertEquals(1, network.closed)
        }
    }

    @Test fun `cancellation before decoding and during collection releases the response`() = runTest {
        for (decode in [false, true]) {
            val network = ScopedNetwork(scopedApplication, suspended = true)
            val entered = CompletableDeferred<Unit>()
            val waiting = launch {
                if (decode) allowed {
                    validateDocument(network.client, 2) { entered.complete(Unit); awaitCancellation() }
                } else validate.exchange(network.client, 2) { entered.complete(Unit); awaitCancellation() }
            }
            entered.await()
            assertEquals(1, network.held)
            waiting.cancelAndJoin()
            assertEquals(0, network.held)
            assertEquals(1, network.closed)
        }
    }

    @Test fun `an escaped active collector is stopped before the exchange returns`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        val ended = CompletableDeferred<Throwable?>()
        allowed {
            validate.exchange(network.client, 2) { response ->
                recover({ response.decode(); Unit }) { problems: Flow<ValidationProblem> ->
                    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        ended.complete(runCatching { problems.collect { awaitCancellation() } }.exceptionOrNull())
                    }
                    assertEquals(1, network.held)
                }
            }
        }
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
        assertContains(assertIs<IllegalStateException>(ended.await()).message.orEmpty(), "that block is over")
    }

    @Test fun `a child of the exchange can finish recovering before cleanup`() = runTest {
        val network = ScopedNetwork(scopedApplication)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val call = async {
            allowed {
                validate.exchange(network.client, 2) { response ->
                    recover({ response.decode(); Unit }) { problems: Flow<ValidationProblem> ->
                        CoroutineScope(currentCoroutineContext()).launch {
                            problems.collect {
                                entered.complete(Unit)
                                finish.await()
                                assertEquals(1, network.held)
                            }
                        }
                    }
                }
            }
        }
        entered.await()
        assertFalse(call.isCompleted)
        assertEquals(1, network.held)
        finish.complete(Unit)
        call.await()
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `authentication errors can themselves be streamed inside the response scope`() = runTest {
        val endpoint = Endpoint.secured(scopedBearer)
            .errors(case(Status.Unauthorized, json.lines<ValidationProblem>()))
            .get("auth").errors(Status.NotFound).returns(Status.NoContent)
        fun refused() = flow { emit(ValidationProblem("token", "Expired")) }
        val authentication = Authentication<String, String, Flow<ValidationProblem>>(scopedBearer, unauthenticated = { refused() }) { raise(refused()) }
        val network = ScopedNetwork(routes(endpoint.server(authentication) { _: String -> Status.NoContent }))
        val fields = endpoint.exchange(network.client) { response ->
            recover({
                recover({ response.decode(); val none: List<String> = []; none }) { _: Status.NotFound -> fail("Wrong error slot") }
            }) { problems: Flow<ValidationProblem> ->
                assertEquals(1, network.held)
                problems.map { assertEquals(1, network.held); it.field }.toList()
            }
        }
        assertEquals(["token"], fields)
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `streamed successes and errors use the same response scope`() = runTest {
        val endpoint = Endpoint.get("success").errors(Status.NotFound, Status.Conflict).returns(ok(json.lines<Int>()))
        val network = ScopedNetwork(routes(endpoint.server { flow { emit(1); yield(); emit(2) } }))
        val numbers = endpoint.exchange(network.client) { response ->
            recover({ recover({
                response.decode().map { assertEquals(1, network.held); it }.toList()
            }) { _: Status.NotFound -> fail("Not found") } }) { _: Status.Conflict -> fail("Conflict") }
        }
        assertEquals([1, 2], numbers)
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `a transport failure while reading the error stays an exception`() = runTest {
        val failure = IllegalStateException("connection lost")
        val network = ScopedNetwork(server = { Response(Status.UnprocessableContent,
            ["Content-Type" to "application/x-ndjson"], Content(flow { yield(); throw failure })) })
        val observed = assertFailsWith<IllegalStateException> {
            allowed { validateDocument(network.client, 2) {} }
        }
        assertOriginalException(failure, observed)
        assertEquals(0, network.held)
        assertEquals(1, network.closed)
    }

    @Test fun `no input and explicit Unit retain their distinct call shapes`() = runTest {
        val absent = Endpoint.get("absent").returns(Status.NoContent)
        val explicit = Endpoint.get("unit").parameters { fixed(Unit) }.returns(Status.NoContent)
        val client = HttpClient(routes(absent.server { Status.NoContent }, explicit.server { _: Unit -> Status.NoContent }))
            .with(scopedBearer) { error("A public call must not ask for a credential") }
        assertSame(Status.NoContent, absent.exchange(client) { response: ScopedResponse0<Status.NoContent> -> response.decode() })
        assertSame(Status.NoContent, explicit.exchange(client, Unit) { response -> response.decode() })
    }
    @Test fun `secured explicit Unit exchange retains the argument and every error context`() = runTest {
        val endpoint = Endpoint.secured(scopedBearer).errors(Status.Unauthorized).post("unit")
            .parameters { fixed(Unit) }.errors(Status.NotFound, Status.Conflict).returns(Status.NoContent)
        val client = HttpClient(routes(endpoint.server(scopedAuthentication) { principal, input: Unit ->
            assertEquals("Ada", principal)
            assertEquals(Unit, input)
            Status.NoContent
        })).with(scopedBearer) { "Ada" }
        val result = endpoint.exchange(client, Unit) {
            response: ScopedResponse3<Status.Unauthorized, Status.NotFound, Status.Conflict, Status.NoContent> ->
            recover({ recover({ recover({ response.decode() }) { _: Status.NotFound -> fail("Not found") } }) {
                _: Status.Conflict -> fail("Conflict")
            } }) { _: Status.Unauthorized -> fail("Unauthorized") }
        }
        assertSame(Status.NoContent, result)
    }

}
