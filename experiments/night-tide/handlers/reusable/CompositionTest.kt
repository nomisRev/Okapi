package tickets

import arrow.core.Either
import arrow.core.raise.context.raise
import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class CompositionTest {
    @Test
    fun `a reused prefix and local error preserve public and secured round trips`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val handler = routes(
            Reused.assembled.server { key ->
                when (key) {
                    1 -> raise(Status.NotFound)
                    2 -> raise(Declined(Refusal.SoldOut))
                    3 -> raise(Expired)
                    else -> Status.NoContent
                }
            },
            Reused.check.server { key ->
                when (key) {
                    1 -> raise(Status.NotFound)
                    2 -> raise(Declined(Refusal.SoldOut))
                    3 -> raise(Expired)
                    else -> Status.NoContent
                }
            },
            Reused.secure.server(auth) { _, key ->
                when (key) {
                    1 -> raise(Status.NotFound)
                    2 -> raise(Declined(Refusal.SoldOut))
                    3 -> raise(Expired)
                    4 -> raise(Status.Unauthorized)
                    else -> Status.NoContent
                }
            },
        )
        val client = Reused.client(HttpClient(handler)).with(OfficeToken("Ada"))
        for ([key, expected] in ["204", "404", "SoldOut", "expired"].withIndex()) {
            assertEquals(expected, attempt(
                { client.assembled(key).code.toString() },
                { _: Expired -> "expired" },
                { d: Declined -> d.reason.name },
                { s: Status.NotFound -> s.code.toString() },
            ))
            assertEquals(expected, attempt(
                { client.check(key).code.toString() },
                { _: Expired -> "expired" },
                { d: Declined -> d.reason.name },
                { s: Status.NotFound -> s.code.toString() },
            ))
            assertEquals(expected, attempt(
                { client.secure(key).code.toString() },
                { s: Status -> s.code.toString() },
                { d: Declined -> d.reason.name },
                { _: Expired -> "expired" },
            ))
        }
        val denied = handler(Reused.secure.encode(4, OfficeToken("Ada")))
        assertEquals(Status.Unauthorized, denied.status)
        assertNotNull(denied.headers["WWW-Authenticate"])
        val malformed = handler(Request(Method.POST, ["reused", "not-an-int"]))
        assertEquals(Status.NotFound, malformed.status)
    }

    @Test
    fun `composition preserves order transformed examples descriptions and explicit IDs`() {
        val base = Reused.check.base
        assertEquals([404, 409, 410], base.errors.cases.map { it.status.code })
        val documented = base.errorExample(Either.Right(Either.Left(Declined(Refusal.SoldOut))), "sold")
        val paths = openApi(ApiInfo("Reused", "1"), [documented, Reused.secure.base.operation])
            .getValue("paths").jsonObject
        val operation = paths.getValue("/reused/{key}").jsonObject.getValue("post").jsonObject
        assertEquals("checkBooking", operation.getValue("operationId").jsonPrimitive.content)
        val conflict = operation.getValue("responses").jsonObject.getValue("409").jsonObject
        assertEquals("Declined hold", conflict.getValue("description").jsonPrimitive.content)
        assertContains(conflict.getValue("content").toString(), "SoldOut")
        assertContains(conflict.getValue("content").toString(), "sold")
        assertEquals(3, Reused.operations.size)
        assertEquals(base.errors.cases.map { it.status }, Reused.assembled.base.errors.cases.map { it.status })
        val secure = paths.getValue("/secure-reused/{key}").jsonObject.getValue("post").jsonObject
        assertEquals("secureBooking", secure.getValue("operationId").jsonPrimitive.content)
    }

    @Test
    fun `duplicates across prefix local success and authentication are rejected`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.get("duplicate")
                // PREFIX_USE
                .errors(case(Status.NotFound))
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get("success")
                // PREFIX_USE
                .returns(Status.NotFound)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(Status.NotFound).get("auth")
                // PREFIX_USE
                .returns(Status.NoContent)
        }
    }

    @Test
    fun `a second malformed policy is rejected at assembly`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.get("malformed")
                // PREFIX_USE
                .errors(expiredBooking.malformed { Expired })
                .returns(Status.NoContent)
        }
    }
}
