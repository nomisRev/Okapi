package tickets

import http.*

val wrongOrder: Endpoint<Pair<Order, Int>, Refusal, Ticket> = Office.holds.confirm // reject
val noRefusal: Endpoint<Pair<Int, Order>, Nothing, Ticket> = Office.holds.confirm // reject
val widened: Path<Pair<String, Int>> = Path { "v1" / string("venue") / int("key") }
val two = Endpoint.post(widened).parameters { venue, key -> Parts.Pair(venue, key) } // reject
val one = Endpoint.get { "v1" / int("key") }.parameters { a, b -> Parts.Pair(a, b) } // reject

suspend fun invalid(http: HttpClient) {
    val office = Office.client(http)
    office.holds.lookup("wrong") // reject
    office.holds.confirm(7 to Order(2)) // reject
}

val noAccess: Secured<String, Pair<Int, Order>, Refusal, Ticket> = Staff.confirm // reject
val noDomain: Secured<String, Pair<Int, Order>, Unauthorized, Ticket> = Staff.confirm // reject
val users = Authentication(bearer, unauthenticated = { Unauthorized }) { it }
val wrongFailure = Staff.confirm.server(users) { _, _ -> raise(Unauthorized) } // reject

suspend fun sessionErrors(staff: StaffSession) {
    staff.confirm(7 to Order(1)) // reject
}
