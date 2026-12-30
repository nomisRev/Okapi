package http

import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object CustomSuccess : Status(299)

@OptIn(CustomStatusCode::class)
private object CustomMissing : Status(404)

class StatusTest {
    @Test
    fun `numeric lookup returns canonical values for every valid code`() {
        for (code in 100..599) {
            val status = Status(code)
            assertEquals(code, status.code)
            assertSame(status, Status(code))
            assertEquals(code.toString(), status.toString())
            assertEquals(code, status.hashCode())
        }
        assertSame(Status.NoContent, Status(204))
        assertSame(Status.NotFound, Status(404))
        assertEquals("Not Found", Status.NotFound.reason)
        assertNull(Status(299).reason)
    }

    @Test
    fun `custom status identity is separate from numeric equality`() {
        assertEquals<Status>(Status(299), CustomSuccess)
        assertEquals<Status>(Status.NotFound, CustomMissing)
        assertEquals(Status.NotFound.hashCode(), CustomMissing.hashCode())
        assertNotSame<Status>(Status(299), CustomSuccess)
        assertSame(Status.NotFound, Status(CustomMissing.code))
        val statuses: Set<Status> = [CustomMissing, Status.NotFound]
        assertEquals(1, statuses.size)
        assertEquals(Status.Kind.Successful, CustomSuccess.kind)
        assertEquals(Status.Kind.ClientError, CustomMissing.kind)
        assertFalse(CustomSuccess.bodiless)
        assertTrue(Status.NoContent.bodiless)
        assertTrue(Status.NotModified.bodiless)
        assertTrue(Status.Continue.bodiless)
    }

    @Test
    fun `numeric and custom statuses validate the same range`() {
        @OptIn(CustomStatusCode::class)
        class Custom(code: Int) : Status(code)
        for (code in [99, 600, Int.MIN_VALUE, Int.MAX_VALUE]) {
            assertFalse(Status.valid(code))
            assertFailsWith<IllegalArgumentException> { Status(code) }
            assertFailsWith<IllegalArgumentException> { Custom(code) }
        }
    }
}
