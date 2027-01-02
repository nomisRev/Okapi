package http.oauth

import http.DPoP
import http.Origin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Resource server nonces for an API origin and verified key (RFC 9449, 8–9 and 11.1).
 * A nonce can accompany many different proofs. [SeenOnce] checks the ID of each proof separately.
 * Instances serving the same API need a shared nonce window and a shared replay store.
 */
fun interface DPoPNonces {
    /** Atomically read or rotate the window. Generate unpredictable values independently for each origin and key. */
    suspend fun window(origin: Origin, thumbprint: String, now: Instant): Window

    /**
     * Send [current] and accept it until [expiresAt]. Include [previous] only while it is
     * still valid. Neither nonce may outlive [expiresAt], the replay store's retention bound.
     */
    class Window(val current: String, val expiresAt: Instant, val previous: String? = null) {
        init {
            require(DPoP.validNonce(current) && (previous == null || DPoP.validNonce(previous))) { "Invalid DPoP nonce" }
        }
    }

    companion object {
        /**
         * One process. Rotate on the first request after [rotateEvery]. A nonce expires two
         * intervals after issuance, even when no requests arrive during the second interval.
         */
        fun inMemory(rotateEvery: Duration = 30.seconds): DPoPNonces {
            require(rotateEvery.isPositive() && (rotateEvery * 2).isFinite()) { "A nonce needs a finite positive lifetime" }
            return LocalNonces(rotateEvery)
        }
    }
}

private class LocalNonces(private val interval: Duration) : DPoPNonces {
    private class Issued(val value: String, val at: Instant)
    private class Slot(val current: Issued, val previous: Issued?)

    private val mutex = Mutex()
    private val slots = mutableMapOf<Pair<Origin, String>, Slot>()
    private var swept = 0

    override suspend fun window(origin: Origin, thumbprint: String, now: Instant): DPoPNonces.Window = mutex.withLock {
        val cutoff = now - interval * 2
        // As in SeenOnce, amortize cleanup over new keys. Expiry is checked on every use.
        if (slots.size >= 2 * swept + 64) {
            slots.entries.removeAll { it.value.current.at <= cutoff }
            swept = slots.size
        }
        val key = origin to thumbprint
        val old = slots[key]
        val slot = if (old == null || old.current.at <= now - interval) {
            Slot(Issued(random(), now), old?.current?.takeIf { it.at > cutoff }).also { slots[key] = it }
        } else old
        DPoPNonces.Window(slot.current.value, slot.current.at + interval * 2, slot.previous?.takeIf { it.at > cutoff }?.value)
    }
}
