package http

import http.Method.GET
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PathTest {
    private val user = "users" / Path.int("id")

    @Test
    fun `a path is matched and written segment by segment`() {
        val post = user / "posts" / Path.string("slug")
        assertEquals(mapOf("id" to "7", "slug" to "hello"), post.match(listOf("users", "7", "posts", "hello")))
        assertEquals(listOf("users", "7", "posts", "hello"), post.render(mapOf("id" to "7", "slug" to "hello")))
        assertEquals(null, post.match(listOf("users", "7", "posts")))
        assertEquals(null, post.match(listOf("users", "seven", "posts", "hello")))
        // The captures are a map like any other, both ways, and a path without one matches as the empty map.
        val captured = post.match(listOf("users", "7", "posts", "hello"))!!
        assertEquals(captured, mapOf("id" to "7", "slug" to "hello"))
        assertEquals(mapOf("id" to "7", "slug" to "hello").hashCode(), captured.hashCode())
        assertEquals(null, captured["name"])
        assertEquals(emptyMap(), literal("users/active").match(listOf("users", "active")))
    }

    @Test
    fun `a capture name holds neither brace and is not empty`() {
        // OpenAPI 3.2, 4.8.2: `template-expression-param-name = 1*( %x00-7A / %x7C / %x7E-10FFFF )`.
        for (name in listOf("", "{id}", "a}b", "a{"))
            assertEquals("A capture name is not empty and holds neither `{` nor `}` (OpenAPI 3.2, 4.8.2): `$name`.",
                assertFailsWith<IllegalArgumentException> { Path.string(name) }.message)
        // Any other character is one, `/` too: it is no segment, and `template` writes it in braces.
        assertEquals("/{a/b c?}/x", (Path.string("a/b c?") / "x").template)
    }

    @Test
    fun `an empty segment is no capture`() {
        // `/users/` is not the user "", as `/users` is not: a rule in front of the server sees another path.
        assertEquals(null, ("users" / Path.string("name")).match(listOf("users", "")))
        assertEquals(false, ("users" / Path.string("name")).matches(listOf("users", "")))
        assertEquals(null, ("users" / Path("name", Scalar("name", { it }, { it }))).match(listOf("users", "")))
        // A client does not write one.
        val get = Endpoint(GET, "users" / Path.string("name"), ok(json<String>()))
        assertFailsWith<IllegalArgumentException> { get.encode("") }
    }

    // Found by PIT (issue 42): `matches` was only ever asked about paths that it finds.
    @Test
    fun `matches finds what match finds and nothing else`() {
        val even = Scalar("even", { it.toInt().also { n -> require(n % 2 == 0) } }, Int::toString)
        val paths = listOf(user, user / "posts" / Path.string("slug"), "users" / Path("n", even), "users" / Path("n", even) / Path.int("id"), literal("users/active"))
        val segments = listOf("users", "active", "7", "8", "x", "", "posts")
        // Every list of these segments, up to three of them.
        val candidates = (1..3).runningFold(listOf(emptyList<String>())) { lists, _ -> lists.flatMap { list -> segments.map { list + it } } }.flatten()
        for (path in paths) for (candidate in candidates + listOf(listOf("users", "8", "7"), listOf("users", "7", "posts", "a"))) {
            assertEquals(path.match(candidate) != null, path.matches(candidate), "$path $candidate")
        }
        // A scalar of your own is parsed again when it is read, next to one that was parsed when it was matched.
        val captured = (("users" / Path("n", even) / Path.int("id")).match(listOf("users", "8", "7")) as Captured)
        assertEquals(Refused to 7, captured.parsed("n") to captured.parsed("id"))
        assertEquals(true, captured.containsKey("id") && !captured.containsKey("x"))
    }

    @Test
    fun `a path under a prefix keeps its captures`() {
        // The type says so: it still has the one capture of `user`.
        val api: Path1<Int> = "api/v1" / user
        assertEquals(mapOf("id" to "7"), api.match(listOf("api", "v1", "users", "7")))
        assertEquals(listOf("api", "v1", "users", "7"), api.render(mapOf("id" to "7")))
        assertEquals(null, api.match(listOf("users", "7")))
        // The path it was made from is not changed.
        assertEquals(mapOf("id" to "7"), user.match(listOf("users", "7")))

        val get = Endpoint(GET, "api" / user / "name", ok(json<String>()))
        assertEquals(Request(GET, listOf("api", "users", "7", "name"), headers = [acceptsJson]), get.encode(7))
    }

    @Test
    fun `the captures of a path are the input when no block names them`() = runTest {
        val repository = "repos" / Path.string("owner") / Path.string("name")
        val one = Endpoint(GET, user, ok(json<String>()))
        val two = Endpoint(GET, repository, ok(json<String>()))
        val three = Endpoint(GET, repository / "issues" / Path.int("number"), ok(json<String>()))
        assertEquals(Request(GET, listOf("users", "7"), headers = [acceptsJson]), one.encode(7))
        assertEquals(Request(GET, listOf("repos", "ada", "engine"), headers = [acceptsJson]), two.encode("ada" to "engine"))
        assertEquals(Request(GET, listOf("repos", "ada", "engine", "issues", "3"), headers = [acceptsJson]), three.encode(Triple("ada", "engine", 3)))

        val server = routes(
            two.server { (owner, name) -> "$owner/$name" },
            three.server { (owner, name, number) -> "$owner/$name#$number" },
        )
        val client = HttpClient(server)
        assertEquals("ada/engine", two.client(client)("ada" to "engine"))
        assertEquals("ada/engine#3", three.client(client)(Triple("ada", "engine", 3)))
    }

    @Test
    fun `a path has a function for each scalar of the standard library`() {
        val since = "events" / Path.instant("since") / Path.uuid("id")
        assertEquals(null, since.match(listOf("events", "yesterday", "123e4567-e89b-12d3-a456-426614174000")))
        assertEquals(
            mapOf("since" to "2026-12-19T10:15:30Z", "id" to "123e4567-e89b-12d3-a456-426614174000"),
            since.match(listOf("events", "2026-12-19T10:15:30Z", "123e4567-e89b-12d3-a456-426614174000")),
        )
    }
}
