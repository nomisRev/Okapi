package example.bound

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class BoundClientTest {
    private val authentication = Authentication(officeSecurity, unauthenticated = { Status.Unauthorized }) { token: String ->
        if (token == "denied") raise(Status.Unauthorized)
        token
    }
    private fun application(problems: Flow<Int> = flow { emit(10); yield(); emit(20) }) = routes(
        Office.health.server { Status.NoContent },
        Office.explicitUnit.server { input: Unit -> assertEquals(Unit, input); Status.NoContent },
        Office.account.server(authentication) { principal -> principal },
        Office.holds.release.server(authentication) { _, id ->
            if (id == 0) raise(Status.NotFound)
            if (id == 1) raise(Status.Conflict)
            Status.NoContent
        },
        Office.validate.server(authentication) { _, id ->
            if (id == 0) raise(Status.NotFound)
            if (id == 2) raise(problems)
            Status.NoContent
        },
        Office.versioned.server { version, id ->
            assertEquals(7, version)
            if (id == 0) raise(Status.NotFound)
            if (id == 2) raise(problems)
            Status.NoContent
        },
        Office.unitVersion.server { version, input: Unit -> assertEquals(7, version); assertEquals(Unit, input); Status.NoContent },
        Office.events.server { problems },
    )

    private suspend fun <A> allowed(block: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) () -> A): A =
        recover({ val auth = this; recover({ block(auth, this) }) { _: Status.NotFound -> fail("Missing") } }) {
            _: Status.Unauthorized -> fail("Unauthorized")
        }

    @Test fun `binding is lazy and credential renewal stays isolated between buyers`() = runTest {
        var asked = 0
        var token = "Ada"
        val requests = mutableListOf<Request>()
        val server = application()
        val transport = HttpClient { request -> requests += request; server(request) }
        val office = Office.client(transport)
        val ada = office.with { asked++; token }
        val bob = office.with("Bob")
        assertEquals(0, asked)
        assertEquals([], requests)
        office.health()
        ada.health()
        ada.explicitUnit(Unit)
        assertEquals(0, asked)
        assertTrue(requests.all { it.headers["Authorization"] == null })
        allowed {
            assertEquals("Ada", ada.account())
            token = "Renewed"
            assertEquals("Bob", bob.account())
            assertEquals("Renewed", ada.account.exchange { it.decode() })
        }
        assertEquals(2, asked)
    }

    @Test fun `nested protected calls preserve authentication and every business error`() = runTest {
        val office = Office.client(HttpClient(application()))
        suspend fun call(token: String, id: Int, scoped: Boolean): Int = recover({ recover({ recover({
            val client = office.with(token)
            (if (scoped) client.holds.release.exchange(id) { it.decode() } else client.holds.release(id)).code
        }) { error: Status.Conflict -> error.code } }) { error: Status.NotFound -> error.code } }) {
            error: Status.Unauthorized -> error.code
        }
        for (scoped in [false, true]) {
            assertEquals(204, call("Ada", 2, scoped))
            assertEquals(404, call("Ada", 0, scoped))
            assertEquals(409, call("Ada", 1, scoped))
            assertEquals(401, call("denied", 2, scoped))
        }
    }

    @Test fun `scoped errors are consumed incrementally and cleanup precedes return`() = runTest {
        var closed = false
        val finish = CompletableDeferred<Unit>()
        val problems = flow {
            try { emit(10); yield(); emit(20); finish.await(); emit(30) }
            finally { closed = true }
        }
        val buyer = Office.client(HttpClient(application(problems))).with("Ada")
        val collected = allowed {
            buyer.validate.exchange(2) { response ->
                recover({ response.decode(); emptyList<Int>() }) { errors: Flow<Int> ->
                    assertFalse(closed)
                    errors.take(2).toList().also { assertFalse(finish.isCompleted) }
                }
            }
        }
        assertEquals([10, 20], collected)
        assertTrue(closed)
    }

    @Test fun `given fields retain their supplier and explicit Unit argument`() = runTest {
        val office = Office.client(HttpClient(application()))
        var supplied = 0
        val result = allowed {
            office.versioned.exchange(2, given = { supplied++; 7 }) { response ->
                recover({ response.decode(); emptyList<Int>() }) { errors: Flow<Int> -> errors.toList() }
            }
        }
        assertEquals([10, 20], result)
        assertEquals(1, supplied)
        assertSame(Status.NoContent, office.unitVersion(Unit, given = { supplied++; 7 }))
        assertSame(Status.NoContent, office.unitVersion.exchange(Unit, given = { supplied++; 7 }) { it.decode() })
        assertEquals(3, supplied)
        assertEquals("versioned", Office.versioned.documentation.id)
        assertTrue(Office.versioned in Office.operations)
    }

    @Test fun `escaping a scoped stream cannot prolong its response`() = runTest {
        val buyer = Office.client(HttpClient(application())).with("Ada")
        val escaped = allowed {
            buyer.validate.exchange(2) { response -> recover({ response.decode(); emptyFlow<Int>() }) { errors: Flow<Int> -> errors } }
        }
        assertContains(assertFailsWith<IllegalStateException> { escaped.toList() }.message.orEmpty(), "that block is over")
    }

    @Test fun `cancellation while recovering a generated exchange releases the stream`() = runTest {
        val closed = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val buyer = Office.client(HttpClient(application(flow {
            try { emit(10); awaitCancellation() } finally { closed.complete(Unit) }
        }))).with("Ada")
        val running = launch {
            allowed {
                buyer.validate.exchange(2) { response ->
                    recover({ response.decode() }) { errors: Flow<Int> ->
                        errors.collect { entered.complete(Unit); awaitCancellation() }
                        Status.NoContent
                    }
                }
            }
        }
        entered.await()
        running.cancelAndJoin()
        assertTrue(closed.isCompleted)
    }

    @Test fun `streamed successes offer callback calls and scoped decoding`() = runTest {
        val office = Office.client(HttpClient(application()))
        assertEquals([10, 20], office.events { it.toList() })
        assertEquals([10, 20], office.events.exchange { it.decode().toList() })
    }

    @Test fun `same credential types cannot silently bind different security declarations`() = runTest {
        var sent = 0
        var asked = 0
        val failure = assertFailsWith<IllegalArgumentException> {
            IndependentSchemes().client(HttpClient { sent++; Response(Status.NoContent) }).with { asked++; "Ada" }
        }
        assertContains(failure.message.orEmpty(), "one shared security declaration")
        assertEquals(0, sent)
        assertEquals(0, asked)
    }

    @Test fun `ordinary calls with streamed errors fail only when invoked and before sending`() = runTest {
        var sent = 0
        val office = Office.client(HttpClient { sent++; Response(Status.NoContent) })
        val buyer = office.with("Ada")
        val failure = assertFailsWith<IllegalStateException> {
            allowed { recover({ buyer.validate(2) }) { _: Flow<Int> -> Status.NoContent } }
        }
        assertContains(failure.message.orEmpty(), "exchange(http")
        assertEquals(0, sent)
    }
}
