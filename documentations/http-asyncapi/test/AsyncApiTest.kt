package http.asyncapi

import http.*
import http.Method.*
import http.docs.ApiInfo
import kotlinx.serialization.json.*
import kotlin.test.*

private fun JsonObject.at(vararg keys: String) = keys.fold(this) { obj, key -> obj.getValue(key).jsonObject }

class AsyncApiTest {
    private val info = ApiInfo("Library", "1", "Books")
    private val feed = Endpoint(GET, "feed", ok(json.events<String>()))

    @Test fun `paired streams share a payload and keep distinct examples including null`() {
        val both = Endpoint(POST, "both", ok(json.events<String?>())) { json.lines<String?>() }
            .example(exampleFlow(["a", null]), exampleFlow(["b", null]), "batch")
        val doc = asyncApi(info, [both])
        val message = doc.at("channels", "postBoth", "messages").values.single().jsonObject
        val samples = message.getValue("examples").jsonArray.map { it.jsonObject }
        assertEquals([JsonPrimitive("a"), JsonNull, JsonPrimitive("b")], samples.map { it.getValue("payload") })
        assertEquals(3, samples.map { it["name"] }.distinct().size)
        assertEquals(doc.at("operations", "postBoth_send")["messages"], doc.at("operations", "postBoth_receive")["messages"])
        assertEquals(doc, Json.parseToJsonElement(asyncApiJson(info, [both])))
    }

    @Test fun `a socket can send and receive JSON null on the same connection`() {
        val socket = WebSocketEndpoint("nullable").messages(json<Int?>(), json<Int?>())
        val doc = asyncApi(info, [socket])
        val message = doc.at("channels", "getNullable", "messages").values.single().jsonObject
        assertEquals(JsonArray([JsonPrimitive("integer"), JsonPrimitive("null")]), message.at("payload")["type"])
    }

    @Test fun `overlapping payloads get separate references at one address`() {
        val socket = WebSocketEndpoint("counter").messages(json<Int>(), json<Double>())
        val doc = asyncApi(info, [socket])
        val channels = doc.at("channels")
        assertEquals(2, channels.size)
        for (channel in channels.values) {
            assertEquals(JsonPrimitive("/counter"), channel.jsonObject["address"])
            assertEquals(1, channel.jsonObject.at("messages").size)
        }
        assertNotEquals(doc.at("operations", "getCounter_send")["channel"], doc.at("operations", "getCounter_receive")["channel"])
    }

    @Test fun `a binary socket advertises the media type without inventing a JSON shape`() {
        val socket = WebSocketEndpoint("files").messages(text(), bytes()).documented(summary = "Upload", id = "files")
        val route = socket.server { fail("document generation called a handler") }
        val doc = asyncApi(info, [route.operation])
        val op = doc.at("operations", "files_send")
        val channel = op.at("channel").getValue("\$ref").jsonPrimitive.content.substringAfterLast('/')
        val msg = doc.at("channels", channel, "messages").values.single().jsonObject
        assertEquals(JsonPrimitive("Upload"), op["summary"])
        assertEquals(JsonPrimitive("application/octet-stream"), msg["contentType"])
        assertFalse("payload" in msg)
    }

    @Test fun `OAuth requirements refer to exactly the requested scopes`() {
        val oauth = Security.oauth2(clientCredentials("https://id.example/token"))
        val socket = WebSocketEndpoint("edit").messages(json<Int>(), json<Int>()).secured(oauth, "write")
        val doc = asyncApi(info, [feed.secured(oauth, "read"), socket])
        val schemes = doc.at("components", "securitySchemes")
        assertEquals(2, schemes.size)
        for ([key, scope] in ["getFeed_send" to "read", "getEdit_send" to "write", "getEdit_receive" to "write"]) {
            val ref = doc.at("operations", key).getValue("security").jsonArray.single().jsonObject
            val scheme = schemes.at(ref.getValue("\$ref").jsonPrimitive.content.substringAfterLast('/'))
            assertEquals(JsonArray([JsonPrimitive(scope)]), scheme["scopes"])
            val available: Set<String> = ["read", "write"]
            assertEquals(available, scheme.at("flows", "clientCredentials", "availableScopes").keys)
        }
    }

    @Test fun `optional handshake security and extra inputs stay separate`() {
        val key = Security.apiKey(Cookie.string("session")).optional().with(Header.int("Version"))
        val socket = WebSocketEndpoint("chat").secured(key).messages(text(), text())
        val doc = asyncApi(info, [socket])
        val op = doc.at("operations", "getChat_send")
        assertFalse("security" in op)
        assertTrue("x-optional-security" in op)
        val scheme = doc.at("components", "securitySchemes", "apiKey_session")
        assertEquals(JsonPrimitive("httpApiKey"), scheme["type"])
        assertEquals(JsonPrimitive("cookie"), scheme["in"])
        val headers = doc.at("channels", "getChat", "bindings", "ws", "headers")
        assertEquals("Version", headers.at("properties").keys.single())
    }

    @Test fun `prefix is encoded once and origins only advertise the protocols in use`() {
        val local = asyncApi(info, [feed], serverPrefix = "/team a//api/")
        assertFalse("servers" in local)
        assertEquals(JsonPrimitive("/team%20a/api/feed"), local.at("channels", "getFeed")["address"])
        val origins = [Origin("http://one.example"), Origin("https://two.example:8080")]
        val deployed = asyncApi(info, [feed], origins, "/team a//api/")
        assertEquals(2, deployed.at("servers").size)
        assertEquals(JsonPrimitive("/team%20a/api"), deployed.at("servers", "http")["pathname"])
        assertEquals(JsonPrimitive("https"), deployed.at("servers", "http2")["protocol"])
        assertEquals(JsonPrimitive("/feed"), deployed.at("channels", "getFeed")["address"])
        assertEquals(2, deployed.at("channels", "getFeed").getValue("servers").jsonArray.size)
        assertFailsWith<IllegalArgumentException> { asyncApi(info, [feed], serverPrefix = "team/../admin") }
    }

    @Test fun `duplicates are reported and buffered operations and raw streams add no channels`() {
        assertFailsWith<IllegalArgumentException> { asyncApi(info, [feed, feed]) }
        assertFailsWith<IllegalArgumentException> { asyncApi(info, [feed.documented(id = "a/b")]) }
        val doc = asyncApi(info, [Endpoint(GET, "health", ok(text())), Endpoint(GET, "raw", ok(stream()))])
        assertTrue(doc.at("channels").isEmpty())
        assertTrue(doc.at("operations").isEmpty())
    }
}
