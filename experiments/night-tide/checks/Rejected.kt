package checks

import http.Authentication
import http.Cookie
import http.HttpClient
import http.Origin
import http.Security
import http.server
import http.oauth.InMemorySessions
import observation.sessions
import tickets.*
import kotlin.time.Clock

// Each marked line has to fail independently. This file is only compiled by --check-types.
context(_: HttpClient, _: Clock)
fun unavailable(origin: Origin, transport: HttpClient) {
    val office = Office.client(origin)
    val raw = transport.with(bearer) { OfficeToken("token") }
    office.holds // reject
    office.account // reject
    office.with("raw string") // reject
    Office.client(raw).holds // reject
    Office.client(origin, Security.apiKey(Cookie.string("buyer"))) { "cookie" } // reject
    Prices.client(origin).with(OfficeToken("token")) // reject
    sessions<String>() // reject
}

fun noClock() {
    InMemorySessions<String>() // reject
}

fun businessHandler(buyers: Authentication<OfficeToken, String, Unauthorized>) {
    Office.holds.release.server(buyers) { _, _ ->
        raise(Unauthorized) // reject: 'Unauthorized', but 'Missing' was expected
    }
}

fun downstream(buyers: Authentication<OfficeToken, String, Unauthorized>, client: OfficeClient) {
    Office.holds.release.server(buyers) { _, key ->
        client.holds.release(key) // reject: Raise<Unauthorized>
    }
}
