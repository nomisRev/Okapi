package tickets

import arrow.core.raise.withError
import http.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.asFlow
import observation.*
import observation.serve as service

// Try the noun at the call site while the rest of the experiment still uses serve.
val priceList = application {
    [Prices.quote.server { 2500 }]
}

private val refusals = ErrorClassifier.from<Refusal, Refusal>("hold.reason") { it }
val reserveSeats = Span("reserve seats", error = refusals)
private val rejected = Counter("holds.rejected", dimension = refusals)
private val quote = Span("read price")

context(_: Clock, _: HttpClient, _: Tracer, _: Meter)
private fun sales(stock: Inventory): Routes = [
    Office.reserve.server { order ->
        arrow.core.raise.recover<Refusal, Ticket>({
            reserveSeats {
                stock.reserve(order) {
                    quote { withError({ _: String -> Refusal.Closed }) { Prices.quote() } }
                }
            }
        }) { reason ->
            rejected.increment(reason)
            raise(reason)
        }
    },
    Office.confirm.server { key -> stock.confirm(key) },
]

context(_: Clock)
private fun reports(stock: Inventory): Routes = [
    Office.available.server { stock.available() },
    Office.manifest.server { stock.manifest().asFlow() },
]

fun boxOffice(stock: Inventory, instruments: Instruments = Instruments.None) = service(instruments) {
    sales(stock) + reports(stock) + health()
}

/** One inventory per execution. The caller can also supply an existing one to boxOffice. */
fun performance(seats: Int, instruments: Instruments = Instruments.None) = application {
    val stock = Inventory(seats, 5.minutes)
    boxOffice(stock, instruments)
}
