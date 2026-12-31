package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import http.*
import http.cache.CacheControl
import http.oauth.*
import http.oidc.StandardClaims
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.Serializable
import observation.Readiness
import observation.Routes
import observation.health
import observation.openIdClient
import observation.serve
import observation.sessions
import kotlin.time.Duration.Companion.minutes

private class Buyer(val subject: String, val token: OfficeToken)
@Serializable private data class Listing(val price: Int, val buyer: String?, val ticket: Ticket?)
@Serializable private data class Confirmation(val ticket: Ticket?, val expired: Boolean)

private val page by Endpoint.get("").returns(ok(html))
private val live by Endpoint.get("api/live").returns(ok(json.lines<Availability>()))

// Only a 409 is recoverable here. A missing hold or a rejected token leaves via its own Raise.
context(_: Raise<Unauthorized>, _: Raise<Missing>)
private suspend fun OfficeClient.checkout(key: Int): Confirmation =
    when (val result = holds.confirm.attempt(key)) {
        is Either.Right -> Confirmation(result.value, false)
        is Either.Left -> Confirmation(account().ticket, true)
    }

class Assets(val page: String, val styles: String, val script: String)

fun storefront(prices: Origin, officeOrigin: Origin, issuer: String, callback: String, assets: Assets) = serve {
    val pricing = Prices.client(prices)
    val office = Office.client(officeOrigin)

    val sessions = sessions<Buyer>(
        InMemorySessions(),
        lifetime = 25.minutes,
        secure = !callback.startsWith("http://127.0.0.1:"),
    )
    val buyers = sessions.authentication(Unauthorized).propagateAccessErrors()
    val identity = openIdClient<StandardClaims>(issuer, ClientAuthentication.Public("night"))
    val login = OAuthLogin(identity, callback, sessions)
    val document = HtmlDocument(assets.page.encodeToByteString())

    val listing by Endpoint.get("api/show").parameters { sessions.cookie.optional() }
        .errors(denied).returns(ok(json<Listing>()))
    val signedIn = Endpoint.secured(sessions.security).errors(denied)
    val reserve by signedIn.post("api/holds")
        .parameters { json<Order>() }
        .errors(case(Status.Conflict, json<Refusal>()))
        .returns(ok(json<Ticket>()))
    val confirm by signedIn.post { "api/holds" / int("key") / "confirm" }
        .errors(missing)
        .returns(ok(json<Confirmation>()))
    val release by signedIn.post { "api/holds" / int("key") / "release" }
        .errors(missing)
        .returns(Status.NoContent)

    val files: Routes = [
        asset("show.css", assets.styles),
        asset("show.js", assets.script),
    ]
    val routes: Routes = [
        login.start(),
        login.callback { Buyer(it.subject, OfficeToken(it.tokens.accessToken)) },
        sessions.logout(),
        page.server { document },
        listing.server { cookie ->
            val buyer = sessions.read(cookie)
            val ticket = buyer?.let { office.with(it.token).account().ticket }
            Listing(pricing.quote(), buyer?.subject, ticket)
        },
        live.server(office.updates),
        reserve.server(buyers) { buyer, order -> office.with(buyer.token).holds.reserve(order) },
        confirm.server(buyers) { buyer, key -> office.with(buyer.token).checkout(key) },
        release.server(buyers) { buyer, key -> office.with(buyer.token).holds.release(key) },
    ]
    routes + files.around { cacheControl(CacheControl.NoCache) } +
        health(Readiness("prices") { pricing.quote() > 0 })
}.with(
    securityHeaders(),
    cacheControl(CacheControl.NoStore),
    referrerPolicy(ReferrerPolicy.NoReferrer),
)
