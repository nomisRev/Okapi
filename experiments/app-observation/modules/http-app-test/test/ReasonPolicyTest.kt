package observation

import http.*
import kotlin.test.*

class ReasonPolicyTest {
    @Test
    fun `a case label survives transforms and malformed handling without reading a payload`() {
        val output = case(Status.NotFound, text(), reason = "missing")
            .description("A public description")
            .transform<String, Int>({ it.length }, { error("must never encode") })
            .malformed { 0 }
        val optional = output.reasons("invitation.reason")
        val required = optional.failWhen { it == Status.NotFound }
        assertEquals("missing", optional(42).label)
        assertFalse(optional(42).isFailure)
        assertTrue(required(42).isFailure)
        assertEquals("missing", Counter("misses", dimension = required).category(42)?.label)
        val unnamed = case(Status(503), text()).reasons()
        assertEquals("503", unnamed("secret").label)
        assertTrue(unnamed("secret").isFailure)
    }
}
