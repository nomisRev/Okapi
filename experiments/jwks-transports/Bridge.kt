package io.github.nomisrev.jwt

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

@Serializable
class Command(
    val op: String, val generation: Long, val revision: Long, val ticket: Long, val value: String?,
)

@Serializable
class Reply(
    val outcome: String, val generation: Long, val revision: Long, val ticket: Long = 0, val value: String? = null,
) {
    internal fun snapshot(): Snapshot {
        check(outcome == "current" && generation > 0 && revision >= 0)
        check((revision == 0L) == (value == null))
        return Snapshot(Version(generation, revision), value)
    }
}

// One dedicated coordinator per configured fixture. No caller-supplied slot name.
fun coordinated(call: suspend (Command) -> Reply): JwksCache.Binding =
    coordinated("https://issuer.example", call)

fun coordinated(binding: String, call: suspend (Command) -> Reply): JwksCache.Binding =
    JwksCache { RemoteSlot(call) }.forIssuer(binding)

private class RemoteSlot(private val call: suspend (Command) -> Reply) : Slot {
    override suspend fun snapshot() = call(Command("read", 0, 0, 0, null)).snapshot()

    override suspend fun refresh(observed: Version, mode: Mode, load: suspend () -> String): RefreshResult {
        val claim = Command(mode.name, observed.generation, observed.revision, 0, null)
        repeat(200) {
            val reply = call(claim)
            when (reply.outcome) {
                "current" -> return RefreshResult.Current(reply.snapshot())
                "busy" -> {
                    check(mode != Mode.IfIdle)
                    delay(5)
                }
                "owner" -> {
                    check(mode != Mode.JoinOnly && reply.ticket > 0)
                    check(Version(reply.generation, reply.revision) == observed)
                    // Abandoned leases expire even if the whole guest disappears.
                    val next = observed.next()
                    val value = load()
                    currentCoroutineContext().ensureActive()
                    val result = call(Command("commit", observed.generation, observed.revision, reply.ticket, value))
                    return if (result.outcome == "committed" && result.ticket == reply.ticket &&
                        Version(result.generation, result.revision) == next
                    ) RefreshResult.Committed(next) else RefreshResult.Unconfirmed
                }
                else -> error("Invalid claim response")
            }
        }
        return RefreshResult.Unconfirmed
    }
}
