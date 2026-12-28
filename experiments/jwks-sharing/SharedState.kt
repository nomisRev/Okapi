package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import io.github.nomisrev.jwt.Jwks.Document
import io.github.nomisrev.jwt.Jwks.Failure
import io.github.nomisrev.jwt.Jwks.State
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

@Serializable
internal data class Policy(
    val variant: String, val rsa: String, val refresh: Duration, val maxAge: Duration,
    val retry: Duration, val attempts: Int, val failureRetry: Duration, val timeout: Duration,
)

@Serializable
private class Record(
    val version: Int, val issuer: String, val policy: Policy, val left: Int, val since: Instant?,
    val failedAt: Instant?, val document: Saved?,
)

@Serializable
private class Saved(
    val body: JsonObject, val at: Instant, val refresh: Duration, val limit: Duration, val metadata: String?,
)

/** OpenID Connect Discovery 1.0, 3. Carry the public fields used by this verifier. */
private val members: Set<String> = ["kty", "alg", "kid", "use", "key_ops", "crv", "x", "y", "n", "e"]

private fun Document.saved(): Saved? {
    if (!retain) return null
    val keys = checkNotNull(body).getValue("keys").jsonArray.mapNotNull { item ->
        (item as? JsonObject)?.let { key -> JsonObject(key.filterKeys { it in members }) }
    }
    return Saved(buildJsonObject { put("keys", JsonArray(keys)) }, validatedAt, refresh, maxAge, metadata)
}

internal class SharedState(
    private val sharing: Jwks.Sharing, private val policy: Policy, private val rsa: Algorithm,
    private val clock: Clock,
) {
    private fun encode(state: State): String = Json.encodeToString(
        Record(1, sharing.binding.name, policy, state.left, state.since, state.failure?.at, state.document?.saved())
    )

    private fun decode(snapshot: Snapshot): State {
        val value = snapshot.value
        if (value == null) {
            require(snapshot.version.revision == 0L)
            return State(null, null, policy.attempts, null, snapshot.version)
        }
        val record = Json.decodeFromString<Record>(value)
        require(snapshot.version.revision > 0 && record.version == 1)
        require(record.issuer == sharing.binding.name && record.policy == policy)
        require(record.left in 0..policy.attempts && (record.since != null || record.left == policy.attempts))
        val document = record.document?.let {
            require(it.at <= clock.now() && it.limit > Duration.ZERO && it.limit <= policy.maxAge)
            require(it.refresh >= Duration.ZERO && it.refresh <= policy.refresh)
            Document(Key.jwks(it.body, rsa), it.at, it.refresh, it.limit, it.metadata?.let(sharing.resume),
                true, it.body, it.metadata)
        }
        val failure = record.failedAt?.let { Failure("Issuer unavailable", it) }
        return State(document, failure, record.left, record.since, snapshot.version)
    }

    context(raise: Raise<JwtProblem.KeysUnavailable>)
    suspend fun observe(): State = checked { decode(sharing.binding.open().snapshot()) }

    context(raise: Raise<JwtProblem.KeysUnavailable>)
    suspend fun refresh(
        observed: State, mode: (State) -> Mode, load: suspend (State) -> State,
    ): State = checked {
        val slot = sharing.binding.open()
        var before = observed
        do {
            var owner: State? = null
            val version = checkNotNull(before.version)
            val admission = mode(before)
            val result = slot.refresh(version, admission) {
                check(owner == null && admission != Mode.JoinOnly)
                val answer = load(before)
                check(answer !== before)
                owner = answer
                encode(answer)
            }
            currentCoroutineContext().ensureActive()
            when (result) {
                RefreshResult.Unconfirmed -> error("Refresh was not confirmed")
                is RefreshResult.Committed -> {
                    check(result.version == version.next())
                    return@checked checkNotNull(owner)
                }
                is RefreshResult.Current -> {
                    val after = result.snapshot
                    check(owner == null && after.version.generation == version.generation)
                    check(after.version.revision >= version.revision)
                    if (after.version == version) return@checked before
                    before = decode(after)
                }
            }
            // A one-use response consumed a read. Only its owner received the keys.
        } while (before.document == null && before.failure == null)
        before
    }

    context(raise: Raise<JwtProblem.KeysUnavailable>)
    private suspend inline fun checked(block: () -> State): State = try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        raise.raise(JwtProblem.KeysUnavailable("Shared issuer state unavailable."))
    }
}
