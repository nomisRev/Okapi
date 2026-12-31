package tickets

import http.*
import http.cache.CacheControl
import http.oauth.*
import io.github.nomisrev.jwt.*
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.json.*

/** A loopback-only test fixture. Selecting a persona replaces authenticating with a real provider. */
internal class DemoIssuer(private val clock: Clock) {
    private class Login(val state: String, val nonce: String, val challenge: String, val until: Long)
    private class Grant(val login: Login, val subject: String)
    private class Access(val subject: String, val until: Long)

    private val pending = ConcurrentHashMap<String, Login>()
    private val codes = ConcurrentHashMap<String, Grant>()
    private val tokens = ConcurrentHashMap<String, Access>()
    private fun now() = clock.now().epochSeconds
    private fun random() = UUID.randomUUID().toString()

    val buyers = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
        tokens[token.value]?.takeIf { it.until > now() }?.subject ?: raise(Unauthorized)
    }

    suspend fun handler(issuer: String, callback: String): HttpHandler {
        val key = SigningKey.generate(Algorithm.ES256, "demo")
        val keys = Json.parseToJsonElement(jwkSet(key).toString()).jsonObject
        val metadata = buildJsonObject {
            put("issuer", issuer)
            put("authorization_endpoint", "$issuer/authorize")
            put("token_endpoint", "$issuer/token")
            put("jwks_uri", "$issuer/keys")
            putJsonArray("response_types_supported") { add("code") }
            putJsonArray("subject_types_supported") { add("public") }
            putJsonArray("id_token_signing_alg_values_supported") { add("ES256") }
            putJsonArray("code_challenge_methods_supported") { add("S256") }
            putJsonArray("token_endpoint_auth_methods_supported") { add("none") }
        }
        val authorize by Endpoint.get("authorize").parameters {
            Parts.Tuple8(Query.string("client_id"), Query.string("redirect_uri"), Query.string("response_type"),
                Query.string("scope"), Query.string("state"), Query.string("nonce"),
                Query.string("code_challenge"), Query.string("code_challenge_method"))
        }.errors(case(Status.BadRequest, text())).returns(ok(html))
        val choose by Endpoint.post("approve").parameters {
            form(Parts.Pair(Field.string("request"), Field.string("subject")))
        }.errors(case(Status.BadRequest, text())).returns(case(Status.SeeOther, Header.string("Location")))
        val loginPage = asset("login.html")
        return routes(
            Endpoint.get(".well-known/openid-configuration").returns(ok(json<JsonObject>())).server { metadata },
            Endpoint.get("keys").returns(ok(json<JsonObject>())).server { keys },
            authorize.server { [id, redirect, response, scopes, state, nonce, challenge, method] ->
                if (id != "night" || redirect != callback || response != "code" || "openid" !in scopes.split(' ') ||
                    method != "S256" || challenge.isBlank() || state.isBlank() || nonce.isBlank()) raise("Invalid login")
                pending.values.removeIf { it.until <= now() }
                codes.values.removeIf { it.login.until <= now() }
                tokens.values.removeIf { it.until <= now() }
                val request = random()
                pending[request] = Login(state, nonce, challenge, now() + 120)
                HtmlDocument(loginPage.replace("REQUEST_ID", request).encodeToByteString())
            },
            choose.server { [request, subject] ->
                val login = pending.remove(request) ?: raise("Start a new login")
                if (now() >= login.until || subject !in listOf("Mira", "Noah")) raise("Invalid login")
                val code = random()
                codes[code] = Grant(login, subject)
                "$callback?code=$code&state=" + URLEncoder.encode(login.state, Charsets.UTF_8)
            },
            tokenEndpoint().server(Authentication(clientBasic) { it }) { basic, form ->
                val grant = form.code?.let { codes.remove(it) } ?: raise(OAuthError("invalid_grant"))
                val verifier = form.codeVerifier ?: raise(OAuthError("invalid_grant"))
                val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
                val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
                if (basic != null || form.clientId != "night" || form.grantType != "authorization_code" ||
                    form.redirectUri != callback || challenge != grant.login.challenge || now() >= grant.login.until)
                    raise(OAuthError("invalid_grant"))
                val jwt = Jwt.sign(JsonObject.serializer(), buildJsonObject {
                    put("iss", issuer)
                    put("aud", "night")
                    put("sub", grant.subject)
                    put("iat", now())
                    put("exp", now() + 300)
                    put("nonce", grant.login.nonce)
                }, key, "JWT")
                val access = random()
                tokens[access] = Access(grant.subject, now() + 1800)
                Tokens(access, "Bearer", expiresIn = 1800, idToken = jwt)
            },
        ).with(
            securityHeaders(),
            cacheControl(CacheControl.NoStore),
            referrerPolicy(ReferrerPolicy.NoReferrer),
        )
    }
}
