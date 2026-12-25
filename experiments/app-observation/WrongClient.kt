package tickets

import http.*
import http.Method.*

val dropped = GET("shows" / Path.int("id"), ok(text())) { _ -> Query.int("page") }

suspend fun wrong(prices: PricesClient, office: OfficeClient) {
    office.reserve(Order(1, 2))
    office.manifest()
    prices.confirm(1)
}

fun swapped(office: OfficeClient): PricesClient = office
