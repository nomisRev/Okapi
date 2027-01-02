package http.oauth

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either

/** What [block] gave, or the problem that it raised. */
internal suspend fun <A> attempt(block: suspend context(Raise<OAuthProblem>) () -> A): Either<OAuthProblem, A> = either { block() }

/** A login that is started, in a test that has nothing to raise to. */
internal suspend fun OAuthClient.started(
    redirectUri: String,
    scopes: Set<String> = emptySet(),
    parameters: http.QueryParameters = http.QueryParameters.Empty,
): Authorization = attempt { authorization(redirectUri, scopes, parameters) }.getOrNull()!!
