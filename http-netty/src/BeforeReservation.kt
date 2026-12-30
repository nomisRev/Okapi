package http.netty

import io.netty.channel.Channel
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Prototype-only observation seam. Suspends the caller immediately before the first HTTP/2 reservation. */
internal class BeforeReservation(val pause: suspend (Channel) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BeforeReservation>
}
