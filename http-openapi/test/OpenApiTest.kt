package http.openapi

import http.Endpoint
import http.Header
import http.Method.*
import http.Origin
import http.Path
import http.Security
import http.Status
import http.case
import http.div
import http.given
import http.noContent
import http.ok
import http.secured
import http.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class OpenApiTest {
    private val info = ApiInfo("Users", "1")

    @Test
    fun `two endpoints share a path and keep their own responses`() {
        val user = "users" / Path.int("id")
        val read = Endpoint(GET, user, ok(text()), case(Status.NotFound)).given(Header.int("Version"))
        val remove = Endpoint(DELETE, user, noContent(), case(Status.Forbidden)).secured(Security.bearer())
        val api = ApiInfo("Users", "1", "Directory")
        val expected = Json.parseToJsonElement(
            """
            {
              "openapi": "3.2.0",
              "info": {"title": "Users", "version": "1", "description": "Directory"},
              "servers": [{"url": "https://api.example.com"}, {"url": "http://localhost:8080"}],
              "components": {"securitySchemes":{"bearer":{"type":"http","scheme":"bearer"}}},
              "paths": {
                "/users/{id}": {
                  "get": {
                    "operationId": "getUsersId",
                    "parameters": [{"name": "id", "in": "path", "required": true, "schema": {"type":"integer","format":"int32"}},
                                   {"name":"Version","in":"header","required":true,"schema":{"type":"integer","format":"int32"}}],
                    "responses": {
                      "200": {"description": "OK", "content":{"text/plain; charset=utf-8":{"schema":{"type":"string"}}}},
                      "404": {"description": "Not Found"},
                      "400": {"description":"Bad Request","content":{"text/plain; charset=utf-8":{"schema":{"type":"string"}}}}
                    }
                  },
                  "delete": {
                    "operationId": "deleteUsersId",
                    "security": [{"bearer":[]}],
                    "parameters": [{"name": "id", "in": "path", "required": true, "schema": {"type":"integer","format":"int32"}}],
                    "responses": {
                      "204": {"description": "No Content"},
                      "400": {"description":"Bad Request","content":{"text/plain; charset=utf-8":{"schema":{"type":"string"}}}},
                      "401": {"description":"Unauthorized","headers":{"WWW-Authenticate":{"required":true,"schema":{"type":"string"}}}},
                      "403": {"description": "Forbidden"}
                    }
                  }
                }
              }
            }
            """,
        )
        val servers = listOf(Origin("https://api.example.com"), Origin("http://localhost:8080"))
        assertEquals(expected, openApi(api, [read, remove], servers))
        assertEquals(expected, Json.parseToJsonElement(openApiJson(api, [read, remove], servers)))
    }

    @Test
    fun `an empty API still has paths and omits optional fields`() {
        val expected = Json.parseToJsonElement("""{"openapi":"3.2.0","info":{"title":"Users","version":"1"},"paths":{}}""")
        assertEquals(expected, openApi(info, []))
    }

    @Test
    fun `an empty description is explicit and server URLs keep their priority`() {
        val servers = listOf(Origin("https://Z.example:443/"), Origin("http://[::1]:8080"), Origin("http://a.example:80"))
        val document = openApi(ApiInfo("Users", "2", ""), [], servers)
        assertEquals(Json.parseToJsonElement("""{"title":"Users","version":"2","description":""}"""), document["info"])
        val urls = """[{"url":"https://z.example"},{"url":"http://[::1]:8080"},{"url":"http://a.example"}]"""
        assertEquals(Json.parseToJsonElement(urls), document["servers"])
    }

    @Test
    fun `pretty and compact JSON preserve user text and the same document`() {
        val api = ApiInfo("A \"directory\"", "v1\\2", "First line\n\tCafé 🐝")
        val read = Endpoint(GET, "users", noContent())
        val pretty = openApiJson(api, [read])
        val compact = openApiJson(api, [read], json = Json)
        assertContains(pretty, '\n')
        assertFalse('\n' in compact)
        val expected = openApi(api, [read])
        assertEquals(expected, Json.parseToJsonElement(pretty))
        assertEquals(expected, Json.parseToJsonElement(compact))
        val fields = expected.getValue("info").jsonObject
        assertEquals(JsonPrimitive(api.title), fields["title"])
        assertEquals(JsonPrimitive(api.version), fields["version"])
        assertEquals(JsonPrimitive(api.description), fields["description"])
    }
}
