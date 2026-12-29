package comparison

import arrow.core.raise.Raise
import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.decodeToString
import kotlin.test.*

class SecuredReadTest {
    private val flowers = Selection("flowers")
    private val exists = Conditions(ifNoneMatch = EntityTags.Any)
    private val store = Store()
    private val route = offersRoute(store)
    private val http = HttpClient(routes(route)).with(cache())

    @Test
    fun `a secured stream authenticates even on a hit and streams the new tier on a miss`() = runTest {
        var token = "guest"
        val check = offerExport.streaming(HttpClient(routes(exportRoute(store)))) { token }
        val hit = ReadRequest(flowers, Conditions.revalidate(Validators(EntityTag.weak("gold-flowers-tulip-1"))))
        assertEquals(Problem.Denied, either { check(hit) { fail("missing scope") } }.leftOrNull())
        token = "weak"
        assertFailsWith<StepUpRequired> { either { check(hit) { fail("missing step-up") } } }
        assertEquals(0, store.lookups)
        token = "gold"
        assertEquals(true, either { check(hit) { it is Conditional.NotModified } }.getOrNull())
        assertEquals(0, store.renders)
        token = "silver"
        val result = either {
            check(hit) { reply ->
                when (reply) {
                    is Conditional.Found -> reply.value.single().decodeToString()
                    else -> fail("Expected the silver representation")
                }
            }
        }
        assertEquals("silver tulip", result.getOrNull())
        assertEquals(1, store.renders)
    }

    @Test
    fun `one secured operation preserves policy and documents the same wire contract as conditioning first`() {
        assertSame(offers.security, conditionalOffers.security)
        assertSame(offers.stepUp, conditionalOffers.stepUp)
        assertEquals(offers.scopes, conditionalOffers.scopes)
        assertSame(conditionalOffers, route.operation)
        val info = ApiInfo("Offers", "1")
        val alternate = offers.endpoint.conditional().wire.secured(
            Security.oauth2(authorizationCode("https://id.example/authorize", "https://id.example/token")), "read",
        ).stepUp(requireNotNull(offers.stepUp))
        assertEquals(openApi(info, [alternate]), openApi(info, [conditionalOffers]))
        val request = ReadRequest(flowers, exists)
        assertEquals(alternate.encode(request, "gold"), conditionalOffers.encode(request, "gold"))
    }

    @Test
    fun `a wildcard cannot bypass authentication scope step up or shop access`() = runTest {
        val anonymous = http(conditionalOffers.endpoint.encode(ReadRequest(flowers, exists)))
        assertEquals(Status.Unauthorized, anonymous.status)
        assertNotNull(anonymous.headers["WWW-Authenticate"])
        var token = "invalid"
        val check = conditionalOffers.conditionalClient(http) { token }
        assertEquals(Problem.SignIn, either { check(flowers, exists) }.leftOrNull())
        token = "weak"
        assertFailsWith<StepUpRequired> { either { check(flowers, exists) } }
        for (denied in ["guest", "other"]) {
            token = denied
            assertEquals(Problem.Denied, either { check(flowers, exists) }.leftOrNull())
        }
        assertEquals(0, store.lookups)
    }

    @Test
    fun `a wildcard and unacceptable coding preserve prior application errors`() = runTest {
        suspend fun status(token: String, shop: String = "flowers"): Status {
            val request = Request(Method.GET, ["catalogues", shop], headers = [
                "Authorization" to "Bearer $token", "If-None-Match" to "*", "Accept-Encoding" to "identity;q=0, *;q=0",
            ])
            return http(request).status
        }
        assertEquals(Status.Forbidden, status("other"))
        assertEquals(Status.NotFound, status("closed", "closed"))
        assertEquals(Status.NotAcceptable, status("gold"))
        assertEquals(2, store.closed)
        assertEquals(0, store.renders)
    }

    @Test
    fun `ordinary calls ask for a credential each time and preserve typed errors`() = runTest {
        var token = "gold"
        val read: suspend Raise<Problem>.(Selection) -> Catalogue = conditionalOffers.valueClient(http) { token }
        assertEquals(Catalogue("flowers", "gold tulip", 1), either { read(flowers) }.getOrNull())
        token = "silver"
        assertEquals("silver tulip", either { read(flowers) }.getOrNull()?.product)
        token = "other"
        assertEquals(Problem.Denied, either { read(flowers) }.leftOrNull())
        token = "weak"
        assertFailsWith<StepUpRequired> { either { read(flowers) } }
        assertEquals(2, store.closed)
        assertEquals(2, store.renders)
    }

    @Test
    fun `a match skips rendering inside the transaction and another tier cannot reuse its tag`() = runTest {
        var token = "gold"
        val check: suspend Raise<Problem>.(Selection, Conditions) -> Conditional<Catalogue> =
            conditionalOffers.conditionalClient(http) { token }
        val fresh = assertIs<Conditional.Found<Catalogue>>(either { check(flowers, Conditions()) }.getOrNull())
        val validate = Conditions.revalidate(fresh.metadata.validators)
        assertIs<Conditional.NotModified>(either { check(flowers, validate) }.getOrNull())
        val mismatch = Conditions(ifMatch = EntityTags(EntityTag.strong("v0")))
        assertEquals(Conditional.PreconditionFailed, either { check(flowers, mismatch) }.getOrNull())
        assertEquals(1, store.renders)
        token = "silver"
        val changed = assertIs<Conditional.Found<Catalogue>>(either { check(flowers, validate) }.getOrNull())
        assertEquals("silver tulip", changed.value.product)
        assertNotEquals(fresh.metadata.validators, changed.metadata.validators)
        assertEquals(2, store.renders)
        assertEquals(4, store.closed)
    }
}
