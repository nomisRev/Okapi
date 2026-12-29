package comparison

import arrow.core.raise.recover
import http.*
import http.cache.*
import http.cache.experiment.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.encodeToByteString

enum class Problem { SignIn, Denied, Missing, Unacceptable }

@OptIn(GeneratedApi::class)
private val problems = oneOf<Problem>([
    only(case(Status.Unauthorized), Problem.SignIn),
    only(case(Status.Forbidden), Problem.Denied),
    only(case(Status.NotFound), Problem.Missing),
    only(case(Status.NotAcceptable), Problem.Unacceptable),
]) { it.ordinal }

private val oauth = Security.oauth2(authorizationCode("https://id.example/authorize", "https://id.example/token"))
private val mfa = StepUp(acr = ["urn:example:mfa"])

val offers = Endpoint(Method.GET, path, ok(json<Catalogue>()), problems) { shop ->
    Parts.Selection(shop, language)
}.documented(id = "offers").secured(oauth, "read").stepUp(mfa)

val conditionalOffers = offers.conditional()

val offerExport = Endpoint(Method.GET, path, ok(stream(MediaType.Text.Plain)), problems) { shop ->
    Parts.Selection(shop, language)
}.documented(id = "export").secured(oauth, "read").stepUp(mfa).conditional()

// Fixture tokens represent the result of verification.
private data class Member(val tier: String, val shop: String = "flowers", val read: Boolean = true, val mfa: Boolean = true)

private val members = Authentication<String, Member, Problem>(
    oauth,
    granted = { if (it.read) ["read"] else [] },
    login = { Login(if (it.mfa) "urn:example:mfa" else "urn:example:password") },
    unauthenticated = { Problem.SignIn },
    insufficient = { Problem.Denied },
) { token ->
    when (token) {
        "silver", "gold" -> Member(token)
        "guest" -> Member("silver", read = false)
        "weak" -> Member("silver", mfa = false)
        "other" -> Member("silver", shop = "books")
        "closed" -> Member("silver", shop = "closed")
        else -> raise(Problem.SignIn)
    }
}

fun exportRoute(store: Store) = offerExport.responding(members, Problem.Unacceptable) { member, input, respond ->
    if (member.shop != input.shop) raise(Problem.Denied)
    val snapshot = recover({ store.snapshot(input) }) { _: Failure -> raise(Problem.Missing) }
    val tier = member.tier
    respond(EntityTag.weak("$tier-${snapshot.etag.revision}"), CacheControl.NoStore, vary) {
        flow { emit("$tier ${snapshot.render().product}".encodeToByteString()) }
    }
}

fun offersRoute(store: Store) = conditionalOffers.responding(members, Problem.Unacceptable) { member, input, respond ->
    // RFC 9110, 13.2.1. Check shop access and existence before comparing validators.
    if (member.shop != input.shop) raise(Problem.Denied)
    recover({
        store.transaction(input) { view ->
            val tag = EntityTag.weak("${member.tier}-${view.etag.revision}")
            respond(tag, CacheControl.NoStore, vary) {
                val catalogue = view.render()
                catalogue.copy(product = "${member.tier} ${catalogue.product}")
            }
        }
    }) { failure: Failure ->
        raise(when (failure) {
            Failure.Missing -> Problem.Missing
            Failure.Unacceptable -> Problem.Unacceptable
        })
    }
}
