package tickets

import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object SoldOut : Status(461, "Sold Out")

class OpenApiStatusTest {
    @Test
    fun `the custom reason is the response description unless the endpoint supplies one`() {
        val plain = Endpoint.get("availability").errors(SoldOut).returns(Status.NoContent)
        val described = Endpoint.get("tickets").errors(case(SoldOut).description("No seats left")).returns(Status.NoContent)
        val paths = openApi(ApiInfo("Tickets", "1"), listOf(plain, described)).getValue("paths").jsonObject
        fun description(path: String) = paths.getValue(path).jsonObject.getValue("get").jsonObject
            .getValue("responses").jsonObject.getValue("461").jsonObject.getValue("description").jsonPrimitive.content
        assertEquals("Sold Out", description("/availability"))
        assertEquals("No seats left", description("/tickets"))
    }
}
