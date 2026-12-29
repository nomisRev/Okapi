package flowers

import http.*
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Advance both sides of the HTTP exchange without sleeping.
class ShopClock : Clock {
    @Volatile private var elapsed = 0
    override fun now() = Instant.parse("2026-01-01T12:00:00Z") + elapsed.seconds
    fun expire() { elapsed += 61 }
}

// Observe the server side so that a cache hit and an HTTP 304 cannot look the same.
class Visit(private val db: Flowers) {
    private data class Exchange(val condition: String?, val code: Int, val tag: String?)
    private val exchanges = ConcurrentLinkedQueue<Exchange>()
    private var lookups = 0
    private var renders = 0

    fun trace(app: HttpHandler): HttpHandler = { request ->
        val response = app(request)
        val fields = request.headers
        val condition = fields["If-None-Match"]?.let { "If-None-Match $it" }
            ?: fields["If-Match"]?.let { "If-Match $it" }
        exchanges.add(Exchange(condition, response.status.code, response.headers["ETag"]))
        response
    }

    fun expect(label: String, status: Int?, condition: String? = null, tag: String? = null) {
        val lookupCount = db.lookups.get() - lookups
        val renderCount = db.renders.get() - renders
        lookups += lookupCount
        renders += renderCount
        val actual = exchanges.poll()
        assertEquals(status?.let { Exchange(condition, it, tag) }, actual, label)
        assertEquals(0, exchanges.size, label)
        assertEquals(if (status == null) 0 else 1, lookupCount, label)
        assertEquals(if (status == 200) 1 else 0, renderCount, label)
        val sent = if (actual == null) "no request" else actual.condition ?: "unconditional"
        println("$label | $sent | ${actual?.code ?: "local"} | " +
            "lookups=$lookupCount renders=$renderCount | ETag ${actual?.tag ?: "—"}")
    }
}
