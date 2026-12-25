package tickets

import http.*
import http.oauth.*
import http.oidc.OpenIdClient
import http.oidc.StandardClaims
import kotlin.time.Clock
import observation.serve as service

fun signedIn(
    prices: Origin,
    office: Origin,
    issuer: String,
    client: ClientAuthentication,
    callback: String,
) = service {
    val clock = contextOf<Clock>()
    val sessions = Sessions(InMemorySessions<String>(clock), clock = clock)
    val identity = OpenIdClient<StandardClaims>(contextOf<HttpClient>(), issuer, client)
    val login = OAuthLogin(identity, callback, sessions)
    val users = sessions.authentication("Please sign in")
    val site = Storefront(Prices.at(prices), Office.at(office))
    [
        login.start(),
        login.callback { it.subject },
        sessions.logout(to = "/tickets"),
        show.secured(sessions.security).server(users) { site.listing(signedIn = true) }.around(login.orLogin()),
        book.secured(sessions.security).server(users) { subject, seats -> site.purchase(subject, seats) },
    ]
}
