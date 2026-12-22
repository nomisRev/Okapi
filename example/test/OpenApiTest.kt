package example

import http.HttpClient
import http.openapi.ApiInfo
import http.openapi.openApiJson
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class OpenApiTest {
    @Test
    fun `the document describes the routes installed by the example server`() {
        val routes = appRoutes(HttpClient { error("Describing a route must not fetch keys") })
        val document = openApiJson(ApiInfo("Directory", "1"), routes.map { it.operation })
        val expected = checkNotNull(javaClass.getResource("/openapi.json")).readText()
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(document))
    }
}
