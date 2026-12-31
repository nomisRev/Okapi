package observation

import http.HttpClient
import http.oauth.*
import http.oidc.OpenIdClient
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

context(_: Clock)
fun <S> sessions(
    store: SessionStore<S>,
    name: String = "session",
    lifetime: Duration = 24.hours,
    idle: Duration? = 30.minutes,
    secure: Boolean = true,
) = Sessions(store, name, lifetime, idle, secure, clock = clock)

context(_: HttpClient, _: Clock)
inline fun <reified C> openIdClient(issuer: String, client: ClientAuthentication) =
    OpenIdClient<C>(httpClient, issuer, client, idTokens = IdTokenChecks(clock = clock))
