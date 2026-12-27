package probe

import example.*
import http.*
import http.Method.*
import http.openapi.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

class ExamplesTest {
    private val info = ApiInfo("Examples", "1")
    private val dir = File(System.getenv("EXAMPLES_DIR"))

    @Test fun `one input and output describe the actual exchange`() = runTest {
        val input = SaveUser(42, "rev-A", NewUser("Ada Example"))
        val result = Saved.Created(User(42, "Ada Stored"), "/users/42")
        val created = UserApi.save.example(input, result, name = "created")
        val save = UserApi.save
        val received = routes(save.server { request -> assertEquals(input, request); result })(save.encode(input))
        assertEquals(received, created.output)
        val spec = openApi(info, [save]).add(created)
        File(dir, "created.json").writeText(spec.toString())
        val updated = save.example(SaveUser(17, null, NewUser("Grace")), Saved.Updated(User(17, "Grace")), "updated")
        val invalid = save.errorExample(ApiError.Invalid(["name is blank"]), name = "invalid")
        val document = spec.add(updated).add(invalid)
        File(dir, "save.json").writeText(document.toString())
        assertFailsWith<IllegalArgumentException> { spec.add(created) }
        assertEquals(Status.Created, created.output!!.status)
        assertEquals("/users/42", created.output.headers["Location"])
        assertEquals(Status.Ok, updated.output!!.status)
        assertEquals(Status.UnprocessableContent, invalid.output!!.status)
        for ([key, viewer] in ["scalar" to Viewer.Scalar, "swagger" to Viewer.SwaggerUI, "redoc" to Viewer.Redoc]) {
            File(dir, "$key.html").writeText(viewer.render(spec, assets = "./assets"))
        }
    }

    @Test fun `omit defaults and keep repeats and transforms`() {
        val one = search.requestExample(Search("Ada", Page(size = 7)))
        assertNull(one.input!!.query.build()["page"])
        assertEquals("7", one.input.query.build()["size"])
        val many = events.requestExample(Events(2, levels = [Level.Warning, Level.Error]))
        assertEquals(["Warning", "Error"], many.input!!.query.build().all("level"))
        val tags = RepositoryApi.tags.requestExample(Tags(Owner("a/b"), Repository("café")))
        assertEquals("a/b", tags.input!!.captures["owner"])
        val spec = openApi(info, [search, events, RepositoryApi.tags]).add(one).add(many).add(tags)
        File(dir, "fields.json").writeText(spec.toString())
    }

    @Serializable private sealed interface Payment {
        @Serializable @SerialName("bank") data class Bank(val iban: String) : Payment
    }

    @Test fun `a custom discriminator and explicit null`() = runTest {
        val format = Format(MediaType.Application.Json, Json { classDiscriminator = "via" })
        val pay = Endpoint(POST, "pay", ok(json<String?>())) { format<Payment>() }
        val sample = pay.example(Payment.Bank("BE"), null)
        assertEquals("""{"via":"bank","iban":"BE"}""", sample.input!!.body.decodeToString())
        assertEquals("null", sample.output!!.body.decodeToString())
        File(dir, "pay.json").writeText(openApi(info, [pay]).add(sample).toString())
    }

    @Test fun `a different wire representation can also have different rules`() {
        val body = text().length(min = 5) or json<String>().length(max = 2)
        val echo = Endpoint(POST, "echo", ok(body)) { body }
        assertFailsWith<Rejected> { echo.requestExample("ok") }
        val json = echo.requestExample("ok", "short", ["application/json"])
        val plain = echo.responseExample("hello", "long")
        assertFailsWith<Rejected> { echo.responseExample("hello", accept = ["application/json"]) }
        File(dir, "echo.json").writeText(openApi(info, [echo]).add(json).add(plain).toString())
    }

    @Test fun `encoding alone misses read-only restrictions`() = runTest {
        val positive = Endpoint(GET, "positive", noContent()) {
            Query.int("n").transform({ require(it > 0); it }, { it })
        }
        val written = positive.requestExample(-1).input!!
        assertFailsWith<Rejected> {
            positive.input.read(Incoming(written.captures, written.query.build(), written.headers.build(), written.body))
        }
        val short = Endpoint(POST, "short", noContent()) { text().limit(2) }
        val sample = short.requestExample("large").input!!
        assertEquals("large", short.input.read(Incoming(sample.captures, sample.query.build(), sample.headers.build(), sample.body)))
        val endpoint = routes(short.server { error("the server must reject this before calling the handler") })
        assertEquals(Status.ContentTooLarge, endpoint(short.encode("large")).status)
    }

    @Test fun `do not collect a stream or ask for credentials`() {
        val sample = UserApi.export.responseExample(flow { error("must never run") })
        assertFailsWith<IllegalArgumentException> { openApi(info, [UserApi.export]).add(sample) }
        val result = UserApi.me.endpoint.responseExample(User(1, "Alice"))
        val doc = openApi(info, [UserApi.me]).add(result)
        assertContains(doc.toString(), "Alice")
        assertContains(doc.toString(), "securitySchemes")
    }
}
