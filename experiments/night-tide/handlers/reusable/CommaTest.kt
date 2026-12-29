package tickets

import http.*
import kotlin.test.*

class CommaTest {
    @Test
    fun `comma and chain mixtures preserve public and secured response contracts`() {
        val public = Endpoint.get("public").errors(missingHold)
            .errors(declinedHold, expiredBooking).returns(Status.NoContent)
        val auth = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val secured = auth.get("secured").errors(missingHold)
            .errors(declinedHold, expiredBooking).returns(Status.NoContent)
        val together = auth.get("together").errors(missingHold, declinedHold, expiredBooking)
            .returns(Status.NoContent)
        val prefix = auth.get("prefix").errors(missingHold, declinedHold)
            .errors(expiredBooking).returns(Status.NoContent)
        val publicPrefix = Endpoint.get("public-prefix").errors(missingHold, declinedHold)
            .errors(expiredBooking).returns(Status.NoContent)
        for (output in [public.base.errors, secured.base.errors, together.base.errors,
            prefix.base.errors, publicPrefix.base.errors]) {
            assertEquals([404, 409, 410], output.cases.map { it.status.code })
            assertEquals(["Unknown hold", "Declined hold", "Expired hold"], output.cases.map { it.description })
            assertTrue(output.handlesMalformed)
        }
        assertEquals([401], secured.base.accessErrors.cases.map { it.status.code })
    }

    @Test
    fun `comma additions reject collisions with earlier errors authentication and success`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.get("earlier").errors(missingHold).errors(declinedHold, missingHold)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get("nonadjacent").errors(missingHold).errors(declinedHold)
                .errors(expiredBooking, missingHold)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(Status.NotFound).get("auth")
                .errors(missingHold, declinedHold).returns(Status.NoContent)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get("success").errors(missingHold, declinedHold).returns(Status.NotFound)
        }
    }
}
