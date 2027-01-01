package contributions

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import arrow.core.raise.recover
import current.contract.InvalidRequest
import current.contract.LargeRequest
import current.contract.MatchRequired
import current.contract.UnsupportedMedia
import http.*
import http.cache.EntityTag
import http.cache.EntityTags
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import products.NewProduct

class MultipleTest {
    private val input = Batch(EntityTags.Any, EntityTags(EntityTag.strong("v0")), 1, NewProduct("Keyboard"))
    private val encoded = batch.encode(input)
    private val absent = encoded.headers.without("If-Match").without("If-None-Match")
    private val missing = encoded.copy(headers = absent)
    private val mixed = missing.copy(headers = absent.without("Count") + ("Count" to "sensitive"), body = Content("{"))
    private val plainServer = routes(batch.server { fail("unexpected handler") })
    private val groupedServer = routes(batchReport.server { fail("unexpected handler") })
    private val hybridServer = routes(batchDetails.server { fail("unexpected handler") })

    // Simulate malformed input from a peer, then decode its real response with each typed client.
    private suspend fun textFailure(request: Request) = either<Any, Status.NoContent> {
        batch.client(HttpClient { plainServer(request) })(input)
    }.leftOrNull()

    private suspend fun groupedFailure(request: Request) = either<RequestProblems, Status.NoContent> {
        batchReport.client(HttpClient { groupedServer(request) })(input)
    }.leftOrNull() ?: fail("expected a grouped rejection")

    private suspend fun hybridFailure(request: Request) = either<Any, Status.NoContent> {
        batchDetails.client(HttpClient { hybridServer(request) })(input)
    }.leftOrNull()

    // Handle a pure 428 locally. A mixed response still belongs to the form as a whole.
    context(_: Raise<RequestProblems>)
    private suspend fun missingNames(request: Request): List<String> = recover({
        assertSame(Status.NoContent, batchReport.client(HttpClient { groupedServer(request) })(input))
        emptyList()
    }) { report: RequestProblems ->
        if (report.code != 428) raise(report)
        report.issues.map { it.name }
    }

    @Test
    fun localRecoveryNeverDropsAnUnrelatedIssue() = runTest {
        assertEquals(listOf("If-Match", "If-None-Match"),
            either<RequestProblems, List<String>> { missingNames(missing) }.getOrNull())
        val report = either<RequestProblems, List<String>> { missingNames(mixed) }.leftOrNull()
        assertEquals(groupedFailure(mixed), report)
    }

    @Test
    fun twoMissingConditionsHaveOneStatusAndTwoReasons() = runTest {
        val message = assertIs<MatchRequired>(textFailure(missing)).message
        assertContains(message, "If-Match")
        assertContains(message, "If-None-Match")
        val report = groupedFailure(missing)
        assertEquals(428, report.code)
        assertEquals(listOf("If-Match", "If-None-Match"), report.issues.map { it.name })
        assertTrue(report.issues.all { it.missing && it.kind == ProblemKind.MissingCondition })
        assertEquals(report.issues, assertIs<MissingFields>(hybridFailure(missing)).issues)
        for (app in [plainServer, groupedServer, hybridServer]) assertEquals(428, app(missing).status.code)
    }

    @Test
    fun aMixedFailureCarriesAllFourIndependentProblems() = runTest {
        assertIs<InvalidRequest>(textFailure(mixed))
        val report = groupedFailure(mixed)
        assertEquals(400, report.code)
        assertEquals(listOf(428, 428, 400, 400), report.issues.map { it.kind.code })
        assertEquals(listOf("If-Match", "If-None-Match", "Count"), report.issues.take(3).map { it.name })
        assertEquals("Body", report.issues.last().location)
        assertEquals(report.issues, assertIs<InvalidFields>(hybridFailure(mixed)).issues)
        for (app in [groupedServer, hybridServer]) {
            val response = app(mixed)
            assertEquals(400, response.status.code)
            assertFalse("sensitive" in response.body.decodeToString())
        }
    }

    @Test
    fun earlyLimitsShortCircuitAndMediaTypeCanCombineWithHeaderProblems() = runTest {
        val oversized = mixed.copy(body = Content("x".repeat(129)))
        assertIs<LargeRequest>(textFailure(oversized))
        assertIs<LargeRequest>(hybridFailure(oversized))
        assertEquals(ProblemKind.TooLarge, groupedFailure(oversized).issues.single().kind)
        val unsupported = encoded.copy(headers = encoded.headers.without("Content-Type") + ("Content-Type" to "image/png"))
        assertIs<UnsupportedMedia>(textFailure(unsupported))
        assertIs<UnsupportedMedia>(hybridFailure(unsupported))
        assertEquals(415, groupedFailure(unsupported).code)
        val both = unsupported.copy(headers = unsupported.headers.without("If-Match"))
        assertEquals(listOf(428, 415), groupedFailure(both).issues.map { it.kind.code })
        assertIs<InvalidFields>(hybridFailure(both))
    }

    @Test
    fun combinedReportKeepsDuplicateBadRequestReasons() = runTest {
        val invalid = encoded.copy(headers = encoded.headers.without("Count"), body = Content("{"))
        val report = groupedFailure(invalid)
        assertEquals(listOf(400, 400), report.issues.map { it.kind.code })
        assertEquals(report.issues, assertIs<InvalidFields>(hybridFailure(invalid)).issues)
    }
}
