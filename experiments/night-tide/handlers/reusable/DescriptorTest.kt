package tickets

import http.*
import kotlin.test.*

class DescriptorTest {
    @Test
    fun `extending a reusable prefix leaves the original unchanged and rejects duplicate statuses`() {
        val full = commonErrors.and(expiredBooking)
        assertEquals([404, 409], commonErrors.statuses.map { it.code })
        assertEquals([404, 409, 410], full.statuses.map { it.code })
        assertFailsWith<IllegalStateException> { full.and(case(Status.NotFound)) }
    }

    @Test
    fun `one and three error descriptions attach to public and secured requests`() {
        val single = errors(missingHold)
        val public = Endpoint.get("one").errors(single).returns(Status.NoContent)
        val secured = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get("one-secured").errors(single).returns(Status.NoContent)
        val full = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get("three-secured").errors(commonErrors.and(expiredBooking)).returns(Status.NoContent)
        assertEquals([404], public.errors.cases.map { it.status.code })
        assertEquals([404], secured.errors.cases.map { it.status.code })
        assertEquals([404, 409, 410], full.base.errors.cases.map { it.status.code })
    }
}
