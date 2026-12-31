package tickets

import arrow.continuations.SuspendApp
import arrow.fx.coroutines.resourceScope
import http.*
import http.app.Engine
import http.app.ServerEngine
import http.netty.nettyClient
import http.netty.nettyServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import observation.application
import observation.use
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val host = "127.0.0.1"
private val Server.origin get() = Origin("http://$host:${port.number}")

private val loopback = ServerEngine { port ->
    Engine(client = { nettyClient() }) { handler, clock ->
        nettyServer(handler, port, host, grace = 1.seconds, clock = clock)
    }
}

internal suspend fun <A> festival(
    port: Port,
    clock: Clock = Clock.System,
    capacity: Int = 24,
    ttl: Duration = 2.minutes,
    visit: suspend (Origin) -> A,
): A = resourceScope {
    val callback = "http://$host:${port.number}/callback"
    val issuer = DemoIssuer(clock)
    val ready = CompletableDeferred<HttpHandler>()
    val identity = nettyServer({ ready.await()(it) }, host = host)
    ready.complete(issuer.handler(identity.origin.toString(), callback))

    pricing.use(loopback.onAnyPort(), clock) { prices ->
        val office = boxOffice(prices.origin, issuer.buyers, capacity, ttl)
        office.use(loopback.onAnyPort(), clock) { tickets ->
            val web = application {
                val assets = Assets(asset("index.html"), asset("show.css"), asset("show.js"))
                storefront(prices.origin, tickets.origin, identity.origin.toString(), callback, assets)
            }
            web.use(loopback.at(port), clock) { visit(it.origin) }
        }
    }
}

fun main() = SuspendApp(timeout = 15.seconds) {
    festival(Port(System.getenv("NIGHT_PORT")?.toInt() ?: 8080)) { shop ->
        println("Night Tide is listening at $shop/")
        awaitCancellation()
    }
}

internal fun asset(name: String): String =
    checkNotNull(DemoIssuer::class.java.getResourceAsStream("/$name")) { "Missing $name" }
        .bufferedReader().use { it.readText() }
