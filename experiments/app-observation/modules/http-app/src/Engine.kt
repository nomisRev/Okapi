package http.app

import arrow.fx.coroutines.ResourceScope
import http.*
import kotlin.time.Clock

/** The outbound client lives through cleanup. The binding lives only while serving. */
class Engine<out Binding>(
    internal val client: suspend context(ResourceScope) () -> HttpClient,
    internal val bind: suspend context(ResourceScope) (HttpHandler, Clock) -> Binding,
) {
    fun withClient(acquire: suspend context(ResourceScope) () -> HttpClient) = Engine(acquire, bind)
}

/** A launcher can select a port only for an engine that actually listens. */
class ServerEngine(private val configure: (Port?) -> Engine<Server>) {
    fun at(port: Port): Engine<Server> = configure(port)
    fun onAnyPort(): Engine<Server> = configure(null)

    fun withClient(acquire: suspend context(ResourceScope) () -> HttpClient): ServerEngine =
        ServerEngine { port -> configure(port).withClient(acquire) }
}
