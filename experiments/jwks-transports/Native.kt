package impl

import bindings.slot.Atomics
import bindings.slot.Store
import bindings.slot.runtime.ComponentException
import io.github.nomisrev.jwt.Command
import io.github.nomisrev.jwt.Reply
import kotlin.time.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Provision once before serving. Never delete or reset a live generation.
@Serializable
private data class Entry(
    val generation: Long, val revision: Long = 0, val value: String? = null,
    val serial: Long = 0, val deadline: Long = 0,
)

private fun <T> Result<T>.checked(): T = getOrElse { error("Key-value store unavailable") }

internal fun exchange(command: Command): Reply = Store.open("default").checked().use { bucket ->
    repeat(8) {
        Atomics.Cas.new(bucket, "slot").checked().use { cas ->
            // Spin's absent-key swap cannot elect an owner. Refuse even a cold claim.
            val bytes = checkNotNull(cas.current().checked())
            val state = Json.decodeFromString<Entry>(ByteArray(bytes.size) { bytes[it].toByte() }.decodeToString())
            val same = command.generation == state.generation && command.revision == state.revision
            val now = Clock.System.now().toEpochMilliseconds()
            val active = now < state.deadline
            val committing = command.op == "commit"
            val next = when {
                committing -> {
                    if (!same || !active || state.serial != command.ticket || command.ticket <= 0)
                        return Reply("lost", state.generation, state.revision)
                    check(state.revision < Long.MAX_VALUE)
                    state.copy(revision = state.revision + 1, value = checkNotNull(command.value), deadline = 0)
                }
                command.op == "read" || !same || (active && command.op == "IfIdle") ||
                    (!active && command.op == "JoinOnly") ->
                    return Reply("current", state.generation, state.revision, value = state.value)
                active -> return Reply("busy", state.generation, state.revision)
                else -> {
                    check(command.op == "Refresh" || command.op == "IfIdle")
                    check(state.serial < Long.MAX_VALUE)
                    state.copy(serial = state.serial + 1, deadline = now + 1500)
                }
            }
            // The swap checks the complete record, including ownership. It cannot
            // also check wall time at the instant Spin updates SQLite.
            val failure = Atomics.swap(cas, Json.encodeToString(next).encodeToByteArray().map { it.toUByte() })
                .exceptionOrNull()
            if (failure == null)
                return Reply(if (committing) "committed" else "owner", next.generation, next.revision, next.serial)
            val conflict = (failure as? ComponentException)?.value as? Atomics.CasError.CasFailed
                ?: error("Swap unavailable")
            conflict.value.close()
        }
    }
    error("Too many concurrent writes")
}
