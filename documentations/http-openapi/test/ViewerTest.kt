package http.openapi

import http.*
import http.Method.GET
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ViewerTest {
    private val info = ApiInfo("Directory", "1")
    private val users = Endpoint(GET, "users", ok(text()))
    private val api = [users.server { "Ada" }]
    private val viewers = [Viewer.Scalar, Viewer.SwaggerUI, Viewer.Redoc]

    @Test
    fun `a proxy prefix belongs to the servers and leaves paths alone`() {
        val document = openApi(info, [users], serverPrefix = "/team/api/")
        assertEquals(Json.parseToJsonElement("""[{"url":"/team/api"}]"""), document["servers"])
        assertEquals(openApi(info, [users])["paths"], document["paths"])
        assertEquals(openApi(info, []), openApi(info, [], serverPrefix = "/"))
        val servers = [Origin("https://example.com"), Origin("http://[::1]:8000")]
        val json = openApiJson(info, [], servers, Json, serverPrefix = "café/a b?#%")
        val prefix = "/caf%C3%A9/a%20b%3F%23%25"
        val expected = """[{"url":"https://example.com$prefix"},{"url":"http://[::1]:8000$prefix"}]"""
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(json).jsonObject["servers"])
        assertFailsWith<IllegalArgumentException> { openApi(info, [], serverPrefix = "/team/../other") }
    }

    @Test
    fun `the opt-in default page describes only the application routes`() = runTest {
        val page = Request(GET, ["help", "my docs"])
        val schema = Request(GET, ["help", "my docs", "openapi.json"])
        assertEquals(Status.NotFound, routes(api)(page).status)
        assertEquals(Status.NotFound, routes(api)(schema).status)
        val server = routes(api + documentation("/help/my docs", info, api, serverPrefix = "/team/api"))
        val response = server(page)
        assertEquals("text/html; charset=utf-8", response.headers["Content-Type"])
        val html = response.body.decodeToString()
        assertContains(html, "Scalar.createApiReference")
        assertContains(html, "./my%20docs/openapi.json")
        val json = server(schema)
        assertEquals("application/json", json.headers["Content-Type"])
        val expected = openApi(info, [users], serverPrefix = "/team/api")
        assertEquals(expected, Json.parseToJsonElement(json.body.decodeToString()))
        assertEquals("Ada", server(Request(GET, ["users"])).body.decodeToString())
        assertEquals(Status.MethodNotAllowed, server(Request(Method.POST, page.path)).status)
    }

    @Test
    fun `the same middleware protects each page and its document and callback`() = runTest {
        val document = openApi(info, [users])
        val guard: Middleware = { next -> { request ->
            if (request.headers["Cookie"] == "session=ok") next(request) else Response(Status.Unauthorized)
        } }
        for (viewer in viewers) {
            val docs = documentation("docs", document, viewer, assets = "./local/")
            val server = routes(api + docs.around { guard })
            assertEquals(Status.Ok, server(Request(GET, ["users"])).status)
            for (route in docs) {
                val request = checkNotNull(requestOrNull(GET, route.operation.path.template))
                assertEquals(Status.Unauthorized, server(request).status)
                val response = server(request.copy(headers = ["Cookie" to "session=ok"]))
                assertEquals(Status.Ok, response.status)
                val body = response.body.decodeToString()
                when (request.path.last()) {
                    "docs" -> assertEquals(viewer.render(document, "./docs", "./local/"), body)
                    "openapi.json" -> assertEquals(document, Json.parseToJsonElement(body))
                    "oauth2-redirect.html" -> assertContains(body, "../local/oauth2-redirect.js")
                    else -> fail("Unexpected route $request")
                }
                assertFalse("cdn.jsdelivr.net" in body)
            }
            assertEquals(if (viewer == Viewer.SwaggerUI) 3 else 2, docs.size)
        }
    }

    @Test
    fun `a root page and a static export can use sibling files`() = runTest {
        val document = openApi(info, [users, Endpoint(Method("PURGE"), "users", case(Status.NoContent))])
        for (viewer in viewers) {
            val server = routes(documentation("", document, viewer))
            val page = server(Request(GET, [])).body.decodeToString()
            assertEquals(viewer.render(document), page)
            assertContains(page, "./openapi.json")
            assertEquals(document, Json.parseToJsonElement(server(Request(GET, ["openapi.json"])).body.decodeToString()))
            when (viewer) {
                Viewer.Scalar -> assertContains(page, "standalone.js")
                Viewer.Redoc -> assertContains(page, "redoc.standalone.js")
                Viewer.SwaggerUI -> {
                    assertContains(page, "swagger-ui.css")
                    assertContains(page, "swagger-ui-bundle.js")
                    assertContains(page, "query PURGE")
                    assertContains(page, "./oauth2-redirect.html")
                    assertContains(page, "usePkceWithAuthorizationCodeGrant: true")
                }
            }
        }
    }

    @Test
    fun `HTML special characters stay in the title and attributes`() {
        val document = openApi(ApiInfo("</title><script>unexpected()</script>&", "1"), [])
        for (viewer in viewers) {
            val page = viewer.render(document, "a\" onload=\"bad", "/files?a=1&b=2")
            assertContains(page, "&lt;/title&gt;&lt;script&gt;unexpected()&lt;/script&gt;&amp;")
            assertContains(page, "a&quot; onload=&quot;bad/openapi.json")
            assertContains(page, "/files?a=1&amp;b=2")
            assertFalse("\" onload=" in page)
        }
        assertFailsWith<IllegalArgumentException> { documentation("docs/..", document) }
    }
}
