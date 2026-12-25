package http.oauth

import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What a server has seen and takes once: the proof of a request (RFC 9449, 11.1), the token of a logout (OpenID Connect
 * Back-Channel Logout 1.0, 2.6). Something that was read on its way, or in a log, opens nothing a second time.
 *
 * [first] remembers [id] until [until] and at it, after which it is too old to be taken anyway, and says whether it was not there before.
 * `now` is the time of the server, of which [until] is counted. [id] is a hash, of the same length whatever was sent.
 *
 * [SeenOnce.inMemory] is of one server. Servers that share an API share a store, such as `SET id 1 NX PXAT until` in Redis:
 * without one, each of them takes it once.
 */
interface SeenOnce {
    suspend fun first(id: String, now: Instant, until: Instant): Boolean

    /**
     * [id] was not acted on after all, and is taken again: what it asked for failed, and its sender tries once more
     * (Back-Channel Logout 1.0, 2.8). `DEL id` in Redis.
     */
    suspend fun forget(id: String)

    companion object {
        /** In the memory of this server: a few dozen bytes for each, until it is too old. It has no limit: what is remembered has passed every other check. */
        fun inMemory(): SeenOnce = InMemory()
    }
}

/** [SeenOnce.first] of the hash of [id] among those of its [kind], so that the store keeps no more than a hash of what a sender chose. */
suspend fun SeenOnce.firstOf(kind: String, id: String, now: Instant, until: Instant): Boolean = first(challenge("$kind $id"), now, until)

/** [SeenOnce.forget] of what [firstOf] remembered. */
suspend fun SeenOnce.forgetOf(kind: String, id: String) = forget(challenge("$kind $id"))

private class InMemory : SeenOnce {
    private val mutex = Mutex()
    private val seen = mutableMapOf<String, Instant>()
    private var swept = 0

    override suspend fun first(id: String, now: Instant, until: Instant): Boolean = mutex.withLock {
        // What is over is dropped when the map has doubled since the last time: each is looked at once more, on average.
        if (seen.size >= 2 * swept + 64) {
            seen.entries.removeAll { it.value < now }
            swept = seen.size
        }
        val before = seen[id]
        // At [until] itself it is still remembered: what is taken up to a time and what is forgotten from it do not meet.
        if (before != null && before >= now) false else true.also { seen[id] = until }
    }

    override suspend fun forget(id: String) {
        mutex.withLock { seen.remove(id) }
    }
}
