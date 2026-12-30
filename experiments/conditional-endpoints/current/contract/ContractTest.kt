package current.contract

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import arrow.core.raise.recover
import fixed.Edit
import fixed.Rename
import fixed.RequiredMatch
import fixed.WriteConditions
import http.*
import http.cache.EntityTag
import http.cache.Validators
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import products.NewProduct
import products.Product

// The editor can handle just 428 and leave the other four errors to its caller.
context(_: Raise<InvalidRequest>, _: Raise<LargeRequest>, _: Raise<UnsupportedMedia>, _: Raise<Status.PreconditionFailed>)
private suspend fun save(http: HttpClient, edit: Rename, explain: (String) -> Unit): Product? {
    val send = required.client(http)
    return recover({ send(edit) }) { error: MatchRequired ->
        explain(error.message)
        null
    }
}

class ContractTest {
    private val id: Long = 1
    private val tag = EntityTag.strong("v1")
    private val edit = Rename(id, RequiredMatch(tag), NewProduct("Keyboard"))
    private val unguarded = Edit(id, WriteConditions(), edit.body)
    private val request = required.encode(edit)
    private val absent = request.copy(headers = request.headers.without("If-Match"))

    @Test
    fun recovering428StillPropagates412() = runTest {
        val app = routes(requiredRoute { _, _, _ -> null })
        val stripped = HttpClient { app(it.copy(headers = it.headers.without("If-Match"))) }
        var explanation = ""
        val missing = either<Any, Product?> { save(stripped, edit) { explanation = it } }
        assertTrue(missing.isRight())
        assertNull(missing.getOrNull())
        assertContains(explanation, "If-Match")
        val stale = either<Any, Product?> { save(HttpClient(app), edit) { fail(it) } }
        assertEquals(Status.PreconditionFailed, stale.leftOrNull())
    }

    @Test
    fun automatic428AndAnExplicitRaiseUseTheSameWireContract() = runTest {
        val missing = routes(required.server { fail("unexpected handler") })(absent)
        assertEquals(Status.PreconditionRequired, missing.status)
        val message = missing.body.decodeToString()
        assertContains(message, "If-Match")
        assertContains(message, "strong ETag")
        val problem = MatchRequired(message)
        val explicit = routes(required.server { raise(problem) })(request)
        assertEquals(missing.status, explicit.status)
        assertEquals(missing.headers["Content-Type"], explicit.headers["Content-Type"])
        assertEquals(message, explicit.body.decodeToString())

        // A well-typed required client always sends the field. Simulate an intermediary dropping it.
        val app = routes(required.server { fail("unexpected handler") })
        val send = required.client(HttpClient { app(it.copy(headers = it.headers.without("If-Match"))) })
        assertEquals(problem, either<Any, Product> { send(edit) }.leftOrNull())
    }

    @Test
    fun bothClientsDecodeOtherUnreadableRequestsWithoutReplacingTheirStatus() = runTest {
        val requiredApp = routes(required.server { fail("unexpected handler") })
        val optionalApp = routes(optional.server { fail("unexpected handler") })
        suspend fun check(broken: Request, status: Status, problem: (String) -> Any) {
            val raw = requiredApp(broken)
            assertEquals(status, raw.status)
            val expected = problem(raw.body.decodeToString())
            val save = required.client(HttpClient { requiredApp(broken) })
            val update = optional.client(HttpClient { optionalApp(broken) })
            assertEquals(expected, either<Any, Product> { save(edit) }.leftOrNull())
            assertEquals(expected, either<Any, Product> { update(unguarded) }.leftOrNull())
        }
        check(absent.copy(headers = absent.headers + ("If-Match" to "broken")), Status.BadRequest, ::InvalidRequest)
        check(request.copy(body = Content("a".repeat(129))), Status.ContentTooLarge, ::LargeRequest)
        // A whole-body read enforces its limit before any individual part sees the request.
        check(absent.copy(body = Content("a".repeat(129))), Status.ContentTooLarge, ::LargeRequest)
        val badMedia = request.headers.without("Content-Type") + ("Content-Type" to "image/png")
        check(request.copy(headers = badMedia), Status.UnsupportedMediaType, ::UnsupportedMedia)

        // Multiple problems with distinct statuses yield one 400 carrying both messages.
        val unsupported = absent.copy(headers = badMedia.without("If-Match"))
        for (broken in [unsupported, absent.copy(body = Content("{"))]) {
            val mixed = requiredApp(broken)
            assertEquals(Status.BadRequest, mixed.status)
            val detail = mixed.body.decodeToString()
            assertContains(detail, "If-Match")
            assertContains(detail, "body")
        }
    }

    @Test
    fun optionalClientHasFourErrorsAndTreats428AsUndeclared() = runTest {
        val store = Store { key, name, accepts ->
            if (accepts(Validators(tag))) Product(key, name, 2) else null
        }
        val update: suspend context(
            Raise<InvalidRequest>, Raise<LargeRequest>, Raise<UnsupportedMedia>, Raise<Status.PreconditionFailed>
        ) (Edit) -> Product = optional.client(HttpClient(routes(optionalRoute(store))))
        assertEquals(Product(id, edit.body.name, 2), either<Any, Product> { update(unguarded) }.getOrNull())
        val stale = edit.copy(conditions = RequiredMatch(EntityTag.strong("older")))
        val save: suspend context(
            Raise<InvalidRequest>, Raise<LargeRequest>, Raise<UnsupportedMedia>,
            Raise<Status.PreconditionFailed>, Raise<MatchRequired>
        ) (Rename) -> Product = required.client(HttpClient(routes(requiredRoute(store))))
        assertEquals(Status.PreconditionFailed, either<Any, Product> { save(stale) }.leftOrNull())
        val mismatched = optional.client(HttpClient(routes(requiredRoute(store))))
        val failure = assertFailsWith<UnexpectedStatus> { either<Any, Product> { mismatched(unguarded) } }
        assertEquals(Status.PreconditionRequired, failure.status)
    }
}
