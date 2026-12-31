package tickets

import arrow.core.raise.Raise
import http.*

private val customers = Authentication(bearer, unauthenticated = { Unauthorized }) { it }
private val lookupCannotExpire = Orders.lookup.server(customers) { _, _ -> raise(Expired) } // reject
private val cancelCannotExpire = Orders.cancel.server(customers) { _, _ -> raise(Expired) } // reject
private val confirmCannotCancel = Orders.confirm.server(customers) { _, _ -> raise(AlreadyUsed) } // reject
private val businessCannotAuthenticate = Orders.confirm.server(customers) { _, _ -> raise(Unauthorized) } // reject
private val missingShared = Cases.ConfirmFailure(expired = case(Status.Conflict)) // reject
private val incomplete = Cases.ConfirmFailure(shared = missing, expired = case(Status.Conflict)) // reject
private val wrongBranch = Cases.ConfirmFailure(shared = cancellation, expired = case(Status.Conflict)) // reject
private val wrongPayload = Cases.Shared(missing = limited, limited = limited) // reject
private val wrongStatusOnly = Cases.CancelFailure(shared, case(Status.Conflict, text())) // reject
private val widened: Output<ConfirmFailure> = shared // reject

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun tooNarrow(api: OrdersClient) {
    api.confirm(7 to Order(2)) // reject
    api.cancel(7) // reject
}

context(_: Raise<Unauthorized>, _: Raise<CancelFailure>)
suspend fun wrongSibling(api: OrdersClient) {
    api.confirm(7 to Order(2)) // reject
}

context(_: Raise<ConfirmFailure>)
suspend fun noAuth(api: OrdersClient) {
    api.lookup(7) // reject
}

context(_: Raise<Unauthorized>, confirm: Raise<ConfirmFailure>, _: Raise<CancelFailure>)
suspend fun ambiguous(api: OrdersClient): Ticket {
    api.lookup(3) // reject
    return context(confirm) { api.lookup(3) }
}
