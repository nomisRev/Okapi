package tickets

import http.*
import http.Method.*

private val conflict = case(Status.Conflict, json<Refusal>())
private val ticket = ok(json<Ticket>())

// 1. A fixed namespace. The name "holds" and the path are independent.
object BoxOffice {
    object Holds {
        private const val root = "v1/holds"
        val reserve = POST(root, ticket, conflict) { json<Order>() }
        val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
    }
}

// 2. A namespace you can construct twice. An explicit list also lets you choose a subset.
class Holds(root: String) {
    val reserve = POST(root, ticket, conflict) { json<Order>() }
    val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
    val operations: List<Operation> = [reserve, confirm]
}

object OfficeV1 {
    val holds = Holds("v1/holds")
}

// 3. Request first. Each endpoint ends at returns, including one without errors.
object Fluent {
    private const val root = "v1/holds"

    val reserve = POST(root)
        .input { json<Order>() }
        .errors(conflict)
        .returns(ticket)

    val confirm = POST(root / Path.int("key") / "confirm")
        .errors(conflict)
        .returns(ticket)

    val available = GET("v1/available").returns(ok(json<Int>()))
}

// 4. A delegate adds the exact value to a catalogue at construction.
class ListedHolds(root: String) : Group() {
    val reserve by POST(root, ticket, conflict) { json<Order>() }
    val confirm by POST(root / Path.int("key") / "confirm", ticket, conflict)
}

object Catalogue : Group() {
    val holds by ListedHolds("v1/holds")
    val lookup by GET("staff" / Path.int("key"), ticket, case(Status.Unauthorized, text())).secured(staffToken)
}

// 5. Share the result and the path. Just the two post shapes used here.
private class Resource<E, O>(val root: String, val output: Output<O>, val errors: Output<E>) {
    fun <I> post(input: () -> Part<I, InRequest>) = POST(root, output, errors, input)
    fun <T> post(path: Captures<*, T>) = POST(root / path, output, errors)
}

object Bookings {
    private val holds = Resource("v1/holds", ticket, conflict)
    val reserve = holds.post { json<Order>() }
    val confirm = holds.post(Path.int("key") / "confirm")
}

// A captured mount changes both inputs. Pass the typed path through the constructor.
class VenueHolds(root: Path1<String>) {
    val reserve = POST(root, ticket, conflict) { venue -> Parts.Pair(venue, json<Order>()) }
    val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
}
