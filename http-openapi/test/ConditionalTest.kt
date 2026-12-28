package http.openapi

import http.*
import http.cache.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ConditionalTest {
    @Test
    fun `a conditional read declares optional headers and only 200 carries content`() {
        val get = Endpoint(Method.GET, "catalogue", conditional(text())) { conditions() }
        val operation = operationOf(get)
        val parameters = operation.getValue("parameters").jsonArray.map { it.jsonObject }
        assertTrue(parameters.any { it["name"] == JsonPrimitive("If-None-Match") && it["required"] != JsonPrimitive(true) })
        val responses = operation.at("responses")
        assertContains(responses.at("200"), "content")
        for (status in ["200", "304"]) assertContains(responses.at(status, "headers"), "ETag")
        for (status in ["304", "412"]) assertFalse("content" in responses.at(status))
    }
}
