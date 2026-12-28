package io.github.nomisrev.jwt

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/** One application trust domain. Bind only names from trusted configuration. */
class JwksCache internal constructor(private val open: suspend (String) -> Slot) {
    class Binding internal constructor(internal val name: String, internal val open: suspend () -> Slot)

    /** Use distinct names for distinct issuer configurations, including response variants. */
    fun forIssuer(name: String): Binding {
        require(name.isNotBlank())
        return Binding(name) { open(name) }
    }

    companion object {
        fun inMemory(): JwksCache {
            val mutex = Mutex()
            val slots = mutableMapOf<String, Slot>()
            return JwksCache { name -> mutex.withLock { slots.getOrPut(name) { MemorySlot() } } }
        }
    }
}

/** Revisions count completed attempts, including failures, 304s and discarded one-use answers. */
internal class Snapshot(val revision: Long, val value: String?)

/** The caller decides which reads it can start. */
internal enum class Mode { Refresh, IfIdle, JoinOnly }

/**
 * One issuer. A newer revision answers a refresh without running the callback.
 * IfIdle returns immediately if busy. JoinOnly may wait but never starts a read.
 * Otherwise run the callback once and publish its result before returning.
 * The callback runs in the caller's coroutine. An exception leaves the slot unchanged.
 */
internal interface Slot {
    suspend fun snapshot(): Snapshot
    suspend fun refresh(observed: Long, mode: Mode, load: suspend () -> String): Snapshot
}

private class MemorySlot : Slot {
    private val mutex = Mutex()
    @Volatile private var current = Snapshot(0L, null)

    override suspend fun snapshot() = current

    override suspend fun refresh(observed: Long, mode: Mode, load: suspend () -> String): Snapshot {
        if (mode == Mode.IfIdle) {
            if (!mutex.tryLock()) return current
        } else mutex.lock()
        try {
            val latest = current
            if (latest.revision != observed || mode == Mode.JoinOnly) return latest
            val value = load()
            currentCoroutineContext().ensureActive()
            return Snapshot(observed + 1, value).also { current = it }
        } finally {
            mutex.unlock()
        }
    }
}
