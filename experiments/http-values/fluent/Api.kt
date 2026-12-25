package tickets

import http.*
import kotlinx.serialization.Serializable

@Serializable
data class Order(val seats: Int)

@Serializable
data class Ticket(val key: Int)

@Serializable
enum class Refusal { Expired }

private val conflict = case(Status.Conflict, json<Refusal>())
private val ticket = ok(json<Ticket>())

val unnamed = Endpoint.get()
val index by Endpoint.get()
val health by Endpoint.get("health").returns(ok(text())).documented(id = "ping")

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
    val available by Endpoint.get("available").returns(ok(json<Int>()))
}
