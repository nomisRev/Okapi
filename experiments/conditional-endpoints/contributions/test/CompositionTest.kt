package contributions

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import arrow.core.raise.recover
import current.contract.*
import fixed.*
import http.*
import http.cache.EntityTag
import http.cache.EntityTags
import http.cache.experiment.write.ifMatch
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import products.NewProduct
import products.Product

class CompositionTest {
    private val id: Long = 1
    private val edit = Rename(id, RequiredMatch(EntityTag.strong("v1")), NewProduct("Keyboard"))
    private val missing = strict.encode(edit).let { it.copy(headers = it.headers.without("If-Match")) }

    private fun codes(op: ResponseOperation) = op.errorOutputs.flatMap { it.cases }.map { it.status.code }

    @Test
    fun eachRecordContributesOnlyOnceAndBusinessErrorsAppend() {
        val tags = Endpoint.put("guard").request { ifMatch().input() }.independent(plain).returns(Status.NoContent)
        val count = Endpoint.put("count").request { Header.int("Count").input() }.independent(plain).returns(Status.NoContent)
        val body = Endpoint.put("name").request { json<NewProduct>().input() }.independent(plain).returns(Status.NoContent)
        assertEquals(listOf(400, 428), codes(tags))
        assertEquals(listOf(400), codes(count))
        assertEquals(listOf(400, 413, 415), codes(body))
        assertEquals(listOf(400, 413, 415, 428), codes(batch))
        assertEquals(listOf(400, 413, 415, 428, 412), codes(strict))
        assertEquals(listOf(400, 413, 415, 412), codes(permissive))
        assertEquals(codes(strict), codes(reported))
        assertEquals(codes(permissive), codes(optionalReport))
        assertEquals(5, strict.errorOutputs.size)
        assertEquals(2, reported.errorOutputs.size)
        assertEquals(5, withDetails.errorOutputs.size)
    }

    @Test
    fun independentErrorsAreInferredAcrossNestedGeneratedRecords() = runTest {
        val client: suspend context(
            Raise<InvalidRequest>, Raise<LargeRequest>, Raise<UnsupportedMedia>,
            Raise<MatchRequired>, Raise<Status.PreconditionFailed>
        ) (Rename) -> Product = strict.client(HttpClient(routes(strict.server { raise(Status.PreconditionFailed) })))
        assertEquals(Status.PreconditionFailed, either<Any, Product> { client(edit) }.leftOrNull())
        val update: suspend context(
            Raise<InvalidRequest>, Raise<LargeRequest>, Raise<UnsupportedMedia>, Raise<Status.PreconditionFailed>
        ) (Edit) -> Product = permissive.client(HttpClient(routes(permissive.server {
            Product(it.id, it.body.name, 2)
        })))
        val request = Edit(id, WriteConditions(), edit.body)
        assertEquals(2, either<Any, Product> { update(request) }.getOrNull()?.version)
        val submit: suspend context(Raise<RequestProblems>, Raise<Status.PreconditionFailed>) (Rename) -> Product =
            reported.client(HttpClient(routes(reported.server { Product(it.id, it.body.name, 2) })))
        assertEquals(2, either<Any, Product> { submit(edit) }.getOrNull()?.version)
    }

    @Test
    fun aScopedExchangeCanRecoverJustTheMissingHeaders() = runTest {
        val app = routes(withDetails.server { fail("unexpected handler") })
        val result = withDetails.exchange(HttpClient { app(missing) }, edit) { response ->
            either<Any, String> {
                recover({ response.decode().name }) { failure: MissingFields -> failure.issues.single().name }
            }
        }
        assertEquals("If-Match", result.getOrNull())
    }

    @Test
    fun widenedMarkersCannotAdvertisePhantomResponses() {
        val optional: InputField<EntityTags?, Nothing, MissingMatch> = ifMatch().optionalInput()
        assertFailsWith<IllegalArgumentException> {
            Endpoint.put("guard").request { optional }.independent(plain)
        }
    }

    @Test
    fun fiveMoreIndependentErrorsFitAfterFourAutomaticOnes() {
        val edit = Endpoint.put { "edit" / long("id") }
            .request { id -> Parts.Rename(id, requiredFields(), json<NewProduct>().input()) }
            .independent(plain)
            .errors(Status.NotFound).errors(Status.Conflict).errors(Status.Gone)
            .errors(Status.Forbidden).errors(Status.UnprocessableContent)
            .returns(Status.NoContent)
        assertEquals(9, edit.errorOutputs.size)
    }

    @Test
    fun aReusableBundleAddsSeveralBusinessErrorsAtOnce() = runTest {
        val business = errors(Status.NotFound).errors(Status.Conflict).errors(Status.PreconditionFailed)
        val path = Endpoint.put { "edit" / long("id") }
        val independent = path.request { id -> Parts.Rename(id, requiredFields(), json<NewProduct>().input()) }
            .independent(detailed).errors(business).returns(Status.NoContent)
        val grouped = path.checkedParameters { id -> Parts.Rename(id, requiredMatch(), json<NewProduct>()) }
            .errors(business).returns(Status.NoContent)
        assertEquals(listOf(400, 413, 415, 428, 404, 409, 412), codes(independent))
        assertEquals(codes(independent), codes(grouped))
        assertEquals(7, independent.errorOutputs.size)
        assertEquals(4, grouped.errorOutputs.size)
        val client: suspend context(
            Raise<RequestProblems>, Raise<Status.NotFound>, Raise<Status.Conflict>, Raise<Status.PreconditionFailed>
        ) (Rename) -> Status.NoContent = grouped.client(HttpClient(routes(grouped.server { raise(Status.Conflict) })))
        assertEquals(Status.Conflict, either<Any, Status.NoContent> { client(edit) }.leftOrNull())
        val collide = errors(Status.NotFound).errors(Status.PreconditionRequired)
        assertFailsWith<IllegalStateException> {
            path.checkedParameters { id -> Parts.Rename(id, requiredMatch(), json<NewProduct>()) }.errors(collide)
        }
    }

    @Test
    fun aDuplicateBusinessStatusFailsAtDeclarationTime() {
        val inputs = Endpoint.put("edit").request { ifMatch().input() }.independent(plain)
        val failure = assertFailsWith<IllegalStateException> { inputs.errors(Status.PreconditionRequired) }
        assertContains(failure.message.orEmpty(), "same status")
        assertFailsWith<IllegalStateException> { inputs.errors(case(Status.BadRequest, json<String>())) }
    }

    @Test
    fun openApiReflectsTheSelectedFormatAndOmissionPolicy() {
        fun responses(operation: Operation): JsonObject {
            val doc = openApi(ApiInfo("Products", "1"), [operation])
            return doc.getValue("paths").jsonObject.values.single().jsonObject
                .getValue("put").jsonObject.getValue("responses").jsonObject
        }
        fun media(op: Operation, status: Int) = responses(op).getValue(status.toString()).jsonObject
            .getValue("content").jsonObject.keys.single().substringBefore(';')
        for (code in [400, 413, 415, 428]) {
            assertEquals("text/plain", media(strict, code))
            assertEquals("application/json", media(reported, code))
            assertEquals(if (code == 400 || code == 428) "application/json" else "text/plain", media(withDetails, code))
        }
        assertFalse("428" in responses(optionalReport))
        assertFalse("428" in responses(permissive))
        assertFalse("content" in responses(reported).getValue("412").jsonObject)
    }
}
