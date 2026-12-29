package products

import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class Database private constructor(private val url: String) : Products {
    val queries = AtomicInteger()

    override suspend fun find(id: Long): Product? = withContext(Dispatchers.IO) {
        queries.incrementAndGet()
        DriverManager.getConnection(url).use { db ->
            db.prepareStatement("SELECT name, version FROM products WHERE id = ?").use { query ->
                query.setLong(1, id)
                query.executeQuery().use { row ->
                    if (row.next()) Product(id, row.getString(1), row.getInt(2)) else null
                }
            }
        }
    }

    override suspend fun rename(id: Long, name: String, expected: Int): UpdateProduct = withContext(Dispatchers.IO) {
        // Each request uses its own connection. The single statement commits atomically.
        DriverManager.getConnection(url).use { db ->
            db.prepareStatement(
                "UPDATE products SET name = ?, version = version + 1 WHERE id = ? AND version = ?"
            ).use { update ->
                update.setString(1, name)
                update.setLong(2, id)
                update.setInt(3, expected)
                if (update.executeUpdate() == 1) UpdateProduct.Updated(Product(id, name, expected + 1))
                else UpdateProduct.VersionMismatch
            }
        }
    }

    companion {
        suspend fun open(block: suspend (Database) -> Unit) = withContext(Dispatchers.IO) {
            val url = "jdbc:h2:mem:${UUID.randomUUID()}"
            DriverManager.getConnection(url).use { keeper ->
                keeper.createStatement().use { statement ->
                    statement.execute("CREATE TABLE products(id BIGINT PRIMARY KEY, name VARCHAR, version INT)")
                    statement.execute("INSERT INTO products VALUES (1, 'Keyboard', 1)")
                }
                block(Database(url))
            }
        }
    }
}
