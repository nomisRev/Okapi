package tickets

import http.*
import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

@Serializable data class Order(val seats: Int)
@Serializable data class Ticket(val key: Int, val seats: Int, val cents: Int, val expiresAt: Long?)
@Serializable data class Availability(val remaining: Int, val capacity: Int)
@Serializable data class Account(val ticket: Ticket?)

@Serializable enum class Refusal { InvalidQuantity, SoldOut, AlreadyBooked }
data object Unauthorized
data object Missing
data object Expired

@JvmInline
value class OfficeToken(val value: String) {
    override fun toString() = "******"
}

val bearer = Security.bearer().transform(::OfficeToken, OfficeToken::value)
val denied = case(Status.Unauthorized).transform({ Unauthorized }, {})
val missing = case(Status.NotFound).transform({ Missing }, {})
private val expired = case(Status.Conflict).transform({ Expired }, {})
private val authorized = Endpoint.secured(bearer).errors(denied)
private val ticket = ok(json<Ticket>())

object Prices : Group() {
    val quote by Endpoint.get("v1/price").returns(ok(json<Int>())).responseExample(2500)
}

class Holds(root: String) : Group() {
    val reserve by authorized.post(root)
        .parameters { json<Order>() }
        .errors(case(Status.Conflict, json<Refusal>()))
        .returns(ticket)
        .requestExample(Order(2), "two seats")
        .errorExample(Refusal.SoldOut, "sold out")

    val confirm by authorized.post { root / int("key") / "confirm" }
        .errors(missing, expired)
        .returns(ticket)

    val release by authorized.post { root / int("key") / "release" }
        .errors(missing)
        .returns(Status.NoContent)
}

object Office : Group() {
    val holds by Holds("v1/holds")
    val account by authorized.get("v1/account").returns(ok(json<Account>()))
    val updates by Endpoint.get("v1/availability").returns(ok(json.lines<Availability>()))
}
