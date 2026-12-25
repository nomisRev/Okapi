package tickets

import http.*
import http.Method.*
import kotlinx.serialization.Serializable

@Serializable
data class Order(val key: Int, val seats: Int)

@Serializable
data class Ticket(val key: Int, val seats: Int, val cents: Long, val confirmed: Boolean)

@Serializable
enum class Refusal { Closed, InvalidQuantity, SoldOut, ReusedKey, Expired, Unknown }

object Prices {
    val quote = Endpoint(GET, "price", ok(json<Int>()), case(Status.NotFound, text()))
}

object Office {
    private val conflict = case(Status.Conflict, json<Refusal>())
    val reserve = Endpoint(POST, "holds", ok(json<Ticket>()), conflict) { json<Order>() }
    val confirm = Endpoint(POST, "holds" / Path.int("key") / "confirm", ok(json<Ticket>()), conflict)
    val available = Endpoint(GET, "available", ok(json<Int>()))
    val manifest = Endpoint(GET, "manifest", ok(json.lines<Ticket>()))
}
