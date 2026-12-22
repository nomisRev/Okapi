package http.openapi

import http.Endpoint
import http.Header
import http.Method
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
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
              "paths": {
                "/users/{id}": {
                  "get": {
                    "parameters": [{"name": "id", "in": "path", "required": true, "schema": {}}],
                    "responses": {
                      "200": {"description": "OK"},
                      "404": {"description": "Not Found"}
                    }
                  },
                  "delete": {
                    "parameters": [{"name": "id", "in": "path", "required": true, "schema": {}}],
                    "responses": {
                      "204": {"description": "No Content"},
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
    fun `QUERY has its own field and additional methods keep their spelling`() {
        val methods = listOf(GET, PUT, POST, DELETE, OPTIONS, HEAD, PATCH, TRACE, QUERY, CONNECT, Method("PURGE"), Method("get"))
        val document = openApi(info, methods.map { Endpoint(it, "/", case(Status(299))) })
        val root = document.getValue("paths").jsonObject.getValue("/").jsonObject
        val response = Json.parseToJsonElement("""{"responses":{"299":{"description":""}}}""")
        val fixed = setOf("get", "put", "post", "delete", "options", "head", "patch", "trace", "query")
        assertEquals(fixed + "additionalOperations", root.keys)
        for (field in fixed) assertEquals(response, root[field])
        val extra = root.getValue("additionalOperations").jsonObject
        assertEquals(setOf("CONNECT", "PURGE", "get"), extra.keys)
        for (operation in extra.values) assertEquals(response, operation)
    }

    @Test
    fun `literal braces are escaped and capture braces are preserved`() {
        val literal = Endpoint(GET, "café/{id}", noContent())
        val capture = Endpoint(GET, "café" / Path.int("id"), noContent())
        val paths = openApi(info, [literal, capture]).getValue("paths").jsonObject
        assertEquals(setOf("/caf%C3%A9/%7Bid%7D", "/caf%C3%A9/{id}"), paths.keys)
    }

    @Test
    fun `two operations cannot take the same method and path or differ only by a capture name`() {
        val read = Endpoint(GET, "users" / Path.int("id"), noContent())
        val byName = Endpoint(DELETE, "users" / Path.string("name"), noContent())
        assertFailsWith<IllegalArgumentException> { openApi(info, [read, read]) }
        assertFailsWith<IllegalArgumentException> { openApi(info, [read, byName]) }
    }

    @Test
    fun `a capture needs a name without braces in OpenAPI`() {
        for (name in listOf("", "a{b", "a}b")) {
            val read = Endpoint(GET, "users" / Path.int(name), noContent())
            assertFailsWith<IllegalArgumentException> { openApi(info, [read]) }
        }
    }
}
