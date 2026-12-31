package tickets

import arrow.core.raise.Raise
import arrow.core.raise.either
import http.*

context(_: Raise<Unauthorized>)
suspend fun onlyAccess(client: StaffClient<Unauthorized>) {
    client.confirm(7 to Order(1)) // reject
}

context(_: Raise<Refusal>)
suspend fun onlyLocal(client: StaffClient<Unauthorized>) {
    client.confirm(7 to Order(1)) // reject
    client.lookup(7) // reject
}

context(_: Raise<BookingFailure>)
suspend fun unmapped(client: StaffClient<Unauthorized>) {
    client.confirm(7 to Order(1)) // reject
}

suspend fun noContext(client: StaffClient<Unauthorized>) {
    client.confirm(7 to Order(1)) // reject
    client.lookup(7) // reject
    val inferred = either { client.confirm(7 to Order(1)) }
    val tooNarrow: arrow.core.Either<BookingFailure, Ticket> = inferred // reject
}

val users = Authentication(bearer, unauthenticated = { Unauthorized }) { it }
val wrongFailure = Staff.confirm.server(users) { _, _ -> raise(Unauthorized) } // reject
val noFailure = Staff.lookup.server(users) { _, _ -> raise(Refusal.Expired) } // reject
val noAccess = Staff.lookup.server(users) { _, _ -> raise(Unauthorized) } // reject
val other = Authentication(bearer, unauthenticated = { Refusal.Expired }) { it }
val wrongAuth = Staff.confirm.server(other) { _, _ -> Ticket(7) } // reject

context(_: Raise<Refusal>)
suspend fun missingMappedAccess(client: StaffClient<SignInRequired>) {
    client.confirm(7 to Order(1)) // reject
}

context(_: Raise<BookingFailure>)
suspend fun wrongOrder(client: StaffClient<SignInRequired>) {
    client.confirm(Order(1) to 7) // reject
}
