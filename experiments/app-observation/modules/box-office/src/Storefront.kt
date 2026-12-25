package tickets

import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import observation.*
import observation.serve as service

val show = Endpoint(Method.GET, "tickets", ok(html), case(Status.Unauthorized, text()))
val book = Endpoint(Method.POST, "tickets", ok(html), case(Status.Unauthorized, text())) { form(Field.int("seats")) }

class Pricing(client: HttpClient) {
    val quote = Prices.quote.client(client)
}

class Reservations(client: HttpClient) {
    val available = Office.available.client(client)
    val reserve = Office.reserve.client(client)
    val confirm = Office.confirm.client(client)
}

class Storefront(private val pricing: Pricing, private val office: Reservations) {
    // One booking per account for this performance. The browser never chooses the order key.
    private val keys = mutableMapOf<String, Int>()
    private val lock = Mutex()

    suspend fun listing(signedIn: Boolean): HtmlDocument = coroutineScope {
        val seats = async { office.available() }
        val price = recover({ pricing.quote() }) { _: String -> null }
        listingPage(seats.await(), price, signedIn)
    }

    suspend fun purchase(subject: String, seats: Int): HtmlDocument {
        if (seats !in 1..4) return refusalPage(Refusal.InvalidQuantity)
        val key = lock.withLock { keys.getOrPut(subject) { -1 - keys.size } }
        return recover({
            val held = office.reserve(Order(key, seats))
            receiptPage(office.confirm(held.key))
        }) { problem: Refusal -> refusalPage(problem) }
    }
}

context(http: HttpClient)
fun storefront(prices: Origin, office: Origin) = Storefront(
    Pricing(http.at(prices)),
    Reservations(http.at(office)),
)

/** Local preview with one shared demo account. The OIDC version supplies the subject from its session. */
fun preview(prices: Origin, office: Origin) = service {
    val site = storefront(prices, office)
    [
        show.server { site.listing(signedIn = false) },
        book.server { seats -> site.purchase("demo", seats) },
    ]
}
