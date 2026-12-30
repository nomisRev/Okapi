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
    fun `a missing scope returns the documented forbidden challenge`() = runTest {
        val oauth = Security.oauth2(clientCredentials("https://id/token"))
        val read = Endpoint(GET, "notes", case(Status.NoContent)).secured(oauth, "read")
        val server = routes(read.server(Authentication(oauth, granted = { emptySet<String>() }) { it }) { _ -> Status.NoContent })
        val response = server(Request(GET, ["notes"], headers = ["Authorization" to "Bearer token"]))
        assertEquals(Status.Forbidden, response.status)
        assertContains(response.headers["WWW-Authenticate"]!!, "insufficient_scope")
        val denied = operationOf(read).at("responses", "403")
        assertEquals(JsonPrimitive(true), denied.at("headers", "WWW-Authenticate")["required"])
        assertNull(denied["content"])
        val unscoped = Endpoint(GET, "notes", case(Status.NoContent)).secured(oauth)
        assertFalse("403" in operationOf(unscoped).at("responses"))
    }

    @Test
    fun `only unsafe cookie operations document the cross-site refusal`() = runTest {
        val session = Security.apiKey(Cookie.string("session"))
        val write = Endpoint(POST, "save", case(Status.NoContent)).secured(session)
        val server = routes(write.server(Authentication(session) { it }) { _ -> Status.NoContent })
        val response = server(Request(POST, ["save"], headers = ["Sec-Fetch-Site" to "cross-site"]))
        assertEquals(Status.Forbidden, response.status)
        val denied = operationOf(write).at("responses", "403")
        assertEquals(response.headers["Content-Type"], denied.at("content").keys.single())
        assertNull(denied["headers"])
        val read = Endpoint(GET, "read", case(Status.NoContent)).secured(session)
        assertFalse("403" in operationOf(read).at("responses"))
    }

    @Test
    fun `a declared forbidden response keeps its content and can also carry a scope challenge`() {
        val oauth = Security.oauth2(clientCredentials("https://id/token"))
        val read = Endpoint(GET, "notes", case(Status.NoContent), case(Status.Forbidden, json<Int>())).secured(oauth, "read")
        val denied = operationOf(read).at("responses", "403")
        assertContains(denied.at("content"), "application/json")
        assertEquals(JsonPrimitive(false), denied.at("headers", "WWW-Authenticate")["required"])
    }

    @Test
    fun `missing credentials on the server match the documented challenge`() = runTest {
        val basic = Security.basic("staff")
        val read = Endpoint(GET, "staff", case(Status.NoContent)).secured(basic)
        val server = routes(read.server(Authentication(basic) { credentials -> credentials.user }) { _ -> Status.NoContent })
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
        val read = Endpoint(GET, "home", case(Status.NoContent)).secured(visitor)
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
        val me = Endpoint(GET, "me", case(Status.NoContent)) { Cookie.string("theme").optional() }.secured(session)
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
        val a = Endpoint(GET, "a", case(Status.NoContent)).secured(header)
        val b = Endpoint(GET, "b", case(Status.NoContent)).secured(query)
        val c = Endpoint(GET, "c", case(Status.NoContent)).secured(Security.apiKey(Header.string("KEY")))
        val doc = openApi(info, [a,b,c])
        val schemes = doc.at("components","securitySchemes")
        assertEquals(["apiKey_Key","apiKey_Key2"], schemes.keys)
        assertEquals(Json.parseToJsonElement("""{"type":"apiKey","in":"query","name":"Key"}"""), schemes["apiKey_Key2"])
        val first = doc.at("paths","/a","get")
        assertEquals(first["security"], doc.at("paths","/c","get")["security"])
        assertFalse("parameters" in first)
        assertFalse("headers" in first.at("responses","401"))
    }

    @Test
    fun `OAuth flows share available scopes but each operation requires its own`() {
        val oauth = Security.oauth2(authorizationCode("https://id/auth","https://id/token"), clientCredentials("https://id/token"))
        val read = Endpoint(GET, "notes", case(Status.NoContent)).secured(oauth, "read")
        val write = Endpoint(PUT, "notes", case(Status.NoContent), case(Status.Unauthorized, text())).secured(oauth, "write")
        val doc = openApi(info, [read,write])
        val flows = doc.at("components","securitySchemes","oauth2","flows")
        assertEquals(["authorizationCode","clientCredentials"], flows.keys)
        for (flow in flows.values) assertEquals(["read","write"], flow.jsonObject.at("scopes").keys)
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
        val dpop = DPoP(oauth, orBearer = true, algorithms = ["ES256"]) { DPoP.Proof.Valid() }
        val pay = Endpoint(POST, "pay", case(Status.NoContent)).secured(dpop, "pay").stepUp(StepUp(["urn:example:mfa"], 5.minutes))
        val read = Endpoint(GET, "notes", case(Status.NoContent)).secured(oauth, "read")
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
