package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes

class SecurityTest {
    private val info = ApiInfo("Test", "1")

    @Test
    fun `missing credentials on the server match the documented challenge`() = runTest {
        val basic = Security.basic("staff")
        val read = Endpoint(GET, "staff", noContent()).secured(basic)
        val server = routes(read.server(Authentication(basic) { credentials -> credentials.user }) { _ -> Unit })
        val response = server(Request(GET, ["staff"]))
        assertEquals(Status.Unauthorized, response.status)
        assertTrue(response.headers["WWW-Authenticate"]!!.startsWith("Basic"))
        val document = openApi(info, [read])
        val scheme = document.at("components","securitySchemes","basic")
        assertEquals(Json.parseToJsonElement("""{"type":"http","scheme":"basic"}"""), scheme)
        val operation = document.at("paths","/staff","get")
        assertEquals(Json.parseToJsonElement("""[{"basic":[]}]"""), operation["security"])
        assertContains(operation.at("responses","401","headers").keys, "WWW-Authenticate")
    }

    @Test
    fun `optional credentials allow anonymous requests and retain additional inputs`() {
        val visitor = Security.bearer().optional().with(Header.int("Version"))
        val read = Endpoint(GET, "home", noContent()).secured(visitor)
        val op = operationOf(read)
        assertEquals(Json.parseToJsonElement("""[{"bearer":[]},{}]"""), op["security"])
        assertFalse("401" in op.at("responses"))
        val parameter = op.getValue("parameters").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("Version"), parameter["name"])
        assertEquals(JsonPrimitive(true), parameter["required"])
    }

    @Test
    fun `a session in a cookie is an API key in a cookie and a cookie is a parameter`() {
        val session = Security.apiKey(Cookie.string("session"))
        val me = Endpoint(GET, "me", noContent()) { Cookie.string("theme").optional() }.secured(session)
        val doc = openApi(info, [me])
        // OpenAPI 3.2, 4.27.1 and 4.12.1.
        assertEquals(Json.parseToJsonElement("""{"type":"apiKey","in":"cookie","name":"session"}"""), doc.at("components","securitySchemes")["apiKey_session"])
        val parameter = (doc.at("paths","/me","get")["parameters"] as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject
        assertEquals(JsonPrimitive("theme"), parameter["name"])
        assertEquals(JsonPrimitive("cookie"), parameter["in"])
        assertEquals(JsonPrimitive(false), parameter["required"])
    }

    @Test
    fun `API keys distinguish locations and share equivalent headers without documenting credentials twice`() {
        val header = Security.apiKey(Header.string("Key"))
        val query = Security.apiKey(Query.string("Key"))
        val a = Endpoint(GET, "a", noContent()).secured(header)
        val b = Endpoint(GET, "b", noContent()).secured(query)
        val c = Endpoint(GET, "c", noContent()).secured(Security.apiKey(Header.string("KEY")))
        val doc = openApi(info, [a,b,c])
        val schemes = doc.at("components","securitySchemes")
        assertEquals(setOf("apiKey_Key","apiKey_Key2"), schemes.keys)
        assertEquals(Json.parseToJsonElement("""{"type":"apiKey","in":"query","name":"Key"}"""), schemes["apiKey_Key2"])
        val first = doc.at("paths","/a","get")
        assertEquals(first["security"], doc.at("paths","/c","get")["security"])
        assertFalse("parameters" in first)
        assertFalse("headers" in first.at("responses","401"))
    }

    @Test
    fun `OAuth flows share available scopes but each operation requires its own`() {
        val oauth = Security.oauth2(authorizationCode("https://id/auth","https://id/token"), clientCredentials("https://id/token"))
        val read = Endpoint(GET, "notes", noContent()).secured(oauth, "read")
        val write = Endpoint(PUT, "notes", noContent(), case(Status.Unauthorized, text())).secured(oauth, "write")
        val doc = openApi(info, [read,write])
        val flows = doc.at("components","securitySchemes","oauth2","flows")
        assertEquals(setOf("authorizationCode","clientCredentials"), flows.keys)
        for (flow in flows.values) assertEquals(setOf("read","write"), flow.jsonObject.at("scopes").keys)
        assertEquals(JsonPrimitive("https://id/auth"), flows.at("authorizationCode")["authorizationUrl"])
        assertFalse("authorizationUrl" in flows.at("clientCredentials"))
        val put = doc.at("paths","/notes","put")
        assertEquals(Json.parseToJsonElement("""[{"oauth2":["write"]}]"""), put["security"])
        assertContains(put.at("responses","401","headers").keys, "WWW-Authenticate")
        assertContains(put.at("responses","401").keys, "content")
    }

    @Test
    fun `a token that is bound to a key and a login that an endpoint asks for are described in words`() {
        val oauth = Security.oauth2(clientCredentials("https://id/token")).protectedResource("https://api.example.com")
        val dpop = DPoP(oauth, orBearer = true, algorithms = ["ES256"]) { true }
        val pay = Endpoint(POST, "pay", noContent()).secured(dpop, "pay").stepUp(StepUp(["urn:example:mfa"], 5.minutes))
        val read = Endpoint(GET, "notes", noContent()).secured(oauth, "read")
        val doc = openApi(info, [pay, read])
        // OpenAPI knows OAuth 2, and the description says how the token is sent (RFC 9449, 7.1).
        val scheme = doc.at("components", "securitySchemes", "dpop")
        assertEquals(JsonPrimitive("oauth2"), scheme["type"])
        assertEquals(setOf("pay"), scheme.at("flows", "clientCredentials", "scopes").keys)
        assertContains(scheme["description"]!!.jsonPrimitive.content, "Authorization: DPoP")
        assertContains(scheme["description"]!!.jsonPrimitive.content, "Authorization: Bearer")
        assertEquals(setOf("read"), doc.at("components", "securitySchemes", "oauth2", "flows", "clientCredentials", "scopes").keys)
        assertEquals(Json.parseToJsonElement("""[{"dpop":["pay"]}]"""), doc.at("paths", "/pay", "post")["security"])
        // What the endpoint asks of a login is said with the header that tells a client of it (RFC 9470, 3).
        assertEquals(
            JsonPrimitive("A token whose login falls short is answered with `error=\"insufficient_user_authentication\"`, `acr_values=\"urn:example:mfa\"`, `max_age=\"300\"` (RFC 9470)."),
            doc.at("paths", "/pay", "post", "responses", "401", "headers", "WWW-Authenticate")["description"],
        )
        assertFalse("description" in doc.at("paths", "/notes", "get", "responses", "401", "headers", "WWW-Authenticate"))
    }
}
