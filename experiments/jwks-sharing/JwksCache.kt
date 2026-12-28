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

/** Each store incarnation has a distinct generation. Revisions count completed attempts. */
internal data class Version(val generation: Long, val revision: Long) {
    fun next(): Version {
        check(revision in 0 until Long.MAX_VALUE)
        return Version(generation, revision + 1)
    }
}

internal class Snapshot(val version: Version, val value: String?)

internal sealed interface RefreshResult {
    /** The store confirms publication of this callback's result under its original ownership. */
    class Committed(val version: Version) : RefreshResult
    /** The callback did not run. The caller can inspect the current record. */
    class Current(val snapshot: Snapshot) : RefreshResult
    /** Ownership lost or publication uncertain. The caller must discard its private result. */
    data object Unconfirmed : RefreshResult
}

/** The caller decides which reads it can start. */
internal enum class Mode { Refresh, IfIdle, JoinOnly }

/**
 * One issuer. A newer revision answers a refresh without running the callback.
 * IfIdle returns immediately if busy. JoinOnly may wait but never starts a read.
 * Otherwise run the callback once in the caller's coroutine. If it throws, publish nothing.
 * Check ownership and the observed version atomically with publication. Cancellation
 * after publication does not undo the commit. Never infer ownership from a revision.
 */
internal interface Slot {
    suspend fun snapshot(): Snapshot
    suspend fun refresh(observed: Version, mode: Mode, load: suspend () -> String): RefreshResult
}

private class MemorySlot : Slot {
    private val mutex = Mutex()
    // A memory slot lives as long as its cache. It is never reopened after a restart.
    @Volatile private var current = Snapshot(Version(0L, 0L), null)

    override suspend fun snapshot() = current

    override suspend fun refresh(observed: Version, mode: Mode, load: suspend () -> String): RefreshResult {
        if (mode == Mode.IfIdle) {
            if (!mutex.tryLock()) return RefreshResult.Current(current)
        } else mutex.lock()
        try {
            val latest = current
            if (latest.version != observed || mode == Mode.JoinOnly) return RefreshResult.Current(latest)
            val next = observed.next()
            val value = load()
            currentCoroutineContext().ensureActive()
            current = Snapshot(next, value)
            return RefreshResult.Committed(next)
        } finally {
            mutex.unlock()
        }
    }
}
