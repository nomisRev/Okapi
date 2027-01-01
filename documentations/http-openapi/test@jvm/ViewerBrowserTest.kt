package http.openapi

import http.*
import http.Method.GET
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

// The browser probe serves these exact responses under /team/api, as a proxy would.
class ViewerBrowserTest {
    @Test
    fun `Swagger UI can send the exact framed request text`() {
        for ([key, body] in ["lines" to json.lines<String>(), "events-in" to json.events<String>()]) {
            val save = Endpoint(Method.POST, key, case(Status.NoContent)) { body }
                .requestExample(exampleFlow(["Ada + 茶", "second\nline"]))
            val document = openApi(ApiInfo("Streams", "1"), [save])
            val page = Viewer.SwaggerUI.render(document, assets = "./assets")
            System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
                File(dir, "$key.json").writeText(document.toString())
                File(dir, "$key.html").writeText(page)
            }
        }
    }

    @Test
    fun `Swagger UI receives named examples for both form encodings`() {
        val fields = Parts.Triple(Field.string("title"), Field.int("copies").list(),
            Parts.Pair(Field.boolean("gift").default(true), Field.string("note").nullable()))
        for ([key, body] in ["order" to form(fields), "multi" to multipart(fields)]) {
            val save = Endpoint(Method.POST, key, case(Status.NoContent)) { body }
                .requestExample(Triple("Ada + tea & 茶", [2, 7], false to null), "first")
                .requestExample(Triple("Another", [3], true to "later"), "second")
            val document = openApi(ApiInfo("Forms", "1"), [save])
            val page = Viewer.SwaggerUI.render(document, assets = "./assets")
            assertFalse("Ada" in page)
            System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
                File(dir, "$key.json").writeText(document.toString())
                File(dir, "$key.html").writeText(page)
            }
        }
    }

    @Test
    fun `all three pages point at the same mounted API`() = runTest {
        val purge = Endpoint(Method("PURGE"), "books", ok(json<Map<String, String>>())).documented(summary = "Purge books")
        val api = [purge.server { mapOf("echoValue" to "RECEIVED") }]
        val info = ApiInfo("Library & Co", "1")
        val expected = openApi(info, [purge], serverPrefix = "/team/api")
        val pages = buildJsonObject {
            for ([name, viewer] in ["scalar" to Viewer.Scalar, "swagger" to Viewer.SwaggerUI, "redoc" to Viewer.Redoc]) {
                val docs = documentation("docs/guide", info, api, viewer, serverPrefix = "/team/api", assets = "./assets")
                val server = routes(api + docs)
                val page = server(Request(GET, ["docs", "guide"]))
                val schema = server(Request(GET, ["docs", "guide", "openapi.json"]))
                assertEquals(Status.Ok, page.status)
                assertEquals(expected, Json.parseToJsonElement(schema.body.decodeToString()))
                put(name, page.body.decodeToString())
            }
            put("document", expected)
        }
        System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { File(it, "viewers.json").writeText(pages.toString()) }
    }
}
