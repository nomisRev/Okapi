package http.openapi

import http.*
import kotlinx.serialization.json.*
import kotlin.test.*

class EndpointInterpreterTest {
    private val info = ApiInfo("Independent errors", "1")

    @OptIn(GeneratedApi::class)
    @Test fun `independent errors describe the same wire contract as a combined output`() {
        val bearer = Security.bearer()
        val access = case(Status.Unauthorized)
        val missing = case(Status.NotFound)
        val gone = case(Status.Gone)
        val errors: Output<Status> = oneOf([access, missing, gone]) {
            when (it) { Status.Unauthorized -> 0; Status.NotFound -> 1; else -> 2 }
        }
        val path = "items" / Path.int("id")
        val existing = Endpoint(Method.GET, path, case(Status.NoContent), errors).secured(bearer).documented(id = "load")
        val independent = Endpoint.secured(bearer).errors(access).get(path).errors(missing, gone)
            .returns(Status.NoContent).id("load")
        assertEquals(openApi(info, [existing]), openApi(info, [independent]))
    }

    @Test fun `payload errors malformed selection and examples are all documented`() {
        val malformed = case(Status.UnprocessableContent, text()).malformed { "bad input" }
        val conflict = case(Status.Conflict, Header.int("Revision"))
        val endpoint = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
            .post("items").parameters { json<Int>() }.errors(Status.NotFound, conflict, malformed)
            .returns(Status.NoContent).errorExample(conflict, 7).id("save")
        val operation = openApi(info, [endpoint]).at("paths", "/items", "post")
        val responses = operation.at("responses")
        assertEquals(["204", "401", "404", "409", "422"], responses.keys)
        assertContains(responses.at("409", "headers"), "Revision")
        assertEquals(JsonPrimitive(7), responses.at("409", "headers", "Revision", "examples", "default")["dataValue"])
        assertContains(responses.at("422", "content"), "text/plain; charset=utf-8")
        assertFalse("400" in responses)
        assertContains(responses.at("401", "headers"), "WWW-Authenticate")
    }

    @Test fun `given fields retain all response alternatives`() {
        val endpoint = Endpoint.get("given").errors(Status.NotFound, Status.Gone)
            .returns(Status.NoContent).given(Header.int("Version"))
        val operation = openApi(info, [endpoint]).at("paths", "/given", "get")
        assertEquals(["204", "404", "410", "400"], operation.at("responses").keys)
        assertEquals(JsonPrimitive("Version"), operation.getValue("parameters").jsonArray.single().jsonObject["name"])
    }
}
