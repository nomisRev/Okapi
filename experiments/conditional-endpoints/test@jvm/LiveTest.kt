package comparison

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.*
import http.cache.*
import http.cache.experiment.*
import http.netty.nettyClient
import http.netty.nettyServer
import java.net.URI
import java.net.http.HttpClient as Jdk
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.*

class LiveTest {
    @Test
    fun `all four handlers serve the same typed operations over Netty`() = runBlocking {
        for (make in variants) resourceScope {
            val store = Store()
            val server = nettyServer(routes(make(store)), host = "127.0.0.1")
            val client = nettyClient("http://127.0.0.1:${server.port}")
            val (read, cached, check) = Clients(client)
            assertEquals(expected, either { read(flowers) }.getOrNull())
            repeat(2) { assertEquals(expected, either { cached(flowers) }.getOrNull()) }
            assertEquals(2, store.lookups)
            val first = assertIs<Conditional.Found<Catalogue>>(either { check(flowers, Conditions()) }.getOrNull())
            val conditions = Conditions.revalidate(first.metadata.validators)
            assertIs<Conditional.NotModified>(either { check(flowers, conditions) }.getOrNull())
            assertEquals(Failure.Missing, either { read(Selection("missing")) }.leftOrNull())
            assertEquals(3, store.renders)
        }
    }

    @Test
    fun `gzip bytes and bodyless responses agree with the selected variant over HTTP`() = runBlocking {
        Jdk.newHttpClient().use { client ->
            for (make in listOf(::scopedRoute, ::versionedRoute, ::directRoute)) resourceScope {
                val store = Store()
                val server = nettyServer(routes(make(store)), host = "127.0.0.1")
                val uri = URI("http://127.0.0.1:${server.port}/catalogues/flowers")
                fun send(coding: String, tag: String? = null, head: Boolean = false) =
                    client.send(HttpRequest.newBuilder(uri).header("Accept-Encoding", coding).apply {
                        if (tag != null) header("If-None-Match", tag)
                        if (head) HEAD()
                    }.build(), BodyHandlers.ofByteArray())

                val full = send("gzip")
                assertEquals(200, full.statusCode())
                assertEquals("gzip", full.headers().firstValue("Content-Encoding").get())
                val bytes = GZIPInputStream(full.body().inputStream()).use { it.readBytes() }
                assertEquals(expected, Json.decodeFromString<Catalogue>(bytes.decodeToString()))
                val tag = full.headers().firstValue("ETag").get()
                for (head in [false, true]) {
                    val hit = send("gzip", tag, head)
                    assertEquals(304, hit.statusCode())
                    assertEquals(0, hit.body().size)
                    for (field in ["ETag", "Cache-Control", "Vary"]) {
                        assertEquals(full.headers().allValues(field), hit.headers().allValues(field))
                    }
                }
                assertEquals(406, send("*;q=0", tag).statusCode())
                assertEquals(1, store.renders)
            }
        }
    }

    // A real JDBC cursor. Read the revision immediately and the product only if needed.
    private suspend fun <T> query(read: suspend (EntityTag, ResultSet) -> T): T =
        DriverManager.getConnection("jdbc:h2:mem:").use { db ->
            db.autoCommit = false
            db.createStatement().use { statement ->
                statement.executeQuery("select 1 as revision, 'tulip' as product").use { row ->
                    check(row.next())
                    read(EntityTag.weak(row.getInt("revision").toString()), row)
                }
            }
        }

    private fun ResultSet.catalogueFor(input: Selection) =
        Catalogue(input.shop, getString("product"), getInt("revision"))

    @Test
    fun `a deferred JDBC read works on 304 but fails on 200 while scoped rendering handles both`() = runBlocking {
        val deferred = catalogue.versioned(Failure.Unacceptable) { input ->
            query { tag, row -> Representation(tag, lifetime, vary) { row.catalogueFor(input) } }
        }
        val scoped = catalogue.responding(Failure.Unacceptable) { input, respond ->
            query { tag, row -> respond(tag, lifetime, vary) { row.catalogueFor(input) } }
        }
        val validate = Conditions.revalidate(Validators(EntityTag.weak("1")))
        for (route in [deferred, scoped]) {
            val check = Clients(HttpClient(routes(route))).check
            assertIs<Conditional.NotModified>(either { check(flowers, validate) }.getOrNull())
        }
        val broken = Clients(HttpClient(routes(deferred))).read
        val error = assertFailsWith<SQLException> { either { broken(flowers) } }
        assertEquals(90007, error.errorCode) // H2 OBJECT_CLOSED
        val read = Clients(HttpClient(routes(scoped))).read
        assertEquals(expected, either { read(flowers) }.getOrNull())
    }
}
