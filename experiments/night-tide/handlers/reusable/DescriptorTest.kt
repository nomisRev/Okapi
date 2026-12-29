package tickets

import http.*
import kotlin.test.*

class DescriptorTest {
    @Test
    fun `comma and chained descriptions preserve the same codecs and order`() {
        val chained = errors(missingHold).errors(declinedHold).errors(expiredBooking)
        val comma = errors(missingHold, declinedHold, expiredBooking)
        val mixed = errors(missingHold).errors(declinedHold, expiredBooking)
        assertSame(chained.output, comma.output)
        assertSame(chained.previous.output, comma.previous.output)
        assertSame(chained.previous.previous.output, comma.previous.previous.output)
        assertEquals(chained.statuses, mixed.statuses)
        assertFailsWith<IllegalStateException> { errors(missingHold, declinedHold, missingHold) }
        assertFailsWith<IllegalStateException> { commonErrors.errors(expiredBooking, missingHold) }
    }

    @Test
    fun `extending a reusable prefix leaves the original unchanged and rejects duplicate statuses`() {
        val full = commonErrors.errors(expiredBooking)
        assertEquals([404, 409], commonErrors.statuses.map { it.code })
        assertEquals([404, 409, 410], full.statuses.map { it.code })
        assertFailsWith<IllegalStateException> { full.errors(case(Status.NotFound)) }
    }

    @Test
    fun `one and three error descriptions attach to public and secured requests`() {
        val single = errors(missingHold)
        val public = Endpoint.get("one").errors(single).returns(Status.NoContent)
        val secured = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get("one-secured").errors(single).returns(Status.NoContent)
        val full = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get("three-secured").errors(commonErrors.errors(expiredBooking)).returns(Status.NoContent)
        assertEquals([404], public.errors.cases.map { it.status.code })
        assertEquals([404], secured.errors.cases.map { it.status.code })
        assertEquals([404, 409, 410], full.base.errors.cases.map { it.status.code })
    }
}
