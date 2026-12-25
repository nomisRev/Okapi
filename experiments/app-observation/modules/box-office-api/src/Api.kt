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

object Prices : HttpApi {
    val quote = GET("price", ok(json<Int>()), case(Status.NotFound, text()))
}

object Office : HttpApi {
    private val conflict = case(Status.Conflict, json<Refusal>())
    val reserve = POST("holds", ok(json<Ticket>()), conflict) { json<Order>() }
    val confirm = POST("holds" / Path.int("key") / "confirm", ok(json<Ticket>()), conflict)
    val available = GET("available", ok(json<Int>()))
    val manifest = GET("manifest", ok(json.lines<Ticket>()))
}

val staffToken = Security.bearer()

object Staff : HttpApi {
    val lookup = GET("staff" / Path.int("key"), ok(json<Ticket>()), case(Status.Unauthorized, text())).secured(staffToken)
    val manifest = GET("staff/manifest", ok(json.lines<Ticket>()), case(Status.Unauthorized, text())).secured(staffToken)
}
