package http.jwt

import arrow.core.Either
import arrow.core.raise.either
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.JwtVerifier
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.time.Instant

internal class Now(var instant: Instant) : Clock {
    override fun now(): Instant = instant
}

internal suspend fun <C> JwtVerifier<C>.read(token: String): Either<JwtProblem, C> = either { verify(token) }

/** The claims of the examples of RFC 7515. */
@Serializable
data class Joe(val iss: String, val exp: Long, @SerialName("http://example.com/is_root") val root: Boolean)
