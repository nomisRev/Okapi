package http.oauth

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either

/** What [block] gave, or the problem that it raised. */
internal suspend fun <A> attempt(block: suspend context(Raise<OAuthProblem>) () -> A): Either<OAuthProblem, A> = either { block() }
