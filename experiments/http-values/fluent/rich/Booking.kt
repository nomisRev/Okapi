package rich

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.*
import tickets.*

error object SignIn
error object Expired
typealias BookingError = SignIn | Expired

// The contract, client and HTTP transport were compiled by Kotlin 2.5.0.
suspend fun StaffClient.book(seats: Int): Ticket | BookingError =
    session<Ticket | BookingError>(onAccess = { SignIn }) { staff ->
        recover<Refusal, Ticket | BookingError>({
            val held = staff.lookup(7)
            staff.confirm(held.key to Order(seats))
        }) { problem ->
            when (problem) {
                Refusal.Expired -> Expired
            }
        }
    }

// The union itself can be the error parameter of Arrow Raise.
fun Raise<BookingError>.ticket(value: Ticket | BookingError): Ticket = when (value) {
    is Ticket -> value
    is SignIn -> raise(value)
    is Expired -> raise(value)
}

inline fun <T : NonError, E : RichError> result(block: Raise<E>.() -> T): T | E =
    recover<E, T | E>({ block() }) { it }

suspend fun StaffClient.roundTrip(seats: Int): Ticket | BookingError =
    result<Ticket, BookingError> { ticket(book(seats)) }

fun <T : NonError, E : RichError> withAccess(value: T | E): T | SignIn | E = value

suspend fun main() {
    val users = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
        if (token != "valid") raise(Unauthorized)
        token
    }
    val server = routes(
        Staff.lookup.server(users) { _, key -> Ticket(key) },
        Staff.confirm.server(users) { _, input ->
            if (input.second.seats < 1) raise(Refusal.Expired)
            Ticket(input.first)
        },
    )
    val allowed = Staff.client(HttpClient(server).with(bearer) { "valid" })
    val denied = Staff.client(HttpClient(server).with(bearer) { "expired" })
    check(allowed.book(1) == Ticket(7))
    check(allowed.book(0) is Expired)
    check(denied.book(1) is SignIn)
    check(allowed.roundTrip(1) == Ticket(7))
    check(allowed.roundTrip(0) is Expired)
    check(denied.roundTrip(1) is SignIn)
    check(allowed.book(1)|.key == 7)
    check(allowed.book(0)|.key is Expired)
    println("Rich errors and Raise round-trip all three HTTP outcomes")
}
