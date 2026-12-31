package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

private data object Released

class SuccessTest {
    @Test
    fun `a fixed empty success discards the last expression while a typed success requires a value`() = runBlocking {
        val fixed: Endpoint<Unit, Nothing, Unit> = Endpoint.post("fixed").returns(Status.NoContent)
        val released = case(Status.NoContent).transform({ Released }, {})
        val typed: Endpoint<Unit, Nothing, Released> = Endpoint.post("typed").returns(released)
        val handler = routes(
            fixed.server { Status.Conflict }, // Kotlin coerces the result to Unit.
            typed.server { Released },
        )
        assertEquals(Status.NoContent, handler(fixed.encode(Unit)).status)
        assertEquals(Status.NoContent, handler(typed.encode(Unit)).status)
    }
}
