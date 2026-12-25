package invitations

import http.*
import http.jwt.Jwks
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtVerifier
import kotlin.time.Clock

/** A client for [origin]: every request that it is given goes there. */
fun HttpClient.at(origin: String): HttpClient {
    val to = Origin(origin)
    return with({ next -> { request -> next(request.copy(origin = to)) } })
}

/** The tokens of [issuer] for [audience]. Its keys are read with the client of the application, and a token expires by its clock. */
context(http: HttpClient, clock: Clock)
inline fun <reified C> Jwt.verifier(issuer: String, audience: String, type: String? = null): JwtVerifier<C> =
    verifier(Jwks(http.at(issuer), clock = clock), issuers = [issuer], audiences = [audience], type = type, clock = clock)
