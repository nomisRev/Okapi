package http.app

import arrow.fx.coroutines.ResourceScope
import http.HttpClient
import http.HttpHandler
import kotlin.time.Clock

/** The outbound client outlives setup resources. The binding lives only while serving. */
class Engine<out Binding>(
    val client: suspend context(ResourceScope) () -> HttpClient,
    val bind: suspend context(ResourceScope) (HttpHandler, Clock) -> Binding,
) {
    fun withClient(acquire: suspend context(ResourceScope) () -> HttpClient) = Engine(acquire, bind)
}
