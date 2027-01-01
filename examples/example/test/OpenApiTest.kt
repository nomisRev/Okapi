package example

import http.*
import http.openapi.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenApiTest {
    @Test
    fun `the typed examples describe the exchange selected by the generated parts and cases`() = runTest {
        val input = SaveUser(42, "rev-A", NewUser("Ada Example"))
        val output = Saved.Created(User(42, "Ada Stored"), "/users/42")
        val save = UserApi.save.example(input, output, name = "created")
        val server = routes(save.server { request ->
            assertEquals(input, request)
            output
        })
        assertEquals(saved.response(output), server(save.encode(input)))

        val info = ApiInfo("Examples", "1")
        val created = openApi(info, [save])
        val all = save.responseExample(Saved.Updated(User(17, "Grace")))
            .errorExample(ApiError.Invalid(["name is blank"]))
        val document = openApi(info, [all])
        fun value(status: String, name: String): JsonElement =
            ["paths", "/users/{id}", "put", "responses", status, "content", "application/json", "examples", name, "dataValue"]
                .fold(document as JsonElement) { obj, key -> obj.jsonObject.getValue(key) }
        assertEquals(Json.encodeToJsonElement(output.user), value("201", "created"))
        assertEquals(Json.encodeToJsonElement(User(17, "Grace")), value("200", "default"))
        assertEquals(Json.encodeToJsonElement(ApiError.Invalid(["name is blank"])), value("422", "default"))
        System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
            File(dir, "created.json").writeText(created.toString())
            File(dir, "examples.json").writeText(document.toString())
            for ([key, viewer] in ["scalar" to Viewer.Scalar, "swagger" to Viewer.SwaggerUI, "redoc" to Viewer.Redoc]) {
                File(dir, "$key.html").writeText(viewer.render(created, assets = "./assets"))
            }
        }
    }

    @Test
    fun `the document describes the routes installed by the example server`() {
        val routes = appRoutes(HttpClient { error("Describing a route must not fetch keys") })
        val document = openApiJson(ApiInfo("Directory", "1"), routes.map { it.operation })
        val expected = checkNotNull(javaClass.getResource("/openapi.json")).readText()
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(document))
    }
}
