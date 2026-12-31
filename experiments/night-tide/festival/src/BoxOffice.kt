package tickets

import http.*
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import observation.Counter
import observation.AttributeKey
import observation.ErrorClassifier
import observation.Meter
import observation.Metrics
import observation.Readiness
import observation.Routes
import observation.Span
import observation.application
import observation.health
import observation.invoke
import observation.server
import observation.serve
import observation.clock
import kotlin.time.Duration

val pricing = application { [Prices.quote.server { 2500 }] }

private val reason = ErrorClassifier.from<Refusal, Refusal>("reason") { it }
val reservation = Span("office.reserve", AttributeKey.long("seats").from<Order> { it.seats.toLong() }, reason)
val refused = Counter<Refusal>("office.refused", reason)

fun boxOffice(
    prices: Origin,
    buyers: Authentication<OfficeToken, String, Unauthorized>,
    capacity: Int,
    ttl: Duration,
    metrics: Metrics = Metrics(Meter.None),
) = serve(metrics = metrics) {
    val pricing = Prices.client(prices)
    val inventory = Inventory(clock, capacity, ttl)
    val sweeper = server.launch(CoroutineName("release expired seats")) {
        while (isActive) {
            delay(500)
            inventory.sweep()
        }
    }
    val sales: Routes = [
        Office.updates.server { inventory.updates },
        Office.account.server(buyers) { subject -> inventory.account(subject) },
        Office.holds.reserve.server(buyers) { subject, order ->
            arrow.core.raise.recover({
                reservation(order) { inventory.reserve(subject, order, pricing.quote) }
            }) { refusal: Refusal ->
                refused.increment(refusal)
                raise(refusal)
            }
        },
        Office.holds.confirm.server(buyers) { subject, key -> inventory.confirm(subject, key) },
        Office.holds.release.server(buyers) { subject, key -> inventory.release(subject, key) },
    ]
    sales + health(Readiness("expiry") { sweeper.isActive })
}
