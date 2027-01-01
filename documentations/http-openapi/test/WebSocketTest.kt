package http.openapi

import http.*
import kotlinx.serialization.json.*
import kotlin.test.*

class WebSocketTest {
    @Test fun `the typed WebSocket documents the secured opening handshake`() {
        val socket = WebSocketEndpoint("chat" / Path.int("room")).messages(json<Int>(), text())
            .documented(id = "chat", tags = ["books"]).secured(Security.bearer())
        val doc = openApi(http.docs.ApiInfo("Library", "1"), [socket])
        val op = doc.at("paths", "/chat/{room}", "get")
        assertEquals(JsonPrimitive("chat"), op["operationId"])
        assertEquals(JsonPrimitive("room"), op.getValue("parameters").jsonArray.single().jsonObject["name"])
        assertTrue("101" in op.at("responses"))
        assertTrue("401" in op.at("responses"))
        assertTrue("bearer" in op.getValue("security").jsonArray.single().jsonObject)
        assertFalse("requestBody" in op)
    }
}
