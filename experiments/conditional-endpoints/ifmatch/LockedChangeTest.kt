package writes

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.*
import http.cache.*
import http.cache.experiment.write.*
import http.netty.nettyClient
import http.netty.nettyServer
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.*
import kotlinx.coroutines.*
import products.*

class LockedChangeTest {
    private val id: Long = 1

    // Alternative for an If-Match-only write with a row count as its result.
    // No HTTP parsing in SQL. Only the application knows how a tag maps to a version.
    private fun Connection.update(key: Long, name: String, expected: IfMatch): Int {
        fun execute(predicate: String, versions: List<Int>): Int = prepareStatement(
            "UPDATE products SET name=?, version=version+1 WHERE id=?$predicate"
        ).use { update ->
            update.setString(1, name)
            update.setLong(2, key)
            versions.forEachIndexed { index, version -> update.setInt(index + 3, version) }
            update.executeUpdate()
        }
        return expected.fold(
            onAny = { execute("", []) },
            onStrongTags = { tags ->
                val versions = tags.mapNotNull { tag ->
                    val v = tag.revision.removePrefix("v").toIntOrNull()
                    v?.takeIf { tag.revision == "v$it" }
                }.distinct()
                if (versions.isEmpty()) 0
                else execute(" AND version IN (${versions.joinToString { "?" }})", versions)
            },
        )
    }

    @Test
    fun oneStatementKeepsWildcardDistinctFromZeroStrongCandidates() {
        DriverManager.getConnection("jdbc:h2:mem:").use { db ->
            db.createStatement().use { sql ->
                sql.execute("CREATE TABLE products(id BIGINT PRIMARY KEY, name VARCHAR, version INT)")
                sql.execute("INSERT INTO products VALUES (1, 'Keyboard', 1)")
            }
            assertEquals(0, db.update(id, "Never", IfMatch.None))
            assertEquals(0, db.update(id, "Never", IfMatch(EntityTag.weak("v1"))))
            assertEquals(0, db.update(id, "Never", IfMatch(EntityTag.strong("v01"))))
            val candidates = IfMatch(EntityTag.strong("v9"), EntityTag.strong("v1"), EntityTag.strong("x,y"))
            assertEquals(1, db.update(id, "First", candidates))
            assertEquals(0, db.update(id, "Never", candidates))
            assertEquals(1, db.update(id, "Second", IfMatch.Any))
            val missing: Long = 2
            assertEquals(0, db.update(missing, "Never", IfMatch.Any))
        }
    }

    private fun locked(url: String) = Changes { key, name, accepts ->
        withContext(Dispatchers.IO) {
            DriverManager.getConnection(url).use { db ->
                db.autoCommit = false
                val version = db.prepareStatement("SELECT version FROM products WHERE id=? FOR UPDATE").use { select ->
                    select.setLong(1, key)
                    select.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else null }
                }
                if (version == null || !accepts(version)) {
                    db.rollback()
                    UpdateProduct.VersionMismatch
                } else {
                    db.prepareStatement("UPDATE products SET name=?, version=version+1 WHERE id=?").use { update ->
                        update.setString(1, name)
                        update.setLong(2, key)
                        check(update.executeUpdate() == 1)
                    }
                    db.commit()
                    UpdateProduct.Updated(Product(key, name, version + 1))
                }
            }
        }
    }

    @Test
    fun onlyOneWriterMayUseTheOriginalVersion() = runBlocking {
        val url = "jdbc:h2:mem:${UUID.randomUUID()}"
        DriverManager.getConnection(url).use { keeper ->
            keeper.createStatement().use { sql ->
                sql.execute("CREATE TABLE products(id BIGINT PRIMARY KEY, name VARCHAR, version INT)")
                sql.execute("INSERT INTO products VALUES (1, 'Keyboard', 1)")
                resourceScope {
                    val server = nettyServer(routes(changeRoute(locked(url))), host = "127.0.0.1")
                    val http = nettyClient("http://127.0.0.1:${server.port}")
                    val send = change.client(http)
                    val expected = IfMatch(EntityTag.strong("v0"), EntityTag.strong("v1"))
                    val results = coroutineScope {
                        listOf("Left", "Right").map { name ->
                            async { either { send(Change(id, expected, NewProduct(name))) } }
                        }.awaitAll()
                    }
                    val winner = results.mapNotNull { it.getOrNull() }.single()
                    assertEquals(RenameError.Mismatch, results.mapNotNull { it.leftOrNull() }.single())
                    sql.executeQuery("SELECT name, version FROM products WHERE id=1").use { row ->
                        assertTrue(row.next())
                        assertEquals(winner.name, row.getString(1))
                        assertEquals(2, row.getInt(2))
                    }
                }
            }
        }
    }
}
