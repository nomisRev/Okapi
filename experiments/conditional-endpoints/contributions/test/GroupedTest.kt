package contributions

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import fixed.*
import http.*
import http.cache.EntityTag
import http.cache.experiment.write.ifMatch
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import products.NewProduct

class GroupedTest {
    private val id: Long = 1
    private val edit = Rename(id, RequiredMatch(EntityTag.strong("v1")), NewProduct("Keyboard"))

    @Test
    fun securityIsIndependentOfInputValidation() = runTest {
        val bearer = Security.bearer()
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
            if (token != "Ada") raise(Status.Unauthorized)
            token
        }
        val update = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .put { "products" / long("id") }
            .checkedParameters { id -> Parts.Rename(id, requiredMatch(), json<NewProduct>()) }
            .errors(Status.PreconditionFailed)
            .returns(Status.NoContent)
        val app = routes(update.server(auth) { _, _ -> fail("invalid input reached the handler") })
        val transport = HttpClient { request -> app(request.copy(headers = request.headers.without("If-Match"))) }
        fun client(token: String): suspend context(
            Raise<Status.Unauthorized>, Raise<RequestProblems>, Raise<Status.PreconditionFailed>
        ) (Rename) -> Status.NoContent = update.client(transport.with(bearer) { token })
        val denied = client("Bob")
        val allowed = client("Ada")
        assertEquals(Status.Unauthorized, either<Any, Status.NoContent> { denied(edit) }.leftOrNull())
        val report = assertIs<RequestProblems>(either<Any, Status.NoContent> { allowed(edit) }.leftOrNull())
        assertEquals(428, report.code)
        assertEquals("If-Match", report.issues.single().name)
    }

    @Test
    fun aPeerCannotSmuggleA428ReportUnder400() = runTest {
        val app = routes(reported.server { fail("unexpected handler") })
        val request = reported.encode(edit)
        val client = reported.client(HttpClient {
            val response = app(request.copy(headers = request.headers.without("If-Match")))
            assertEquals(428, response.status.code)
            response.copy(status = Status.BadRequest)
        })
        val error = assertFailsWith<Rejected> { either<Any, Any> { client(edit) } }
        assertContains(error.message.orEmpty(), "disagrees")
    }

    @Test
    fun ordinaryPartsCarryThePolicyThroughTransforms() {
        val guard = Endpoint.put("guard").checkedParameters { ifMatch().transform({ it }, { it }) }
            .returns(Status.NoContent)
        assertEquals(listOf(400, 428), guard.errorOutputs.single().cases.map { it.status.code })
        assertEquals(listOf(400, 413, 415, 412), optionalReport.errorOutputs.flatMap { it.cases }.map { it.status.code })
    }
}
