package tickets

import arrow.core.raise.recover
import arrow.fx.coroutines.resourceScope
import http.*
import http.app.netty
import http.netty.nettyClient
import kotlinx.coroutines.awaitCancellation
import kotlinx.io.bytestring.decodeToString
import observation.use

private val Server.origin get() = Origin("http://127.0.0.1:${port.number}")

suspend fun main() {
    val live = System.getenv("TICKETS_PREVIEW") == "1"
    val listener = netty(host = "127.0.0.1")
    priceList.use(listener.onAnyPort()) { prices ->
        val engine = listener.withClient { nettyClient(prices.origin.toString()) }
        performance(if (live) 24 else 2).use(engine.onAnyPort()) { office ->
            preview(prices.origin, office.origin).use(listener.onAnyPort()) { web ->
                if (live) {
                    println("${web.origin}/tickets")
                    awaitCancellation()
                }
                resourceScope {
                    val browser = nettyClient(web.origin.toString())
                    recover({
                        check("€25.00" in show.client(browser)().bytes.decodeToString())
                        check("Booking confirmed" in book.client(browser)(2).bytes.decodeToString())
                        check("Sold out" in show.client(browser)().bytes.decodeToString())
                    }) { message: String -> error(message) }
                }
            }
        }
        performance(2).use(engine.onAnyPort()) { office ->
            resourceScope {
                context(nettyClient(office.origin.toString())) { buyLastSeats() }
            }
        }
    }
    println("Netty ticket scenario passed")
}
