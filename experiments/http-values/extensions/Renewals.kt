package renewals

import arrow.core.left
import arrow.core.right
import http.*
import planned.common
import planned.including
import tickets.*

@Cases sealed interface RenewalFailure
data class Lookup(val reason: Shared) : RenewalFailure
data object TooLate : RenewalFailure
data object Locked

val tooLate = case(Status.Conflict).transform({ TooLate }, {})
val renewal: Output<RenewalFailure> =
    output(shared.transform(::Lookup, Lookup::reason), tooLate) { error ->
        when (error) {
            is Lookup -> error.left()
            TooLate -> TooLate.right()
        }
    }

private val issued = ok(json<Ticket>())

object Renewals : Group() {
    val split by authenticated.post { "split" / int("key") }
        .errors(shared, tooLate)
        .returns(issued)

    val wrapped by authenticated.post { "wrapped" / int("key") }
        .errors(renewal)
        .returns(issued)

    val planned by authenticated.post { "planned" / int("key") }
        .errors(common.including(tooLate))
        .returns(issued)
}


// A second independent operation using the same shared output and its own 409.
object Transfers : Group() {
    val transfer by authenticated.post { "transfer" / int("key") }
        .errors(shared, case(Status.Conflict).transform({ Locked }, {}))
        .returns(issued)
}
