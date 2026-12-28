package impl

import http.*
import http.wasi.wasiClient
import io.github.nomisrev.jwt.Jwks
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Instant

// Test transport only. One loopback port per trusted issuer and deployment.
// The host supplies a deterministic key clock. Token validation uses the real clock.
@Serializable
internal class Reply(
    val time: Long, val revision: Int, val lease: Int? = null,
    val payload: String? = null, val accepted: Boolean = true,
)

internal class HostSlot(
    private val call: suspend (String) -> Reply, private var reply: Reply,
) : Jwks.Slot, Clock {
    private fun Reply.unpack(): Jwks.Snapshot? = payload?.let { Json.decodeFromString<Jwks.Snapshot>(it) }
    override val initial = reply.unpack().also { check(reply.accepted && (reply.revision == 0) == (it == null)) }
    override fun now() = Instant.fromEpochSeconds(reply.time)

    override suspend fun claim(mode: String): Jwks.Grant {
        val revision = reply.revision
        reply = call("$mode $revision")
        check(reply.accepted)
        check(reply.revision >= revision)
        val joined = if (reply.revision != revision) checkNotNull(reply.unpack()) else null
        return Jwks.Grant(reply.lease != null, joined)
    }

    override suspend fun finish(snapshot: Jwks.Snapshot) {
        val lease = checkNotNull(reply.lease)
        val result = call("finish $lease\n" + Json.encodeToString(snapshot))
        check(result.accepted && result.revision == reply.revision + 1)
    }
}

internal suspend fun shared(request: Request): Response {
    val origin = checkNotNull(loopback("UPSTREAM_PORT"))
    val endpoint = Endpoint(Method.POST, "slot", ok(text().limit(2_000_000L))) { text().limit(2_000_000L) }
    val send = endpoint.client(wasiClient(origin, maxBodyBytes = 2_000_000))
    suspend fun call(command: String): Reply = Json.decodeFromString<Reply>(send(command))
    return try {
        val slot = HostSlot(::call, call("read"))
        routes(secured(slot))(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Deliberately no issuer bypass if shared state cannot be restored or committed.
        Response(Status.ServiceUnavailable)
    }
}
