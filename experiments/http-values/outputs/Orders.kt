package tickets

import http.*

val shared = Cases.Shared(missing = missing, limited = limited)
val confirmation = Cases.ConfirmFailure(shared = shared, expired = case(Status.Conflict))
val cancellation = Cases.CancelFailure(shared = shared, alreadyUsed = case(Status.Conflict))

private val issued = ok(json<Ticket>())

object Orders : Group() {
    val lookup by authenticated.get { "orders" / int("key") }
        .errors(shared)
        .returns(issued)

    val confirm by authenticated.post { "orders" / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(confirmation)
        .returns(issued)

    val cancel by authenticated.post { "orders" / int("key") / "cancel" }
        .errors(cancellation)
        .returns(noContent())
}
