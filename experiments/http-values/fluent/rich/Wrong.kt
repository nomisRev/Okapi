package rich

import tickets.Ticket

fun <A : RichError, E : RichError> two(error: E): Ticket | A | E = error // reject
fun <T : Any, E : RichError> unconstrained(value: T): T | E = value // reject
fun incomplete(value: Ticket | BookingError): Ticket = when (value) { // reject
    is Ticket -> value
    is Expired -> Ticket(0)
}
