package renewals

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import planned.HoldFailure
import planned.Rejected
import tickets.*

private val customers = Authentication(bearer, unauthenticated = { Unauthorized }) { it }

private val wrongOperation = Renewals.split.server(customers) { _, _ -> raise(Expired) } // reject
private val authInHandler = Renewals.split.server(customers) { _, _ -> raise(Unauthorized) } // reject
private val localOnLookup = Orders.lookup.server(customers) { _, _ -> raise(TooLate) } // reject
private val rawInWrapper = Renewals.wrapped.server(customers) { _, _ -> raise(Missing(0)) } // reject
private val rawInPlanned = Renewals.planned.server(customers) { _, _ -> raise(TooLate) } // reject
private val wrongPlanned = Renewals.planned.server(customers) { _, _ -> raise(Rejected(Expired)) } // reject

context(_: Raise<Shared>, _: Raise<Unauthorized>)
suspend fun noLocal(client: RenewalsClient) {
    client.split(2) // reject
}

context(_: Raise<TooLate>, _: Raise<Unauthorized>)
suspend fun noShared(client: RenewalsClient) {
    client.split(2) // reject
}

context(_: Raise<TooLate>, _: Raise<Shared>)
suspend fun noAccess(client: RenewalsClient) {
    client.split(2) // reject
}

context(_: Raise<RenewalFailure>, _: Raise<Unauthorized>)
suspend fun wrappedErrorsDoNotCoverShared(client: RenewalsClient) {
    client.split(2) // reject
}

context(_: Raise<HoldFailure<Expired>>, _: Raise<Unauthorized>)
suspend fun otherLocalError(client: RenewalsClient) {
    client.planned(2) // reject
}

class Downstream : Shared // reject

private val wrongSibling = Transfers.transfer.server(customers) { _, _ -> raise(TooLate) } // reject
