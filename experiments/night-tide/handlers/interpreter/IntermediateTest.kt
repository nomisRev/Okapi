package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

private typealias Action = suspend context(Raise<Status>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) () -> Status.NoContent
private typealias InputAction = suspend context(Raise<Status>, Raise<Declined>, Raise<Expired>, Raise<StaleRevision>) (Int) -> Status.NoContent

private suspend fun outcome(call: Action): String = attempt(
    { call().code.toString() }, { s: Status -> s.code.toString() },
    { d: Declined -> d.reason.name }, { _: Expired -> "expired" }, { s: StaleRevision -> "stale:${s.tag}" },
)

context(_: Raise<Status.Unauthorized>)
private fun buyer(principal: String, key: Int) {
    assertEquals("Ada", principal)
    if (key == -1) raise(Status.Unauthorized)
}

private suspend fun exercise(arity: Int, select: (Int) -> Unit, input: InputAction, noInput: Action,
                             secure: InputAction, secureNoInput: Action) {
    val expected = ["204", "404", "SoldOut", "expired", "stale:v-old", "429", "500", "503", "504"]
    for (key in 0..arity) {
        select(key)
        assertEquals(expected[key], outcome { input(key) }, "public input at $arity/$key")
        assertEquals(expected[key], outcome(noInput), "public no-input at $arity/$key")
        assertEquals(expected[key], outcome { secure(key) }, "secured input at $arity/$key")
        assertEquals(expected[key], outcome(secureNoInput), "secured no-input at $arity/$key")
    }
    select(-1)
    assertEquals("401", outcome { secure(-1) })
    assertEquals("401", outcome(secureNoInput))
}

class IntermediateTest {
    private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }

    @Test
    fun `four errors preserve payloads and auth with and without input`() = runBlocking {
        var key = 0
        val http = HttpClient(routes(
            IntermediateBookings.check4.server { input: Int -> fourResult(input) },
            IntermediateBookings.current4.server { fourResult(key) },
            IntermediateBookings.secure4.server(auth) { principal, input -> buyer(principal, input); fourResult(input) },
            IntermediateBookings.secureCurrent4.server(auth) { principal -> buyer(principal, key); fourResult(key) },
        ))
        val public = IntermediateBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        exercise(4, { key = it }, { public.check4(it) }, { public.current4() },
            { bound.secure4(it) }, { bound.secureCurrent4() })
    }

    @Test
    fun `five errors preserve payloads and auth with and without input`() = runBlocking {
        var key = 0
        val http = HttpClient(routes(
            IntermediateBookings.check5.server { input: Int -> fiveResult(input) },
            IntermediateBookings.current5.server { fiveResult(key) },
            IntermediateBookings.secure5.server(auth) { principal, input -> buyer(principal, input); fiveResult(input) },
            IntermediateBookings.secureCurrent5.server(auth) { principal -> buyer(principal, key); fiveResult(key) },
        ))
        val public = IntermediateBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        exercise(5, { key = it }, { public.check5(it) }, { public.current5() },
            { bound.secure5(it) }, { bound.secureCurrent5() })
    }

    @Test
    fun `six errors preserve payloads and auth with and without input`() = runBlocking {
        var key = 0
        val http = HttpClient(routes(
            IntermediateBookings.check6.server { input: Int -> sixResult(input) },
            IntermediateBookings.current6.server { sixResult(key) },
            IntermediateBookings.secure6.server(auth) { principal, input -> buyer(principal, input); sixResult(input) },
            IntermediateBookings.secureCurrent6.server(auth) { principal -> buyer(principal, key); sixResult(key) },
        ))
        val public = IntermediateBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        exercise(6, { key = it }, { public.check6(it) }, { public.current6() },
            { bound.secure6(it) }, { bound.secureCurrent6() })
    }

    @Test
    fun `seven errors preserve payloads and auth with and without input`() = runBlocking {
        var key = 0
        val http = HttpClient(routes(
            IntermediateBookings.check7.server { input: Int -> sevenResult(input) },
            IntermediateBookings.current7.server { sevenResult(key) },
            IntermediateBookings.secure7.server(auth) { principal, input -> buyer(principal, input); sevenResult(input) },
            IntermediateBookings.secureCurrent7.server(auth) { principal -> buyer(principal, key); sevenResult(key) },
        ))
        val public = IntermediateBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        exercise(7, { key = it }, { public.check7(it) }, { public.current7() },
            { bound.secure7(it) }, { bound.secureCurrent7() })
    }

    @Test
    fun `eight errors preserve payloads and auth with and without input`() = runBlocking {
        var key = 0
        val http = HttpClient(routes(
            IntermediateBookings.check8.server { input: Int -> eightResult(input) },
            IntermediateBookings.current8.server { eightResult(key) },
            IntermediateBookings.secure8.server(auth) { principal, input -> buyer(principal, input); eightResult(input) },
            IntermediateBookings.secureCurrent8.server(auth) { principal -> buyer(principal, key); eightResult(key) },
        ))
        val public = IntermediateBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        exercise(8, { key = it }, { public.check8(it) }, { public.current8() },
            { bound.secure8(it) }, { bound.secureCurrent8() })
    }
}
