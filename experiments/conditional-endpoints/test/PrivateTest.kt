package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PrivateTest {
    private enum class Access { SignIn, Denied }

    @OptIn(GeneratedApi::class)
    private val errors = oneOf<Access>([
        only(case(Status.Unauthorized), Access.SignIn), only(case(Status.Forbidden), Access.Denied),
    ]) { it.ordinal }

    @Test
    fun `a secured interpretation checks access before considering a matching version`() = runTest {
        val privateRead = Endpoint(Method.GET, path, ok(json<Catalogue>()), errors) { shop ->
            Parts.Selection(shop, language)
        }.conditional()
        val bearer = Security.bearer()
        val endpoint = privateRead.wire.secured(bearer)
        val auth = Authentication(bearer, unauthenticated = { Access.SignIn }) { token ->
            when (token) {
                "staff" -> true
                "guest" -> false
                else -> raise(Access.SignIn)
            }
        }
        var renders = 0
        val route = endpoint.server(auth) { staff, request ->
            if (!staff) raise(Access.Denied)
            val fields = CacheMetadata(Validators(EntityTag.weak("staff-1")), CacheControl.NoStore)
            request.conditions.respond(fields) {
                renders++
                Catalogue(request.input.shop, "staff offer", 1)
            }
        }
        val client = HttpClient(routes(route)).with(cache())
        val exists = Conditions(ifNoneMatch = EntityTags.Any)
        val anonymous = privateRead.wire.encode(ReadRequest(flowers, exists))
        assertEquals(Status.Unauthorized, client(anonymous).status)
        val guest = endpoint.client(client) { "guest" }
        assertEquals(Access.Denied, either { guest(ReadRequest(flowers, exists)) }.leftOrNull())
        val staff = endpoint.client(client) { "staff" }
        assertIs<Conditional.NotModified>(either { staff(ReadRequest(flowers, exists)) }.getOrNull())
        assertEquals(0, renders)
        repeat(2) { assertIs<Conditional.Found<Catalogue>>(either { staff(ReadRequest(flowers)) }.getOrNull()) }
        assertEquals(2, renders)
    }
}
