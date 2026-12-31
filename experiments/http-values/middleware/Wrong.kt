package tickets

import arrow.core.raise.Raise
import arrow.core.raise.either
import http.*

private val users = Authentication(bearer, unauthenticated = { Unauthorized }) { it }
private val hours: Check<String, Closed> = { raise(Closed) }
private val quotaCheck: Check<String, Limited> = { raise(Limited(5)) }
private val wrong: Check<String, Limited> = { raise(Closed) } // reject
private val auth: Check<String, Limited> = { raise(Unauthorized) } // reject
private val missing = Sales.lookup.server(users) { _, key -> Ticket(key) } // reject
private val unsupported = Sales.lookup.server(users.check(hours)) { _, key -> Ticket(key) } // reject
private val wrongHandler = Sales.confirm.server(users.check(hours, quotaCheck)) { _, _ -> raise(Limited(5)) } // reject
private val noError = Sales.lookup.server(users.check(quotaCheck)) { _, _ -> raise(Refusal.Expired) } // reject

context(_: Raise<Unauthorized>, _: Raise<Refusal>)
suspend fun missingPolicy(api: SalesClient) {
    api.confirm(7 to Order(2)) // reject
}

context(_: Raise<Unauthorized>, _: Raise<Limited>, _: Raise<Refusal>)
suspend fun missingHours(api: SalesClient) {
    api.confirm(7 to Order(2)) // reject
}

context(_: Raise<Unauthorized>, _: Raise<Admission>)
suspend fun missingLocal(api: SalesClient) {
    api.confirm(7 to Order(2)) // reject
}

context(_: Raise<BookingFailure>)
suspend fun missingAuth(api: SalesClient) {
    api.confirm(7 to Order(2)) // reject
    api.lookup(7) // reject
}

suspend fun inferred(api: SalesClient) {
    val result = either { api.confirm(7 to Order(2)) }
    val tooNarrow: arrow.core.Either<BookingFailure, Ticket> = result // reject
}
