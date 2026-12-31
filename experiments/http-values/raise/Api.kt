package tickets

import http.*
import kotlinx.serialization.Serializable

@Serializable
data class Order(val seats: Int)

@Serializable
data class Ticket(val key: Int)

sealed interface BookingFailure
data object SignInRequired : BookingFailure

@Serializable
enum class Refusal : BookingFailure { Expired }

private val conflict = case(Status.Conflict, json<Refusal>())
private val ticket = ok(json<Ticket>())

val unnamed = Endpoint.get()
val index by Endpoint.get()
val health by Endpoint.get("health").id("ping").returns(ok(text()))

class Holds(private val root: String) : Group() {
    val confirm by Endpoint
        .post { root / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(conflict)
        .returns(ticket)

    val lookup by Endpoint.get { root / int("key") }.returns(ticket)
}

object Office : Group() {
    val holds by Holds("v1/holds")
    val available by Endpoint.get { "available" }.returns(ok(json<Int>()))
}

data object Unauthorized
val bearer = Security.bearer()
private val unauthorized = case(Status.Unauthorized).transform({ Unauthorized }, { })
val authenticated = Endpoint.secured(bearer).errors(unauthorized)

object Staff : AuthenticatedGroup<Unauthorized>() {
    val confirm by authenticated
        .post { "staff/holds" / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(conflict)
        .returns(ticket)

    val lookup by authenticated
        .get { "staff/holds" / int("key") }
        .returns(ticket)
}

// Same operations with only the default group bindings.
object Desk : Group() {
    val lookup by Staff.lookup
    val confirm by Staff.confirm
}
