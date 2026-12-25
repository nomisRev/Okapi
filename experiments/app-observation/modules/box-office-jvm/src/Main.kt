package tickets

import arrow.fx.coroutines.resourceScope
import http.app.netty
import http.netty.nettyClient
import observation.use

suspend fun main() {
    val listener = netty(host = "127.0.0.1")
    priceList.use(listener.onAnyPort()) { prices ->
        val engine = listener.withClient { nettyClient("http://127.0.0.1:${prices.port.number}") }
        performance(2).use(engine.onAnyPort()) { office ->
            resourceScope {
                context(nettyClient("http://127.0.0.1:${office.port.number}")) { buyLastSeats() }
            }
        }
    }
    println("Netty ticket scenario passed")
}
