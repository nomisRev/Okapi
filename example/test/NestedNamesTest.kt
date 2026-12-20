package example

import http.Cases
import http.Header
import http.Parts
import http.Status
import http.case
import http.json
import kotlin.test.Test
import kotlin.test.assertEquals

/** A second sealed type whose subclass is also called `Created`: nested classes are named through their outer class. */
@Cases
sealed interface Signup {
    data class Created(val id: Int) : Signup

    data object Pending : Signup
}

class NestedNamesTest {
    @Test
    fun `two nested classes of one simple name do not clash`() {
        val signup = Cases.Signup(created = case(Status.Created, Parts.Signup.Created(id = Header.int("X-Id"))), pending = case(Status.Accepted))
        val saved = case(Status.Created, Parts.Saved.Created(user = json(), location = Header.string("Location")))
        assertEquals(listOf(Status.Created, Status.Accepted), signup.cases.map { it.status })
        assertEquals(listOf(Status.Created), saved.cases.map { it.status })
    }
}
